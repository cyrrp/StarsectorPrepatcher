#!/usr/bin/env python3
"""Start a headless battle and its interactive Linux Vulkan client, together or on separate machines."""
import argparse
from contextlib import contextmanager
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time

HERE = Path(__file__).resolve().parent


def client(opt, folder):
    if not os.environ.get("DISPLAY"):
        raise ValueError("The Vulkan client needs X11 or Xwayland. Use --serve for a host without a display.")
    if opt.client:
        return opt.client.expanduser().resolve(strict=True)
    if (HERE / "scene-vk").is_file():
        return HERE / "scene-vk"
    output = folder / "client"
    subprocess.run(["bash", HERE / "vulkan/build.sh", output, "--window"], check=True)
    return output / "scene-vk"


@contextmanager
def process(cmd, **kwargs):
    child = subprocess.Popen(cmd, **kwargs)
    try:
        yield child
    finally:
        if child.poll() is None:
            child.terminate()
            try:
                child.wait(timeout=5)
            except subprocess.TimeoutExpired:
                child.kill()
                child.wait()


def join(exe, endpoint):
    # The relative address stays short even inside a deeply nested project.
    return subprocess.run([exe, "--play", endpoint.name], cwd=endpoint.parent).returncode


def host(opt, folder, exe):
    # Standalone client bundles require neither the game nor the Java launcher.
    import launch

    game = opt.game.expanduser().resolve(strict=True)
    destination = (opt.serve or opt.out or folder / "flight").expanduser().resolve()
    if destination.exists() or destination.is_relative_to(game) or folder.is_relative_to(game):
        raise ValueError("Use a new private session folder outside the game")
    destination.mkdir(parents=True, mode=0o700)
    out = destination / "run"
    endpoint = out / "play.sock"
    log = destination / "host.log"
    print(f"Loading {opt.player} and {opt.enemy} ({opt.profile})", flush=True)
    work, mounts, _ = launch.prepare(game, folder, opt.profile, extra=opt.with_mod)
    options = ["indexed-assets", "workers=3", "queries", "fr-plugin-order", "events", "defer-trails", "defer-arcs"]
    cmd = launch.program(work, mounts, opt.profile, HERE / "example/Play.java", options=options,
                         args=[str(opt.seed), opt.player, opt.enemy, str(opt.distance), str(opt.record).lower()],
                         output=out, client=True, library=opt.library)
    try:
        with log.open("wb") as stream, process(cmd, stdout=stream, stderr=subprocess.STDOUT) as sim:
            while not endpoint.is_socket():
                if sim.poll() is not None:
                    raise RuntimeError("The battle ended before the client connected")
                time.sleep(.05)
            if opt.serve:
                print(f"Ready for one pilot on {endpoint}", flush=True)
                result = sim.wait()
            else:
                print("Space to fly or pause, F1 for controls, Esc to exit", flush=True)
                with process([exe, "--play", endpoint.name], cwd=out) as window:
                    while window.poll() is None and sim.poll() is None:
                        time.sleep(.05)
                    if sim.poll() is not None and sim.returncode:
                        raise RuntimeError(f"Battle exited with status {sim.returncode}")
                    if window.wait(timeout=8):
                        raise RuntimeError(f"Window exited with status {window.returncode}")
                result = sim.wait(timeout=12)
            if result:
                raise RuntimeError(f"Battle exited with status {result}")
    except (RuntimeError, subprocess.TimeoutExpired):
        with log.open("rb") as stream:
            stream.seek(max(0, log.stat().st_size - 2400))
            print(stream.read().decode(errors="replace"), file=sys.stderr)
        raise
    if opt.record:
        print(f"Pilot input and state log {out / 'pilot.tsv'}")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("game", type=Path, nargs="?", help="Linux RC10 installation on the simulation machine")
    role = parser.add_mutually_exclusive_group()
    role.add_argument("--serve", type=Path, help="Host only, with a new session directory")
    role.add_argument("--join", type=Path, help="Client only, with a local or forwarded play.sock")
    parser.add_argument("--client", type=Path, help="Existing scene-vk executable built with --window")
    parser.add_argument("--library", type=Path, help="Reuse a matching headless agent JAR")
    parser.add_argument("--profile", choices=["core", "mini", "pack"], default="mini")
    parser.add_argument("--with-mod", action="append", default=[], help="Additional enabled mod ID")
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--player", default="hammerhead_Balanced")
    parser.add_argument("--enemy", default="lasher_Standard")
    parser.add_argument("--distance", type=float, default=880)
    parser.add_argument("--out", type=Path, help="Keep a local session in a new directory")
    parser.add_argument("--record", action="store_true", help="Log each applied pilot input and the resulting state")
    opt = parser.parse_args()
    if opt.join:
        if opt.game or opt.out or opt.record or opt.library or opt.with_mod:
            parser.error("--join only needs the socket path and optionally --client")
    elif not opt.game:
        parser.error("Provide the installed game's path or --join")
    if opt.serve and (opt.out or opt.client):
        parser.error("--serve uses its own directory and does not start a client")
    if opt.record and not (opt.serve or opt.out):
        parser.error("--record requires --out or --serve")
    if not 0 < opt.distance <= 7000 or not 0 < opt.seed < 2**63:
        parser.error("Use a positive seed and a distance within 7000 units")
    with tempfile.TemporaryDirectory(prefix="flight-", dir="/tmp") as name:
        folder = Path(name)
        exe = None if opt.serve else client(opt, folder)
        if opt.join:
            return join(exe, opt.join.expanduser().resolve(strict=True))
        return host(opt, folder, exe)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        sys.exit(130)
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as error:
        sys.exit(f"Flight failed: {error}")
