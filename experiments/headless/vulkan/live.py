#!/usr/bin/env python3
"""Follow one headless combat. Pipe stdout to scene-vk --views. There is no feedback to the JVM."""
import argparse
import json
import math
import os
from pathlib import Path
import stat
import struct
import sys
import time

HEADER = struct.Struct("<4sIifQ4I")
CAPACITY = 65536
WINDOW = struct.Struct("<IifI3Q")
ARC = struct.Struct("<ifQ4f2I5fI")
EFFECT = struct.Struct("<ifQ48sII")
PAYLOAD = {4: struct.Struct("<7f20x"), 5: struct.Struct("<4fIi5fi"), 9: struct.Struct("<4f2I5f4x")}
TAG = struct.Struct("<ifQIHH")
FIELDS = {4: struct.Struct("<7f"), 5: PAYLOAD[5], 8: struct.Struct("<10f2I"), 9: struct.Struct("<4f2I5f"),
          11: struct.Struct("<7f2I"), 12: struct.Struct("<5f2I")}
EXTENDED = {b"HLV3": ARC, b"HLV4": EFFECT, b"HLV5": TAG}
MAX_BYTES = HEADER.size + CAPACITY * 80 + WINDOW.size + 256 * EFFECT.size


def tagged(data, count):
    """HLV5 has the HLV4 scene, followed by length-delimited events."""
    _, _, _, _, _, ships, mounts, shots, beams = HEADER.unpack_from(data)
    offset = HEADER.size + WINDOW.size + 80*ships + 16*mounts + 32*(shots + beams)
    view = memoryview(data)
    for _ in range(count):
        if offset + TAG.size > len(data):
            raise ValueError("Truncated effect header")
        tick, now, seed, order, kind, size = TAG.unpack_from(data, offset)
        offset += TAG.size
        if not kind or offset + size > len(data) or (kind in FIELDS and size != FIELDS[kind].size):
            raise ValueError("Invalid effect type or length")
        yield tick, now, seed, view[offset:offset+size], order, kind
        offset += size
    if offset != len(data):
        raise ValueError("Trailing effect bytes")


def unpack(data, *, with_window=False):
    if not HEADER.size <= len(data) <= MAX_BYTES:
        raise ValueError("Invalid live snapshot length")
    magic, size, tick, elapsed, rng, ships, mounts, shots, beams = HEADER.unpack_from(data)
    extra, window = 0, None
    if magic in EXTENDED:
        if len(data) < HEADER.size + WINDOW.size:
            raise ValueError("Missing live window")
        window = WINDOW.unpack_from(data, HEADER.size)
        bound, first, previous, count, before, through, total = window
        if (bound > 1 or not 0 <= first <= tick < first + 8 or not 0 <= previous <= elapsed
                or (first <= 1) != (previous == 0) or (tick == 0) != (elapsed == previous)
                or total > through - before or count != min(total, 256)):
            raise ValueError("Invalid live window")
        stride = 80 if bound else 60
        if magic == b"HLV5":
            extra = size - HEADER.size - stride * ships - 16 * mounts - 32 * (shots + beams)
            if bound != 1 or not TAG.size*count <= extra - WINDOW.size <= 256*EFFECT.size:
                raise ValueError("Invalid live extension size")
            for _ in tagged(data, count):
                pass
        else:
            extra = WINDOW.size + EXTENDED[magic].size * count
    else:
        stride = {b"HLV1": 60, b"HLV2": 80}.get(magic)
    if (not stride or size != len(data) or tick < 0 or not math.isfinite(elapsed) or elapsed < 0
            or size > HEADER.size + extra + stride * CAPACITY or shots + beams + mounts > CAPACITY
            or size != HEADER.size + extra + stride * ships + 16 * mounts + 32 * (shots + beams)):
        raise ValueError("Invalid live snapshot header")
    return (tick, elapsed, rng, window) if with_window else (tick, elapsed, rng)


def atlas_header(atlas):
    """TXR1 followed by the rectangle for each numeric logical texture ID."""
    table = bytearray(struct.pack("<I", len(atlas.bounds)))
    for key, rect in sorted(atlas.bounds.items()):
        table.extend(struct.pack("<5I", key, *rect))
    return atlas.data + table


