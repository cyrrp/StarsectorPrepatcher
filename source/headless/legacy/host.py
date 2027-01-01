"""Launch a display-only LWJGL 2 JVM on a private GPU channel."""
import os
from pathlib import Path
import launch


def command(game, binary, device):
    core = game / "starsector-core"
    mods = launch.select_mods(game / "mods", "core", ["MagicLib", "lw_lazylib"])
    args = ["bwrap", "--unshare-all", "--die-with-parent", "--new-session", "--clearenv",
            "--ro-bind", "/usr", "/usr", "--symlink", "usr/lib", "/lib", "--symlink", "usr/lib64", "/lib64",
            "--symlink", "usr/bin", "/bin", "--ro-bind", "/etc/ld.so.cache", "/etc/ld.so.cache",
            "--proc", "/proc", "--dev", "/dev", "--tmpfs", "/tmp", "--chdir", "/tmp",
            "--setenv", "HOME", "/tmp", "--setenv", "LANG", "C.UTF-8", "--setenv", "LD_LIBRARY_PATH", "/jdk/lib"]

    def bind(path, target):
        args.extend(["--ro-bind", path.resolve(strict=True), target])

    bind(game / "jdk-28+13-linux", "/jdk")
    bind(core / "native/linux", "/native")
    for jar in ["lwjgl.jar", "lwjgl_util.jar", "starfarer.api.jar", "starfarer_obf.jar",
                "fs.common_obf.jar", "log4j-1.2.9.jar", "json.jar"]:
        bind(core / jar, f"/cp/{jar}")
    bind(mods["MagicLib"] / "jars/MagicLib.jar", "/cp/MagicLib.jar")
    bind(mods["lw_lazylib"] / "jars/internal/Kotlin-Runtime.jar", "/cp/Kotlin-Runtime.jar")
    for name in ["liblegacy_layer.so", "LegacyLayer.class", "LegacyLayer$Callback.class"]:
        bind(binary.parent / name, f"/bridge/{name}")
    bind(Path(__file__).with_name("FlightLayer.java"), "/src/FlightLayer.java")
    dev = Path("/dev")
    for node in [dev / "nvidiactl", *dev.glob("nvidia[0-9]*"), *dev.glob("dri/renderD*")]:
        if node.is_char_device():
            args.extend(["--dev-bind", node, node])
    return args + ["/bin/bash", "-ec", """
        exec 3<&0 </dev/null
        /jdk/bin/javac -J-Xmx256m -J-XX:ActiveProcessorCount=2 -proc:none -sourcepath /tmp \\
            -cp '/cp/*:/bridge' -d . /src/*.java
        exec /jdk/bin/java -Xmx384m -XX:ActiveProcessorCount=2 --enable-native-access=ALL-UNNAMED \\
            -Djava.awt.headless=true -Djava.library.path=/bridge:/native -cp '.:/bridge:/cp/*' FlightLayer "$1"
    """, "--", str(device)]


def panels(game, root, mode, variants, legacy=False, graphics=None, assets=(), *, saves=None):
    """Run the same LWJGL 2 widgets as on Windows, isolated from the user's X server."""
    work, mounts, _ = launch.prepare(game, root, "core")
    # Keep owner-selected images outside RC10's display-side mod discovery.
    mounts += [(mod, "/lab/mods/" + mod.name) for mod in assets]
    deps = launch.select_mods(game / "mods", "core", ["MagicLib", "lw_lazylib"])
    mounts += [(game / "mikohime/linux", "/lab/set/mikohime/linux"),
               (Path(__file__).parent, "/lab/ui"),
               (deps["MagicLib"] / "jars/MagicLib.jar", "/MagicLib.jar"),
               (deps["lw_lazylib"] / "jars/internal/Kotlin-Runtime.jar", "/Kotlin.jar"),
               (Path("/etc/X11"), "/etc/X11")]
    if graphics:
        mounts += [(graphics / path, "/graphicslib/" + path) for path in
                   ("jars/Graphics.jar", "data/shaders/distortion", "graphics/shaders/distortions/smallripple")]
    cmd = launch.sandbox(work, mounts, "core", launcher="/lab/ui/panel.sh")
    if saves is not None:
        # Load and Delete run in the title panel. This directory belongs only to its local client.
        cmd[-2:-2] = ["--bind", str(saves), "/lab/set/saves"]
    cmd[-2:-2] = ["--setenv", "SSP_LEGACY_HUD", "1" if legacy else "0",
                  "--dir", "/tmp/.X11-unix", "--setenv", "LIBGL_ALWAYS_SOFTWARE", "1",
                  "--setenv", "__GLX_VENDOR_LIBRARY_NAME", "mesa",
                  "--setenv", "__EGL_VENDOR_LIBRARY_FILENAMES", "/usr/share/glvnd/egl_vendor.d/50_mesa.json",
                  "--ro-bind-try", "/etc/alternatives/awk", "/etc/alternatives/awk",
                  "xvfb-run", "-a", "-e", "/dev/stderr", "-s", "-screen 0 1280x1024x24 +extension GLX -nolisten tcp"]
    # Both processes reopen the same anonymous panel slot through their standard input.
    slot = os.fdopen(os.memfd_create("panel.bin"), "w+b")
    slot.truncate(64 + (4 << 20))
    if graphics:
        os.pwrite(slot.fileno(), (1).to_bytes(4, "little"), 60)
    return slot, [*cmd, mode, *variants]
