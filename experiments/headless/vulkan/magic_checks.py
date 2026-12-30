"""Offline MagicLib timeline tests. Optionally add the offscreen Vulkan renderer and a recorded trace."""
import argparse
import math
from pathlib import Path
import random
import struct
import tempfile

import frame
import legacy_magic as magic
from capture import CapturedAtlas, Surface


def check(ok, label):
    if not ok:
        raise AssertionError(label)


def event(kind="BATTLE", *, tick=0, source=0, seed=35, layer="BELOW_SHIPS_LAYER", position="",
          image="tile", age=(0, 1, 2), location=(3, 5), size=(20, 10), center=(-1, -1), movement=(4, 0),
          offset=(0, 0), growth=(0, 0), spin=0, parent=0, death=0, noise=None,
          color=-1, alpha=1, blend=(770, 771)):
    row = ["EVENT", tick, source, 0, seed, "MAGIC", kind]
    if kind == "BEAM":
        row += [1, 1, 10, 4, 5, 90, 100, -1, -65536]
    else:
        row += [layer, position, image, *size, *center, 0, color, alpha, *blend, 0, 0, 1, 1,
                *location, *movement, *growth, *offset, 0, spin, parent, death, *age, 0]
        row += noise or [0] * 12
    return list(map(str, row))


def sample(timeline, tick, time, rows=(), objects=()):
    out = timeline.commit(tick, time, rows, objects)
    return out[0][1] if out else None


def draw(snapshot, group="below", **kwargs):
    return list(magic.instances(snapshot, group, frame.sprite, **kwargs))


def timeline_checks():
    timeline = magic.Timeline()
    first = sample(timeline, 0, 0, [event("SINGLE"), event("BEAM"), event(age=(.5, 1, 2), growth=(8, -4))])
    one = sample(timeline, 1, .25)
    two = sample(timeline, 2, 1.25)
    check([q[11] for q in draw(sample(timeline, 3, 2.5), "above")] == [.5, .75], "beam fade")
    check(sample(timeline, 4, 2.75) is None, "expired")
    check(len(draw(first)) == 1 and len(draw(one)) == 1, "single frame and fade in")
    check(draw(one)[0][:4] == (4, 5, 22, 9) and draw(one)[0][11] == .5, "world transform")
    check(draw(two)[0][11] == .75, "fade out")
    beam = draw(first, "above")
    check(len(beam) == 2 and math.isclose(beam[0][0], 4) and beam[0][1] == 55, "beam position")
    check([q[7] for q in beam] == [-1, -1] and beam[0][8:11] == (1, 1, 1), "beam additive order")
    check(draw(two, "above")[0][11] == 1, "beam sampled before decay")

    timeline = magic.Timeline()
    ship = ["SHIP", "7", "0", "test", "3", "7", "0", "0", "90"]
    rows = [event(source=7), event("OBJECT", source=7, offset=(6, 0), parent=1, death=1)]
    first = sample(timeline, 0, 0, rows, [ship])
    ship[4] = "30"
    later = sample(timeline, 1, .5, [], [ship])
    check(draw(first)[0][:2] == (3, 7) and draw(later)[0][:2] == (30, 7), "tracked motion applied twice")
    check(draw(later)[1][1] == 15 and math.isclose(draw(later)[1][4], -1), "local offset or facing")
    check(ship[4] == "30" and len(draw(sample(timeline, 2, .75))) == 1, "ship row mutated or drop missed")

    timeline = magic.Timeline()
    attached = event("OBJECT", source=7, offset=(6, 0), parent=1)
    sample(timeline, 0, 0, [attached], [ship])
    gone = draw(sample(timeline, 1, .5))[0]
    check(gone[:2] == (38, 7) and math.isclose(gone[4], -1), "detached OBJECT transform")
    missing = draw(sample(magic.Timeline(), 0, 0, [attached]))[0]
    check(missing[:2] == (9, 5) and missing[4] == 1, "OBJECT missing at birth")

    timeline = magic.Timeline()
    noise = [10, 5, 0, 0, 0, .3, .7, 1, .2, .2, .2, 0]
    rows = [event(noise=noise, seed=n) for n in (33, -33)]
    first = sample(timeline, 0, 0, rows)
    jitter = sample(timeline, 1, .25)
    hold = sample(timeline, 2, .3)
    changed = sample(timeline, 3, .55)
    check(draw(jitter)[0] != draw(jitter)[1], "seed sign discarded")
    check(draw(jitter)[0][1:] == draw(hold)[0][1:] and draw(jitter) != draw(changed), "interval sampling")
    repeat = magic.Timeline()
    sample(repeat, 0, 0, rows)
    check(draw(jitter) == draw(sample(repeat, 1, .25)), "replay changes jitter")
    check(draw(first)[0] == draw(first)[1], "old snapshot changed")

    timeline = magic.Timeline()
    rows = [event("SCREEN", position="CENTER", offset=(20, 40)),
            event("SCREEN", position="STRETCH_TO_FULLSCREEN", age=(0, 0, -1))]
    screen = sample(timeline, 0, 0, rows)
    check(draw(screen, camera=(40, 50, 640))[0][:4] == (43, 55, 20, 40), "screen offset")
    check(draw(screen, camera=(3, 8, 320))[1][:4] == (3, 8, 512, 320), "fullscreen camera")
    check(len(draw(sample(timeline, 1, .1))) == 1, "negative screen TTL")
    check(draw(sample(magic.Timeline(), 0, 0, [event(center=(2, 4))]))[0][:2] == (11, 6), "pivot")
    class Binding:
        def lookup_magic(self, key, u, v, du, dv):
            check((key, u, v, du, dv) == ("tile", 0, 0, 1, 1), "Magic texture region")
            return .9, .2, .5, .6
    tile = sample(magic.Timeline(), 0, 0, [event()])
    check(draw(tile, atlas=Binding())[0][-4:] == (.9, .2, .5, .6), "mirrored atlas mapping")
    try:
        sample(magic.Timeline(), 0, 0, [event()[:-1]])
    except ValueError:
        pass
    else:
        raise AssertionError("truncated event accepted")


