"""Offline RC10 exhaust tests. Optionally compare recorded trace/defer streams and Vulkan pixels."""
import argparse
from itertools import zip_longest
import math
from pathlib import Path
import struct
import tempfile
from unittest.mock import patch

import exhaust
import frame


def check(ok, label):
    if not ok:
        raise AssertionError(label)


def send(timeline, data):
    timeline.event(("EVENT 0 0 0 42 EXHAUST " + data).split())


def source(mode="WIDEN", blend="SMOKE", width=10, minimum=15):
    timeline = exhaust.Timeline()
    send(timeline, f"START 1 -65536 {width} 1 {minimum} 50 2 {mode} {blend}")
    return timeline


def lines(timeline, time):
    timeline.advance(time)
    return timeline.frame().strips


def movement():
    t = source()
    send(t, "POINT 1 0 0 10 0 1")
    send(t, "POINT 1 100 0 10 0 1")
    send(t, "POINT 1 104 0 0 0 1")
    first = lines(t, .1)
    check(len(first) == 2, "unexpected strip count")
    check(math.isclose(first[0][0], .9) and first[0][1:8] == (0, 100.9, 0, 12, 12, 6, 0),
          "drift, widening or blending")
    check(first[0][11] == 256 * int(255 * .9 / .95), "point opacity or first cap")
    check(first[1][2:6] == (104, 0, 12, 6), "unfiltered head position or half-width")
    check(first == lines(t, .1), "pause changed trajectory")
    later = lines(t, .3)
    check(math.isclose(later[0][0], .9 + .2 * 10 * .9 * .7), "compounded variable-step drag")
    send(t, "STOP 1")
    stopped = lines(t, .6)
    check(stopped[0][:4] == later[0][:4] and math.isclose(stopped[0][4], 24), "stop drift or aging")
    check(not lines(t, .84), "bright points retained beyond accelerated expiry")
    check(not lines(t, 1.06) and not t.trails, "invisible end cap retained after expiry")
    check(first[0][4] == 12, "mutable snapshot")

    t = source("NARROW", "GLOW")
    send(t, "POINT 1 0 0 0 0 1")
    send(t, "POINT 1 60 0 0 0 1")
    send(t, "POINT 1 160 0 0 0 1")
    send(t, "BREAK 1")
    # MissileAPI.interruptContrail submits two dark points at the new location.
    send(t, "POINT 1 1200 0 0 0 0")
    send(t, "POINT 1 1200 0 0 0 0")
    send(t, "POINT 1 1240 0 0 0 1")
    strips = lines(t, .2)
    check([(s[0], s[2]) for s in strips] == [(0, 60), (60, 160), (160, 180), (1200, 1240)],
          "break bridge or maxSeg incorrectly rejected")
    check(all(s[4] == 8.5 and s[7] == -1 for s in strips), "narrowing or additive")

    t = source("CONSTANT", minimum=0)
    for i in range(exhaust.HISTORY + 17):
        send(t, f"POINT 1 {i} 0 0 0 1")
    check(len(lines(t, .1)) == exhaust.HISTORY - 1, "history limit")
    check(all(s[4] == 10 for s in t.frame().strips), "constant width")
    with patch.object(exhaust, "SEGMENTS", 5):
        check(len(t.frame().strips) == 5, "instance limit")
    for i in range(exhaust.STEPS + 1):
        t.advance(.11 + i / 10000)
    check(not t.frame().strips, "stale positions after clock ring wrap")
    for bad in ("POINT 1 nan 0 0 0 1", "POINT 2 0 0 0 0 1", "BREAK", "STOP 2",
                "START 1 0 1 1 1 1 1 CONSTANT SMOKE", "START 2 0 1 1 1 1 1 OTHER SMOKE"):
        try:
            send(t, bad)
        except ValueError:
            continue
        raise AssertionError(f"invalid record accepted {bad}")


