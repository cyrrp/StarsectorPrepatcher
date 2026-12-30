"""Launch a display-only LWJGL 2 JVM on a private GPU channel."""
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
