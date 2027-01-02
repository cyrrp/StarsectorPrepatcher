"""Launch a display-only LWJGL 2 JVM on a private GPU channel."""
import os
import subprocess
from pathlib import Path
import launch


def panels(game, root, assets, graphics=None):
    """Replay the owner's panel commands on LWJGL 2, isolated from the user's X server."""
    work, mounts, _ = launch.prepare(game, root, "core")
    if launch.PACKAGED:
        for name in ("display.jar", "core.jar", "libpanel-gl.so"):
            mounts.append((launch.HERE / name, "/lab/set/starsector-core/" + name))
    else:
        subprocess.run(["bash", launch.HERE / "display/build.sh", game, work / "starsector-core"], check=True)
    # Keep owner-selected images outside RC10's display-side mod discovery.
    mounts += [(mod, "/lab/mods/" + mod.name) for mod in assets]
    mounts += [(game / "mikohime/linux", "/lab/set/mikohime/linux"),
               (Path(__file__).parent, "/lab/ui"),
               (Path("/etc/X11"), "/etc/X11")]
    if graphics:
        mounts += [(graphics / path, "/graphicslib/" + path) for path in
                   ("jars/Graphics.jar", "data/shaders/distortion", "graphics/shaders/distortions/smallripple")]
    cmd = launch.sandbox(work, mounts, "core", launcher="/lab/ui/panel.sh")
    cmd[-2:-2] = ["--dir", "/tmp/.X11-unix", "--setenv", "LIBGL_ALWAYS_SOFTWARE", "1",
                  "--setenv", "__GLX_VENDOR_LIBRARY_NAME", "mesa",
                  "--setenv", "__EGL_VENDOR_LIBRARY_FILENAMES", "/usr/share/glvnd/egl_vendor.d/50_mesa.json",
                  "--ro-bind-try", "/etc/alternatives/awk", "/etc/alternatives/awk",
                  "xvfb-run", "-a", "-e", "/dev/stderr", "-s", "-screen 0 1280x1024x24 +extension GLX -nolisten tcp"]
    # Both processes reopen the same anonymous panel slot through their standard input.
    slot = os.fdopen(os.memfd_create("panel.bin"), "w+b")
    slot.truncate(128 + (4 << 20))
    if graphics:
        os.pwrite(slot.fileno(), (1).to_bytes(4, "little"), 60)
    return slot, cmd
