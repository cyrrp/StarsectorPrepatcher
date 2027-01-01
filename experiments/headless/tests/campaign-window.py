#!/usr/bin/env python3
"""Exercise New Game, the tutorial, resize, F5/F9 and fresh owners in one Linux Vulkan window."""
import argparse
import base64
import hashlib
import re
import struct
import subprocess
import sys
import time
from pathlib import Path
from tempfile import TemporaryDirectory

from client_window import HERE, client, lettering, new_game, options


RESIZES = [(1024, 768), (1920, 1080), (1280, 800)]


def last_frame(journal):
    try:
        rows = journal.read_bytes().split(b"\n")
    except FileNotFoundError:
        return None
    # The writer flushes each frame, but an input row may have started since then.
    for row in reversed(rows[:-1]):
        if row.startswith(b"F\t"):
            return row.decode().split("\t")
    return None


def drive(window):
    run = window.session / "run"
    journal = run / "campaign.tsv"

    def stop(name, *, timeout=30):
        def read():
            frame = last_frame(journal)
            if frame and frame[6] == name:
                return frame
        return window.wait(f"campaign {name}", read, timeout)

    def shown(name):
        # The stock logistics row is dimmed during a modal dialog.
        window.wait(name, lambda: lettering(window.picture((0, 683, 234, 795))) > 5900)
        window.picture().save(window.out / f"{name}.png")

    def back(number):
        window.x("key", "Escape")
        stop("MENU")
        window.button("Exit to menu", (790, 500, 871, 530), 799, 505, pixels=140)
        window.confirm_exit()
        archived = run / f"sector-{number}" / journal.name
        window.wait("archived sector", archived.is_file)
        if last_frame(archived)[6] != "TRANSITION":
            raise RuntimeError(f"No title transition in {archived}")
        window.wait("Continue enabled after restart",
                    lambda: lettering(window.picture((1019, 216, 1135, 251))) > 260, 120)
        window.picture().save(window.out / f"title-{number}.png")

    new_game(window)
    welcome = stop("DIALOG", timeout=180)
    if not welcome[8].endswith(".TutorialWelcomeDialogPluginImpl"):
        raise RuntimeError(f"Unexpected tutorial dialog {welcome[8]}")
    time.sleep(.8)
    for width, height in RESIZES:
        window.resize(width, height)
        # RC10 centres the tutorial dialog. Wait for its Continue label in the new frame.
        dx, dy = width // 2 - 640, height // 2 - 400
        rect = (187 + dx, 557 + dy, 298 + dx, 582 + dy)
        window.wait(f"tutorial {width}x{height}", lambda: lettering(window.picture(rect)) > 200)
        window.picture().save(window.out / f"tutorial-{width}.png")
    window.x("key", "1")
    time.sleep(.7)
    window.click(241, 570)
    stop("READY")
    window.x("key", "space")
    saved = stop("PAUSE")[5]
    shown("saved")
    window.x("key", "F5")
    window.wait("F5", lambda: "Time quicksaving:" in window.host.read_text(errors="replace"), 90)
    window.x("key", "space")
    stop("READY")
    time.sleep(.8)
    window.x("key", "F9", "sleep", ".25", "key", "f")
    window.wait("F9", lambda: "Campaign reloaded Snapshot" in window.host.read_text(errors="replace"), 90)

    for number, name in enumerate(("F9", "continue", "load"), 1):
        frame = stop("PAUSE", timeout=120)
        if frame[5] != saved or frame[11] != "true":
            raise RuntimeError(f"{name} did not restore the paused save at {saved} ms: {frame}")
        shown(name)
        time.sleep(.7)
        back(number)
        if number == 1:
            window.button("Continue", (1019, 216, 1135, 251), 1040, 232)
        elif number == 2:
            window.button("Load Game", (995, 362, 1135, 389), 1040, 381)
            time.sleep(.9)
            window.click(535, 141)
            window.button("Load slot", (461, 680, 554, 710), 496, 696, pixels=90)
    window.quit()

    # The archived headers name the source of each new JVM. Verify both the slot
    # and the very first loaded frame, even if a later frame has already paused.
    def archive(number):
        return (run / f"sector-{number}" / journal.name).read_bytes().splitlines()

    names = []
    for number in (2, 3):
        rows = archive(number)
        names.append(rows[1])
        first = rows[2].decode().split("\t")
        if first[:2] != ["F", "0"] or first[5:7] != [saved, "PAUSE"] or first[11] != "true":
            raise RuntimeError(f"Incorrect first frame for sector {number}: {first}")
    if names[0] != names[1] or not names[0].startswith(b"L2\tsave_"):
        raise RuntimeError(f"Continue and Load did not select the same private slot: {names}")

    rows = archive(1)
    first = next(i for i, row in enumerate(rows) if row.startswith(b"F\t"))
    if (not rows[1].startswith(b"N4\t") or first < 4 or not rows[first - 1].endswith(b"\tA")
            or any(b"\tT\t" not in row for row in rows[2:first - 1])):
        raise RuntimeError("Missing or incomplete New Game input before the first campaign frame")
    sizes = []
    for row in rows:
        if row.startswith(b"I\t"):
            packet = base64.b64decode(row.split(b"\t")[2])
            if packet.startswith(struct.pack("<I", 12)):  # MSN1 WINDOW
                sizes.append(struct.unpack("<III", packet)[1:])
        if b"\tCOREUI\t" in row:
            raise RuntimeError("Fleet opened from input sent during F9")
    if rows[0].split(b"\t")[:3] != [b"W", b"1280", b"800"] or sizes != RESIZES:
        raise RuntimeError(f"Unexpected window sizes {rows[0]!r}, {sizes}")
    return run


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").digest()


