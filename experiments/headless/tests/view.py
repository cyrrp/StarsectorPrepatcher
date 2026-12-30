"""Cross-check each delivered binary snapshot against the independent, lossless TSV archive."""
import argparse
from collections import deque
import csv
import math
from pathlib import Path
import re
import struct
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "vulkan"))
from live import HEADER, WINDOW, ARC, EFFECT, PAYLOAD, TAG, FIELDS, tagged, EXTENDED, MAX_BYTES, atlas_header, unpack
from capture import CapturedAtlas
from legacy_magic import _parse as parse_magic


def committed(stream, clocks=None):
    last, last_elapsed, version = -1, 0., None
    while head := stream.read(HEADER.size):
        if len(head) != HEADER.size:
            raise ValueError("Truncated live header")
        size = HEADER.unpack(head)[1]
        if not HEADER.size <= size <= MAX_BYTES:
            raise ValueError("Invalid live length")
        data = head + stream.read(size - HEADER.size)
        tick, elapsed, _, window = unpack(data, with_window=True)
        layout = data[:4], window and window[0]
        if (version and layout != version) or tick <= last:
            raise ValueError("Changed live format or unordered ticks")
        if window:
            _, first, previous, count, _, _, total = window
            clock, at, missing = previous, first - 1, total - count
            orders = {}
            lower = start = clock
            record = EXTENDED[data[:4]]
            body = memoryview(data)[len(data) - count * record.size:]
            records = tagged(data, count) if record is TAG else record.iter_unpack(body)
            formats = FIELDS if record is TAG else PAYLOAD
            for i, frame in enumerate(records):
                if record is ARC:
                    step, now, _, *fields, order = frame
                    kind = 9
                else:
                    step, now, _, payload, order, kind = frame
                    if kind not in formats and record is not TAG:
                        raise ValueError("Invalid live effect kind")
                    fields = formats[kind].unpack(payload) if kind in formats else ()
                    if (kind in formats and payload != formats[kind].pack(*fields) or
                            kind == 8 and not (0 < fields[11] < 2**31 and min(fields[2:4]) > 0
                                               and 0 <= fields[6] <= fields[7] < fields[8]
                                               and (0 <= fields[9] < now or fields[9] == now == 0)) or
                            kind == 11 and not (min(fields[:2]) >= 0 and max(fields[:2]) > 0
                                                and fields[2] > 0 and fields[6] > 0) or
                            kind == 12 and not (min(fields[2:4]) > 0 and 0 < fields[6] < 2**31) or
                            kind == 5 and (fields[4] > 2 or fields[5] <= 0 or not -1 <= fields[-1] <= 0xffffff)):
                        raise ValueError("Invalid live effect payload")
                if step != at:
                    orders.clear()
                    if i:
                        missing = 0
                    lower = clock
                    start = clock if step <= 1 or step == at + 1 else None
                    if start is None and step > last:
                        if step - 1 == last:
                            start = last_elapsed
                        else:
                            lower = max(lower, last_elapsed)
                if kind == 8:
                    prior = clocks.get(step - 1) if clocks else None
                    if ((fields[9] != start if start is not None else fields[9] <= lower)
                            or (prior is not None and struct.pack("<f", fields[9]) != struct.pack("<I", prior))):
                        raise ValueError("Invalid live sprite start time")
                    start = fields[9]
                expected = clocks.get(step) if clocks else None
                known = record is not TAG or kind in formats
                if (not first <= step <= tick or step < at or not clock <= now <= elapsed
                        or (step == tick) != (now == elapsed) or (step == 0) != (now == 0)
                        or (step == at and now != clock) or (step != at and step and now == clock)
                        or known and (order != orders[kind] if kind in orders else order > missing)
                        or (expected is not None and struct.pack("<f", now) != struct.pack("<I", expected))
                        or not all(map(math.isfinite, fields))):
                    raise ValueError("Invalid live effect")
                if known:
                    if kind not in orders:
                        missing -= order
                    orders[kind] = order + 1
                clock, at = now, step
        last, last_elapsed, version = tick, elapsed, layout
        yield tick, data, window


def archived_effect(version, tick, elapsed, row, start, textures, orders):
    prefix = tick, elapsed, int(row[4]) & 0xffffffffffffffff
    ordinal = int(row[3])
    if row[5] == "ARC":
        kind = 9
        fields = (*map(float, row[6:10]), int(row[10]) & 0xffffffff, int(row[11]) & 0xffffffff, *map(float, row[12:]))
        if version == b"HLV3":
            return ARC.pack(*prefix, *fields, ordinal)
    elif version in (b"HLV4", b"HLV5") and row[5] == "DEBRIS":
        kind, fields = 4, map(float, row[6:])
    elif version in (b"HLV4", b"HLV5") and row[5] == "BURST":
        kind = 5
        size = ("SMALL", "MEDIUM", "LARGE").index(row[10])
        fields = (*map(float, row[6:10]), size, int(row[11]), *map(float, row[12:17]),
                  -1 if row[17] == "null" else int(row[17]))
    elif version == b"HLV5" and row[5:7] == ["MAGIC", "BEAM"]:
        b = parse_magic(row)
        if not (min(b.duration, b.fade) >= 0 and max(b.duration, b.fade) > 0 and b.width > 0 and b.length > 0):
            return None
        kind = 11
        fields = (*b[1:8], b.core & 0xffffffff, b.fringe & 0xffffffff)
    elif version == b"HLV5" and row[5] == "MAGIC" and row[6] in ("BATTLE", "SINGLE"):
        s = parse_magic(row)
        if not (s.layer == "BELOW_INDICATORS_LAYER" and int(row[2]) == 0 and not s.parent and not s.death
                and not s.delayed and s.cx == s.cy == -1 and s.alpha == 1
                and (s.u, s.v, s.du, s.dv, s.src, s.dst) == (0, 0, 1, 1, 770, 1)):
            return None
        if s.texture not in textures:
            return None
        if s.kind == "SINGLE":
            if min(s.width, s.height) <= 0:
                return None
            kind, fields = 12, (s.x, s.y, s.width, s.height, s.angle)
        else:
            if not (s.vx == s.vy == s.width == s.height == 0 and min(s.gx, s.gy) > 0
                    and 0 <= s.fade_in <= s.full < s.fade_out):
                return None
            kind, fields = 8, (s.x, s.y, s.gx, s.gy, s.angle, s.spin, s.fade_in, s.full, s.fade_out, start)
        key = textures[s.texture]
        if not key:
            raise ValueError(f"Need one texture ID to verify {s.texture}")
        fields += (s.argb & 0xffffffff, key)
    else:
        return None
    if version == b"HLV5":
        if row[5] == "MAGIC":
            ordinal = orders.get(kind, 0)
            orders[kind] = ordinal + 1
        payload = FIELDS[kind].pack(*fields)
        return TAG.pack(*prefix, ordinal, kind, len(payload)) + payload
    return EFFECT.pack(*prefix, PAYLOAD[kind].pack(*fields), ordinal, kind)


