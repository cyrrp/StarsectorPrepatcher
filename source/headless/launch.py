"""Build a disposable Linux RC10 process using the selected game's assets and this checkout's agent."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
PACKAGED = (HERE / "host.jar").is_file()
PROJECT = HERE / "StarsectorPrepatcher" if PACKAGED else HERE.parents[1]
PLAY = HERE / ("host.jar" if PACKAGED else "example/Play.java")
PP = "starsector_prepatcher"
MINI = {PP, "lw_lazylib", "MagicLib", "lunalib", "shaderLib", "vayramerged"}
# A Linux-only spelling discrepancy in the descriptors of two installed mods.
JAR_NAMES = {
    "chickentechshop": ("chickentechshop.jar", "ChickenTechShop.jar"),
    "Erexeus_Tech_Complex_FactionMod": ("jars/ETCMod.jar", "jars/ETCMOD.jar"),
}
# The game accepts comments, unquoted keys and trailing commas. Its own ModManager
# verifies the full descriptor and exact enabled order before any content is loaded.
ID_LINE = re.compile(r'''^\s*(?:"id"|'id'|id)\s*:\s*(?:"([^"]+)"|'([^']+)')''', re.M)


def select_mods(folder, profile, extra=()):
    if profile == "core" and not extra:
        return {PP: PROJECT}
    enabled = json.loads((folder / "enabled_mods.json").read_text(encoding="utf-8-sig"))["enabledMods"]
    if not isinstance(enabled, list) or not all(isinstance(s, str) and s for s in enabled):
        raise ValueError("Invalid enabledMods")
    if len(set(enabled)) != len(enabled) or PP not in enabled:
        raise ValueError("Expected distinct enabled mod IDs including Prepatcher")
    if profile in ("core", "mini"):
        wanted = (MINI if profile == "mini" else {PP}).union(extra)
        if missing := wanted.difference(enabled):
            raise ValueError(f"Missing enabled mods for {profile}: {sorted(missing)}")
        # A subset keeps the pack's order, even when --with-mod was specified in another order.
        enabled = [s for s in enabled if s in wanted]
    elif profile != "pack" or extra:
        raise ValueError("Select extra mod IDs only with the core or mini profile")
    selected = {PP: PROJECT}
    for path in folder.glob("*/mod_info.json"):
        match = ID_LINE.search(path.read_text(encoding="utf-8-sig", errors="replace"))
        if not match:
            continue
        mid = match[1] or match[2]
        if mid == PP or mid not in enabled:
            continue
        if mid in selected or path.parent.is_symlink() or path.is_symlink():
            raise ValueError(f"Ambiguous mod directory for {mid}: {path}")
        selected[mid] = path.parent
    if missing := set(enabled).difference(selected):
        raise ValueError(f"Could not locate enabled mods: {sorted(missing)}")
    return {mid: selected[mid] for mid in enabled}


def configure(path, pattern, replacement):
    data, n = re.subn(pattern, replacement, path.read_bytes())
    if n != 1:
        raise ValueError(f"Expected one match in {path}, got {n}")
    path.write_bytes(data)


def private_copy(source, target):
    # Do not dereference links while copying a mod into a writable staging directory.
    shutil.copytree(source, target, symlinks=True, ignore=shutil.ignore_patterns(".git", "cache"))
    if any(p.is_symlink() for p in target.rglob("*")):
        raise ValueError(f"Unexpected symlink in configured mod {source.name}")


def configure_mod(mid, source, root, campaign, panels):
    if campaign and mid == "weapon_tooltip_preview":
        dest = root / "configured" / source.name
        private_copy(source, dest)
        # The same master switch is labelled "Enable previews" in 0.4.2 and "Enable Mod" in 0.4.3.
        configure(dest / "data/config/LunaSettings.csv",
                  rb'(?m)^(WeaponTooltipPreview_enablePreviews,[^,\r\n]+,Boolean,)(true|false),', rb'\g<1>false,')
        return dest
    if mid in ("shaderLib", "particleengine"):
        dest = root / "configured" / source.name
        private_copy(source, dest)
        if mid == "shaderLib":
            if panels:
                return dest
            configure(dest / "GRAPHICS_OPTIONS.ini",
                      rb'("enableShaders"\s*:\s*)(true|false)', rb'\g<1>false')
            configure(dest / "data/config/LunaSettings.csv",
                      rb'(?m)^(shaderLib,enableShaders,[^,]*,Boolean,)(TRUE|FALSE),', rb'\g<1>FALSE,')
        else:
            configure(dest / "particleengine_settings.json",
                      rb'("enabled"\s*:\s*)(true|false)', rb'\g<1>false')
        return dest
    if mid in JAR_NAMES:
        expected, real = JAR_NAMES[mid]
        if expected in (source / "mod_info.json").read_text() and not (source / expected).exists():
            if not (source / real).is_file():
                raise FileNotFoundError(source / expected)
            dest = root / "configured" / source.name
            private_copy(source, dest)
            (dest / expected).symlink_to(Path(real).name)
            return dest
    return source


def game_env():
    env = os.environ.copy()
    for name in ("_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "CLASSPATH"):
        env.pop(name, None)
    return env


def game_setup(game, work, *args):
    main = ["-cp", HERE / "launcher.jar", "GameSetup"] if PACKAGED else [HERE / "launcher/GameSetup.java"]
    subprocess.run([game / "jdk-28+13-linux/bin/java", "-XX:TieredStopAtLevel=1",
                    "-Djava.awt.headless=true", f"-Djava.io.tmpdir={work / 'tmp'}", *main, *args],
                   cwd=work, env=game_env(), check=True)


def game_settings(game, work, selected):
    # The same Properties reader and literal agent selection run inside WindowsHost.
    mods = [path for mid, path in selected.items() if mid != PP]
    game_setup(game, work, game, work, *mods)


def check_empty_saves(work, root):
    saves = work / "saves"
    if saves.resolve(strict=True) != Path(root).resolve() / "set/saves" or any(saves.iterdir()):
        raise ValueError("Expected an empty private saves directory before launch")


def libraries(game):
    # Read the classpath as data. Never execute the installed startup script.
    script = (game / "Starsector-Linux.sh").read_text(encoding="utf-8-sig", errors="replace")
    jars = re.findall(r'^CLASSPATH\+?=":?([^"]+\.jar)"', script, re.MULTILINE)
    jars = [jar for jar in jars if Path(jar).name not in {"fr-linux.jar", "fr.jar", "fr-resource-cache-agent.jar"}]
    if not {"starfarer_obf.jar", "starfarer.api.jar"}.issubset(jars):
        raise ValueError("Missing game JARs in Starsector-Linux.sh")
    for jar in jars:
        if not (game / "starsector-core" / jar).resolve().is_relative_to(game):
            raise ValueError(f"Invalid jar path {jar}")
    return jars


def prepare(game, root, profile, campaign=False, extra=(), *, selected=None, panels=False):
    """Stage private game files. Original assets are mounted read-only."""
    work = root / "set"
    core = work / "starsector-core"
    mods = work / "mods"
    for folder in ("home", "logs", "saves", "screenshots", "tmp", "starsector-core/classes",
                   "mods/StarsectorPrepatcher/logs"):
        (work / folder).mkdir(parents=True, exist_ok=True)
    (root / "hosts").write_text("127.0.0.1 localhost lab\n")
    stage = mods / "StarsectorPrepatcher"
    if campaign:
        agent = stage / "agent/StarsectorPrepatcherAgent.jar"
        if PACKAGED:
            agent.parent.mkdir()
            shutil.copyfile(HERE / "CampaignAgent.jar", agent)
        else:
            subprocess.run(["bash", HERE / "campaign/build.sh", game, agent], check=True)
    else:
        shutil.copytree(PROJECT / "agent", stage / "agent")
    for name in ("jars", "lib"):
        shutil.copytree(PROJECT / name, stage / name)
    for name in ("mod_info.json", "prepatcher.properties"):
        shutil.copyfile(PROJECT / name, stage / name)
    config = stage / "prepatcher.properties"
    if campaign and not PACKAGED:
        with config.open("ab") as out:
            out.write((HERE / "campaign/prepatcher.properties").read_bytes())
    configure(config, rb'(?m)^patch\.followDefaultAudioDevice=(?:true|false)$',
              b"patch.followDefaultAudioDevice=false")
    configure(config, rb'(?m)^patch\.graphicsLibPerSpriteNormalCache=(?:true|false)$',
              b"patch.graphicsLibPerSpriteNormalCache=false")

    jars = libraries(game)
    for jar in jars:
        target = (core / jar).resolve()
        source = (game / "starsector-core" / jar).resolve()
        if not target.is_relative_to(work):
            raise ValueError(f"Invalid jar path {jar}")
        target.parent.mkdir(exist_ok=True, parents=True)
        shutil.copyfile(source, target)
    (core / "cp").write_text(":".join(jars))
    # Freeze the checkout sources when running development builds. A package already contains its JARs.
    scripts = root / "headless"
    scripts.mkdir()
    if not PACKAGED:
        shutil.copytree(HERE / "com", scripts / "com")
        shutil.copyfile(HERE / "build.sh", scripts / "build.sh")
    shutil.copyfile(HERE / "jvm.sh", scripts / "jvm.sh")
    shutil.copyfile(HERE / "quiet.properties", core / "quiet.properties")
    mounts = [(game / "jdk-28+13-linux", "/jdk"), (root / "hosts", "/etc/hosts"),
              (root / "headless", "/lab/headless")]
    for name in ("data", "graphics", "sounds"):
        (core / name).mkdir()
        mounts.append((game / "starsector-core" / name, "/lab/set/starsector-core/" + name))

    if selected is None:
        selected = select_mods(game / "mods", profile, extra)
    for mid, original in selected.items():
        if mid == PP:
            continue
        source = configure_mod(mid, original, root, campaign, panels)
        dest = "/lab/set/mods/" + original.name
        (mods / original.name).mkdir()
        mounts.append((source, dest))
        if mid == "shaderLib":
            (source / "cache").mkdir(exist_ok=True)
            mounts.append((None, dest + "/cache"))
    if profile == "pack" and (game / "mods/DDSCache").is_dir():
        (mods / "DDSCache").mkdir()
        mounts.append((game / "mods/DDSCache", "/lab/set/mods/DDSCache"))
    (mods / "enabled_mods.json").write_text(json.dumps({"enabledMods": list(selected)}))
    (work / "order.txt").write_text("".join(mid + "\n" for mid in selected))
    return work, mounts, selected


def sandbox(work, mounts, profile, launcher="/lab/headless/jvm.sh", *, output=None, timeout=None, saves=None, heap=None):
    args = ["bwrap", "--unshare-all", "--die-with-parent", "--new-session",
            "--cap-drop", "ALL", "--clearenv", "--tmpfs", "/tmp", "--proc", "/proc",
            "--dev", "/dev", "--dir", "/home", "--hostname", "lab"]
    for path in ("/usr", "/lib", "/lib64", "/bin", "/etc/ld.so.cache", "/etc/fonts", "/etc/localtime"):
        args += ["--ro-bind", path, path]
    args += ["--bind", str(work), "/lab/set"]
    if saves is not None:
        args += ["--bind", str(saves), "/lab/saves"]
    if output is not None:
        args += ["--bind", str(output), "/lab/set/output"]
    for source, target in mounts:
        args += ["--ro-bind", str(source), target] if source is not None else ["--tmpfs", target]
    env = {"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8", "HOME": "/lab/set/home",
           "XDG_CONFIG_HOME": "/lab/set/home/.config", "XDG_DATA_HOME": "/lab/set/home/.local/share",
           "TMPDIR": "/lab/set/tmp", "PROFILE": profile, "HEAP": heap or ("10g" if profile == "pack" else "3g")}
    if timeout:
        env["TIME_LIMIT"] = timeout
    for k, v in env.items():
        args += ["--setenv", k, v]
    return args + ["--chdir", "/lab", "/bin/bash", launcher]


def program(work, mounts, profile, entry, *, sources=(), options=(), client=False, vm_args=(), args=(),
            output=None, timeout=None, library=None, read_catalog=None, write_catalog=False, saves=None):
    """Run a host in the unnamed package. Compile only the files supplied by the caller."""
    if saves is not None and (not client or "checkpoints" not in options
                              or entry.resolve() != PLAY):
        raise ValueError("Only Play can mount an external save directory")
    if not entry.stem.replace("$", "_").isidentifier():
        raise ValueError(f"Expected a Java main class name, got {entry.name}")
    if write_catalog:
        if read_catalog is not None or output is None:
            raise ValueError("Recording a texture catalog requires output and no input catalog")
        options = [*options, "write-catalog=../output/image-catalog.bin"]
    elif read_catalog is not None:
        shutil.copyfile(read_catalog, work / "image-catalog.in")
        options = [*options, "read-catalog=../image-catalog.in"]
    host = work.parent / "host"
    host.mkdir()
    if PACKAGED and entry == PLAY:
        shutil.copyfile(entry, host / "host.jar")
    else:
        for path in (entry, *sources):
            target = host / path.name
            if path.suffix != ".java" or target.exists():
                raise ValueError(f"Expected distinct Java source file names, got {path}")
            shutil.copyfile(path, target)
    if "checkpoints" in options:
        check_empty_saves(work, work.parent)
    if client and "campaign" in options and "encounters" in options:
        # A cold strategic index returns no destinations until its wall-clock budget catches up.
        config = work / "mods/StarsectorPrepatcher/prepatcher.properties"
        configure(config, rb'(?m)^patch\.strategicJumpDestinationIndex=(?:true|false)$',
                  b"patch.strategicJumpDestinationIndex=false")
    mods = (work / "order.txt").read_text().splitlines()
    edition = "core" if mods == [PP] else "all"
    if PACKAGED:
        if library is None:
            library = HERE / f"{edition}.jar"
        if client and edition == "core":
            shutil.copyfile(HERE / "client.jar", work / "starsector-core/client.jar")
    if library is not None:
        # Check the exact file that will run. Never substitute a different build for an explicit input.
        jar = work / "starsector-core/StarsectorPrepatcherHeadless.jar"
        shutil.copyfile(library, jar)
        agent = "core.HeadlessAgent" if edition == "core" else "compat.ModAgent"
        with ZipFile(jar) as archive:
            manifest = archive.read("META-INF/MANIFEST.MF").decode().replace("\r\n ", "")
        if f"Premain-Class: com.starsector.prepatcher.headless.{agent}" not in manifest.splitlines():
            raise ValueError(f"{library} must be a headless {edition} build for these mods")
    (work / "output").mkdir()
    if output is not None:
        output.mkdir(parents=True)
    flags = ["-DworldStreams=true"] if "campaign" in options else []
    if saves is not None:
        flags += ["-Dheadless.savesDir=/lab/saves", "-Dcom.fs.starfarer.settings.paths.saves=/lab/saves"]
    heap = None
    if profile == "pack" and client and "checkpoints" in options:
        mib = os.environ.get("MIKO_HEAP_MIB") or "26624"
        if not mib.isdecimal() or int(mib) < 2048:
            raise ValueError("MIKO_HEAP_MIB must be at least 2048")
        heap = f"{int(mib)}m"
        flags += ["-XX:+UseShenandoahGC", "-XX:ShenandoahGCMode=generational",
                  "-XX:+UseCompactObjectHeaders", "-XX:+UseStringDeduplication"]
    cmd = sandbox(work, [*mounts, (host, "/lab/host")], profile,
                  output=output, timeout=timeout, saves=saves, heap=heap)
    main = "Play" if entry == PLAY else entry.stem
    return [*cmd, main, ",".join(options), edition,
            "client" if client else "none", *flags, *vm_args, "--", *args]


def main(argv):
    parser = argparse.ArgumentParser(description="Run an RC10 headless Java main in a temporary Linux installation.")
    parser.add_argument("game", type=Path)
    parser.add_argument("entry", type=Path, nargs="?", default=HERE / "example/Advance.java",
                        help="Java source containing main (default: Advance.java). Pass main arguments after --.")
    parser.add_argument("--source", type=Path, action="append", default=[], help="Additional Java source")
    parser.add_argument("--profile", choices=["core", "mini", "pack"], default="core")
    parser.add_argument("--with-mod", action="append", default=[], help="Additional enabled mod ID")
    parser.add_argument("--options", default="", help="Comma-separated options for the headless agent")
    parser.add_argument("--library", type=Path, help="Reuse a core or all JAR from source/headless/build.sh")
    catalog = parser.add_mutually_exclusive_group()
    catalog.add_argument("--read-catalog", type=Path, help="Reuse trusted local texture metadata on the loading thread")
    catalog.add_argument("--write-catalog", action="store_true", help="Record texture metadata in --out")
    parser.add_argument("--client", action="store_true", help="Include the client library on the core profile")
    parser.add_argument("--out", type=Path, help="New directory for files written by the host in ../output")
    end = argv.index("--") if "--" in argv else len(argv)
    opt = parser.parse_args(argv[:end])
    options = opt.options.split(",") if opt.options else []
    if opt.write_catalog and not opt.out:
        parser.error("--write-catalog requires --out")
    game = opt.game.expanduser().resolve(strict=True)
    output = opt.out.expanduser().resolve() if opt.out else None
    if output is not None and (output.is_relative_to(game) or output.exists()):
        parser.error("--out must be a new directory outside the game installation")
    with tempfile.TemporaryDirectory(prefix="rc10-") as folder:
        # A recorded flight initializes the same panel renderers as the live window.
        panels = opt.client and "campaign" in options and "encounters" in options and "ripples" not in options
        work, mounts, _ = prepare(game, Path(folder), opt.profile, "campaign" in options, opt.with_mod,
                                  panels=panels)
        cmd = program(work, mounts, opt.profile, opt.entry, sources=opt.source, options=options,
                      client=opt.client, args=argv[end + 1:], output=output, library=opt.library,
                      read_catalog=opt.read_catalog, write_catalog=opt.write_catalog)
        return subprocess.run(cmd).returncode


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
