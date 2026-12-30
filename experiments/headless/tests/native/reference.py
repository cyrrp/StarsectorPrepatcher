"""Run RC10's real CombatState.traverse in an isolated software GL context.

Use the same profile in run.py. Mini needs --no-stubs and match.py --original.
Only this test launcher mounts graphics libraries and starts Xvfb.
"""
from pathlib import Path
import argparse
import json
import shutil
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent.parent))
from stage import check_deployment, deployment_args, digest, prepare, sandbox, stage_deployment


def launcher(script, fr):
    text = script.read_text()
    patches = {
        'lib=../nonexistent\nunset DISPLAY XAUTHORITY WAYLAND_DISPLAY':
            'lib=../mikohime/linux\n[[ -n "$DISPLAY" && -n "$XAUTHORITY" ]]\nexport LP_NUM_THREADS=2',
        'agent=StubBackend': 'agent=NativeAgent',
        '-DnativeGL=false': '-DnativeGL=true',
        'host=Boot': 'host=NativeTest',
    }
    if fr:
        patches['agents=(-javaagent:backend.jar)'] = 'agents=(-javaagent:backend.jar -javaagent:fr-linux.jar)'
    for old, new in patches.items():
        if text.count(old) != 1:
            raise RuntimeError(f"Unknown test launcher at {old!r}")
        text = text.replace(old, new)
    script.write_text(text)


