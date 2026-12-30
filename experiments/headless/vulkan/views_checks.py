"""Check both live formats against frame.py and the Vulkan stream on the same device."""
import argparse
from pathlib import Path
import select
import struct
import subprocess
import tempfile

from capture import CapturedAtlas, Surface
from frame import Stream, batch
from live import atlas_header
from stream_checks import require


HEADER = struct.Struct("<4sIifQ4I")
SHIP, MOUNT = struct.Struct("<Ii7fI5f"), struct.Struct("<I3f")
SHOT, BEAM = struct.Struct("<QiI4f"), struct.Struct("<Q6f")
BINDING = struct.Struct("<I4f")
MAX_TICK = 2**31 - 1
CAMERA = (0, 0, 250)


def encode(tick, ships=b"", mounts=b"", shots=b"", beams=b"", *, bound=False):
    body = ships + mounts + shots + beams
    return HEADER.pack(b"HLV2" if bound else b"HLV1", HEADER.size + len(body), tick, tick / 60, 2**64 - 1,
                       len(ships)//(80 if bound else 60), len(mounts)//16, len(shots)//32, len(beams)//32) + body


def reference(data, atlas=None):
    """Use exactly the published binary32 values, including pivot and surface overrides."""
    magic, size, _, _, _, ships, mounts, shots, beams = HEADER.unpack_from(data)
    require(magic in (b"HLV1", b"HLV2") and size == len(data), "Need a single live view")
    stride = SHIP.size + (BINDING.size if magic == b"HLV2" else 0)
    mount_start = HEADER.size + stride * ships
    shot_start = mount_start + MOUNT.size * mounts
    beam_start = shot_start + SHOT.size * shots
    require(beam_start + BEAM.size * beams == size, "Wrong payload size")
    weapons, assets, objects = {}, {}, []
    for key, x, y, angle in MOUNT.iter_unpack(data[mount_start:shot_start]):
        weapons.setdefault(key, []).append(["MOUNT", str(key), "", "", x, y, angle])
    for offset in range(HEADER.size, mount_start, stride):
        key, owner, x, y, facing, w, h, cx, cy, flags, sa, arc, radius, hp, flux = SHIP.unpack_from(data, offset)
        name = Surface(*BINDING.unpack_from(data, offset + SHIP.size)) if magic == b"HLV2" else ""
        assets[str(key)] = (name, w, h, cx, cy)
        objects.append(["SHIP", str(key), str(owner), "", x, y, 0, 0, facing, hp, flux,
                        str(flags & 1), str(flags >> 1), sa, arc, radius])
        objects.extend(weapons.pop(key, ()))
    require(not weapons, "Unbound mounts")
    for key, owner, missile, x, y, angle, _ in SHOT.iter_unpack(data[shot_start:beam_start]):
        objects.append(["MISSILE" if missile else "SHOT", str(key), str(owner), "", x, y, 0, 0, angle])
    for key, *values in BEAM.iter_unpack(data[beam_start:]):
        objects.append(["BEAM", str(key), *values])
    return batch((assets, objects, {}, []), atlas=atlas)


def run(renderer, payload, camera=CAMERA, *, readback=False, fail=False, textured=False, steps=None):
    args = [renderer, "--views", "--profile"]
    if steps is not None:
        args.extend(("--interpolate", str(steps)))
    if textured:
        args.append("--atlas")
    if not readback:
        args.append("--no-readback")
    result = subprocess.run([*args, *map(str, camera)], input=payload, capture_output=True, timeout=60)
    log = result.stderr.decode()
    require(result.returncode == int(fail) and "Validation Error" not in log,
            f"Unexpected return {result.returncode} for {payload[:60].hex()}\n{log}")
    return result.stdout, log


def compare(renderer, records, camera, atlas=None):
    frames = [reference(record, atlas) for record in records]
    with Stream(renderer, atlas=atlas) as stream:
        images = [stream.render(data, camera) for data in frames]
    require(len(images) == 1 or len(set(images)) > 1, "The camera missed the test")
    payload = (atlas_header(atlas) if atlas else b"") + b"".join(records)
    result, log = run(renderer, payload, camera, readback=True, textured=bool(atlas))
    require(result == b"".join(images), f"Pixel mismatch at {camera}")
    require(run(renderer, payload, camera, textured=bool(atlas))[0] == b"".join(data[:4] for data in frames),
            "Wrong instance count")
    if len(records) > 1:
        require("avg_view_ms=" in log and f"warm_frames={len(records)-1} " in log, log)


def word(record, offset, value):
    return record[:offset] + struct.pack("<I", value) + record[offset+4:]


def live(renderer, records):
    # A slow writer may supply nothing else until the reader has presented this snapshot.
    args = [renderer, "--views", "--no-readback", *map(str, CAMERA)]
    with subprocess.Popen(args, stdin=subprocess.PIPE, stdout=subprocess.PIPE) as pipe:
        try:
            for record in records:
                pipe.stdin.write(record)
                pipe.stdin.flush()
                require(select.select([pipe.stdout], [], [], 15)[0], "Waited for next tick or EOF")
                require(pipe.stdout.read(4) == reference(record)[:4], "Wrong live frame")
            pipe.stdin.close()
            require(pipe.wait(15) == 0 and not pipe.stdout.read(), "Incomplete live close")
        finally:
            if pipe.poll() is None:
                pipe.kill()


def materials(renderer, s, t, mount, shot, beam):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        (root / "index.tsv").write_text("7\t3\t5\ta\n8\t4\t2\tb\n")
        for key, w, h in ((7, 3, 5), (8, 4, 2)):
            (root / f"{key}.txr").write_bytes(struct.pack("<4sIII", b"TXR1", key, w, h)
                    + b"".join(bytes((key*23, i*17, 200-i, 17*i)) for i in range(w*h)))
        atlas = CapturedAtlas(root)
        (root / "live-index.tsv").write_text("")
        empty = CapturedAtlas(root, startup=True)
    # Non-POT, replacement on the same ship, signed UVs and uncaptured fallback.
    first = encode(3, s+BINDING.pack(7, 0, 0, .75, .625)+t+BINDING.pack(8, 0, 0, 1, 1),
                   mount, shot, beam, bound=True)
    second = encode(9, t+BINDING.pack(7, .5, .5, -.5, -.25)+s+BINDING.pack(90, 0, 0, 1, 1), bound=True)
    hidden = encode(12, word(s, 20, 0) + BINDING.pack(7, 0, 0, 1, 1), mount, bound=True)
    compare(renderer, [first, second, hidden], CAMERA, atlas)
    compare(renderer, [second], CAMERA, atlas)
    compare(renderer, [first], CAMERA)
    compare(renderer, [first, second], CAMERA, empty)
    table = atlas_header(atlas)
    # Bindings, mount removal and shot disappearance take effect at the endpoint.
    expected = run(renderer, table+first+word(first, 8, 6)+second, readback=True, textured=True)[0]
    require(run(renderer, table+first+second, readback=True, textured=True, steps=2)[0] == expected,
            "Future material or missing previous object")
    pos = len(atlas.data)
    for bad in (b"", table[:pos], table[:-1], word(table, pos, 0), word(table, pos, 257),
                word(table, pos + 24, 7), word(table, pos + 8, 2**32-1), word(table, pos + 16, 0)):
        require(not run(renderer, bad+first, fail=True, textured=True)[0], "Malformed material table")
    for bad in (encode(0, s), word(first, 104, 0x7fc00000), word(first, 112, 0x3f800000),
                word(hidden, 104, 0x7fc00000)):
        require(not run(renderer, table+bad, fail=True, textured=True)[0], "Malformed HLV2 surface")
    print("PASS HLV2 atlas, ID changes, mirrored crops, fallback, malformed data and pixel parity")


def interpolate(renderer):
    def ship(key, x, y, facing, shield=0):
        return SHIP.pack(key, 0, x, y, facing, 22, 38, 9, 15, 2, shield, 70, 32, 500, .4)

    def shot(x, angle, key=2**63 + 4):
        return SHOT.pack(key, 0, 1, x, 95, angle, 0)

    def beam(x, width=3):
        return BEAM.pack(4, x, -95, x+50, -85, width, .8)

    # Reordering, both 360-degree crossings, a half turn with a mount,
    # teleport, new projectile ID, and independently moving beam endpoints.
    first = encode(0, ship(4,-30,0,0)+ship(3,-80,-55,350,10)+ship(8,-85,45,20),
                   MOUNT.pack(4,-12,0,0), shot(-50,350)+shot(55,0,4), beam(-60))
    last = encode(6, ship(8,85,45,20)+ship(3,0,-55,10,350)+ship(4,30,0,180),
                  MOUNT.pack(4,12,0,25), shot(80,0,5)+shot(10,10), beam(20,7))
    mid = encode(3, ship(4,0,0,90)+ship(3,-40,-55,360)+ship(8,-85,45,20),
                 MOUNT.pack(4,0,18,90), shot(-20,360)+shot(55,0,4), beam(-20))
    expected = run(renderer, first+mid+last, readback=True)[0]
    actual, log = run(renderer, first+last, steps=2, readback=True)
    require(expected == actual and "inputs=2 interpolated=1" in log, log)
    # No time advance, long gap, malformed endpoint and invalid step counts.
    data, log = run(renderer, first+word(last,12,0)+encode(17), steps=8)
    require(data == struct.pack("<3I",10,10,0) and "interpolated=0" in log, log)
    require(run(renderer, first+word(last,48,0x7fc00000), steps=4, fail=True)[0] == struct.pack("<I",10),
            "Malformed endpoint produced intermediate frames")
    for steps in (1,9):
        require(not run(renderer, first, steps=steps, fail=True)[0], "Invalid interpolation steps")
    print("PASS HLV interpolation, stable IDs, pivots, mounts, jumps, pause, endpoint validation")


def checks(renderer):
    interpolate(renderer)
    # Ship IDs need not be sorted. A mount under a phased ship tests alpha compositing order.
    s = SHIP.pack(9, 0, 0, 0, 117, 40, 100, 8, 41, 2, 45, 237, 80, 5000, .4)
    t = SHIP.pack(2, 1, -3, 0, 12, 72, 86, 36, 43, 3, 165, 119, 60, 991, .3)
    hidden = SHIP.pack(4, -1, 25, 4, 0, 0, 7, 0, 0, 2, 25, 300, 41, 100, 0)
    m1 = MOUNT.pack(9, -3, 0, 57)
    m2 = MOUNT.pack(2, 6, 8, -24)
    shot = SHOT.pack(2**63 + 1, 1, 0, -20, 92, 75.5, 0)
    missile = SHOT.pack(2, 0, 1, -48, -19, 110, 0)
    beam = BEAM.pack(7, 40, 20, -88, 52, 4.2, .37)
    materials(renderer, s, t, m1, shot, beam)
    full = encode(0, s+t+hidden, m1+m2, shot+missile, beam)
    samples = [full, encode(4), encode(MAX_TICK, t, m2, missile)]
    live(renderer, samples)
    for camera in (CAMERA, (-3, 12, 85)):
        compare(renderer, samples, camera)
    require(run(renderer, samples[-1])[0] == struct.pack("<I", 4), "Late join")
    limit = encode(0, s, shots=shot*65534)
    require(run(renderer, limit)[0] == struct.pack("<I", 65536), "Exact instance limit")
    single = encode(1, s, m1, shot, beam)
    bad = [b"", b"HLV2"+full[4:], full[:39], full[:-1], word(full, 4, len(full)+1),
           word(full, 8, 2**32-1), word(full, 12, 0xbf800000), word(full, 24, 2**32-1),
           HEADER.pack(b"HLV1", 40+60*65537, 0, 0, 0, 65537, 0, 0, 0),
           encode(0, s+s), encode(0, s, m2), encode(0, s+t, m2+m1),
           encode(0, s, shots=shot*65535), word(single, 76, 4),
           word(single, 128, 2), word(single, 144, 1)]
    # Include values unused by glyphs, such as hp and flux.
    for offset in (12, *range(48, 76, 4), *range(80, 100, 4), *range(104, 116, 4),
                   *range(132, 144, 4), *range(156, 180, 4)):
        bad.append(word(single, offset, 0x7fc00000))
    bad.append(word(single, 176, 0x7f800000))
    for payload in bad:
        require(not run(renderer, payload, fail=True)[0], "Malformed input produced a frame")
    for tail in (single, full, b"H", encode(2, t)[:-1], word(encode(2), 12, 0)):
        require(run(renderer, single+tail, fail=True)[0] == struct.pack("<I", 5),
                "A malformed second frame changed committed output")
    for camera in ((0, 0, 0), (0, "nan", 50), ("3foo", 0, 50)):
        require(not run(renderer, full, camera, fail=True)[0], "Invalid camera")
    print(f"PASS HLV1 pixels, live, tick gaps, late join, capacity, {len(bad)+8} malformed cases")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("renderer", type=Path)
    cli.add_argument("--view", type=Path, help="also check a single frame from ViewPublisher")
    cli.add_argument("--textures", type=Path, help="captured TXR1 directory for an HLV2 frame")
    args = cli.parse_args()
    checks(args.renderer)
    if args.view:
        record = args.view.read_bytes()
        compare(args.renderer, [record], (0, 0, 5000))
        if args.textures:
            compare(args.renderer, [record], (0, 0, 5000), CapturedAtlas(args.textures))
        count = reference(record)[:4]
        # Replay the same geometry to isolate native preparation from IPC and first use.
        result, profile = run(args.renderer, b"".join(word(record, 8, t) for t in range(101)))
        require(result == count*101 and "avg_view_ms=" in profile, "Recorded view replay")
        print(f"PASS recorded {record[:4].decode()} instances={int.from_bytes(count, 'little')}\n{profile}", end="")
