"""Offline geometry, camera and readback checks for the two RC10 scenes."""
from pathlib import Path
import math
import sys
import tempfile
from frame import instances, legacy_splinter, packet, render, tick_at


def check(ok, message):
    if not ok:
        raise AssertionError(message)


def check_camera(snapshot):
    batch = packet(snapshot)
    before = render(renderer, batch, (0, 0, 1280))
    after = render(renderer, batch, (160, -80, 1280))
    check(before != after and packet(snapshot) == batch, "camera or packet mutation")
    check(before == render(renderer, batch, (0, 0, 1280)), "non-repeatable render")
    check(render(renderer, batch, (0, 0, 640)) != before, "zoom ignored")
    # Positive camera displacement lowers the screen coordinate of world points.
    # Inspect the friendly ship's center and a region around it, clear of the second ship.
    def cyan(image):
        pixels = memoryview(image)[-1024 * 640 * 3:]
        found = []
        for y in range(430, 600):
            for x in range(350, 600):
                idx = (y * 1024 + x) * 3
                if pixels[idx+2] > 100 and pixels[idx] < 100:
                    found.append((x, y))
        check(len(found) > 100, "friendly ship absent from Vulkan output")
        return tuple(sum(values) / len(found) for values in zip(*found))
    x0, y0 = cyan(before)
    x1, y1 = cyan(after)
    check(abs(x1-x0+80) < .1 and abs(y1-y0+40) < .1, "wrong pan or Y inversion")
    print(f"world batch unchanged, cyan centroid delta={x1-x0:.2f},{y1-y0:.2f} px")


renderer, core, mini = map(Path, sys.argv[1:])
snapshot = tick_at(core, 0)
check_camera(snapshot)
if snapshot[0]:
    ships = [s for s in instances(snapshot) if s[6] == 1]
    check(ships[0][1:4] == (-387, 96, 68) and ships[1][1:4] == (389, 164, 108), "asset pivot")
    check(tick_at(core, 238)[0]["1"] == snapshot[0]["1"], "persistent asset lost")
late = tick_at(core, 238)
check(len(list(instances(late))) > 2, "missing combat instances")
print("combat instances", len(packet(late)) // 48)
check(render(renderer, packet(late), (0, 0, 700)) != render(renderer, packet(snapshot), (0, 0, 700)),
      "missing combat geometry")

marker = legacy_splinter(10, 30, 90, (4, 8, 7, 20, 45, 2))
check(marker[:4] == (2, 34, 7, 20) and math.isclose(marker[4], math.cos(math.pi/4)), "local transform")
start = tick_at(mini, 0)
check(len(packet(start, True)) == len(packet(start)) + 48, "missing splinter")
plain = render(renderer, packet(start), (0, 1200, 250))
marked = render(renderer, packet(start, True), (0, 1200, 250))
check(plain != marked, "Vulkan missed legacy sprite")
end = tick_at(mini, 122)
check(packet(end) == packet(end, True), "DROP ignored")
with tempfile.TemporaryDirectory() as work:
    partial = Path(work) / "partial.tsv"
    partial.write_text("SCENE\t1\t1\t60\nTICK\t0\t0.0\t0\n")
    try:
        tick_at(partial, 0)
        raise AssertionError("accepted partial tick")
    except ValueError:
        pass
print("PASS Vulkan offscreen scene and optional Vayra input")
