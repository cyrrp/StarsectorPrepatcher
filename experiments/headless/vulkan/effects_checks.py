"""Offline Vulkan checks for the optional HLV3–5 effect windows."""
import argparse
import os
from pathlib import Path
import select
import signal
import struct
import subprocess
import tempfile

from follow_checks import commit
from capture import CapturedAtlas
from live import ARC, EFFECT, PAYLOAD, TAG, FIELDS, HEADER, WINDOW, atlas_header, unpack
from views_checks import CAMERA, encode, require, run, word


def arc(tick, ordinal=0):
    return ARC.pack(tick, tick * .04, 100 + ordinal, -20, ordinal, 20, ordinal,
                    0xffff0000, 0xffffffff, 7, 1, 0, 0, 1, ordinal)


def view(tick, first, before, events, *, bound=False, version=b"HLV3", step=.04):
    body = b"".join(events[-256:])
    total = len(events)
    window = WINDOW.pack(bound, first, max(0, first - 1) * step, min(total, 256), before, before + total, total)
    record = HEADER.pack(version, 80 + len(body), tick, tick * step, 0, 0, 0, 0, 0) + window + body
    require(unpack(record)[0] == tick, "Wrong Python cursor")
    return record


def follow(renderer, records, replay=False, missed=None):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        args = [renderer, "--views", "--follow", root, "--no-readback", "--timeout-ms", "3000", *map(str, CAMERA)]
        with subprocess.Popen(args, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE) as pipe:
            def output(count):
                require(select.select([pipe.stdout], [], [], 5)[0], "No reply to atomic replacement")
                require(pipe.stdout.read(4) == struct.pack("<I", count), "Wrong arc instances")
            try:
                commit(root, "view.hlv", records[0])
                output(4)
                pipe.send_signal(signal.SIGSTOP)
                require(os.WIFSTOPPED(os.waitpid(pipe.pid, os.WUNTRACED)[1]), "Client still running")
                commit(root, "view.hlv", missed or view(1, 1, 1, [arc(1)]))
                commit(root, "view.hlv", records[1])
                pipe.send_signal(signal.SIGCONT)
                output(16 if replay else 8)
                commit(root, "view.hlv", records[2])
                output(16 if replay else 8)
                commit(root, "frames.tsv", b"complete\n")
                data, log = pipe.communicate(timeout=5)
                expect = b"arcs=4 lostTicks=0 lostSignals=0" if replay else b"arcs=3 lostTicks=1 lostSignals=1"
                if missed:
                    expect = b"debris=2 bursts=1 otherSignals=0"
                require(pipe.returncode == 0 and not data and expect in log,
                        f"Replayed or lost an event: {log}")
            finally:
                if pipe.poll() is None:
                    pipe.kill()


