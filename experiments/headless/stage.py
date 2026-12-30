"""Build a disposable Linux RC10 process using the selected game's assets and this checkout's agent."""
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess

HERE = Path(__file__).resolve().parent
PROJECT = HERE.parents[1]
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


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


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


def configure_mod(mid, source, root, campaign):
    if campaign and mid == "weapon_tooltip_preview":
        dest = root / "configured" / source.name
        private_copy(source, dest)
        configure(dest / "data/config/LunaSettings.csv",
                  rb'(?m)^(WeaponTooltipPreview_enablePreviews,Enable previews,Boolean,)(true|false),', rb'\g<1>false,')
        return dest
    if mid in ("shaderLib", "particleengine"):
        dest = root / "configured" / source.name
        private_copy(source, dest)
        if mid == "shaderLib":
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


def stage_sources(root, no_stubs):
    ignore = shutil.ignore_patterns("stubs", "StubBackend.java", "StubSymbols.java", "Counts.java") if no_stubs else None
    shutil.copytree(HERE / "src", root / "src", ignore=ignore)


def check_empty_saves(work, root):
    saves = work / "saves"
    if saves.resolve(strict=True) != Path(root).resolve() / "set/saves" or any(saves.iterdir()):
        raise ValueError("Expected an empty private saves directory before launch")


def prepare(game, root, profile, campaign=False, extra=(), *, no_stubs=False):
    """Only this temporary directory is writable by the game process."""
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
        subprocess.run(["bash", str(PROJECT / "source/headless/campaign/build.sh"), str(game), str(agent)], check=True)
    else:
        shutil.copytree(PROJECT / "agent", stage / "agent")
    for name in ("jars", "lib"):
        shutil.copytree(PROJECT / name, stage / name)
    for name in ("mod_info.json", "prepatcher.properties"):
        shutil.copyfile(PROJECT / name, stage / name)
    config = stage / "prepatcher.properties"
    configure(config, rb'(?m)^patch\.followDefaultAudioDevice=(?:true|false)$',
              b"patch.followDefaultAudioDevice=false")
    configure(config, rb'(?m)^patch\.graphicsLibPerSpriteNormalCache=(?:true|false)$',
              b"patch.graphicsLibPerSpriteNormalCache=false")

    # Read the classpath as data. Never execute the desktop launcher.
    script = (game / "Starsector-Linux.sh").read_text()
    jars = re.findall(r'^CLASSPATH\+?=":?([^"]+\.jar)"', script, re.MULTILINE)
    jars = [jar for jar in jars if Path(jar).name not in {"fr-linux.jar", "fr.jar", "fr-resource-cache-agent.jar"}]
    if not {"starfarer_obf.jar", "starfarer.api.jar"}.issubset(jars):
        raise ValueError("Missing game JARs in Starsector-Linux.sh")
    for jar in jars:
        target = (core / jar).resolve()
        source = (game / "starsector-core" / jar).resolve()
        if not target.is_relative_to(work) or not source.is_relative_to(game):
            raise ValueError(f"Invalid jar path {jar}")
        target.parent.mkdir(exist_ok=True, parents=True)
        shutil.copyfile(source, target)
    (core / "cp").write_text(":".join(jars))
    # Compile precisely the inputs recorded by run.py, even during concurrent development.
    stage_sources(root, no_stubs)
    shutil.copytree(PROJECT / "source/headless", root / "headless")
    shutil.copyfile(HERE / "jvm.sh", root / "jvm.sh")
    shutil.copyfile(root / "src/quiet.properties", core / "quiet.properties")
    mounts = [(game / "jdk-28+13-linux", "/jdk"), (root / "hosts", "/etc/hosts"),
              (root / "src", "/lab/src"), (root / "headless", "/lab/headless"), (root / "jvm.sh", "/lab/jvm.sh")]
    for name in ("data", "graphics", "sounds"):
        (core / name).mkdir()
        mounts.append((game / "starsector-core" / name, "/lab/set/starsector-core/" + name))

    selected = select_mods(game / "mods", profile, extra)
    for mid, original in selected.items():
        if mid == PP:
            continue
        source = configure_mod(mid, original, root, campaign)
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
    hashes = {f.name: digest(f) for f in (core / "starfarer_obf.jar", core / "starfarer.api.jar",
              stage / "agent/StarsectorPrepatcherAgent.jar", config, work / "order.txt")}
    hashes["classpath"] = [(jar, digest(core / jar)) for jar in jars]
    hashes["jdk"] = digest(game / "jdk-28+13-linux/release")
    hashes["configured"] = {str(f.relative_to(root / "configured")): digest(f)
                            for f in sorted((root / "configured").glob("*/**/*"))
                            if f.name in ("GRAPHICS_OPTIONS.ini", "LunaSettings.csv", "particleengine_settings.json")}
    return work, mounts, hashes, selected


