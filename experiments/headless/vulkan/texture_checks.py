"""TXR1 synthetic atlas, real Vulkan readback. No scene files or game assets."""
import math
from pathlib import Path
import struct
import sys
from frame import Atlas, packet, render


def check(ok, message):
    if not ok:
        raise AssertionError(message)


def ship(key, x, y, facing, phased=0):
    return ["SHIP", key, "0", "test", x, y, 0, 0, facing, 0, 0, str(phased), "0", 0, 0, 1]


def verify(ppm, camera):
    pixels = memoryview(ppm)[-1024 * 640 * 3:]
    cx, cy, span = camera

    def sample(x, y):
        col = math.floor(512 + (x - cx) * 640 / span)
        row = math.floor(320 - (y - cy) * 640 / span)
        index = 3 * (row * 1024 + col)
        return tuple(pixels[index:index+3])

    bg = sample(0, -180)
    check(bg == (6, 11, 21), "clear color")

    def expect(x, y, rgb, alpha=1):
        wanted = tuple(round(d + alpha * (s - d)) for s, d in zip(rgb, bg))
        actual = sample(x, y)
        check(all(abs(a-b) <= 1 for a, b in zip(wanted, actual)),
              f"at {x},{y} expected {wanted}, got {actual}")

    # Independent world-space centers for each source texel. Sprite 120x80,
    # bottom-left pivot (20,30), three texels across by two down.
    colors = [(255, 0, 0), (0, 255, 0), (0, 0, 255), (255, 255, 0), (0, 255, 255), bg]
    offsets = [(0, 30), (40, 30), (80, 30), (0, -10), (40, -10), (80, -10)]
    for (x, y), rgb in zip(offsets, colors):
        a = 128 / 255 if rgb == (0, 255, 255) else 1
        expect(-240+x, y, rgb, a)        # facing 90
        expect(-y, x, rgb, a)            # facing 180
        expect(240+y, -x, rgb, a * .36)  # facing 0, phased
        expect(-180+(x-y)/math.sqrt(2), 120+(x+y)/math.sqrt(2), rgb, a)
    expect(-265, 0, bg)
    expect(-143, 47, (0, 0, 255))
    expect(160, 150, (255, 255, 255))
    expect(160, 130, (0, 0, 0))
    check(sample(100, 0)[0] > 140, "missing procedural mount in sampled batch")


data = sys.stdin.buffer.read()
renderer = Path(sys.argv[1])
check(struct.unpack_from("<4sIII", data) == (b"TXR1", 1, 8, 4), "CPU storage metadata")
check(data[20:24] == bytes((255, 0, 0, 255)), "source mutation after snapshot")
check(data[40:48] == bytes(8) and data[-32:] == bytes(32), "texture padding")
atlas = Atlas(data, {"motif": (1, 0, 3, 2), "bars": (5, 0, 1, 2)})
assets = {key: ("motif", 120, 80, 20, 30) for key in "abcd"}
assets["e"] = ("bars", 20, 40, 10, 20)
objects = [ship("a", -240, 0, 90), ship("b", 0, 0, 180), ship("c", 240, 0, 0, 1),
           ship("d", -180, 120, 135), ship("e", 160, 140, 90),
           ["MOUNT", "b", "slot", "test", 100, 0, 0]]
snapshot = assets, objects, {}, []
batch = packet(snapshot, atlas=atlas)
check(batch.startswith(data), "missing upload")
for camera in [(0, 0, 640), (20, 35, 480)]:
    verify(render(renderer, batch, camera), camera)
check(batch == packet(snapshot, atlas=atlas), "mutation by camera")
for broken, regions in [(data[:-1], {}), (data, {"bad": (7, 0, 2, 1)})]:
    try:
        Atlas(broken, regions)
        raise AssertionError("bad TXR1 accepted")
    except ValueError:
        pass
print("PASS TXR1 CPU snapshot, padded atlas, Vulkan UVs, pivot, rotation, alpha, mixed batch and camera")