def debris(renderer):
    def tagged(tick, first, before, events):
        return view(tick, first, before, events, version=b"HLV4")

    def hit(tick, order=0):
        return EFFECT.pack(tick, tick * .04, 90 + order, PAYLOAD[4].pack(5, 6, 20, 10, 30, 500, 60), order, 4)

    def burst(tick, order=0):
        payload = PAYLOAD[5].pack(10, -5, 5, 0, 1, 6, 90, 180, 10, 50, 720, 0xff00ff)
        return EFFECT.pack(tick, tick * .04, 75 + order, payload, order, 5)

    emp = arc(0)[:60] + struct.pack("<3I", 0, 0, 9)
    root = tagged(0, 0, 0, [emp])
    require(run(renderer, root, readback=True)[0] == run(renderer, view(0, 0, 0, [arc(0)]), readback=True)[0],
            "HLV4 changed arc geometry")
    tail = [hit(1), burst(1), hit(1, 1)]
    shared = tagged(3, 0, 0, [emp, *tail])
    later = tagged(4, 1, 1, tail)
    follow(renderer, [root, shared, later], replay=True, missed=tagged(1, 1, 1, tail))
    plain = root + tagged(3, 1, 1, tail) + tagged(4, 4, 4, [])
    overlap = root + shared + later
    require(run(renderer, plain, readback=True, steps=3)[0] == run(renderer, overlap, readback=True, steps=3)[0],
            "Repeated window changed pixels")
    data, log = run(renderer, overlap + tagged(50, 50, 4, []) + tagged(52, 52, 4, []) + tagged(77, 77, 4, []))
    require(data == struct.pack("<6I", 4, 16, 16, 12, 6, 0) and "lostTicks=70" in log
            and "debris=2 bursts=1 otherSignals=0" in log, log)
    for event in (hit(0), burst(0)):
        pixels = run(renderer, tagged(0, 0, 0, [event]) + tagged(5, 1, 1, []), readback=True)[0]
        blank = run(renderer, encode(0), readback=True)[0]
        require(len({blank, pixels[:len(blank)], pixels[len(blank):]}) == 3, "Missing or frozen debris")
    # All 255 arcs expire between the two snapshots, before the next hit.
    arcs = [arc(1, i)[:60] + struct.pack("<3I", 0, i, 9) for i in range(255)]
    crowded = tagged(5, 0, 0, [burst(0), *arcs]) + tagged(7, 6, 256, [hit(6)])
    data, log = run(renderer, crowded, steps=2)
    require(data == struct.pack("<3I", 1026, 9, 9) and "droppedEffects=0" in log,
            f"Expired arcs displaced a surviving burst: {log}")
    many = [event(0, i) for i in range(150) for event in (hit, burst)]
    data, log = run(renderer, tagged(0, 0, 0, many))
    require(data == struct.pack("<I", 128 * 9) and "droppedEffects=44" in log, log)
    huge = word(tagged(0, 0, 0, [burst(0)]), 116, 0x7fffffff)
    data, log = run(renderer, huge)
    require(data == struct.pack("<I", 4096) and "clipped=1" in log, log)
    for offset, value in ((112, 3), (116, 0), (128, 0x7fc00000), (140, 0x1000000), (148, 8), (148, 12)):
        bad = word(huge, offset, value)
        require(not run(renderer, bad, fail=True)[0], "Malformed HLV4 produced a frame")
    for bad in (word(later, 88, 123), word(later, 144 + 2 * EFFECT.size, 0), view(4, 4, 4, [])):
        require(run(renderer, shared + bad, fail=True)[0] == struct.pack("<I", 16), "Changed HLV4 replay")
    print("PASS HLV4 debris, bursts, overlap, expiry, loss, pixels, limits and malformed data")