def sandbox(work, mounts, profile):
    args = ["bwrap", "--unshare-all", "--die-with-parent", "--new-session",
            "--cap-drop", "ALL", "--clearenv", "--tmpfs", "/tmp", "--proc", "/proc",
            "--dev", "/dev", "--dir", "/home", "--hostname", "lab"]
    for path in ("/usr", "/lib", "/lib64", "/bin", "/etc/ld.so.cache", "/etc/fonts", "/etc/localtime"):
        args += ["--ro-bind", path, path]
    args += ["--bind", str(work), "/lab/set"]
    for source, target in mounts:
        args += ["--ro-bind", str(source), target] if source is not None else ["--tmpfs", target]
    env = {"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8", "HOME": "/lab/set/home",
           "XDG_CONFIG_HOME": "/lab/set/home/.config", "XDG_DATA_HOME": "/lab/set/home/.local/share",
           "TMPDIR": "/lab/set/tmp", "HEAP": "10g" if profile == "pack" else "3g",
           "TIME_LIMIT": "1200s" if profile == "pack" else "300s"}
    for k, v in env.items():
        args += ["--setenv", k, v]
    return args + ["--chdir", "/lab", "/bin/bash", "/lab/jvm.sh"]


def verify_original(text, events):
    # The original classes do not call probe.Counts. A caught JNI lookup failure can
    # leave neither an application exception nor a mapping at process exit.
    if (len(re.findall(r"^\[Probe\] Original LWJGL class bytes checked=[1-9][0-9]* stub counters unavailable$", text, re.M)) != 1
            or "[Probe] no native LWJGL/GL mappings at exit" not in text
            or re.search(r"^\[(?:Call|Origin)\] |^\[Probe\] \w+ GL=", text, re.M)):
        raise ValueError("Missing or conflicting LWJGL class audit")
    if ("Initializing 'Boot'" not in events or "Initializing 'org/lwjgl/util/vector/Vector2f'" not in events
            or "Loaded library /jdk/lib/libinstrument.so" not in events
            or events.count("Initializing 'OriginalClasses$Checked'") != 1):
        raise ValueError("Missing HotSpot class initialization or library audit")
    verify_devices(events)


def verify_devices(events):
    forbidden = re.compile(
        r"Initializing 'org/lwjgl/(?:Sys|opengl/(?:GLContext|Display|GlobalLock)|input/OpenGLPackageAccess|openal/AL|system/Library|glfw/GLFW)'"
        r"|Loaded library [^,\n]*lib(?:lwjgl|glfw|GLX|OpenGL|GL\.so|EGL|OSMesa|GLdispatch|openal)"
        r"|JNI_OnLoad_(?:lwjgl|glfw|GLX|OpenGL|GL\b|EGL|OSMesa|GLdispatch|openal)"
        r"|Java_org_lwjgl_")
    for line in events.splitlines():
        if forbidden.search(line):
            raise ValueError(f"LWJGL device access in original.log: {line}")
