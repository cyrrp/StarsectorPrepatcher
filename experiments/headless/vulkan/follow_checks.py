"""Exercise the Linux latest-snapshot reader against stdin using two recorded ViewPublisher streams."""
import argparse
import os
from pathlib import Path
import select
import signal
import subprocess
import tempfile
import time

from views_checks import CapturedAtlas, HEADER, atlas_header, reference, require, run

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


def check(renderer, data, *, closed=True, atlas=None, error=None):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        if data:
            commit(root, "view.hlv", data)
        if closed:
            commit(root, "frames.tsv", b"complete\n")
        args = [renderer, "--views", "--follow", root, "--timeout-ms", "150"]
        prefix = b""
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


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    for name in ("renderer", "hlv1", "hlv2"):
        cli.add_argument(name, type=Path)
    cli.add_argument("--textures", type=Path)
    args = cli.parse_args()
    for battle, (path, magic) in enumerate(((args.hlv1, b"HLV1"), (args.hlv2, b"HLV2")), start=1):
        saved = records(path, magic)
        for handover in (False, True, "paused"):
            burst(args.renderer, saved, battle, handover)
        last = saved[-1]
        check(args.renderer, last)
        check(args.renderer, last, closed=False, error="No new view after tick")
        check(args.renderer, last + b"+", error="Trailing snapshot")
        check(args.renderer, last[:23], error="Truncated")
    for success in (True, False):
        finish(args.renderer, last, success)
    incomplete(args.renderer, last)
    check(args.renderer, b"", closed=False, error="No new view after tick -1")
    if args.textures:
        check(args.renderer, last, atlas=CapturedAtlas(args.textures))
    print("PASS HLV1/2 atomic updates, slow client, skipped ticks, stage handover, crash, missing battle, timeout, malformed files, final pixels")
