"""Cross-check each delivered binary snapshot against the independent, lossless TSV archive."""
import argparse
import csv
from pathlib import Path
import struct
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "vulkan"))
from live import HEADER, MAX_BYTES, atlas_header, unpack
from capture import CapturedAtlas


def committed(stream):
    last = -1
    while head := stream.read(HEADER.size):
        if len(head) != HEADER.size:
            raise ValueError("Truncated live header")
        size = HEADER.unpack(head)[1]
        if not HEADER.size <= size <= MAX_BYTES:
            raise ValueError("Invalid live length")
        data = head + stream.read(size - HEADER.size)
        tick, _, _ = unpack(data)
        if tick <= last:
            raise ValueError("Repeated or reversed live tick")
        last = tick
        yield tick, data


def check(archive, stream, textures=None):
    if textures is not None:
        expected = atlas_header(CapturedAtlas(textures, startup=True))
        if stream.read(len(expected)) != expected:
            raise ValueError("The live atlas differs from the specified material set")
    frames = committed(stream)
    wanted, data = next(frames, (None, None))
    if data is None or textures is not None and data[:4] != b"HLV2":
        raise ValueError("Missing or incompatible live view")
    assets = {}
    surfaces = {}
    version = data[:4]
    sent = 0
    with archive.open(encoding="utf-8") as file:
        rows = csv.reader(file, delimiter="\t", quoting=csv.QUOTE_NONE)
        for row in rows:
            tag = row[0]
            if tag == "TICK":
                tick, elapsed, rng = int(row[1]), float(row[2]), int(row[3], 16)
                ships, mounts, shots, beams = bytearray(), bytearray(), bytearray(), bytearray()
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
                if version == b"HLV2":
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
                stride = 80 if version == b"HLV2" else 60
                header = HEADER.pack(version, len(data), tick, elapsed, rng, len(ships)//stride, len(mounts)//16,
                                     len(shots)//32, len(beams)//32)
                if data != header + ships + mounts + shots + beams:
                    raise ValueError(f"Different live view at tick {tick}")
                sent += 1
                wanted, data = next(frames, (None, None))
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