def check(archive, stream, textures=None):
    if textures is not None:
        expected = atlas_header(CapturedAtlas(textures, startup=True))
        if stream.read(len(expected)) != expected:
            raise ValueError("The live atlas differs from the specified material set")
    frames = committed(stream)
    wanted, data, window = next(frames, (None, None, None))
    bound = window[0] if window else data is not None and data[:4] == b"HLV2"
    if data is None or textures is not None and not bound:
        raise ValueError("Missing or incompatible live view")
    assets = {}
    surfaces = {}
    version = data[:4]
    if version == b"HLV5":
        if textures is None:
            # Missions in a series share their root atlas. view.hlv itself has no TXR1 prefix.
            root = archive.parent
            textures = root / "textures"
            if (not textures.exists() and re.fullmatch(r"battle-[0-9]+", root.name)
                    and not (root / "run.json").is_file()):
                textures = root.parent / "textures"
        textures = CapturedAtlas(textures).resources
    sent = signals = 0
    elapsed = 0.
    history = deque(maxlen=8)
    effect_count = 0
    effects = deque(maxlen=256)
    with archive.open(encoding="utf-8") as file:
        rows = csv.reader(file, delimiter="\t", quoting=csv.QUOTE_NONE)
        for row in rows:
            tag = row[0]
            if tag == "TICK":
                tick = int(row[1])
                if window:
                    history.append((tick, elapsed, signals, effect_count))
                start, orders = elapsed, {}
                elapsed, rng = float(row[2]), int(row[3], 16)
                ships, mounts, shots, beams = bytearray(), bytearray(), bytearray(), bytearray()
            elif tag == "EVENT" and window:
                signals += 1
                if effect := archived_effect(version, tick, elapsed, row, start, textures, orders):
                    effect_count += 1
                    effects.append(effect)
            elif tag in ("ASSET", "SURFACE"):
                assets[row[1]] = tuple(map(float, row[3:7]))
                if tag == "SURFACE":
                    surfaces[row[1]] = struct.pack("<i4f", int(row[2]), *map(float, row[7:11]))
            elif tag == "SCENE" or tick != wanted:
                continue
            elif tag == "SHIP":
                flags = int(row[11]) + 2 * int(row[12])
                ships += struct.pack("<Ii7fI5f", int(row[1]), int(row[2]), float(row[4]), float(row[5]),
                                     float(row[8]), *assets[row[1]], flags, *map(float, row[13:16]),
                                     float(row[9]), float(row[10]))
                if bound:
                    if row[1] not in surfaces:
                        raise ValueError(f"No recorded binding for ship {row[1]} at tick {tick}")
                    ships += surfaces[row[1]]
            elif tag == "MOUNT":
                mounts += struct.pack("<I3f", int(row[1]), *map(float, row[4:7]))
            elif tag in ("SHOT", "MISSILE"):
                shots += struct.pack("<QiI3fI", int(row[1]), int(row[2]), tag == "MISSILE",
                                     float(row[4]), float(row[5]), float(row[8]), 0)
            elif tag == "BEAM":
                beams += struct.pack("<Q6f", int(row[1]), *map(float, row[2:8]))
            elif tag == "END":
                stride = 80 if bound else 60
                header = HEADER.pack(version, len(data), tick, elapsed, rng, len(ships)//stride, len(mounts)//16,
                                     len(shots)//32, len(beams)//32)
                extra = payload = b""
                if window:
                    n = tick - window[1] + 1
                    if n > len(history) or history[-n][0] != window[1]:
                        raise ValueError(f"Missing start of live window at tick {window[1]}")
                    _, previous, before, prior = history[-n]
                    total = effect_count - prior
                    extra = WINDOW.pack(bound, window[1], previous, min(total, 256), before, signals, total)
                    if total:
                        payload = b"".join(list(effects)[-total:])
                if data != header + extra + ships + mounts + shots + beams + payload:
                    raise ValueError(f"Different live view at tick {tick}")
                sent += 1
                wanted, data, window = next(frames, (None, None, None))
        if wanted is not None or not sent:
            raise ValueError("Missing or incomplete view")
    return sent


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("archive", type=Path)
    cli.add_argument("stream", type=Path)
    cli.add_argument("--textures", type=Path, help="Verify the atlas prefix against a matching material set")
    args = cli.parse_args()
    with args.stream.open("rb") as stream:
        print(f"Matched {check(args.archive, stream, args.textures)} live views against the combat archive")