def sprites(renderer):
    def event(kind, data, order=0):
        return TAG.pack(2, .08, 100, order, kind, len(data)) + data

    def growing(start=.04, key=1, order=0):
        return event(8, FIELDS[8].pack(0, 0, 800, 800, 5, 90, .02, .1, .5, start, 0xffffffff, key), order)

    def packet(*events, first=2):
        return view(2, first, 0, events, bound=True, version=b"HLV5")

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        (root / "index.tsv").write_text("1\t4\t4\ta\n2\t3\t3\tb\n3\t1\t1\tc\n")
        for key, n in enumerate((4, 3, 1), 1):
            (root / f"{key}.txr").write_bytes(struct.pack("<4sIII", b"TXR1", key, n, n) + b"\xff"*4*n*n)
        table = atlas_header(CapturedAtlas(root))

    def pixels(data, steps=None):
        return run(renderer, table + data, textured=True, readback=True, steps=steps)

    image = pixels(packet(growing()))[0]
    blank = pixels(packet())[0]
    require(image != blank, "Missing HLV5 sprite")
    # A sprite born at tick 1 lives through tick 2 but expires before the next input at 4.
    step = 1 / 32

    def sprite(order=0, end=3, tick=1):
        data = FIELDS[8].pack(0, 0, 800, 800, 5, 90, 0, 0, end * step, 0, 0xffffffff, 1)
        return TAG.pack(tick, tick * step, 100, order, 8, len(data)) + data

    def frame(tick, events, before=0):
        return view(tick, min(1, tick), before, events, bound=True, version=b"HLV5", step=step)

    short = [sprite()]
    middle = pixels(frame(2, short))[0]
    data, log = pixels(frame(0, []) + frame(4, short) + frame(6, short), steps=2)
    require(middle != blank and data == blank + middle + blank * 3 and "sprites=1 " in log,
            f"Missing or repeated short sprite: {log}")

    # RC10 accumulates binary32 time. The midpoint of ticks 2 and 4 is just
    # below the stored time of tick 3, the only frame that can show this sprite.
    def single(value):
        return struct.unpack("<f", struct.pack("<f", value))[0]

    clock = [0.]
    for _ in range(8):
        clock.append(single(clock[-1] + single(1 / 60)))

    def born(now, start):
        data = FIELDS[8].pack(0, 0, 800, 800, 5, 90, 0, .017, .025, start, 0xffffffff, 1)
        return TAG.pack(3, now, 101, 0, 8, len(data)) + data

    def timed(tick, events):
        return view(tick, 3 if events else 0, 0, events, bound=True, version=b"HLV5", step=clock[tick] / tick)

    flash = [born(clock[3], clock[2])]
    direct = pixels(timed(3, flash))[0]
    interpolated = pixels(timed(2, []) + timed(4, flash), steps=2)[0]
    require(direct != blank and interpolated == blank + direct + blank, "Lost sprite at a 60 Hz tick boundary")
    delayed = [born(clock[3] + .001, clock[2])]
    require(pixels(timed(2, []) + timed(4, delayed), steps=2)[0] == blank * 3, "Showed a later event early")

    # Unlike sprites, a fake beam is at full width on its birth tick. The two
    # effects share a simulation seed domain, but both start at wire ordinal 0.
    beam = FIELDS[11].pack(.004, .008, 4, -50, 0, 0, 100, 0xffffffff, 0xff4040ff)
    ray = TAG.pack(3, clock[3], 102, 0, 11, len(beam)) + beam
    mixed = flash + [ray]
    birth = pixels(timed(3, mixed))[0]
    data, log = pixels(timed(2, []) + timed(4, mixed), steps=2)
    require(birth != direct and data == blank + birth + blank and "fakeBeams=1 " in log, log)
    data, log = run(renderer, packet(event(11, beam), growing()))
    require(data == struct.pack("<I", 2) and "sprites=1 " in log and "fakeBeams=1 " in log, log)

    # SINGLE appears once on the first presented pose that reaches the event.
    def pulse(key=1, width=160):
        data = FIELDS[12].pack(5, 6, width, 3, 15, 0x7fffeedd, key)
        return TAG.pack(3, clock[3], 71, 0, 12, len(data)) + data

    one = [pulse()]
    third = pixels(timed(3, one))[0]
    require(third != blank, "Missing SINGLE on its tick")
    for parts in range(2, 9):
        data, log = pixels(timed(2, []) + timed(4, one), steps=parts)
        expected = blank * ((parts + 1) // 2) + third + blank * (parts // 2)
        require(data == expected and "singles=1 " in log, log)
    data, log = pixels(timed(3, one) + timed(4, one))
    require(data == third + blank and "singles=1 " in log, log)
    after_gap = view(6, 6, 1, [], bound=True, version=b"HLV5", step=clock[6]/6)
    data, log = pixels(timed(3, one) + after_gap, steps=3)
    require(data == third + blank and "lostTicks=5" in log, log)
    require(pixels(timed(3, [pulse(2)]))[0] == blank, "SINGLE used a padded texture")
    require(pixels(timed(3, mixed + one))[0] != birth, "Missing SINGLE alongside sprite and beam")

    # No signal at tick 7. A double-precision midpoint of 6 and 8 would
    # expire this beam one frame before the direct binary32 simulation.
    full = FIELDS[11].pack(.05, 0, 4, -50, 0, 0, 100, 0xffffffff, 0xff4040ff)
    held = [TAG.pack(4, clock[4], 103, 0, 11, len(full)) + full]
    seventh = pixels(timed(7, held))[0]
    ends = pixels(timed(6, held) + timed(8, held), steps=2)[0]
    require(seventh != blank and ends == seventh * 2 + blank, "Beam expired early on a silent tick")

    # An earlier, still visible sprite keeps the window open across a silent
    # tick. Its elapsed time is known from the preceding input.
    old = [sprite(end=8)]
    pair = frame(2, old)

    def overlap(start):
        return table + pair + frame(4, old + [born(3 * step, start)])

    data, log = run(renderer, overlap(2 * step), textured=True, steps=2)
    require(data == struct.pack("<3I", 1, 1, 1), log)
    data, log = run(renderer, overlap(.08), textured=True, steps=2, fail=True)
    require(data == struct.pack("<I", 1) and "Invalid sprite start time" in log, log)

    # Only 255 of the 256 newcomers survive at tick 2. Keep the older sprite in the free slot.
    many = [sprite(i, 2 if not i else 3) for i in range(256)]
    data, log = run(renderer, table + frame(0, [sprite(end=8, tick=0)]) + frame(4, many, 1),
                    textured=True, steps=4)
    require(data == struct.pack("<5I", 0, 256, 256, 1, 1) and "droppedEffects=0" in log, log)
    for key in (2, 3, 4):
        require(pixels(packet(growing(key=key)))[0] == blank, "Unsupported or unknown sprite drawn")
    extra = event(65535, b"abc")
    after, log = pixels(packet(extra, growing()))
    require(image == after and "sprites=1 " in log and "otherSignals=1" in log, log)
    bad_start = packet(growing(), growing(.03, order=1), first=1)
    for bad in (bad_start, timed(3, [pulse(0)]), timed(3, [pulse(width=0)]), timed(3, one + one),
                word(timed(3, one), 100, 12 | (27 << 16)), word(packet(event(11, beam)), 100, 11 | (32 << 16)),
                packet(event(11, bytes(36))), packet(growing(0)), packet(growing(.06)),
                word(packet(growing()), 100, 8 | (47 << 16)),
                word(packet(extra), 100, 100 | (4 << 16)), word(packet(growing()), 40, 0)):
        require(not run(renderer, bad, fail=True)[0], "Malformed HLV5 produced a frame")
    print("PASS HLV5 growing, single and fake beam pixels, unsupported rectangles, unaligned extensions, clocks and lengths")


def trails(renderer):
    # Each packet describes the newest positive sample. Its original event need not be
    # present in the next window, and a missing batch must break the line.
    def frame(tick, x, *, segment=0, flags=0, before=None, link=None):
        body = struct.pack("<iifffffIfffffIf", 1, segment, x, 0, 0, 0, 1, 0xffffffff,
                           30, 2, 0, 50, 0, flags, tick / 32)
        heads = TAG.pack(tick, tick / 32, tick, link or 0, 13 if link is None else 14, len(body)) + body
        return view(tick, tick, tick if before is None else before, [heads], bound=True, version=b"HLV5", step=1/32)

    def empty(tick, before):
        return view(tick, tick, before, [], bound=True, version=b"HLV5", step=1/32)

    # The first endpoint is transparent. The next one must brighten on the following tick.
    pair = frame(0, -40) + frame(1, 40)
    held = pair + empty(2, 2)
    rgb, log = run(renderer, held, readback=True)
    blank = run(renderer, empty(0, 0), readback=True)[0]
    require("trailHeads=2 " in log and rgb[:len(blank)*2] == blank*2 and rgb[-len(blank):] != blank,
            "Missing live trail")
    first = frame(0, -40, link=0)
    resumed = frame(2, 40, before=1, link=1) + empty(3, 2)
    for pause in (b"", empty(1, 1)):
        require(run(renderer, first + pause + resumed, readback=True)[0][-len(blank):] != blank,
                "A pause between linked heads split the trail")
    # One signal on tick 1 was counted but the head batch did not fit. The common
    # window is continuous, while the link points to a batch we did not receive.
    lost = word(empty(1, 1), 64, 2)
    require(run(renderer, first + lost + frame(2, 40, link=2) + empty(3, 3))[0] == bytes(16),
            "Connected a trail across an overflowing sample")
    for data in (frame(0, -40, flags=8) + frame(1, 40) + empty(2, 2),
                 first + frame(1, 40, link=0) + empty(2, 2),
                 first + frame(2, 40, link=2) + empty(3, 3),
                 frame(0, -40) + frame(1, 40, segment=1) + empty(2, 2),
                 frame(0, -40) + frame(2, 40, before=1) + empty(3, 2),
                 frame(0, -40) + frame(1, 480) + empty(2, 2)):
        require(run(renderer, data)[0] == bytes(12), "Connected a broken trail")
    for bad in (frame(0, 0, link=1), frame(0, 0, flags=3), frame(0, 0, flags=0x100), frame(0, float("nan")),
                word(frame(0, 0), 88, 1), word(frame(0, 0), 104, 0)):
        require(not run(renderer, bad, fail=True)[0], "Malformed exhaust sample produced a frame")
    print("PASS HLV5 trail pixels, discontinuities, missing batches, timestamps and bounds")


def check(renderer):
    records = [view(0, 0, 0, [arc(0)]), view(3, 2, 2, [arc(2), arc(2, 1)]),
               view(4, 4, 4, []), view(7, 5, 4, [])]
    follow(renderer, records)
    # The reader misses the publication at tick 1. Replay it, never apply tick
    # zero twice, and keep both arcs of tick 2 as the window rolls forward.
    tail = [arc(1), arc(2), arc(2, 1)]
    shared = view(3, 0, 0, [arc(0), *tail])
    later = view(4, 1, 1, tail)
    follow(renderer, [records[0], shared, later], replay=True)
    full = records[0] + view(3, 1, 1, tail) + view(4, 4, 4, [])
    overlap = records[0] + shared + later
    require(run(renderer, full, readback=True, steps=2)[0] == run(renderer, overlap, readback=True, steps=2)[0],
            "Replaying an event changed its age, appearance or interpolated onset")
    for bad in (word(shared, 88, 123), word(shared, 56, 1), view(3, 0, 0, tail)):
        require(run(renderer, records[0] + bad, fail=True)[0] == struct.pack("<I", 4), "Changed replay accepted")
    _, log = run(renderer, records[0] + word(shared, 64, 6) + word(later, 64, 6))
    require("arcs=4 lostTicks=0 lostSignals=0" in log and "nonArcSignals=2" in log, log)
    data, log = run(renderer, b"".join(records), steps=2)
    require(data == struct.pack("<6I", 4, 8, 8, 8, 8, 0) and "arcs=3 lostTicks=1 lostSignals=1" in log,
            f"Interpolated across a lost window: {log}")
    # 0 -> 3 without a gap. Retained tick 0 must appear once, and the two
    # distinct tick 2 arcs must appear together, only after their timestamp.
    window = view(3, 1, 1, [arc(1), arc(2), arc(2, 1), arc(3)])
    data, log = run(renderer, records[0] + window, steps=3)
    require(data == struct.pack("<4I", 4, 8, 16, 20) and "arcs=5 lostTicks=0 lostSignals=0 droppedArcs=0" in log,
            f"Early, late or repeated interpolated arc: {log}")
    duplicate = word(window, 80 + 2 * ARC.size + 60, 0)
    require(run(renderer, records[0] + duplicate, steps=3, fail=True)[0] == struct.pack("<I", 4),
            "Duplicate ordinal produced intermediate frames")
    crowded = view(3, 1, 1, [arc(1, i) for i in range(256)])
    data, log = run(renderer, records[0] + crowded, steps=2)
    require(data == struct.pack("<3I", 4, 1024, 1024) and "arcs=257 lostTicks=0 lostSignals=0 droppedArcs=1" in log,
            f"Interpolation changed arc limit or loss counters: {log}")
    data, log = run(renderer, b"".join(records))
    require(data == struct.pack("<4I", 4, 8, 8, 0) and "lostTicks=1 lostSignals=1" in log, log)
    data, log = run(renderer, records[1])
    require(data == struct.pack("<I", 8) and "lostTicks=2 lostSignals=2" in log, log)
    data, log = run(renderer, view(0, 0, 0, [arc(0, i) for i in range(300)]))
    require(data == struct.pack("<I", 1024) and "droppedArcs=44" in log, log)
    full = view(0, 0, 0, [arc(0)])
    blank = run(renderer, encode(0), readback=True)[0]
    rendered = run(renderer, full, readback=True)[0]
    require(rendered != blank and rendered == run(renderer, view(0, 0, 0, [arc(0)], bound=True), readback=True)[0],
            "Arc not visible or binding-dependent")
    def clock(value):
        return struct.unpack("<I", struct.pack("<f", value))[0]

    for bad in (full[:-1], full[:75], word(full, 52, 257), word(full, 44, 1), word(full, 80, 1),
                word(full, 84, 0x7fc00000), word(records[1], 204, 0), word(full, 140, 1),
                word(records[1], 48, 0), word(records[1], 8, 10), word(records[1], 84, clock(.04)),
                word(records[1], 84, clock(.12)), word(records[1], 144, 3)):
        require(not run(renderer, bad, fail=True)[0], "Malformed HLV3 produced a frame")
    print("PASS HLV3 window, native follow, missed file, late start, same-tick order, expiry, cap and malformed data")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("renderer", type=Path)
    renderer = cli.parse_args().renderer
    check(renderer)
    debris(renderer)
    sprites(renderer)
    trails(renderer)
