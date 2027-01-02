#!/usr/bin/env python3
"""Exercise the desktop entry point on a disposable installation with real RC10 widgets."""
import argparse
import json
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
import time

from client_window import HEADLESS, Window, desktop, launch, lettering, new_game


def installation(source, game):
    # Only the descriptors participate in the launcher. No real saves or mod code enter this copy.
    core = game / "starsector-core"
    core.mkdir()
    mods = game / "mods"
    mods.mkdir()
    shutil.copytree(source / "starsector-core/data", core / "data")
    # Exercise Prepatcher's own compression setting even when the source installation uses RC10 ZIP.
    launch.configure(core / "data/config/settings.json", rb'("compressSaveGameData"\s*:\s*)(true|false)', rb'\g<1>false')
    for name in ("graphics", "sounds"):
        (core / name).symlink_to(source / "starsector-core" / name)
    (game / "jdk-28+13-linux").symlink_to(source / "jdk-28+13-linux")
    shutil.copyfile(source / "Starsector-Linux.sh", game / "Starsector-Linux.sh")
    for jar in {*launch.libraries(source), "lwjgl_util.jar"}:
        path = core / jar
        path.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source / "starsector-core" / jar, path)
    (game / "mikohime/linux").symlink_to(source / "mikohime/linux")
    for file in (source / "mods").glob("*/mod_info.json"):
        dest = mods / file.parent.name
        dest.mkdir()
        shutil.copyfile(file, dest / file.name)
    enabled = mods / "enabled_mods.json"
    shutil.copyfile(source / "mods" / enabled.name, enabled)
    runtime = mods / "StarsectorPrepatcher"
    runtime.mkdir(exist_ok=True)
    (runtime / "prepatcher.properties").write_text("patch.zstdSaveCompression=true\n"
                                                  "patch.zstdSaveCompression : \\u0066alse\n")
    if not json.loads(enabled.read_text(encoding="utf-8-sig"))["enabledMods"]:
        # Exercise an actual checkbox change even when no mods are currently enabled.
        shutil.copyfile(launch.PROJECT / "mod_info.json", runtime / "mod_info.json")
        enabled.write_text(json.dumps({"enabledMods": [launch.PP]}))
    return enabled


def choose(process, out, game, enabled):
    initial = enabled.read_bytes()
    window = Window(process, out, 960, 600, title="^Starsector +[|] +Saves")
    # LWJGL 2 uses X11 COMPOUND_TEXT for non-Latin titles. xprop performs the locale conversion.
    title = subprocess.check_output(["xprop", "-id", window.id, "WM_NAME"], text=True)
    if str(game / "saves") not in title:
        raise RuntimeError(f"Unexpected launcher title {title!r}")
    for save in (False, True):
        window.button("Mods", (415, 307, 540, 348), 478, 328, pixels=115)
        window.button("Disable All", (111, 566, 216, 598), 163, 580, pixels=70)
        window.picture().save(out / "mods.png")
        window.click(789 if save else 894, 580)
        window.wait("Play", lambda: lettering(window.picture((430, 240, 529, 282))) > 100)
        actual = enabled.read_bytes()
        if (save and json.loads(actual)["enabledMods"]) or (not save and actual != initial):
            raise RuntimeError(f"Unexpected mods after {'Save' if save else 'Cancel'}")
    if (game / "saves").exists():
        raise RuntimeError("Opening Mods created saves before Play")
    window.picture().save(out / "launcher.png")
    window.click(472, 262)


def drive(process, out, game):
    window = Window(process, out, 1280, 800)
    new_game(window)
    # Start Tutorial and Continue occupy the same part of the screen. Require
    # the welcome text and the dimmed TriPad together before sending a key.
    def welcome():
        image = window.picture()
        return (lettering(image.crop((160, 117, 512, 202))) > 2800
                and lettering(image.crop((187, 557, 298, 582))) > 280
                and 3400 < lettering(image.crop((0, 683, 234, 795))) < 4600)

    window.wait("tutorial welcome", welcome, 180)
    time.sleep(.8)
    window.x("key", "1", "sleep", ".7")
    window.click(241, 570)
    window.wait("campaign", lambda: lettering(window.picture((88, 695, 235, 762))) > 2900)
    window.x("key", "space", "sleep", ".5", "key", "F5")
    slot = window.wait("desktop F5", lambda: next((game / "saves").glob("save_*/campaign.rng"), None), 90).parent
    time.sleep(.6)
    window.x("key", "Escape")
    window.button("Exit to menu", (790, 500, 871, 530), 799, 505, pixels=140)
    window.confirm_exit()
    window.wait("title", lambda: lettering(window.picture((995, 362, 1135, 389))) > 200, 120)
    window.quit()
    payload = "campaign.xml"
    with (slot / payload).open("rb") as stream:
        if not stream.read(32).lstrip().startswith(b"<"):
            raise RuntimeError("The desktop client ignored patch.zstdSaveCompression=false")
    for name in (payload, "campaign.rng", "descriptor.xml"):
        if not (slot / name).stat().st_size:
            raise RuntimeError(f"Missing desktop save {name}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("game", type=Path)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--app", type=Path, help="Prebuilt Linux Headless directory to install in the disposable game")
    opt = parser.parse_args()
    source = opt.game.expanduser().resolve(strict=True)
    out = opt.out.expanduser().resolve()
    if out.is_relative_to(source):
        parser.error("Use a new output directory outside the game")
    out.mkdir(mode=0o700, parents=True)
    with TemporaryDirectory(prefix="Игра RC10 ", dir=out) as name:
        game = Path(name)
        enabled = installation(source, game)
        if opt.app:
            app = opt.app.expanduser().resolve(strict=True)
            if not (app / "host.jar").is_file() or not (app / "Play").is_file():
                parser.error("--app expects a packaged Linux Headless directory")
            shutil.copytree(app, game / "Headless")
            command = [game / "Headless/Play"]
        else:
            command = [HEADLESS / "Play", game]
        with desktop(command, out, cwd=game if opt.app else None) as process:
            choose(process, out, game, enabled)
            drive(process, out, game)
        if json.loads(enabled.read_bytes())["enabledMods"]:
            raise RuntimeError("Staging the game changed the player's mod list")
    print("PASS launcher Mods Cancel, Save, Play, F5, return and Quit")


if __name__ == "__main__":
    main()
