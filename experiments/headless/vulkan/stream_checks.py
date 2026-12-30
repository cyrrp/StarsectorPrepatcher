"""Compare a single device to independent cold renders. No game, JVM, asset files or display."""
import argparse
import hashlib
from pathlib import Path
import struct
import subprocess
import time
from frame import Atlas, Stream, batch, packet, render, snapshots


def require(ok, message):
    if not ok:
        raise AssertionError(message)


def test_stream(renderer, reference, atlas, mini, core, frames):
    # Tick order, camera order and sampling frequency are independent. Repeat older ticks
    # after newer ones to detect accidental accumulation, stale buffer tails or mutated input.
    marks = {t: s for t, s in snapshots(mini) if t in (0, 60, 121, 122)}
    require(batch(marks[0], True) != batch(marks[0]) and batch(marks[122], True) == batch(marks[122]),
            "Expected Vayra hit and drop")
    scenes = {t: s for t, s in snapshots(core) if t in (0, 180, 238)}
    require(238 in scenes, "Expected combat trace through tick 238")
    empty = {}, [], {}, []
    tile = ({"1": ("tile", 134, 96, 25, 38)},
            [["SHIP", "1", "0", "test", 0, 0, 0, 0, 132, 0, 0, "0", "0", 0, 0, 1]], {}, [])
    samples = [(scenes[0], False, (0, 0, 1280)), (scenes[238], False, (12, -32, 800)),
               (marks[0], True, (0, 1200, 250)), (marks[0], False, (0, 1200, 250)),
               (marks[122], True, (0, 1200, 250)), (tile, False, (-40, 30, 400)),
               (empty, False, (0, 0, 640)), (scenes[0], False, (160, -80, 1280))]
    expected = []
    for snapshot, legacy, camera in samples:
        full = packet(snapshot, legacy, atlas=atlas)
        image = render(reference, full, camera)
        if renderer != reference:
            require(render(renderer, full, camera) == image, "Cold render changed")
        expected.append(image)
    require(expected[2] != expected[3] and expected[5] != expected[6], "Test geometry missing")
    prepared = [batch(s, legacy, atlas=atlas) for s, legacy, _ in samples]
    digest = hashlib.sha256()
    with Stream(renderer, atlas=atlas) as stream:
        for i in range(frames + 1):
            idx = (i * 3) % len(samples)
            result = stream.render(prepared[idx], samples[idx][2])
            require(expected[idx] == result, f"Frame {i} differs, sample {idx}")
            digest.update(result)
    print(f"PASS sampled={bool(atlas)} frames={frames + 1} digest={digest.hexdigest()}")
    with Stream(renderer, atlas=atlas, readback=False, profile=True) as stream:
        for data, (_, _, camera) in zip(prepared, samples):
            require(stream.render(data, camera) is None, "Device-only output contained pixels")


def profile_scene(renderer, path, start, frames):
    """Pack once on the CPU. Submit identical warm batches with and without host image copies."""
    camera = (0, 0, 5000)
    packed = []
    cpu = 0
    for tick, snapshot in snapshots(path, magic=True):
        if tick < start:
            continue
        before = time.thread_time_ns()
        data = batch(snapshot, True, camera=camera)
        cpu += time.thread_time_ns() - before
        packed.append(data)
        if len(packed) == frames:
            break
    require(len(packed) == frames, "Need a longer recorded scene for profiling")
    # Repeat the first frame to separate device startup and first submission from the sample.
    population = [struct.unpack_from("<I", data)[0] for data in packed]
    print(f"start={start} frames={frames} mean_instances={sum(population)/frames:.1f} "
          f"max_instances={max(population)} avg_cpu_batch_ms={cpu / frames / 1e6:.4f}", flush=True)
    for readback in (True, False):
        with Stream(renderer, readback=readback, profile=True) as stream:
            stream.render(packed[0], camera)
            before = time.perf_counter_ns()
            for data in packed:
                stream.render(data, camera)
            elapsed = time.perf_counter_ns() - before
        print(f"readback={readback} avg_roundtrip_ms={elapsed / frames / 1e6:.4f}", flush=True)


def malformed(renderer):
    valid = struct.pack("<3fI", 0, 0, 1, 0)
    for payload in [bytes(3), b"bad!", bytes(4) + valid[:-1], bytes(4) + valid + b"x",
                    bytes(4) + struct.pack("<3fI", 0, 0, 1, 65537),
                    bytes(4) + struct.pack("<3fI", 0, 0, 1, 1),
                    bytes(4) + struct.pack("<3fI", 0, 0, float("nan"), 0)]:
        result = subprocess.run([renderer, "--stream"], input=payload, stdout=subprocess.DEVNULL,
                                stderr=subprocess.PIPE, timeout=30)
        require(result.returncode == 1, f"Unexpected malformed stream result {result.returncode}")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("renderer", type=Path)
    cli.add_argument("core", type=Path, help="first-hit scene.tsv")
    cli.add_argument("mini", type=Path, help="Vayra scene.tsv")
    cli.add_argument("--reference", type=Path, help="optional previous single-frame scene-vk executable")
    cli.add_argument("--frames", type=int, default=120, help="warm frames per pipeline, plus one cold frame")
    cli.add_argument("--profile-scene", type=Path, help="also measure packing and output on a recorded scene")
    cli.add_argument("--start", type=int, default=0, help="first committed tick in the measured interval")
    args = cli.parse_args()
    if args.frames < 8:
        cli.error("Need at least 8 frames")
    atlas = Atlas(struct.pack("<4sIII", b"TXR1", 1, 2, 2) +
                  bytes.fromhex("ff1020ff 10ff20ff 1020ff80 ffff1000"), {"tile": (0, 0, 2, 2)})
    malformed(args.renderer.resolve())
    for texture in (None, atlas):
        test_stream(args.renderer, args.reference or args.renderer, texture, args.mini, args.core, args.frames)
    if args.profile_scene:
        profile_scene(args.renderer, args.profile_scene, args.start, args.frames)
