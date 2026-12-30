"""Exercise the Linux latest-snapshot reader against stdin using two recorded ViewPublisher streams."""
import argparse
import os
from pathlib import Path
import select
import signal
import subprocess
import struct
import tempfile
import time

from views_checks import BINDING, SHIP, encode, CapturedAtlas, HEADER, atlas_header, reference, require, run

CAMERA = (0, 0, 5000)


def records(path, version):
    data = memoryview(path.read_bytes())
    result = []
    while data:
        magic, size, *_ = HEADER.unpack_from(data)
        require(magic == version and HEADER.size <= size <= len(data), "Need a recorded HLV stream")
        result.append(bytes(data[:size]))
        data = data[size:]
    require(len(result) >= 4, "Need four snapshots or more")
    return result


def commit(directory, name, data):
    temporary = directory / (name + ".part")
    temporary.write_bytes(data)
    temporary.replace(directory / name)


def output(pipe, record):
    require(select.select([pipe.stdout], [], [], 10)[0], "No reply to atomic replacement")
    require(pipe.stdout.read(4) == reference(record)[:4], "Wrong frame")


def window_id():
    ids = subprocess.check_output(["xdotool", "search", "--sync", "--name", "^scene-vk$"],
                                  timeout=5).splitlines()
    require(len(ids) == 1, "Use a private display")
    return ids[0]


def check_window(window, image, x=0, y=0):
    w, h = 1024 + x * 2, 640 + y * 2
    pixels = image.removeprefix(b"P6\n1024 640\n255\n")
    require(len(pixels) == 1024 * 640 * 3 and any(pixels), "Empty comparison frame")
    target = bytearray(w * h * 3)
    for row in range(640):
        start = ((y + row) * w + x) * 3
        target[start:start+3072] = pixels[row*3072:(row+1)*3072]
    # The presentation engine may display the submitted image after its fence signals.
    for _ in range(50):
        raw = subprocess.check_output(["xwd", "-silent", "-id", window], timeout=5)
        hd = struct.unpack_from(">25I", raw)
        require(hd[4:6] == (w, h) and hd[7] == 0 and hd[11] == 32, "Unexpected X11 surface")
        bgra = raw[hd[0]+hd[19]*12:]
        if all(bgra[2-i::4] == target[i::3] for i in range(3)):
            break
        time.sleep(.02)
    else:
        raise AssertionError("Presented image or padding differs")


def window(renderer, frames):
    """Run on a private 24-bit Xvfb. Compare the rendered area and both axes of padding."""
    args = [renderer, "--views", "--window", "--no-readback", *map(str, CAMERA)]
    with subprocess.Popen(args, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE) as pipe:
        try:
            handle = window_id()
            for frame, x, y in zip(frames, [0, 64, 0], [0, 0, 64]):
                w, h = 1024 + x * 2, 640 + y * 2
                if x or y:
                    subprocess.run(["xdotool", "windowsize", "--sync", handle, str(w), str(h)], check=True, timeout=5)
                pipe.stdin.write(frame)
                pipe.stdin.flush()
                output(pipe, frame)
                image, _ = run(renderer, frame, CAMERA, readback=True)
                check_window(handle, image, x, y)
            pipe.stdin.write(frames[-1][:15])
            pipe.stdin.flush()
            subprocess.run(["xdotool", "windowclose", handle], check=True, timeout=5)
            code = pipe.wait(timeout=3)
            require(code == 0 and not pipe.stdout.read() and b"Validation" not in pipe.stderr.read(),
                    "Window did not close cleanly with a partial input")
        finally:
            if pipe.poll() is None:
                pipe.kill()
    print("PASS Vulkan presentation, X11 pixels, resize and partial input")