def order():
    with tempfile.TemporaryDirectory() as work:
        scene = Path(work) / "mixed.tsv"
        events = ["EXHAUST START 1 -65536 10 1 1 50 0 CONSTANT GLOW",
                  "EXHAUST POINT 1 0 0 10 0 1", "EXHAUST POINT 1 60 0 10 0 1",
                  "MAGIC BEAM 1 1 10 4 5 90 100 -1 -65536",
                  "ARC 0 0 200 0 -65536 -1 4 1 0 1 1"]
        rows = ["SCENE 1 1 60", "TICK 0 0 0", "END 0 0", "TICK 1 0.1 0"]
        rows.extend(f"EVENT 1 0 {i} 1 {e}" for i, e in enumerate(events))
        rows.extend(["END 1 5", "TICK 2 0.2 0", "END 2 0"])
        scene.write_text("\n".join(s.replace(" ", "\t") for s in rows) + "\n")
        first = list(frame.instances(frame.tick_at(scene, 1, magic=True)))
        check(all(s[6] != 6 for s in first), "newborn points aged before entity advance")
        second = list(frame.instances(frame.tick_at(scene, 2, magic=True)))
        check(second[0][6] == 6 and math.isclose(second[0][0], .9), "incorrect first integrated step")
        check(second[-1][7] == -1 and len(second) > 4, "ARC or Magic overlay missing")


def gpu(renderer):
    blue = frame.sprite(0, 0, 1000, 1000, 0, (0, 0, 1, 1), 4)
    camera = 0, 0, 640
    dummy = frame.Atlas(struct.pack("<4sIII", b"TXR1", 1, 1, 1) + bytes(4), {})
    for atlas in (None, dummy):
        with frame.Stream(renderer, atlas=atlas) as stream:
            for blend in (0, -1):
                ribbon = (-100, 0, 100, 0, 40, 20, 6, blend, 1, 0, 0, 255 * 256)
                snap = ({}, [], {}, [(0., exhaust.Frame((blue, ribbon)))])
                data = frame.batch(snap, atlas=atlas)
                image = stream.render(data, camera)

                def color(x, y):
                    off = len(frame.HEADER) + ((320 + y) * 1024 + 512 + x) * 3
                    return tuple(image[off:off+3])
                r, g, b = color(0, 0)
                check((126 <= r <= 130 and g == 0 and (b == 255 if blend else 125 <= b <= 129)),
                      f"strip blend sampled={bool(atlas)} rgb={r,g,b}")
                check(color(-80, 0)[0] < r < color(80, 0)[0], "opacity gradient")
                check(color(-80, 12)[0] > 0 and color(80, 12)[0] == 0, "geometric taper")


def replay(renderer, trace, deferred):
    peak, selected, touched, commits = 0, None, 0, 0
    for a, b in zip_longest(frame.snapshots(trace), frame.snapshots(deferred)):
        check(a is not None and b is not None and a[0] == b[0], "different committed ticks")
        tick, shot = a
        commits += 1
        check(frame.batch(shot) == frame.batch(b[1]), f"trace/defer mismatch at {tick}")
        strips = next((e.strips for age, e in shot[3] if isinstance(e, exhaust.Frame)), ())
        if strips:
            touched += 1
            if len(strips) > peak:
                peak, selected = len(strips), (tick, shot, strips)
    check(selected is not None, "trace has no visible exhaust")
    tick, shot, strips = selected
    with patch.object(exhaust.Timeline, "frame", autospec=True, side_effect=exhaust.Timeline.frame) as sample:
        check(frame.batch(frame.tick_at(trace, tick)) == frame.batch(shot), "seek changed movement")
        check(sample.call_count == 1, "discarded frames built geometry")
    no_trails = frame.tick_at(trace, tick, contrails=False)
    check(frame.batch(no_trails) != frame.batch(shot), "exhaust switch had no effect")
    x, y = max(strips, key=lambda s: s[11])[:2]
    with frame.Stream(renderer) as stream:
        camera = x, y, 500
        image = stream.render(frame.batch(shot), camera)
        check(image != stream.render(frame.batch(no_trails), camera), "recorded exhaust invisible")
        check(image == stream.render(frame.batch(shot), camera), "second draw changed exhaust")
    print(f"EXHAUST matched frames={commits} affected={touched} peak={peak} tick={tick}")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("renderer", type=Path, nargs="?")
    cli.add_argument("trace", type=Path, nargs="?")
    cli.add_argument("defer", type=Path, nargs="?")
    args = cli.parse_args()
    if bool(args.trace) != bool(args.defer):
        cli.error("Supply both trace and defer recordings")
    movement()
    order()
    if args.renderer:
        gpu(args.renderer)
    if args.trace:
        replay(args.renderer, args.trace, args.defer)
    print("EXHAUST checks passed")
