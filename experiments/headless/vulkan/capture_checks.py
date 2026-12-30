"""One-to-one GPU pixel test on an existing RC10 Lasher/Hammerhead scene with --texture."""
import argparse
from pathlib import Path
import struct
from capture import CapturedAtlas, Surface, texture_extent
from frame import Stream, batch, instances, tick_at


def verify(run, renderer):
    atlas = CapturedAtlas(run / "textures")
    assets, objects, _, _ = tick_at(run / "scene.tsv", 0)
    ships = [r for r in objects if r[0] == "SHIP"]
    if {r[3] for r in ships} != {"lasher", "hammerhead"} or len(ships) != 2:
        raise ValueError("Expected Lasher and Hammerhead at tick 0")
    count = 0
    # Removing a bound sprite must leave the shield visible and must not sample a stale texture.
    ship = list(ships[0])
    ship[12:16] = ["1", "90", "120", "25"]
    empty = {ship[1]: (Surface(0, 0, 0, 0, 0), 0, 0, 0, 0)}
    for textures in (None, atlas):
        sprites = list(instances((empty, [ship], {}, []), atlas=textures))
        if len(sprites) != 1 or sprites[0][6] != 2:
            raise AssertionError("A removed hull must leave only its shield")
    with Stream(renderer, atlas=atlas) as device:
        for ship in ships:
            binding, width, height, pivot_x, pivot_y = assets[ship[1]]
            if not isinstance(binding, Surface):
                raise ValueError("The simulation did not export texture bindings")
            texture = binding.texture
            source = (run / "textures" / f"{texture}.txr").read_bytes()
            magic, key, stride, lines = struct.unpack_from("<4sIII", source)
            w, h = int(width), int(height)
            if (magic, key, stride, lines) != (b"TXR1", texture, texture_extent(w), texture_extent(h)):
                raise AssertionError("Unexpected capture metadata")
            # With a one-unit pixel, a 640-tall camera and no rotation, the raster should be
            # identical to the CPU input after blending. Apply a horizontal and a vertical flip
            # independently. Use a central crop to exercise atlas offsets and row orientation.
            for left, top, cw, ch in [(0, 0, w, h), (7, 5, w // 2, h // 2)]:
                for mirror_x, mirror_y in [(False, False), (True, False), (False, True)]:
                    u = (left + (cw if mirror_x else 0)) / stride
                    v = (h - top - (0 if mirror_y else ch)) / lines
                    uv = Surface(texture, u, v, (-cw if mirror_x else cw) / stride,
                                 (-ch if mirror_y else ch) / lines)
                    if left == top == 0 and not mirror_x and not mirror_y and binding != uv:
                        raise AssertionError("SpriteAPI and decoded image disagree")
                    centered = list(ship)
                    centered[4], centered[5], centered[8] = 0, 0, 90
                    snapshot = ({ship[1]: (uv, cw, ch, pivot_x, pivot_y)}, [centered], {}, [])
                    rgb = memoryview(device.render(batch(snapshot, atlas=atlas), (0, 0, 640)))[-1024*640*3:]
                    for y in range(ch):
                        for x in range(cw):
                            sx = left + (cw - 1 - x if mirror_x else x)
                            sy = top + (ch - 1 - y if mirror_y else y)
                            offset = 16 + (sy * stride + sx) * 4
                            pixel = source[offset:offset+4]
                            col, row = 512 - int(pivot_x) + x, 320 + int(pivot_y) - ch + y
                            pos = (row * 1024 + col) * 3
                            expected = tuple(round(bg + pixel[3] * (fg - bg) / 255)
                                             for fg, bg in zip(pixel, (6, 11, 21)))
                            if any(abs(a - b) > 1 for a, b in zip(expected, rgb[pos:pos+3])):
                                raise AssertionError(f"Mismatch at {texture} {sx},{sy} screen {col},{row}")
                            count += 1
    if atlas.missing:
        raise AssertionError(atlas.missing)
    print(f"PASS {count} pixel comparisons, two CPU textures, atlas offsets, alpha, pivots, crops and flips")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("run", type=Path)
    cli.add_argument("renderer", type=Path)
    args = cli.parse_args()
    verify(args.run, args.renderer)