def burst(renderer, saved, battle, handover):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        stage = root / "stage-check/set"
        final = root
        if battle > 1:
            stage /= f"battle-{battle}"
            final /= f"battle-{battle}"
        args = [renderer, "--views", "--follow", root, "--battle", str(battle), "--timeout-ms", "3000",
                "--no-readback", *map(str, CAMERA)]
        with subprocess.Popen(args, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE) as pipe:
            try:
                time.sleep(.15)  # Attach before run.py creates the stage.
                stage.mkdir(parents=True)
                commit(stage, "view.hlv", saved[0])
                output(pipe, saved[0])
                (stage / "view.hlv.part").write_bytes(saved[1][:20])
                require(not select.select([pipe.stdout], [], [], .08)[0], "Read incomplete snapshot")
                commit(stage, "view.hlv", saved[1])
                output(pipe, saved[1])
                # Suspend only the client. A whole burst and the final handover fit in its pause.
                pipe.send_signal(signal.SIGSTOP)
                require(os.WIFSTOPPED(os.waitpid(pipe.pid, os.WUNTRACED)[1]), "Client still running")
                for record in saved[2:]:
                    commit(stage, "view.hlv", record)
                commit(stage, "frames.tsv", b"complete\n")
                if handover:
                    commit(root, "simulation.log", b"finished")
                    final.mkdir(exist_ok=True)
                    (stage / "frames.tsv").rename(final / "frames.tsv")
                    if handover == "paused":
                        pipe.send_signal(signal.SIGCONT)
                        output(pipe, saved[-1])
                        require(not select.select([pipe.stdout], [], [], .08)[0], "Closed during handover")
                    (stage / "view.hlv").rename(final / "view.hlv")
                    while stage != root:
                        stage.rmdir()
                        stage = stage.parent
                if handover != "paused":
                    pipe.send_signal(signal.SIGCONT)
                    output(pipe, saved[-1])
                require(pipe.wait(10) == 0 and not pipe.stdout.read(), "Final snapshot lost or duplicated")
                tick = HEADER.unpack_from(saved[-1])[2]
                log = pipe.stderr.read().decode()
                require(f"views=3 skipped={tick-2} last={tick}" in log, log)
            finally:
                if pipe.poll() is None:
                    pipe.kill()


def finish(renderer, data, success):
    # No newer snapshot is coming. A commit must close without drawing twice.
    # An aborted battle must fail promptly once run.py removes the stage.
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        stage = root / "stage-check/set"
        stage.mkdir(parents=True)
        commit(stage, "view.hlv", data)
        args = [renderer, "--views", "--follow", root, "--no-readback", *map(str, CAMERA)]
        with subprocess.Popen(args, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE) as pipe:
            try:
                output(pipe, data)
                if success:
                    commit(stage, "frames.tsv", b"complete\n")
                else:
                    commit(root, "simulation.log", b"failed")
                    (stage / "view.hlv").rename(root / "view.hlv")
                    stage.rmdir()
                    require(not select.select([pipe.stdout], [], [], .08)[0], "Failed before stage disappeared")
                    stage.parent.rmdir()
                status = pipe.wait(5)
                log = pipe.stderr.read().decode()
                require(not pipe.stdout.read() and status == int(not success), log)
                require(("views=1 " if success else "Run ended without ") in log, log)
                if not success:
                    require("frames.tsv" in log, log)
            finally:
                if pipe.poll() is None:
                    pipe.kill()


def incomplete(renderer, data):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        commit(root, "simulation.log", b"finished")
        for create, battle, expected in ((None, 1, "frames.tsv"), ("frames.tsv", 1, "view.hlv"),
                                         ("view.hlv", 2, "battle-2/frames.tsv")):
            if create:
                commit(root, create, data if create == "view.hlv" else b"complete\n")
            args = [renderer, "--views", "--follow", root, "--battle", str(battle), "--no-readback",
                    *map(str, CAMERA)]
            out = subprocess.run(args, input=b"", capture_output=True, timeout=5)
            log = out.stderr.decode()
            require(out.returncode == 1 and not out.stdout and "Run ended without " in log and expected in log, log)


