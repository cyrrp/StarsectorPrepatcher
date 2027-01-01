#!/usr/bin/env python3
"""Play stock RC10 missions through the Linux Vulkan window, then replay the complete journal."""
import argparse
import base64
import csv
from pathlib import Path
import re
import subprocess
import tempfile
import time

from PIL import ImageChops

from client_window import HERE, client, launch, lettering, options, play


def drive(window, roster, missions):
    journal = window.session / "run/pilot.tsv"
    window.button("Missions", (893, 284, 1008, 309), 895, 294, timeout=180)

    def briefing():
        # Results and the list both have a bright button at the bottom centre.
        window.wait("mission list", lambda: lettering(window.picture((769, 737, 953, 760))) > 400
                    and lettering(window.picture((371, 735, 582, 761))) > 400)
        time.sleep(.5)

    for number, name in enumerate(missions):
        print(f"Playing {name}", flush=True)
        # RC10 keeps the list's scroll position when returning from Results.
        briefing()
        index = roster.index(name)
        top = index < 9
        edge = 10 if top else 748

        def scrolled():
            bar = window.picture((310, edge, 313, edge + 10)).getchannel("G")
            return sum(bar.histogram()[139:]) > 25

        if not scrolled():
            window.x("mousemove", "--window", window.id, 183, 335, "sleep", ".12", "click",
                     "--delay", 50, "--repeat", len(roster), 4 if top else 5)
            window.wait("scrollbar at end of list", scrolled)
            time.sleep(.35)
        window.click(162, 43 + 86 * index if top else 724 - 86 * (len(roster) - 1 - index))
        time.sleep(.5)
        window.button("Play Mission", (769, 737, 953, 760), 841, 747)
        if name == "forlornhope":
            # A focus loss clears unsent clicks. RC10 fades the briefing after accepting Play Mission.
            window.wait("briefing fade", lambda: lettering(window.picture((371, 735, 582, 761))) < 200)
            window.x("windowfocus", 0)

        def selection():
            matches = re.findall(r"^Mission ready id=(\S+).*deploy=(true|false)",
                                 window.host.read_text(errors="replace"), re.MULTILINE)
            return len(matches) > number and matches[number]

        selected, deploy = window.wait(name, selection, 120)
        if selected != name:
            raise RuntimeError(f"Selected {selected}, expected {name}")

        def combat(label, flags):
            def ready():
                latest = journal.read_bytes().rsplit(b"\n", 2)
                if len(latest) < 2 or not latest[-2].startswith(b"C\t"):
                    return False
                return int(latest[-2].split(b"\t", 4)[3]) == flags
            window.wait(f"{name} {label}", ready)

            def shown():
                image = window.picture()
                if flags & opening:
                    # Deployed count and the enabled All button.
                    visible = (lettering(image.crop((292, 567, 365, 589))) > 110
                               and lettering(image.crop((723, 566, 777, 587))) > 108)
                elif flags & tactical:
                    # Undimmed Reinforcements label.
                    visible = lettering(image.crop((670, 23, 895, 53))) > 300
                else:
                    # Yellow-green ship name and class on the stock flight HUD.
                    red, green, blue = image.crop((18, 709, 207, 751)).convert("RGB").split()
                    visible = sum(ImageChops.subtract(ImageChops.darker(red, green), blue).histogram()[111:]) > 120
                return image if visible else None

            frame = window.wait(f"visible {name} {label}", shown)
            frame.save(window.out / f"{number + 1:02d}-{Path(name).name}-{label}.png")
            time.sleep(.25)

        # C bits for pause, map, dialog and initial deployment, respectively.
        paused, tactical, dialog, opening = 1, 2, 4, 8
        if deploy == "true":
            combat("deploy", paused | tactical | dialog | opening)
            window.click(664, 578)
            time.sleep(.4)
            window.x("key", "Return")
            combat("orders", paused | tactical)
            window.x("key", "Tab")
        elif name == "forlornhope":
            combat("inactive", paused)
            current = journal.read_bytes().rsplit(b"\nB2\t", 1)[-1]
            frames = [r.split(b"\t", 4) for r in current.splitlines() if r.startswith(b"C\t")]
            if not frames or any(row[2:4] != [b"0", b"1"] for row in frames):
                raise RuntimeError("Mission advanced before the window received focus")
            window.x("windowfocus", window.id, "sleep", ".35", "key", "space")
        combat("flight", 0)
        if name == "forlornhope":
            before = journal.stat().st_size
            window.x("windowfocus", 0, "mousedown", 4, "mouseup", 4, "windowfocus", window.id)
            combat("refocused", paused)
            # CAMPAIGN_FLIGHT has a 28-byte header and a 24-byte record per input event.
            for row in journal.read_bytes()[before:].split(b"\n")[:-1]:
                if row.startswith(b"C\t") and not row.endswith(b"\t-"):
                    packet = base64.b64decode(row.rsplit(b"\t", 1)[-1])
                    if 6 in packet[28::24]:  # MOUSE_SCROLL
                        raise RuntimeError("The mission received a wheel event while inactive")
            window.x("key", "space")
            combat("resumed", 0)
        window.x("key", "Tab")
        combat("map", paused | tactical)
        window.x("key", "Tab")
        combat("return", 0)
        window.x("key", "Escape")
        window.button("End mission", (613, 453, 679, 479), 634, 466)
        time.sleep(.6)
        window.x("key", "Return")
        window.button("Continue", (447, 730, 564, 748), 510, 737)
        window.wait("mission result", lambda: journal.read_bytes().count(b"\tR\t") == number + 1)

    briefing()
    window.button("Back to Menu", (371, 735, 582, 761), 485, 748)
    window.quit()
    return journal


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--missions", nargs="+")
    opt = options(parser)
    game, out = opt.game, opt.out
    with (game / "starsector-core/data/missions/mission_list.csv").open(newline="") as stream:
        roster = [row["mission"].strip() for row in csv.DictReader(stream) if row["mission"].strip()]
    missions = opt.missions or roster
    if not missions or not set(missions) <= set(roster):
        parser.error("Select mission IDs from the installed mission_list.csv")
    with client(opt, 1024, 768) as window:
        journal = drive(window, roster, missions)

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