def resource_checks():
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        # A known name binds one surface. Duplicate resource names must not override each other.
        index = ""
        for key, name in enumerate(("known", "duplicate", "duplicate"), 1):
            index += f"{key}\t2\t2\t{name}\n"
            (root / f"{key}.txr").write_bytes(struct.pack("<4sIII", b"TXR1", key, 2, 2) + bytes(16))
        (root / "index.tsv").write_text(index)
        atlas = CapturedAtlas(root)
        uv = atlas.lookup(Surface(1, 0, 0, 1, 1))
        check(atlas.lookup_magic("known", 1, 0, -1, 1) == (uv[2], uv[1], uv[0], uv[3]), "mirrored resource")
        rows = [event(image=name) for name in ("known", "duplicate", "other")]
        quads = draw(sample(magic.Timeline(), 0, 0, rows), atlas=atlas)
        check([q[6] for q in quads] == [5, 4, 4], "ambiguous name was resolved")
        check(atlas.missing_magic == {"duplicate", "other"} and not atlas.missing, "missing texture report")
        check(atlas.lookup(Surface(2, 0, 0, 1, 1)) != atlas.lookup(Surface(3, 0, 0, 1, 1)), "distinct IDs")


def arc_checks():
    row = "EVENT 0 0 0 -99 ARC 0 0 200 0 -65536 -1 4 1 0 1 1".split()
    before = random.getstate()
    segments = list(frame.arc(0, row))
    changed = row.copy()
    changed[4] = "99"
    check(segments == list(frame.arc(0, row)) != list(frame.arc(0, changed)), "ARC replay or seed")
    check(random.getstate() == before and list(frame.arc(.072, row)) != segments, "ARC flicker or global RNG")
    check(segments[0][8:11] == (1, 0, 0) and segments[-1][8:11] == (1, 1, 1), "ARC colors")
    check(segments[0][3] > segments[-1][3] and list(frame.arc(.1, row))[0][11] < 1, "ARC core and fade")
    check(not list(frame.arc(frame.ARC_SECONDS, row)), "ARC expiry")
    changed[8] = "10000000"
    cap = list(frame.arc(0, changed))
    check(len(cap) <= 64 and math.isclose(cap[-1][0] + cap[-1][2]*cap[-1][4]/2, 8192), "ARC bounds")
    with tempfile.TemporaryDirectory() as work:
        scene = Path(work) / "probe.tsv"
        count = frame.MAX_ARCS + 3
        scene.write_text("SCENE\t1\t1\t60\nTICK\t0\t0\t0\n"
                         + ("\t".join(row) + "\n") * count + "\t".join(event()) + "\n"
                         + f"END\t0\t{count + 1}\nTICK\t1\t0.2\t0\nEND\t1\t0\n")
        active = frame.tick_at(scene, 0)
        check(len(active[3]) == frame.MAX_ARCS and not frame.tick_at(scene, 1)[3], "ARC frame budget")
        check(len(frame.tick_at(scene, 0, magic=True)[3]) == frame.MAX_ARCS + 1, "MAGIC opt-in")
        check(len(list(frame.instances(active))) == len(segments)*frame.MAX_ARCS, "ARC instance stream")
    return row