def check(renderer, data, *, closed=True, atlas=None, error=None, native=False):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        if data:
            commit(root, "view.hlv", data)
        if closed:
            commit(root, "frames.tsv", b"complete\n")
        args = [renderer, "--views", "--follow", root, "--timeout-ms", "150"]
        prefix = b""
        if native:
            args.append("--materials")
        if atlas:
            args.append("--atlas")
            prefix = atlas_header(atlas)
        result = subprocess.run([*args, *map(str, CAMERA)], input=prefix, capture_output=True, timeout=10)
        log = result.stderr.decode()
        require(result.returncode == int(bool(error)) and "Validation Error" not in log, log)
        if error:
            require(error in log, log)
        if data and (not error or not closed):
            expected, _ = run(renderer, prefix + data, CAMERA, readback=True, textured=bool(atlas))
            require(result.stdout == expected, "Different final pixels from stdin")
        else:
            require(not result.stdout, "Malformed frame committed")


def updates(renderer, native, interpolate=False, present=False):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        stage = root / "stage-live/set"
        tex = stage / "textures"
        tex.mkdir(parents=True)
        args = [renderer, "--views", "--follow", root, "--materials" if native else "--atlas", "--timeout-ms", "5000", "0", "0", "250"]
        if present:
            args[2:2] = ["--window", "--no-readback"]
        if interpolate:
            args[2:2] = ["--interpolate", "3"]
        index = b""
        commit(tex, "live-index.tsv", index)
        initial = b"" if native else atlas_header(CapturedAtlas(tex, startup=True))
        with subprocess.Popen(args, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE) as pipe:
            try:
                pipe.stdin.write(initial)
                pipe.stdin.close()
                handle = window_id() if present else None
                ships = previous = b""
                if interpolate:
                    # An existing ship binds an ID whose pixels arrive one snapshot later.
                    ships = SHIP.pack(5, 1, 100, 0, 90, 30, 30, 15, 15, 0, 0, 0, 0, 1, 0)
                    ships += BINDING.pack(2, .75, 0, -.75, 1)
                for key in range(1, 4):
                    ship = SHIP.pack(key, 1, 50*key-100, 0, 90, 30, 30, 15, 15, 0, 0, 0, 0, 1, 0)
                    ships += ship + BINDING.pack(key, .75, 0, -.75, 1)
                    data = encode(key*2, ships, bound=True)
                    index += f"{key}\t3\t2\tignored/path\n".encode()
                    commit(tex, f"{key}.txr", struct.pack("<4sIII", b"TXR1", key, 4, 2)
                           + bytes((20, 64*key, 0, 255))*8)
                    commit(tex, "late-index.tsv", index)
                    commit(tex, "index.tsv", index)
                    current = atlas_header(CapturedAtlas(tex))
                    expected, _ = run(renderer, current+data, (0,0,250), readback=True, textured=True)
                    if key == 3:
                        # Keep only new image files. No previous TXR1 can be reopened, even across a move.
                        (tex / "1.txr").unlink()
                        (tex / "2.txr").unlink()
                        tex.rename(root / "textures")
                    commit(stage, "view.hlv", data)
                    if present:
                        output(pipe, data)
                        check_window(handle, expected)
                        continue
                    require(select.select([pipe.stdout], [], [], 10)[0], "No material update")
                    if interpolate and previous:
                        require(pipe.stdout.read(2*len(previous)) == previous*2, "Premature late material")
                    require(pipe.stdout.read(len(expected)) == expected, "Late atlas pixels")
                    previous = expected
                commit(stage, "frames.tsv", b"ok")
                require(pipe.wait(10) == 0 and not pipe.stdout.read(), "Incomplete material stream")
                log = pipe.stderr.read()
                require(b"views=3 skipped=4 last=6" in log and b"Validation" not in log, log)
            finally:
                if pipe.poll() is None:
                    pipe.kill()
        tex = root / "textures"
        commit(tex, "late-index.tsv", b"3\t3\t2\tbad\n")
        commit(tex, "3.txr", b"TXR1")
        result = subprocess.run(args, input=initial, capture_output=True, timeout=10)
        require(result.returncode == 1 and not result.stdout and b"Invalid live TXR1" in result.stderr,
                "Accepted partial TXR1")


