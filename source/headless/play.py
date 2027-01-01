#!/usr/bin/env python3
"""Open the installed RC10 game in a local Vulkan window."""
import argparse
from contextlib import ExitStack, contextmanager
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time

import launch

HERE = Path(__file__).resolve().parent
PLAY_SOURCES = (launch.PLAY,)
if not launch.PACKAGED:
    PLAY_SOURCES += tuple(HERE / "example" / name for name in
                          ("BattlePackets.java", "CampaignPlay.java", "CampaignFlight.java", "CreationJournal.java"))
RESTART = 42
FLIGHT_OPTIONS = ("indexed-assets", "workers=3", "queries", "fr-plugin-order", "events", "defer-trails", "defer-arcs")
CAMPAIGN_OPTIONS = (*FLIGHT_OPTIONS, "campaign", "encounters", "checkpoints")


def client(opt, folder):
    if not os.environ.get("DISPLAY"):
        raise ValueError("The Vulkan client needs X11 or Xwayland.")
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


def host(opt, folder, exe, selected=None):
    from display.host import panels

    game = opt.game.expanduser().resolve(strict=True)
    destination = (opt.out or folder / "session").expanduser().resolve()
    if destination.exists() or destination.is_relative_to(game) or folder.is_relative_to(game):
        raise ValueError("Use a new private session folder outside the game")
    saves = opt.saves_dir
    if saves is not None:
        saves = saves.expanduser().resolve(strict=True)
        if game.is_relative_to(saves):
            raise ValueError("--saves-dir must not contain the game installation")
        if not saves.is_dir() or not os.access(saves, os.R_OK | os.W_OK | os.X_OK):
            raise ValueError("--saves-dir requires a readable, writable directory")
        if destination.is_relative_to(saves) or folder.is_relative_to(saves):
            raise ValueError("Keep session files outside --saves-dir")
    destination.mkdir(parents=True, mode=0o700)
    out = destination / "run"
    endpoint = out / "play.sock"
    log = destination / "host.log"
    print(f"Loading the RC10 menu ({opt.profile})", flush=True)
    work, mounts, selected = launch.prepare(game, folder, opt.profile, campaign=True, extra=opt.with_mod, selected=selected)
    if saves is not None:
        launch.game_save_settings(game, work)
    mounts.append((game / "mikohime/linux", "/lab/set/mikohime/linux"))
    options = list(CAMPAIGN_OPTIONS)
    if opt.ripples:
        if "shaderLib" not in selected:
            raise ValueError("--ripples needs GraphicsLib in the selected profile")
        options.append("ripples")
    argv = [str(opt.seed), str(opt.record).lower()]
    cmd = launch.program(work, mounts, opt.profile, PLAY_SOURCES[0], options=options,
                         sources=PLAY_SOURCES[1:], args=argv,
                         output=out, client=True, library=opt.library, saves=saves)
    try:
        with ExitStack() as stack:
            assets = (path for mid, path in selected.items() if mid != launch.PP)
            mapping, gl = panels(game, folder / "ui", assets, selected["shaderLib"] if opt.ripples else None)
            stack.enter_context(mapping)
            panel_log = stack.enter_context((destination / "panel.log").open("wb"))
            panel = stack.enter_context(process(gl, stdin=mapping, stdout=panel_log, stderr=subprocess.STDOUT))
            stream = stack.enter_context(log.open("wb"))
            # Reuse the staged command, assets and private saves. Only Play gets a fresh JVM.
            def owner():
                return stack.enter_context(process(cmd, stdout=stream, stderr=subprocess.STDOUT))

            sim = owner()
            while not endpoint.is_socket():
                if sim.poll() is not None:
                    raise RuntimeError("The game ended before the client connected")
                time.sleep(.05)
            print("Private saves are removed when the client closes." if saves is None
                  else f"Using writable RC10 saves in {saves}", flush=True)
            window = stack.enter_context(process([exe, "--play", endpoint.name, "/proc/self/fd/0"],
                                                 cwd=endpoint.parent, stdin=mapping))
            sector = 1
            closed = None
            while True:
                result = sim.poll()
                if result == RESTART:
                    campaign = out / "campaign.tsv"
                    if opt.record and campaign.is_file():
                        target = out / f"sector-{sector}"
                        target.mkdir()
                        journal = campaign.rename(target / campaign.name)
                        print(f"Input and state log {journal}", flush=True)
                    if window.poll() is not None:
                        result = 0
                        break
                    sector += 1
                    sim = owner()
                    continue
                if result is not None:
                    break
                if window.poll() is not None:
                    # Before a menu owner finishes loading there are no inputs to drain.
                    if endpoint.is_socket():
                        result = 0
                        break
                    # Otherwise let the owner close its journals after QUIT.
                    if closed is None:
                        closed = time.monotonic()
                    elif time.monotonic() - closed > 12:
                        raise subprocess.TimeoutExpired(cmd, 12)
                if panel and panel.poll() is not None and panel.returncode:
                    print(f"Display adapter stopped. See {destination / 'panel.log'}", file=sys.stderr)
                    # Notify the client even when compilation failed before Panel.main.
                    os.pwrite(mapping.fileno(), b"\xff" * 4, 8)
                    panel = None
                time.sleep(.05)
            if not result and window.wait(timeout=8):
                raise RuntimeError(f"Window exited with status {window.returncode}")
            if result:
                raise RuntimeError(f"Game exited with status {result}")
    except (RuntimeError, subprocess.TimeoutExpired):
        with log.open("rb") as stream:
            stream.seek(max(0, log.stat().st_size - 2400))
            print(stream.read().decode(errors="replace"), file=sys.stderr)
        raise
    finally:
        if endpoint.is_socket():
            endpoint.unlink(missing_ok=True)
        if opt.record:
            for name in ("pilot.tsv", "campaign.tsv"):
                journal = out / name
                if journal.is_file() and journal.stat().st_size:
                    print(f"Input and state log {journal}", flush=True)
    return result


