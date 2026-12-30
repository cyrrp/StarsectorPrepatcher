"""Cross-check each delivered binary snapshot against the independent, lossless TSV archive."""
import argparse
from collections import deque
import csv
import math
from pathlib import Path
import struct
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "vulkan"))
from live import HEADER, WINDOW, ARC, MAX_BYTES, atlas_header, unpack
from capture import CapturedAtlas


def committed(stream, clocks=None):
    last, version = -1, None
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
            clock, at, ordinal = previous, first - 1, -1
            arcs = memoryview(data)[len(data) - count * ARC.size:]
            for i, (step, now, _, *fields, order) in enumerate(ARC.iter_unpack(arcs)):
                expected = clocks.get(step) if clocks else None
                if (not first <= step <= tick or step < at or not clock <= now <= elapsed
                        or (step == tick) != (now == elapsed) or (step == 0) != (now == 0)
                        or (step == at and (now != clock or order != ordinal + 1))
                        or (step != at and step and now == clock)
                        or (step != at and order > (0 if i else total - count))
                        or (expected is not None and struct.pack("<f", now) != struct.pack("<I", expected))
                        or not all(map(math.isfinite, fields))):
                    raise ValueError("Invalid live arc")
                clock, at, ordinal = now, step, order
        last, version = tick, layout
        yield tick, data, window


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
    sent = signals = 0
    elapsed = 0.
    history = deque(maxlen=8)
    arc_count = 0
    arcs = deque(maxlen=256)
    with archive.open(encoding="utf-8") as file:
        rows = csv.reader(file, delimiter="\t", quoting=csv.QUOTE_NONE)
        for row in rows:
            tag = row[0]
            if tag == "TICK":
                tick = int(row[1])
                if window:
                    history.append((tick, elapsed, signals, arc_count))
                elapsed, rng = float(row[2]), int(row[3], 16)
                ships, mounts, shots, beams = bytearray(), bytearray(), bytearray(), bytearray()
            elif tag == "EVENT" and window:
                signals += 1
                if row[5] == "ARC":
                    arc_count += 1
                    arcs.append(ARC.pack(tick, elapsed, int(row[4]) & 0xffffffffffffffff, *map(float, row[6:10]),
                                         int(row[10]) & 0xffffffff, int(row[11]) & 0xffffffff,
                                         *map(float, row[12:]), int(row[3])))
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
                    total = arc_count - prior
                    extra = WINDOW.pack(bound, window[1], previous, min(total, 256), before, signals, total)
                    if total:
                        payload = b"".join(list(arcs)[-total:])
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
