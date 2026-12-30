"""Add recording and verification to the shared disposable RC10 installation."""
import hashlib
from pathlib import Path
import re
import shutil
import sys

HERE = Path(__file__).resolve().parent
PROJECT = HERE.parents[1]
sys.path.insert(0, str(PROJECT))
from source.headless import launch
from source.headless.launch import PP, MINI, check_empty_saves, select_mods


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def stage_sources(root, no_stubs):
    ignore = shutil.ignore_patterns("stubs", "StubBackend.java", "StubSymbols.java", "Counts.java") if no_stubs else None
    shutil.copytree(HERE / "src", root / "src", ignore=ignore)


def prepare(game, root, profile, campaign=False, extra=(), *, no_stubs=False):
    work, mounts, selected = launch.prepare(game, root, profile, campaign, extra)
    stage_sources(root, no_stubs)
    shutil.copyfile(HERE / "jvm.sh", root / "jvm.sh")
    mounts.extend([(root / "src", "/lab/src"), (root / "jvm.sh", "/lab/jvm.sh")])
    core = work / "starsector-core"
    stage = work / "mods/StarsectorPrepatcher"
    config = stage / "prepatcher.properties"
    jars = (core / "cp").read_text().split(":")
    hashes = {f.name: digest(f) for f in (core / "starfarer_obf.jar", core / "starfarer.api.jar",
              stage / "agent/StarsectorPrepatcherAgent.jar", config, work / "order.txt")}
    hashes["classpath"] = [(jar, digest(core / jar)) for jar in jars]
    hashes["jdk"] = digest(game / "jdk-28+13-linux/release")
    hashes["configured"] = {str(f.relative_to(root / "configured")): digest(f)
                            for f in sorted((root / "configured").glob("*/**/*"))
                            if f.name in ("GRAPHICS_OPTIONS.ini", "LunaSettings.csv", "particleengine_settings.json")}
    return work, mounts, hashes, selected


def timeout(profile):
    return "1200s" if profile == "pack" else "300s"


def sandbox(work, mounts, profile):
    return launch.sandbox(work, mounts, profile, "/lab/jvm.sh", timeout=timeout(profile))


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
