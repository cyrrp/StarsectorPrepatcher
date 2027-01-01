#!/usr/bin/env python3
"""Play stock RC10 missions through the Linux Vulkan window, then replay the complete journal."""
import argparse
import csv
import os
from pathlib import Path
import re
import signal
import subprocess
import sys
import tempfile
import time

from PIL import ImageChops, ImageGrab

HERE = Path(__file__).resolve().parent
HEADLESS = HERE.parents[2] / "source/headless"
sys.path.insert(0, str(HEADLESS))
import launch
import play


def drive(process, out, roster, missions):
    session = out / "session"
    host = session / "host.log"
    journal = session / "run/pilot.tsv"

    def picture(box=(0, 0, 1024, 768)):
        return ImageGrab.grab(bbox=box, xdisplay=os.environ["DISPLAY"])

    def wait(description, read, timeout=30):
        end = time.monotonic() + timeout
        while process.poll() is None and time.monotonic() < end:
            if value := read():
                return value
            time.sleep(.08)
        picture().save(out / "failure.png")
        raise RuntimeError(f"Waiting for {description}, process status {process.poll()}. See {out}")

    def x(*args):
        subprocess.run(["xdotool", *map(str, args)], check=True)

    def window():
        ids = subprocess.run(["xdotool", "search", "--onlyvisible", "--name", "Prepatcher"],
                             stdout=subprocess.PIPE, text=True).stdout.splitlines()
        return ids and ids[0]

    def click(a, b):
        x("mousemove", "--window", wid, a, b, "sleep", ".12", "click", 1)

    def button(name, box, a, b):
        # A journal row can predate the first visible frame. Wait for the bright button
        # lettering in its 1024x768 RC10 rectangle before sending the click.
        def visible():
            image = picture(box)
            green, blue = image.getchannel("G"), image.getchannel("B")
            return sum(ImageChops.darker(green, blue).histogram()[166:]) > 200
        wait(name, visible, 180 if name == "Missions" else 30)
        time.sleep(.35)
        click(a, b)

    wid = wait("Vulkan window", window, 180)
    x("windowfocus", wid)
    x("windowsize", "--sync", wid, 1024, 768)
    button("Missions", (893, 284, 1008, 309), 895, 294)
    for number, name in enumerate(missions):
        print(f"Playing {name}", flush=True)
        # RC10 keeps the list's scroll position when returning from Results.
        time.sleep(1)
        index = roster.index(name)
        top = index < 9
        x("mousemove", "--window", wid, 183, 335, "sleep", ".12", "click",
          "--delay", 25, "--repeat", len(roster), 4 if top else 5)
        time.sleep(.6)
        click(162, 43 + 86 * index if top else 724 - 86 * (len(roster) - 1 - index))
        time.sleep(.5)
        button("Play Mission", (769, 737, 953, 760), 841, 747)

        def selection():
            matches = re.findall(r"^Mission ready id=(\S+).*deploy=(true|false)",
                                 host.read_text(errors="replace"), re.MULTILINE)
            return len(matches) > number and matches[number]

        selected, deploy = wait(name, selection, 120)
        if selected != name:
            raise RuntimeError(f"Selected {selected}, expected {name}")

        def combat(label, flags):
            def ready():
                latest = journal.read_bytes().rsplit(b"\n", 2)
                if len(latest) < 2 or not latest[-2].startswith(b"C\t"):
                    return False
                return int(latest[-2].split(b"\t", 4)[3]) == flags
            wait(f"{name} {label}", ready)
            time.sleep(.65)
            picture().save(out / f"{number + 1:02d}-{Path(name).name}-{label}.png")

        # C bits for pause, map, dialog and initial deployment, respectively.
        paused, tactical, dialog, opening = 1, 2, 4, 8
        if deploy == "true":
            combat("deploy", paused | tactical | dialog | opening)
            click(664, 578)
            time.sleep(.4)
            x("key", "Return")
            combat("orders", paused | tactical)
            x("key", "Tab")
        combat("flight", 0)
        x("key", "Tab")
        combat("map", paused | tactical)
        x("key", "Tab")
        combat("return", 0)
        x("key", "Escape")
        button("End mission", (613, 453, 679, 479), 634, 466)
        time.sleep(.6)
        x("key", "Return")
        button("Continue", (447, 730, 564, 748), 510, 737)
        wait("mission result", lambda: journal.read_bytes().count(b"\tR\t") == number + 1)

    time.sleep(1)
    x("key", "Escape")
    button("Quit", (940, 488, 1007, 512), 963, 500)
    time.sleep(.6)
    if process.poll() is None:
        x("key", "Return")
        # A final motion may still be in flight when the owner finishes its last frame.
        for i in range(24):
            x("mousemove", 900 + i, 525)
            time.sleep(.01)
    if process.wait(timeout=30):
        raise RuntimeError(f"Client exited with {process.returncode}. See {out}")
    return journal


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("game", type=Path)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--client", type=Path)
    parser.add_argument("--library", type=Path)
    parser.add_argument("--missions", nargs="+")
    opt = parser.parse_args()
    game = opt.game.expanduser().resolve(strict=True)
    out = opt.out.expanduser().resolve()
    if out.is_relative_to(game):
        parser.error("Use a new output directory outside the game")
    with (game / "starsector-core/data/missions/mission_list.csv").open(newline="") as stream:
        roster = [row["mission"].strip() for row in csv.DictReader(stream) if row["mission"].strip()]
    missions = opt.missions or roster
    if not missions or not set(missions) <= set(roster):
        parser.error("Select mission IDs from the installed mission_list.csv")
    out.mkdir(parents=True, mode=0o700)
    cmd = [sys.executable, "-B", HEADLESS / "play.py", game, "--profile", "core", "--refit",
           "--record", "--seed", "42", "--out", out / "session"]
    if opt.client:
        cmd += ["--client", opt.client]
    if opt.library:
        cmd += ["--library", opt.library]
    # XTest must never send input to the user's desktop.
    with (out / "window.log").open("wb") as log, play.process(
        ["Xvfb", "-displayfd", "1", "-nolisten", "tcp", "-screen", "0", "1280x800x24"],
        stdout=subprocess.PIPE, stderr=log,
    ) as display:
        os.environ["DISPLAY"] = f":{int(display.stdout.readline())}"
        os.environ["SDL_AUDIODRIVER"] = "dummy"
        with play.process(cmd, stdout=log, stderr=subprocess.STDOUT) as process:
            try:
                journal = drive(process, out, roster, missions)
            finally:
                if process.poll() is None:
                    process.send_signal(signal.SIGINT)
                    process.wait(timeout=15)

    with tempfile.TemporaryDirectory(prefix="rc10-missions-") as root:
        work, mounts, _ = launch.prepare(game, Path(root), "core", campaign=True)
        replay = launch.program(work, mounts, "core", HERE / "ReplayPilot.java", sources=play.PLAY_SOURCES,
                                options=play.CAMPAIGN_OPTIONS, client=True, args=["42"], library=opt.library)
        log = out / "replay.log"
        with journal.open("rb") as stream, log.open("wb") as output:
            subprocess.run(replay, stdin=stream, stdout=output, stderr=subprocess.STDOUT, check=True)
        if log.read_bytes().count(b" result=matched") != len(missions):
            raise RuntimeError(f"Incomplete replay. See {log}")
    print(f"PASS {len(missions)} missions and replays in {out}")


if __name__ == "__main__":
    main()