def main(args=None, *, chooser=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("game", type=Path, help="Linux RC10 installation")
    parser.add_argument("--client", type=Path, help="Existing scene-vk executable built with --window")
    parser.add_argument("--game", dest="menu", action="store_true", help="Open the full RC10 menu (default)")
    parser.add_argument("--ripples", action="store_true", help="Render finite GraphicsLib ripples under the stock panels")
    parser.add_argument("--library", type=Path, help="Reuse a matching headless agent JAR")
    parser.add_argument("--profile", choices=["core", "mini", "pack"], default="mini")
    parser.add_argument("--with-mod", action="append", default=[], help="Additional enabled mod ID")
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--saves-dir", type=Path, help="Read and write an existing RC10 saves directory")
    parser.add_argument("--out", type=Path, help="Keep a local session in a new directory")
    parser.add_argument("--record", action="store_true", help="Log each applied pilot input and the resulting state")
    opt = parser.parse_args(args)
    if opt.record and opt.saves_dir is not None:
        parser.error("--record needs private saves. Omit --saves-dir to record a reproducible session.")
    if opt.record and not opt.out:
        parser.error("--record requires --out")
    if not 0 < opt.seed < 2**63:
        parser.error("Use a positive seed within signed 64-bit range")
    with tempfile.TemporaryDirectory(prefix="flight-", dir="/tmp") as name:
        folder = Path(name)
        selected = None
        if chooser is not None:
            selected = chooser(opt.game, folder)
            if selected is None:
                return 0
            opt.profile = "core" if len(selected) == 1 else "pack"
            opt.saves_dir = opt.game / "saves"
            opt.saves_dir.mkdir(exist_ok=True)
        return host(opt, folder, client(opt, folder), selected)


def run(args=None, *, chooser=None):
    try:
        sys.exit(main(args, chooser=chooser))
    except KeyboardInterrupt:
        sys.exit(130)
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as error:
        sys.exit(f"Game failed: {error}")


if __name__ == "__main__":
    run()