def run(opt):
    game, out = opt.game, opt.out
    out.mkdir(parents=True)
    with tempfile.TemporaryDirectory(prefix="stage-", dir=out) as folder:
        root = Path(folder)
        work, mounts, hashes, mods = prepare(game, root, opt.profile, extra=opt.with_mod)
        stage_deployment(opt, work, hashes)
        for file in HERE.glob("*.java"):
            shutil.copyfile(file, root / "src" / file.name)
        launcher(root / "jvm.sh", opt.fr)
        (work / "mikohime/linux").mkdir(exist_ok=True)
        hashes["so"] = {}
        for file in sorted((game / "mikohime/linux").glob("*.so")):
            if file.is_symlink() or not file.is_file():
                raise RuntimeError(f"Unexpected native library {file}")
            mounts.append((file, "/lab/set/mikohime/linux/" + file.name))
            hashes["so"][file.name] = digest(file)
        if opt.fr:
            core = work / "starsector-core"
            shutil.copyfile(game / "starsector-core/fr-linux.jar", core / "fr-linux.jar")
            hashes["fr-linux.jar"] = digest(core / "fr-linux.jar")
            cp = core / "cp"
            cp.write_text("fr-linux.jar:" + cp.read_text())
        cmd = sandbox(work, mounts, opt.profile)
        if cmd[-2:] != ["/bin/bash", "/lab/jvm.sh"]:
            raise RuntimeError("Unknown stage command")
        cmd[-2:-2] = [
            "--dir", "/tmp/.X11-unix", "--setenv", "LIBGL_ALWAYS_SOFTWARE", "1",
            "--setenv", "__EGL_VENDOR_LIBRARY_FILENAMES", "/usr/share/glvnd/egl_vendor.d/50_mesa.json",
            "--setenv", "__GLX_VENDOR_LIBRARY_NAME", "mesa", "--ro-bind", "/etc/X11", "/etc/X11",
            "--ro-bind-try", "/etc/alternatives/awk", "/etc/alternatives/awk",
            "xvfb-run", "-a", "-e", "/dev/stderr", "-s", "-screen 0 1280x1024x24 +extension GLX -nolisten tcp",
        ]
        props = dict(mode="combat", scenario=opt.scenario, steps=opt.steps, seed=opt.seed, distance=opt.distance,
                     mapSize=opt.map_size, deploymentSize=2 + len(opt.add_ship), a=opt.a, b=opt.b,
                     traceStreams=not opt.final_state, traceState=not opt.final_state,
                     finalState=opt.final_state, frTest=opt.fr, split=opt.split, center=opt.center,
                     traceRngSites=opt.trace_rng_sites, tracePluginOrder=opt.trace_rng_sites,
                     separateRender=opt.jitter, noHudChecks=True, deferArcs=False)
        if opt.trace_rng:
            props["traceRng"] = opt.trace_rng
        files = [p for tree in ("src", "headless") for p in (root / tree).rglob("*") if p.is_file()]
        hashes["source"] = {str(f.relative_to(root)): digest(f) for f in sorted(files)}
        hashes["source"]["jvm.sh"] = digest(root / "jvm.sh")
        hashes["source"]["tests/native/reference.py"] = digest(Path(__file__))
        record = dict(profile=opt.profile, mods=len(mods), options=props, hashes=hashes)
        (out / "run.json").write_text(json.dumps(record, indent=2) + "\n")
        flags = [f"-D{k}={str(v).lower() if isinstance(v, bool) else v}" for k, v in props.items()]
        with (out / "build.log").open("w") as log:
            result = subprocess.run([*cmd, "simulation", *flags], stdout=log, stderr=subprocess.STDOUT)
        for name in ("simulation.log", "state.tsv", "reference.rgb", "last.rgb", "tmp/loaded-jars.tsv",
                     "tmp/loaded-mods.tsv", "order.txt"):
            file = work / name
            if file.is_file() and not file.is_symlink() and file.resolve().is_relative_to(work):
                file.rename(out / file.name)
        if result.returncode or "[Reference] PASS" not in (out / "simulation.log").read_text(errors="replace"):
            raise RuntimeError(f"Reference failed {result.returncode} in {out}")
        print(f"Recorded {opt.steps} steps with Mesa in {out}")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("game", type=Path)
    cli.add_argument("--out", type=Path, required=True, help="New directory outside the installation")
    cli.add_argument("--profile", choices=("core", "mini"), default="core")
    cli.add_argument("--with-mod", action="append", default=[], metavar="ID", help="extra enabled mod in mini")
    cli.add_argument("--scenario", choices=("combat", "splinter"), default="combat")
    cli.add_argument("--steps", type=int, default=360)
    cli.add_argument("--seed", type=int, default=42)
    cli.add_argument("--distance", type=int, default=600)
    cli.add_argument("--a", default="lasher_Standard")
    cli.add_argument("--b", default="hammerhead_Balanced")
    deployment_args(cli)
    cli.add_argument("--fr", action=argparse.BooleanOptionalAction, default=True)
    cli.add_argument("--trace-rng", type=int, default=0, metavar="N", help="same RNG diagnostics as run.py")
    cli.add_argument("--trace-rng-sites", action="store_true")
    cli.add_argument("--final-state", action="store_true", help="No state or RNG observations between steps")
    cli.add_argument("--split", action="store_true", help="Isolate starfield RNG after deployment")
    cli.add_argument("--jitter", action="store_true", help="Isolate JitterRenderer draws during rendering")
    cli.add_argument("--center", action="store_true", help="Fix combat viewport before advancement")
    args = cli.parse_args()
    args.game = args.game.expanduser().resolve(strict=True)
    args.out = args.out.expanduser().resolve()
    if not 2 <= args.steps <= 2000 or args.distance <= 0 or args.out.is_relative_to(args.game):
        cli.error("Use a new directory outside the game, positive distance and 2..2000 steps")
    if not 0 <= args.trace_rng <= args.steps or args.trace_rng and args.final_state:
        cli.error("--trace-rng requires a per-step trace and a value in [0, steps]")
    if args.profile == "mini" and not args.fr:
        cli.error("--profile mini requires Faster Rendering")
    if args.with_mod and args.profile != "mini":
        cli.error("--with-mod requires --profile mini")
    if args.scenario == "splinter":
        if args.profile != "mini" or args.steps < 180 or args.final_state or not args.trace_rng_sites:
            cli.error("splinter requires --profile mini, 180+ traced steps and --trace-rng-sites")
        args.distance = 2400
    check_deployment(cli, args)
    run(args)
