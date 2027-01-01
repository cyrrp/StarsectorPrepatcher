#!/usr/bin/env python3
"""Start a headless battle and its interactive Linux Vulkan client, together or on separate machines."""
import argparse
from contextlib import ExitStack, contextmanager
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import time

HERE = Path(__file__).resolve().parent
PLAY_SOURCES = tuple(HERE / "example" / file for file in
                     ("Play.java", "HudSnapshot.java", "CampaignPlay.java", "CampaignFlight.java", "CreationJournal.java"))
RESTART = 42
FLIGHT_OPTIONS = ("indexed-assets", "workers=3", "queries", "fr-plugin-order", "events", "defer-trails", "defer-arcs")
CAMPAIGN_OPTIONS = (*FLIGHT_OPTIONS, "campaign", "encounters", "checkpoints")


def client(opt, folder):
    if not os.environ.get("DISPLAY"):
        raise ValueError("The Vulkan client needs X11 or Xwayland. Use --serve for a host without a display.")
    if opt.client:
        return opt.client.expanduser().resolve(strict=True)
    if (HERE / "scene-vk").is_file():
        return HERE / "scene-vk"
    output = folder / "client"
    options = ["--window"]
    env = os.environ.copy()
    if opt.legacy and not (opt.hud or opt.full_game):
        options.append("--legacy")
        env["JAVA_HOME"] = str(opt.game.expanduser().resolve() / "jdk-28+13-linux")
    subprocess.run(["bash", HERE / "vulkan/build.sh", output, *options], env=env, check=True)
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