def replay(path):
    count = peak = peak_arcs = 0
    shot = discharge = None
    for tick, snapshot in frame.snapshots(path, magic=True):
        count += 1
        arcs = []
        for age, e in snapshot[3]:
            if isinstance(e, magic.MagicFrame):
                n = len(e.below) + len(e.above)
                if n > peak:
                    peak, shot = n, (tick, snapshot)
            elif isinstance(e, list) and e[5] == "ARC":
                arcs.append((age, e))
        if len(arcs) > peak_arcs:
            peak_arcs, discharge = len(arcs), (tick, arcs)
    check(shot, "expected a recorded trace with MagicLib effects")
    tick, snapshot = shot
    original = frame.batch(snapshot)
    skipped = next(frame.snapshots(path, only=tick, magic=True))[1]
    check(frame.batch(skipped) == original, "selecting one tick changed the effect state")
    check(frame.batch(frame.tick_at(path, tick)) != original, "opt-in has no effect")
    print(f"Magic replay commits={count} peak={peak} checked={tick}")
    if discharge:
        tick, arcs = discharge
        selected = [(age, e) for age, e in frame.tick_at(path, tick)[3] if isinstance(e, list) and e[5] == "ARC"]
        check(arcs == selected, "ARC state changed when skipping frames or disabling Magic")
        count = sum(1 for age, e in arcs for _ in frame.arc(age, e))
        check(0 < count <= 64 * frame.MAX_ARCS, "invalid ARC instances from recording")
        print(f"ARC peak={peak_arcs} checked={tick} segments={count}")
    return snapshot


def blend_checks(renderer):
    texture = struct.pack("<4sIII", b"TXR1", 1, 2, 1) + bytes.fromhex("ffffffff ffffff80")
    tiles = frame.Atlas(texture, {"tile": (0, 0, 1, 1), "half": (1, 0, 1, 1)})
    camera = 3, 5, 640
    px = len(frame.HEADER) + (320 * 1024 + 512) * 3
    blue = event("SINGLE", color=-16776961)
    green = event("SINGLE", color=-16711936, alpha=.5)
    red = event("SINGLE", color=-65536, alpha=.5, blend=(770, 1))
    for atlas in (None, tiles):
        with frame.Stream(renderer, atlas=atlas) as stream:
            def expect(rows, expected):
                shot = ({}, [], {}, magic.Timeline().commit(0, 0, rows, []))
                rgb = stream.render(frame.batch(shot, atlas=atlas), camera)[px:px+3]
                check(all(abs(a-b) <= 1 for a, b in zip(rgb, expected)),
                      f"overlap sampled={bool(atlas)} expected={expected} actual={tuple(rgb)}")
            expect([blue, red], (128, 0, 255))
            expect([blue, red, green], (64, 128, 128))
            expect([blue, green, red], (128, 128, 128))
            expect([blue, red, red, red, green, red], (255, 128, 128))
            for mode in ((-1, -1), (770, 771), (1, 1)):
                expect([blue, event("SINGLE", color=-65536, alpha=.5, blend=mode)], (128, 0, 128))
            if atlas:
                expect([blue, event("SINGLE", image="half", color=-65536, alpha=.5, blend=(770, 1))],
                       (64, 0, 255))


def gpu(renderer, arc, recorded=None):
    blend_checks(renderer)
    # Synthetic texels and generated geometry only. No path in the snapshot is opened.
    tex = struct.pack("<4sIII", b"TXR1", 1, 2, 2) + bytes((255, 0, 0, 255)) * 4
    atlas = frame.Atlas(tex, {"tile": (0, 0, 2, 2)})
    timeline = magic.Timeline()
    scene = sample(timeline, 0, 0, [event(location=(0, 0)), event("SINGLE", image="unknown", location=(40, 40))])
    quads = draw(scene, atlas=atlas)
    check([q[6] for q in quads] == [5, 4], "missing procedural marker or texture binding")
    snapshot = ({}, [], {}, [(0., scene)])
    data = frame.batch(snapshot, atlas=atlas)
    camera = (0, 0, 640)
    with frame.Stream(renderer, atlas=atlas) as stream:
        first = stream.render(data, camera)
        check(first != stream.render(data, (100, 50, 640)), "camera ignored")
        check(first == stream.render(data, camera), "camera changed source snapshot")
        px = len(frame.HEADER) + (320 * 1024 + 512) * 3
        check(first[px:px+3] == bytes((255, 0, 0)), "synthetic texture sample")
        bolt = frame.batch(({}, [], {}, [(0., arc)]), atlas=atlas)
        check(stream.render(bolt, camera) != stream.render(frame.batch(({}, [], {}, []), atlas=atlas), camera),
              "invisible procedural arc")
    if recorded:
        with frame.Stream(renderer) as stream:
            full = frame.batch(recorded)
            check(stream.render(full, camera) == stream.render(full, camera), "recorded repeat")
    print("Magic Vulkan checks passed")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("renderer", type=Path, nargs="?")
    cli.add_argument("scene", type=Path, nargs="?")
    args = cli.parse_args()
    timeline_checks()
    resource_checks()
    bolt = arc_checks()
    print("Magic timeline, named textures and procedural ARC checks passed")
    capture = replay(args.scene) if args.scene else None
    if args.renderer:
        gpu(args.renderer, bolt, capture)