def repack(renderer, dimensions, start):
    # A full capture fits, even if a partially built atlas has run out of shelves.
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        tex = root / "textures"
        tex.mkdir()
        index, ships = b"", b""
        for key, (w,h) in enumerate(dimensions, 1):
            if key == start+1:
                commit(tex, "live-index.tsv", index)
                initial_size = len(index)
                initial = atlas_header(CapturedAtlas(tex, startup=True))
            # Distinct half rows also check the source pitch and row offsets after relocation.
            row = bytes((key*32, 99, 22, 255))*w
            pixels = row*(h//2) + bytes((255, 190, key*22, 255))*w*(h-h//2)
            commit(tex, f"{key}.txr", struct.pack("<4sIII", b"TXR1", key, w, h) + pixels)
            index += f"{key}\t{w}\t{h}\t{key}\n".encode()
            ship = SHIP.pack(key, 1, 50*key-150, 0, 90, 38, 38, 19, 19, 0, 0, 0, 0, 1, 0)
            ships += ship + BINDING.pack(key, 0, 0, .5 if w == 1 else 1, 1)
        commit(tex, "late-index.tsv", index[initial_size:])
        commit(tex, "index.tsv", index)
        full = atlas_header(CapturedAtlas(tex))
        data = encode(5, ships, bound=True)
        reference, _ = run(renderer, full+data, (0,0,250), readback=True, textured=True)
        commit(root, "view.hlv", data)
        commit(root, "frames.tsv", b"ok")
        args = [renderer, "--views", "--follow", root, "--materials", "0", "0", "250"]
        # The startup and late indices remain authoritative after the battle ends.
        commit(tex, "index.tsv", b"not a live index")
        native = subprocess.run(args, input=b"", capture_output=True, timeout=15)
        require(native.returncode == 0 and native.stdout == reference, f"Native atlas {dimensions} {native.stderr}")
        for key in range(1, start+1):
            (tex / f"{key}.txr").unlink()
        out = subprocess.run([renderer, "--views", "--follow", root, "--atlas", "0", "0", "250"],
                             input=initial, capture_output=True, timeout=15)
        require(out.returncode == 0 and out.stdout == reference, f"Late atlas repack {dimensions} {out.stderr}")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    for name in ("renderer", "hlv1", "hlv2"):
        cli.add_argument(name, type=Path)
    cli.add_argument("--textures", type=Path)
    cli.add_argument("--window", action="store_true", help="also check X11 output inside a private Xvfb")
    args = cli.parse_args()
    for battle, (path, magic) in enumerate(((args.hlv1, b"HLV1"), (args.hlv2, b"HLV2")), start=1):
        saved = records(path, magic)
        if args.window and magic == b"HLV1":
            window(args.renderer, [saved[0], saved[len(saved)//2], saved[-1]])
        for handover in (False, True, "paused"):
            burst(args.renderer, saved, battle, handover)
        last = saved[-1]
        check(args.renderer, last)
        check(args.renderer, last, native=True)  # Absent texture directory, with and without bindings.
        check(args.renderer, last, closed=False, error="No new view after tick")
        check(args.renderer, last + b"+", error="Trailing snapshot")
        check(args.renderer, last[:23], error="Truncated")
    for success in (True, False):
        finish(args.renderer, last, success)
    incomplete(args.renderer, last)
    for flags in (["--materials"], ["--materials", "--atlas", "--follow", "."]):
        invalid = subprocess.run([args.renderer, "--views", *flags, *map(str, CAMERA)],
                                 input=b"", capture_output=True, timeout=5)
        require(invalid.returncode == 1 and not invalid.stdout, "Accepted conflicting material source")
    for native in (False, True):
        updates(args.renderer, native)
    updates(args.renderer, True, interpolate=True)
    if args.window:
        updates(args.renderer, True, present=True)
        print("PASS X11 pixels for --follow --materials with late textures")
    repack(args.renderer, [(1024,1024)]*4 + [(8192,64)], 1)
    repack(args.renderer, [(1,16384)], 0)
    check(args.renderer, b"", closed=False, error="No new view after tick -1")
    if args.textures:
        check(args.renderer, last, atlas=CapturedAtlas(args.textures))
    print("PASS HLV1/2 atomic updates, slow client, skipped ticks, stage handover, crash, missing battle, timeout, malformed files, final pixels")