@contextmanager
def display(opt, exe, endpoint, panels=None):
    # The relative address stays short even inside a deeply nested project.
    cmd = [exe, "--play", endpoint.name]
    if panels:
        cmd.extend([panels[0], "/proc/self/fd/0"])
    if panels or not opt.legacy:
        env = dict(os.environ, SSP_LEGACY_HUD="1" if panels and opt.legacy else "0")
        with process(cmd, cwd=endpoint.parent, env=env, stdin=panels[1] if panels else None) as window:
            yield window
        return
    from legacy.host import command
    gl = command(opt.game.expanduser().resolve(strict=True), exe, opt.egl_device)
    vk_side, gl_side = socket.socketpair(type=socket.SOCK_SEQPACKET)
    with vk_side, gl_side, process(gl, stdin=gl_side) as adapter:
        gl_side.close()
        fd = vk_side.fileno()
        with process([*cmd, "--layer", str(fd)], cwd=endpoint.parent, pass_fds=(fd,)) as window:
            vk_side.close()
            yield window
        try:
            if adapter.wait(timeout=5):
                print(f"Legacy display exited with status {adapter.returncode}", file=sys.stderr)
        except subprocess.TimeoutExpired:
            print("Stopping unresponsive legacy display", file=sys.stderr)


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
    selection = "the RC10 menu" if opt.full_game else f"{opt.player} and {opt.enemy}"
    print(f"Loading {selection} ({opt.profile})", flush=True)
    work, mounts, selected = launch.prepare(game, folder, opt.profile, campaign=opt.full_game, extra=opt.with_mod)
    options = list(CAMPAIGN_OPTIONS if opt.full_game else FLIGHT_OPTIONS)
    argv = [str(opt.seed), opt.player, opt.enemy, str(opt.distance), str(opt.record).lower(), "compact"]
    panels = None
    if opt.full_game or opt.hud:
        from legacy.host import panels as panel_host
        mode = "--game" if opt.full_game else "--hud"
        variants = () if opt.full_game else (opt.player, opt.enemy)
        if opt.ripples:
            if "shaderLib" not in selected:
                raise ValueError("--ripples needs GraphicsLib in the battle profile")
            options.append("ripples")
        mapping, gl = panel_host(game, folder / "ui", mode, variants, opt.legacy,
                                 selected["shaderLib"] if opt.ripples else None,
                                 (path for mid, path in selected.items() if mid != launch.PP) if opt.full_game else ())
        panels = mode, mapping
        argv.extend(["--local-ui", mode])
    elif not opt.serve:
        argv.append("--local-ui")
    cmd = launch.program(work, mounts, opt.profile, PLAY_SOURCES[0], options=options,
                         sources=PLAY_SOURCES[1:], args=argv,
                         output=out, client=True, library=opt.library)
    try:
        with ExitStack() as stack:
            if panels:
                panel_log = stack.enter_context((destination / "panel.log").open("wb"))
                stack.enter_context(mapping)
                panel = stack.enter_context(process(gl, stdin=mapping, stdout=panel_log, stderr=subprocess.STDOUT))
            stream = stack.enter_context(log.open("wb"))
            # Reuse the staged command, assets and private saves. Only Play gets a fresh JVM.
            def owner():
                return stack.enter_context(process(cmd, stdout=stream, stderr=subprocess.STDOUT))

            sim = owner()
            while not endpoint.is_socket():
                if sim.poll() is not None:
                    raise RuntimeError("The battle ended before the client connected")
                time.sleep(.05)
            if opt.serve:
                print(f"Ready for one pilot on {endpoint}", flush=True)
                result = sim.wait()
            else:
                print("Select New Game, Missions or Tutorials. Private saves are removed when the client closes."
                      if opt.full_game else "Space to fly or pause, F1 for controls, Esc to exit",
                      flush=True)
                with display(opt, exe, endpoint, panels) as window:
                    sector = 1
                    closed = None
                    while True:
                        result = sim.poll()
                        if opt.full_game and result == RESTART:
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
                        if panels and panel.poll() is not None and panel.returncode:
                            print(f"Display adapter stopped. See {destination / 'panel.log'}", file=sys.stderr)
                            # Notify the client even when compilation failed before Panel.main.
                            os.pwrite(mapping.fileno(), b"\xff" * 4, 8)
                            panels = None
                        time.sleep(.05)
                    if not result and window.wait(timeout=8):
                        raise RuntimeError(f"Window exited with status {window.returncode}")
            if result:
                raise RuntimeError(f"Battle exited with status {result}")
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


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("game", type=Path, nargs="?", help="Linux RC10 installation on the simulation machine")
    role = parser.add_mutually_exclusive_group()
    role.add_argument("--serve", type=Path, help="Host only, with a new session directory")
    role.add_argument("--join", type=Path, help="Client only, with a local or forwarded play.sock")
    parser.add_argument("--client", type=Path, help="Existing scene-vk executable built with --window")
    adapter = parser.add_mutually_exclusive_group()
    adapter.add_argument("--hud", action="store_true", help="Draw the installed RC10 pilot and target panels")
    adapter.add_argument("--game", dest="full_game", action="store_true", help="Open the RC10 menu, tutorials, missions and private campaigns")
    parser.add_argument("--legacy", action="store_true", help="Enable the optional panels in direct flight (including --hud)")
    parser.add_argument("--ripples", action="store_true", help="Render finite GraphicsLib ripples under the stock panels")
    parser.add_argument("--egl-device", type=int, default=0, help="Legacy layer EGL device index")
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
    if opt.full_game:
        opt.legacy = False  # The menu and all its battles use RC10's own controls.
    if opt.ripples and not (opt.hud or opt.full_game):
        parser.error("--ripples requires --hud or --game")
    if (opt.full_game or opt.hud) and (opt.serve or opt.join):
        parser.error("--game and --hud use a local game and Vulkan window")
    if opt.join:
        if (opt.game and not opt.legacy) or opt.out or opt.record or opt.library or opt.with_mod:
            parser.error("--join needs a socket path. Provide a local game only with --legacy")
    elif not opt.game:
        parser.error("Provide the installed game's path or --join")
    if opt.legacy and not opt.game:
        parser.error("--legacy needs a local game directory")
    if opt.serve and (opt.out or opt.client or opt.legacy):
        parser.error("--serve uses its own directory and does not start a client")
    if opt.record and not (opt.serve or opt.out):
        parser.error("--record requires --out or --serve")
    if not 0 < opt.distance <= 7000 or not 0 < opt.seed < 2**63:
        parser.error("Use a positive seed and a distance within 7000 units")
    with tempfile.TemporaryDirectory(prefix="flight-", dir="/tmp") as name:
        folder = Path(name)
        exe = None if opt.serve else client(opt, folder)
        if opt.join:
            with display(opt, exe, opt.join.expanduser().resolve(strict=True)) as window:
                return window.wait()
        return host(opt, folder, exe)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        sys.exit(130)
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as error:
        sys.exit(f"Flight failed: {error}")
