"""Private X11 desktop for the stock RC10 Vulkan client checks."""
from contextlib import contextmanager, suppress
import os
from pathlib import Path
import signal
import subprocess
import sys
import time

from PIL import ImageChops, ImageGrab

HERE = Path(__file__).resolve().parent
HEADLESS = HERE.parents[2] / "source/headless"
sys.path.insert(0, str(HEADLESS))
import play
import launch


def options(parser):
    parser.add_argument("game", type=Path)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--client", type=Path)
    parser.add_argument("--library", type=Path)
    opt = parser.parse_args()
    opt.game = opt.game.expanduser().resolve(strict=True)
    opt.out = opt.out.expanduser().resolve()
    if opt.out.is_relative_to(opt.game):
        parser.error("Use a new output directory outside the game")
    return opt


def lettering(image):
    return sum(ImageChops.darker(image.getchannel("G"), image.getchannel("B")).histogram()[166:])


class Window:
    def __init__(self, process, out, width, height, *, title="Prepatcher"):
        self.process = process
        self.out = out
        self.session = out / "session"
        self.host = self.session / "host.log"
        self.bounds = (0, 0, width, height)

        def visible():
            matches = subprocess.run(["xdotool", "search", "--onlyvisible", "--name", title],
                                     stdout=subprocess.PIPE, text=True).stdout.splitlines()
            return matches and matches[0]

        self.id = self.wait(title, visible, 180)
        self.x("windowfocus", self.id)
        self.x("windowmove", self.id, 0, 0)
        self.resize(width, height)

    def picture(self, box=None):
        return ImageGrab.grab(bbox=box or self.bounds, xdisplay=os.environ["DISPLAY"])

    def wait(self, name, read, timeout=30):
        end = time.monotonic() + timeout
        while self.process.poll() is None and time.monotonic() < end:
            if value := read():
                return value
            time.sleep(.08)
        self.picture().save(self.out / "failure.png")
        raise RuntimeError(f"Waiting for {name}, process status {self.process.poll()}. See {self.out}")

    @staticmethod
    def x(*args):
        subprocess.run(["xdotool", *map(str, args)], check=True)

    def resize(self, width, height):
        self.x("windowsize", "--sync", self.id, width, height)
        self.bounds = (0, 0, width, height)

    def click(self, x, y):
        self.x("mousemove", "--window", self.id, x, y, "sleep", ".12", "click", 1)

    def button(self, name, box, x, y, *, pixels=200, timeout=30):
        self.wait(name, lambda: lettering(self.picture(box)) > pixels, timeout)
        time.sleep(.35)
        self.click(x, y)

    def confirm_exit(self):
        time.sleep(.6)
        if self.process.poll() is not None:
            raise RuntimeError(f"Client closed before confirmation. See {self.out}")
        self.x("key", "Return")
        # Keep one X connection through the final frame. Reopening it for each
        # motion can race Xvfb's last-client reset when the game closes.
        self.x(*(arg for i in range(48) for arg in ("mousemove", 900 + i, 525, "sleep", ".01")))

    def quit(self):
        w, h = self.bounds[2:]
        x, y = w // 2, h // 2
        # RC10 anchors the title menu to a centred 1024x768 area.
        self.button("Quit", (x + 428, y + 104, x + 495, y + 128), x + 451, y + 116)
        self.confirm_exit()
        if self.process.wait(timeout=30):
            raise RuntimeError(f"Client exited with {self.process.returncode}. See {self.out}")


def new_game(window):
    window.button("New Game", (1002, 334, 1136, 364), 1073, 344, timeout=180)
    time.sleep(.8)
    for x, y in ((928, 216), (407, 396), (769, 318), (322, 313)):
        window.click(x, y)
    window.button("Continue", (187, 557, 298, 582), 214, 571)
    window.button("Career", (205, 648, 487, 672), 285, 660, pixels=500)
    window.button("Easy", (198, 589, 257, 610), 229, 599, pixels=190)
    window.button("Start tutorial", (308, 558, 390, 585), 252, 567)


@contextmanager
def client(opt, width, height, *, saves=None):
    opt.out.mkdir(parents=True, mode=0o700)
    cmd = [sys.executable, "-B", HEADLESS / "play.py", opt.game, "--profile", "core", "--game",
           "--seed", "42", "--out", opt.out / "session"]
    cmd += ["--record"] if saves is None else ["--saves-dir", saves]
    if opt.client:
        cmd += ["--client", opt.client]
    if opt.library:
        cmd += ["--library", opt.library]
    with desktop(cmd, opt.out) as process:
        yield Window(process, opt.out, width, height)


@contextmanager
def desktop(cmd, out, *, cwd=None):
    # XTest must never send input to the user's desktop.
    with (out / "window.log").open("wb") as log, play.process(
        ["Xvfb", "-displayfd", "1", "-noreset", "-nolisten", "tcp", "-screen", "0", "1920x1080x24"],
        stdout=subprocess.PIPE, stderr=log,
    ) as display:
        os.environ["DISPLAY"] = f":{int(display.stdout.readline())}"
        os.environ["SDL_AUDIODRIVER"] = "dummy"
        os.environ["LIBGL_ALWAYS_SOFTWARE"] = "1"
        env = None
        if cwd is not None:
            # Exercise the desktop launcher's own discovery, outside the build environment.
            env = dict(PATH=os.defpath, LANG="C.UTF-8", HOME=str(cwd), DISPLAY=os.environ["DISPLAY"],
                       SDL_AUDIODRIVER="dummy", LIBGL_ALWAYS_SOFTWARE="1")
        with play.process(cmd, cwd=cwd, env=env, stdout=log, stderr=subprocess.STDOUT) as process:
            try:
                yield process
            finally:
                if process.poll() is None:
                    process.send_signal(signal.SIGINT)
                    with suppress(subprocess.TimeoutExpired):
                        process.wait(timeout=15)