def ordinary(opt):
    # The only writable library in this test is a temporary directory, including
    # the damaged primary used to exercise RC10's own backup selection.
    opt.out.mkdir(parents=True, mode=0o700)
    with TemporaryDirectory(prefix="Слоты RC10 ", dir=opt.out) as folder:
        saves = Path(folder)
        for turn in ("new", "load", "native", "rotated", "backup", "import"):
            run = argparse.Namespace(**vars(opt))
            run.out = opt.out / turn
            with client(run, 1280, 800, saves=saves) as window:
                def logged(needle, count=1):
                    window.wait(needle, lambda: window.host.read_text(errors="replace").count(needle) >= count, 180)

                if turn == "new":
                    new_game(window)
                    logged("TutorialWelcomeDialogPluginImpl sprites=")
                    time.sleep(.8)
                    window.x("key", "1")
                    time.sleep(.7)
                    window.click(241, 570)
                    logged("stop=READY", 2)
                    window.x("key", "space")
                    logged("stop=PAUSE")
                    saved = re.search(r"Campaign frame=\d+ time=(\d+) stop=PAUSE", window.host.read_text()).group(1)
                    if int(saved) <= 0:
                        raise RuntimeError("The campaign clock did not advance before saving")
                else:
                    window.button("Load Game", (995, 362, 1135, 389), 1040, 381, timeout=180)
                    time.sleep(.9)
                    window.click(535, 141)
                    window.button("Load slot", (461, 680, 554, 710), 496, 696, pixels=90)
                    stamp = "0" if turn in ("native", "import") else saved
                    logged(f"Campaign frame=0 time={stamp} stop=PAUSE")
                window.wait("stock logistics", lambda: lettering(window.picture((0, 683, 234, 795))) > 5900)
                window.picture().save(run.out / "loaded.png")
                if turn in ("new", "load"):
                    window.x("key", "F5")
                    logged("Time quicksaving:")
                    window.x("key", "F9")
                    logged(f"elapsedMs={saved}, stop=PAUSE, paused=true")
                    time.sleep(.8)
                elif turn == "import":
                    # RC10 never touches this file. A bad companion must not block live F9 either.
                    streams.write_bytes(b"unfinished companion")
                    window.x("key", "F9")
                    logged("elapsedMs=0, stop=PAUSE, paused=true")
                    if streams.read_bytes() != b"unfinished companion":
                        raise RuntimeError("Import modified the invalid companion")
                    streams.unlink()
                    time.sleep(.8)
                window.x("key", "Escape")
                logged("stop=MENU")
                window.button("Exit to menu", (790, 500, 871, 530), 799, 505, pixels=140)
                window.confirm_exit()
                window.wait("title", lambda: lettering(window.picture((995, 362, 1135, 389))) > 200, 120)
                window.quit()
            slots = list(saves.glob("save_*/descriptor.xml"))
            if len(slots) != 1:
                raise RuntimeError(f"Unexpected RC10 save files in {turn}")
            slot = slots[0].parent
            primary = slot / "campaign.zip"
            if not primary.exists():
                primary = slot / "campaign.xml"
            streams = slot / "campaign.rng"
            reserve = slot / "campaign.rng.bak"
            backup = primary.with_name(primary.name + ".bak")
            if turn == "new":
                original = (digest(primary), digest(streams))
                # After an interrupted rotation the matching streams can already be in the backup.
                streams.replace(reserve)
                streams.write_bytes(b"invalid primary")
            elif turn == "load":
                if (digest(backup), digest(reserve)) != original or digest(primary) == original[0]:
                    raise RuntimeError("Expected the original payload and RNG together in the backup")
                # Model the stock launcher overwriting the XML on pause. Its Save leaves
                # the previous RNG at the primary path, now paired with the backup XML.
                second = digest(primary)
                reserve.replace(streams)
                reserve.write_bytes(b"invalid backup")
            elif turn == "native":
                if digest(primary) != second or digest(streams) != original[1]:
                    raise RuntimeError("Import changed files from the ordinary launcher")
                primary.write_text("<damaged/>", encoding="utf-8")
            elif turn == "rotated":
                if (digest(backup), digest(streams)) != original:
                    raise RuntimeError("The original pair must survive recovery without rotation")
                streams.replace(reserve)  # Interrupted save with no primary RNG.
            elif turn == "backup":
                if streams.exists() or (digest(backup), digest(reserve)) != original:
                    raise RuntimeError("Loading changed the backup pair")
                backup.replace(primary)
                (slot / "descriptor.xml.bak").replace(slot / "descriptor.xml")
                reserve.unlink()
            elif streams.exists() or digest(primary) != original[0]:
                raise RuntimeError("Loading changed the ordinary RC10 save")
    print(f"PASS temporary RC10 {primary.name} and RNG across six launches including backup recovery and import in {opt.out}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check-saves", action="store_true", help="Exercise --saves-dir in a temporary directory")
    opt = options(parser)
    if opt.check_saves:
        return ordinary(opt)
    with client(opt, 1280, 800) as window:
        run = drive(window)
    cmd = [sys.executable, "-B", HERE / "replay-campaign.py", opt.game, run, "--profile", "core"]
    if opt.library:
        cmd.extend(["--library", opt.library])
    log = opt.out / "replay.log"
    with log.open("wb") as stream:
        subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, check=True)
    if log.read_bytes().count(b"PASS campaign frames=") != 3:
        raise RuntimeError(f"Expected three replayed sectors. See {log}")
    print(f"PASS private campaign, F5/F9, Continue, Load and three replays in {opt.out}")


if __name__ == "__main__":
    main()
