"""Offline Vulkan checks for the optional HLV3 EMP event window."""
import argparse
import os
from pathlib import Path
import select
import signal
import struct
import subprocess
import tempfile

from follow_checks import commit
from live import ARC, HEADER, WINDOW, unpack
from views_checks import CAMERA, encode, require, run, word


def arc(tick, ordinal=0):
    return ARC.pack(tick, tick * .04, 100 + ordinal, -20, ordinal, 20, ordinal,
                    0xffff0000, 0xffffffff, 7, 1, 0, 0, 1, ordinal)


def view(tick, first, before, arcs, *, bound=False):
    body = b"".join(arcs[-256:])
    total = len(arcs)
    window = WINDOW.pack(bound, first, max(0, first - 1) * .04, min(total, 256), before, before + total, total)
    record = HEADER.pack(b"HLV3", 80 + len(body), tick, tick * .04, 0, 0, 0, 0, 0) + window + body
    require(unpack(record)[0] == tick, "Wrong Python cursor")
    return record


def follow(renderer, records, replay=False):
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
                commit(root, "view.hlv", view(1, 1, 1, [arc(1)]))
                commit(root, "view.hlv", records[1])
                pipe.send_signal(signal.SIGCONT)
                output(16 if replay else 8)
                commit(root, "view.hlv", records[2])
                output(16 if replay else 8)
                commit(root, "frames.tsv", b"complete\n")
                data, log = pipe.communicate(timeout=5)
                expect = b"arcs=4 lostTicks=0 lostSignals=0" if replay else b"arcs=3 lostTicks=1 lostSignals=1"
                require(pipe.returncode == 0 and not data and expect in log,
                        f"Replayed or lost an event: {log}")
            finally:
                if pipe.poll() is None:
                    pipe.kill()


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
    check(cli.parse_args().renderer)