def upload(directory, record):
    from capture import CapturedAtlas
    if record[:4] != b"HLV2" and not (record[:4] in EXTENDED and WINDOW.unpack_from(record, HEADER.size)[0]):
        raise ValueError("A live atlas requires --texture in the simulation")
    # Both before and after the output directory is moved, use the same
    # immutable index, even if additional images have been decoded meanwhile.
    stage = next(directory.glob("stage-*"), None)
    if stage is not None:
        try:
            return atlas_header(CapturedAtlas(stage / "set/textures", startup=True))
        except FileNotFoundError:
            pass
    return atlas_header(CapturedAtlas(directory / "textures", startup=True))


def read(path):
    # Replacing the path never changes an open file descriptor.
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb") as stream:
        if not stat.S_ISREG(os.fstat(fd).st_mode):
            raise ValueError("Expected a regular snapshot file")
        data = stream.read(MAX_BYTES + 1)
    return data, unpack(data)


def follow(directory, battle, interval, timeout):
    previous, seen = -1, 0
    elapsed = -1.
    deadline = time.monotonic() + timeout
    options = None
    relative = Path("view.hlv") if battle == 1 else Path(f"battle-{battle}/view.hlv")
    while time.monotonic() < deadline:
        if options is None:
            try:
                options = json.loads((directory / "run.json").read_text())["options"]
            except (FileNotFoundError, json.JSONDecodeError):
                time.sleep(interval)
                continue
            encounter = options["mode"] == "campaign" and options.get("encounter")
            limit = options["encounterLimit"] if encounter else options["steps"]
            if (not options.get("liveView") or not (options["mode"] == "combat" or encounter)
                    or battle > 1 + len(list(filter(None, options.get("nextSeeds", "").split(","))))):
                raise ValueError("This run has no live feed for the requested battle")
        path = directory / relative
        try:
            if not path.exists():
                stage = next(directory.glob("stage-*"), None)
                if stage is not None:
                    path = stage / "set" / relative
            # The sampler atomically publishes this index after the last view.
            # Check first, so that a racing close never makes an earlier read final.
            closed = path.with_name("frames.tsv").is_file()
            data, (tick, now, _) = read(path)
        except FileNotFoundError:
            if (directory / "simulation.log").exists() and not any(directory.glob("stage-*")) and not (directory / relative).exists():
                raise RuntimeError("The simulation exited before publishing the requested view") from None
        else:
            if tick < previous or tick > limit or now < elapsed:
                raise ValueError("Unexpected combat clock")
            if tick != previous:
                yield data
                previous, elapsed, seen = tick, now, seen + 1
                deadline = time.monotonic() + timeout
            if closed:
                if not encounter and tick != limit:
                    raise ValueError(f"Incorrect final tick {tick}, expected {limit}")
                print(f"views={seen} skipped={tick+1-seen} last={tick}", file=sys.stderr)
                return
            if (path == directory / relative and (directory / "simulation.log").exists()
                    and not any(directory.glob("stage-*")) and not path.with_name("frames.tsv").is_file()):
                raise RuntimeError(f"Simulation ended at tick {tick} without a completed frame index")
        time.sleep(interval)
    raise TimeoutError(f"No new view after tick {previous}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=Path)
    parser.add_argument("--battle", type=int, default=1)
    materials = parser.add_mutually_exclusive_group()
    materials.add_argument("--atlas", action="store_true", help="send startup materials before the snapshots")
    materials.add_argument("--atlas-only", action="store_true", help="send only startup materials for native --follow")
    parser.add_argument("--interval-ms", type=int, default=4)
    parser.add_argument("--timeout", type=int, default=900, help="seconds without a new view")
    args = parser.parse_args()
    if min(args.battle, args.interval_ms, args.timeout) < 1:
        parser.error("Expected positive arguments")
    try:
        for i, record in enumerate(follow(args.run, args.battle, args.interval_ms / 1000., args.timeout)):
            if not i and (args.atlas or args.atlas_only):
                sys.stdout.buffer.write(upload(args.run, record))
                if args.atlas_only:
                    sys.stdout.buffer.flush()
                    break
            sys.stdout.buffer.write(record)
            sys.stdout.buffer.flush()
    except BrokenPipeError:
        # A stopped viewer need not wait for the remaining ticks. Closing the
        # buffered writer would retry the failed write during shutdown.
        with open(os.devnull, "wb") as discard:
            os.dup2(discard.fileno(), sys.stdout.fileno())
