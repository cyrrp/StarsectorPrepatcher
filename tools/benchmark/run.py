"""Windows RC10 / Miko campaign A/B runner. All writes stay in a fresh benchmark directory."""
import argparse
import ctypes
import csv
import hashlib
import json
import math
import random
import re
import shutil
import statistics
import subprocess
import tempfile
from datetime import datetime
from contextlib import contextmanager
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
JAR = "AoTDToolboxTheory.jar"
SPP = "StarsectorPrepatcher"


@contextmanager
def affinity(mask):
    """Windows children inherit their parent's CPU mask at creation, before JVM sizing."""
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    process = ctypes.c_void_p(-1)  # GetCurrentProcess pseudo-handle
    old, system = ctypes.c_size_t(), ctypes.c_size_t()
    if not kernel.GetProcessAffinityMask(process, ctypes.byref(old), ctypes.byref(system)):
        raise ctypes.WinError(ctypes.get_last_error())
    if mask is None:
        yield old.value
        return
    if mask <= 0 or mask & ~old.value:
        raise ValueError(f"Expected a non-empty subset of {old.value:#x}")
    if not kernel.SetProcessAffinityMask(process, ctypes.c_size_t(mask)):
        raise ctypes.WinError(ctypes.get_last_error())
    try:
        yield mask
    finally:
        if not kernel.SetProcessAffinityMask(process, old):
            raise ctypes.WinError(ctypes.get_last_error())


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def compile_agent(game, suite):
    core = game / "starsector-core"
    classes = suite / "classes"
    classes.mkdir()
    asm, = (ROOT / "lib").glob("asm-[0-9]*.jar")
    shutil.copyfile(asm, suite / "asm.jar")
    cp = ";".join(map(str, [asm, core / "starfarer.api.jar", game / "mikohime/lwjgl.jar",
                             game / "mikohime/lwjgl_util.jar"]))
    subprocess.run([game / "jre/bin/javac.exe", "-encoding", "UTF-8", "-cp", cp, "-d", classes,
                    *HERE.glob("*.java")], check=True)
    manifest = suite / "MANIFEST.MF"
    manifest.write_text("Premain-Class: bench.BenchAgent\nClass-Path: asm.jar\n", encoding="ascii")
    subprocess.run([game / "jre/bin/jar.exe", "cfm", suite / "bench.jar", manifest, "-C", classes, "."], check=True)


def crossover(out, rows):
    with (out / "crossover.csv").open() as stream:
        schedule = list(csv.DictReader(stream))
    blocks = [[] for _ in range(24)]
    order = "ABBABAAB" * 3
    if json.loads((out / "inputs.json").read_text()).get("invert"):
        order = order.translate(str.maketrans("AB", "BA"))
    elapsed = 0
    for i, (row, slot) in enumerate(zip(rows, schedule, strict=True)):
        index, offset = divmod(elapsed, 2_000_000_000)
        elapsed += int(row["frame_ns"])
        steady = index >= 6 and offset >= 250_000_000 and elapsed <= (index + 1) * 2_000_000_000
        if (int(slot["frame"]) != i or int(slot["block"]) != index
                or slot["steady"] != str(steady).lower()):
            raise RuntimeError("Misaligned crossover frames")
        if slot["steady"] == "true":
            block = int(slot["block"]) - 6
            if not 0 <= block < len(order) or order[block] != slot["arm"]:
                raise RuntimeError("Invalid crossover schedule")
            outside = int(row["frame_ns"]) - int(row["advance_ns"])
            blocks[block].append(dict(row, outside_advance_ns=outside))
    if not all(blocks):
        raise RuntimeError("Missing crossover observations")
    with (out / "paired.csv").open("w", newline="") as stream:
        w = csv.writer(stream)
        w.writerow(["pair", "metric", "A", "B", "B_minus_A"])
        for key in ("frame_ns", "advance_ns", "outside_advance_ns", "thread_cpu_ns", "thread_bytes",
                    *(k for k in rows[0] if k.endswith(("_ns", "_calls", "_bytes"))
                      and k not in ("frame_ns", "advance_ns", "thread_cpu_ns", "thread_bytes"))):
            pairs = []
            for i in range(0, len(blocks), 2):
                a, b = sorted(range(i, i + 2), key=order.__getitem__)
                av, bv = (statistics.mean(int(r[key]) for r in blocks[j]) for j in (a, b))
                pairs.append((av, bv, bv - av))
                w.writerow([i // 2 + 1, key, *pairs[-1]])
            w.writerow(["mean", key, *map(statistics.mean, zip(*pairs))])


def paired_report(suite, runs, filename="effects.csv"):
    """Keep A/A separate. Only combine matched forward and inverted flights."""
    if len(runs) < 3 or len(runs) % 2 == 0 or len(set(runs)) != len(runs):
        raise RuntimeError("Need one control and complete mirrored flights")
    reference = probe = None
    for i, label in enumerate(runs):
        meta = json.loads((suite / label / "inputs.json").read_text())
        if (meta.pop("placebo") != (i == 0) or meta.pop("invert") != (i > 0 and i % 2 == 0)
                or len(meta["probes"]) != int(i > 0)):
            raise RuntimeError("Expected A/A and complementary flight orientations")
        probes = meta.pop("probes")
        if i == 0:
            reference = meta
        if i == 1:
            probe = probes
        if reference != meta or (i and probes != probe):
            raise RuntimeError("Different inputs in paired flights")
    data = {}
    for label in runs:
        with (suite / label / "paired.csv").open() as stream:
            for row in csv.DictReader(stream):
                if row["pair"] != "mean":
                    data.setdefault(row["metric"], {}).setdefault(label, []).append(float(row["B_minus_A"]))
    if "frame_ns" not in data or any(list(g) != runs or any(len(d) != 12 for d in g.values())
                                     for g in data.values()):
        raise RuntimeError("Incomplete paired series")
    with (suite / filename).open("w", newline="") as stream:
        w = csv.writer(stream)
        w.writerow(["metric", "run", "pairs", "negative", "mean_B_minus_A", "median_B_minus_A",
                    "bootstrap_low95", "bootstrap_high95"])
        for metric, groups in data.items():
            for label, flights in [(k, [v]) for k, v in groups.items()] + [
                    ("treatment", [groups[k] for k in runs[1:]])]:
                values = [v for flight in flights for v in flight]
                # Within-flight variation is not an interval for independent launches.
                interval = ("", "")
                if len(flights) == 1:
                    rng = random.Random(12345)
                    draws = sorted(sum(rng.choices(values, k=len(values))) / len(values) for _ in range(4000))
                    interval = draws[99], draws[3899]
                w.writerow([metric, label, len(values), sum(v < 0 for v in values),
                            statistics.mean(values), statistics.median(values), *interval])


def observe_rows(out, rows):
    """Keep the original frames file stable for agents and offline replay."""
    meta = json.loads((out / "inputs.json").read_text())
    for kind in ("stages", "counts"):
        path = out / (kind + ".csv")
        if not path.exists() and not meta.get(kind):
            continue
        with path.open() as stream:
            reader = csv.DictReader(stream)
            keys = reader.fieldnames[1:]
            for i, (frame, sample) in enumerate(zip(rows, reader, strict=True)):
                if int(sample.pop("frame")) != i:
                    raise RuntimeError(f"Misaligned {kind}")
                if kind == "counts":
                    sample = {name + "_calls": value for name, value in sample.items()}
                frame.update(sample)
        if kind == "stages":
            with (out / "stage-means.csv").open("w", newline="") as stream:
                w = csv.writer(stream)
                w.writerow(["stage", "ms_per_frame", "calls_per_frame", "bytes_per_frame"])
                for key in keys:
                    if key.endswith("_ns"):
                        allocated = key[:-3] + "_bytes"
                        w.writerow([key[:-3], statistics.mean(int(f[key]) for f in rows) / 1e6,
                                    statistics.mean(int(f[key[:-3] + "_calls"]) for f in rows),
                                    statistics.mean(int(f[allocated]) for f in rows) if allocated in keys else ""])
        else:
            with (out / "count-means.csv").open("w", newline="") as stream:
                w = csv.writer(stream)
                w.writerow(["event", "total", "per_frame"])
                for key in keys:
                    total = sum(int(f[key + "_calls"]) for f in rows)
                    w.writerow([key, total, total / len(rows)])
    return meta


def gc_pauses(out):
    """G1 unified log records pause completion in JVM uptime milliseconds."""
    start, end = map(int, (out / "uptime.txt").read_text().split())
    log = (out / "gc.log").read_text(encoding="utf-8", errors="replace")
    if start >= end or "Using G1" not in log or "messages dropped" in log:
        raise ValueError(f"Invalid measurement window or G1 log in {out}")
    pauses = []
    for line in log.splitlines():
        if not re.search(r"GC\(\d+\) Pause ", line):
            continue
        match = re.fullmatch(r"\[(\d+)ms\] GC\(\d+\) Pause .* (\d+(?:\.\d+)?)ms", line)
        if not match:
            raise ValueError(f"Unexpected G1 pause in {out}: {line}")
        if start < int(match[1]) <= end:
            pauses.append(float(match[2]))
    return dict(gc_pauses=len(pauses), gc_pause_sum_ms=round(sum(pauses), 3),
                gc_pause_max_ms=max(pauses, default=0))


def route_segments(out, rows, north):
    """Compare only complete 3000-unit strips above each flight's starting Y."""
    origin = float(rows[-1]["y"]) - north
    strips = {}
    for frame in rows:
        strip = math.floor((float(frame["y"]) - origin) / 3000)
        if 0 <= strip < math.floor(north / 3000):
            strips.setdefault(strip, []).append(frame)
    with (out / "segments.csv").open("w", newline="") as stream:
        w = csv.writer(stream)
        w.writerow(["north_from", "north_to", "frames", "min_x", "max_x", "frame_ms", "advance_ms"])
        for i, group in sorted(strips.items()):
            x = [float(r["x"]) for r in group]
            w.writerow([i * 3000, (i + 1) * 3000, len(group), min(x), max(x),
                        statistics.mean(int(r["frame_ns"]) for r in group) / 1e6,
                        statistics.mean(int(r["advance_ns"]) for r in group) / 1e6])


def summarize(out):
    with (out / "frames.csv").open() as stream:
        rows = list(csv.DictReader(stream))
    meta = observe_rows(out, rows)
    if (out / "crossover.csv").exists():
        crossover(out, rows)
    frames = sorted(int(r["frame_ns"]) / 1e6 for r in rows)
    n = len(frames)
    allocated = sum(int(r["thread_bytes"]) for r in rows)
    activity = json.loads((out / "activity.json").read_text())
    if meta.get("gc_log"):
        activity.update(gc_pauses(out))
    if activity["north"] > 0:
        route_segments(out, rows, activity["north"])
    return dict(run=out.name, crossover=int((out / "crossover.csv").exists()),
                frames=n, fps=round(1000 / statistics.mean(frames), 2),
                mean_ms=round(statistics.mean(frames), 3),
                p50_ms=round(statistics.median(frames), 3),
                p95_ms=round(frames[math.ceil(n * .95) - 1], 3),
                p99_ms=round(frames[math.ceil(n * .99) - 1], 3),
                over33=sum(t > 1000 / 30 for t in frames),
                advance_ms=round(statistics.mean(int(r["advance_ns"]) for r in rows) / 1e6, 3),
                cpu_ms=round(statistics.mean(int(r["thread_cpu_ns"]) for r in rows) / 1e6, 3),
                bytes_per_frame=round(allocated / n),
                thread_mb_per_second=round(allocated / (1000 * sum(frames)), 3), **activity)


def compare(suite):
    with (suite / "summary.csv").open() as stream:
        rows = list(csv.DictReader(stream))
    groups = [[row for row in rows if row["run"].endswith("-" + key)] for key in "AB"]
    if not all(groups) or any(row["crossover"] == "1" for row in rows):
        return
    with (suite / "comparison.csv").open("w", newline="") as stream:
        writer = csv.writer(stream)
        writer.writerow(["metric", "A_mean", "A_min", "A_max", "B_mean", "B_min", "B_max", "B_minus_A"])
        for key in rows[0]:
            if key == "run":
                continue
            a, b = ([float(row[key]) for row in group] for group in groups)
            numbers = [statistics.mean(a), min(a), max(a), statistics.mean(b), min(b), max(b),
                       statistics.mean(b) - statistics.mean(a)]
            writer.writerow([key, *(round(x, 5) for x in numbers)])
    paths = [suite / r["run"] / "segments.csv" for r in rows]
    if not all(path.exists() for path in paths):
        return
    bands = {}
    for row, path in zip(rows, paths):
        with path.open() as stream:
            bands[row["run"]] = {int(r["north_from"]): r for r in csv.DictReader(stream)}
    with (suite / "segment-comparison.csv").open("w", newline="") as stream:
        writer = csv.writer(stream)
        writer.writerow(["north_from", "north_to", "x_gap", "metric", "A_mean", "B_mean", "B_minus_A"])
        for start in sorted(set.intersection(*(set(b) for b in bands.values()))):
            strips = [b[start] for b in bands.values()]
            gap = max(float(r["min_x"]) for r in strips) - min(float(r["max_x"]) for r in strips)
            for key in ("frame_ms", "advance_ms"):
                a, b = [statistics.mean(float(bands[r["run"]][start][key]) for r in g) for g in groups]
                writer.writerow([start, start + 3000, max(0, gap), key, a, b, b - a])


def run(args, suite, fixture, work, source, jar, settings, save, label, invert=False):
    out = suite / label
    out.mkdir()
    print(datetime.now(), out, flush=True)
    game = args.game
    profile = args.profile
    core = work / "starsector-core"
    shutil.copytree(fixture, work, dirs_exist_ok=True)
    spp = work / "mods" / SPP
    if label.endswith("-B") and (suite / "agent-B.jar").exists():
        shutil.copyfile(suite / "agent-B.jar", spp / "agent/StarsectorPrepatcherAgent.jar")
    target = work / source.relative_to(game)
    shutil.copyfile(jar, target)
    if settings:
        shutil.copyfile(settings, spp / "prepatcher.properties")
    logs = (core / "starsector.log", spp / "logs/prepatcher.log")
    for log in logs:
        log.write_bytes(b"")
    shutil.copyfile(spp / "prepatcher.properties", out / "prepatcher.properties")
    meta = dict(aotd=digest(target), agent=digest(spp / "agent/StarsectorPrepatcherAgent.jar"),
                settings=digest(spp / "prepatcher.properties"), save=digest(work / "saves" / save.name / "campaign.xml"),
                launcher=digest(work / "Miko_Simple.txt"), warm=args.warm, seconds=args.seconds, profile=profile,
                no_engaging=not args.allow_encounters, bench=digest(suite / "bench.jar"), invert=invert,
                paired=bool(getattr(args, "paired", 0)), placebo=label.endswith("-AA"),
                stationary=getattr(args, "stationary", False), census=getattr(args, "census", False),
                stages=getattr(args, "stages", False), counts=getattr(args, "counts", False),
                gc_log=args.gc_log, ceiling=args.ceiling, game_settings=digest(core / "data/config/settings.json"))
    # Keep Miko's classpath and existing agent order. The observer sees the final transformed game.
    launcher = (work / "Miko_Simple.txt").read_text(encoding="utf-8-sig")
    main = "com.fs.starfarer.StarfarerLauncher"
    if not launcher.rstrip().endswith(main) or "-Dcom.fs.starfarer.settings.paths.saves=..\\\\saves" not in launcher:
        raise ValueError("Unexpected Miko launcher")
    probes = args.probe_b if label.endswith("-B") or getattr(args, "fixed_arms", False) else {}
    if getattr(args, "fixed_arms", False):
        meta["fixed_arm"] = label[-1]
    meta["probes"] = {name: digest(path) for name, path in probes.items()}
    opts = ["-DlaunchDirect=true", "-DstartRes=" + args.resolution, "-DstartFS=false", "-DstartSound=true",
            *([f"-Xlog:gc=info:file=../../{label}/gc.log:uptimemillis:filecount=0", "-Dbench.gcLog=true"]
              if args.gc_log else []),
            *("-javaagent:../../" + path.name for path in probes.values()),
            "-javaagent:../../bench.jar",
            *(["-Dbench.fixedArm=" + meta["fixed_arm"]] if "fixed_arm" in meta else []),
            *("-Dbench." + key + "=" + str(meta[key]).lower()
              for key in ("paired", "placebo", "invert", "stationary", "census", "stages", "counts")),
            "-Dbench.warm=" + str(args.warm), "-Dbench.seconds=" + str(args.seconds),
            "-Dbench.noEngaging=" + str(meta["no_engaging"]).lower(),
            "-Dbench.profile=" + str(profile).lower()]
    argfile = out / "bench.txt"
    argfile.write_text(launcher.rstrip()[:-len(main)] + "\n".join(opts + [main]) + "\n", encoding="utf-8")
    cmd = [game / "jre/bin/java.exe", "-Dbench.out=" + str(out),
           "-Dbench.save=" + str(work / "saves" / save.name), "@" + str(argfile)]
    with (out / "console.log").open("wb") as log, affinity(args.affinity) as mask:
        meta["affinity"] = hex(mask)
        (out / "inputs.json").write_text(json.dumps(meta, indent=2))
        try:
            subprocess.run(cmd, cwd=core, stdout=log, stderr=subprocess.STDOUT,
                           timeout=args.seconds + args.warm + 160, check=True)
        finally:
            for path in logs:
                shutil.copyfile(path, out / path.name)
    if probes:
        expected = sorted("BENCH_APPLIED " + name for name in probes)
        with (out / "console.log").open(encoding="utf-8", errors="replace") as log:
            actual = sorted(line.strip() for line in log if line.startswith("BENCH_APPLIED "))
        if actual != expected:
            raise RuntimeError(f"Expected {expected}, observed {actual}")
    applied = (out / "prepatcher.log").read_text(encoding="utf-8", errors="replace")
    if "AoTD fork contract active:" not in applied or "SKIPPED_ERROR" in applied:
        raise RuntimeError(f"Check Prepatcher status in {out / 'prepatcher.log'}")
    if profile and not (out / "profile.jfr").is_file():
        raise RuntimeError("Missing profile")
    if profile:
        subprocess.run([game / "jre/bin/java.exe", "-cp", suite / "classes", "bench.Profile", out], check=True)
    if meta["paired"] and not (out / "crossover.csv").exists():
        raise RuntimeError("Missing paired data")
    if "fixed_arm" in meta and (out / "crossover.csv").exists():
        raise RuntimeError("Unexpected crossover in fixed flight")
    result = summarize(out)
    scene = (out / "scene.txt").read_text().split(" location=")[0]
    reference = suite / "scene.txt"
    if reference.exists() and reference.read_text() != scene:
        raise RuntimeError(f"Scene changed: {scene}")
    reference.write_text(scene)
    summary = suite / "summary.csv"
    new = not summary.exists()
    with summary.open("a", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=result)
        if new:
            writer.writeheader()
        writer.writerow(result)
    print(result, flush=True)


def raise_frame_cap(fixture, suite):
    """Only alter the temporary game's settings, never the source installation."""
    cfg = (fixture / "starsector-core/data/config/settings.json").resolve(strict=True)
    if not fixture.resolve().is_relative_to(suite.resolve()) or not cfg.is_relative_to(fixture.resolve()):
        raise ValueError("Frame cap requires a local benchmark copy")
    raw = cfg.read_bytes()
    if raw.count(b'"vsync":true,') != 1 or raw.count(b'"fps":60,') != 1:
        raise ValueError("Expected the reference 60 FPS settings with vsync")
    cfg.write_bytes(raw.replace(b'"vsync":true,', b'"vsync":false,').replace(b'"fps":60,', b'"fps":240,'))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--game", type=Path, required=True)
    parser.add_argument("--release", type=Path, required=True, help="Reference AoTD JAR")
    parser.add_argument("--candidate", type=Path, help="Defaults to the installed AoTD JAR")
    parser.add_argument("--settings-a", type=Path, help="Optional Prepatcher properties for A")
    parser.add_argument("--settings-b", type=Path, help="Optional Prepatcher properties for B")
    parser.add_argument("--probe-b", action="append", default=[], metavar="NAME=JAR",
                        help="Experimental javaagent for B, expects one BENCH_APPLIED NAME line")
    parser.add_argument("--save", required=True, help="Name of save folder inside saves")
    parser.add_argument("--seconds", type=int, default=60)
    parser.add_argument("--warm", type=int, default=0, help="Additional seconds flying north before sampling")
    parser.add_argument("--resolution", default="2560x1440")
    parser.add_argument("--affinity", type=lambda s: int(s, 0), help="Windows CPU mask inherited by the game JVM")
    parser.add_argument("--order", default="ABBA", help="A = release, B = candidate")
    parser.add_argument("--ceiling", action="store_true", help="Use 240 FPS without vsync in the temporary game only")
    parser.add_argument("--profile", action="store_true", help="Enable JFR for all runs")
    parser.add_argument("--gc-log", action="store_true", help="Measure G1 pauses during flight without requiring JFR")
    parser.add_argument("--agent", type=Path, help="Prepatcher agent to use in all temporary copies")
    parser.add_argument("--agent-b", type=Path, help="Override the Prepatcher JAR only in separate B launches")
    parser.add_argument("--stationary", action="store_true", help="Hold the fleet at the jump exit during 2x simulation")
    parser.add_argument("--stages", action="store_true", help="Time and allocated bytes for simulation, rendering and selected passes")
    parser.add_argument("--census", action="store_true", help="Diagnostic entity snapshots before and after timing")
    parser.add_argument("--counts", action="store_true", help="Count main-thread tag, memory and detection calls")
    parser.add_argument("--paired", type=int, metavar="N", help="One A/A then N mirrored pairs of crossover flights")
    parser.add_argument("--fixed-arms", action="store_true",
                        help="Load one crossover probe in both JVMs and hold the selected arm from departure")
    parser.add_argument("--allow-encounters", action="store_true",
                        help="Keep normal player fleet encounters in every run of this suite")
    args = parser.parse_args()
    if args.agent_b and (args.paired is not None or args.fixed_arms):
        parser.error("--agent-b requires independent launches without a crossover switch")
    if args.fixed_arms and (args.paired is not None or len(args.probe_b) != 1 or args.settings_a or args.candidate):
        parser.error("--fixed-arms needs one --probe-b, one --release and optional --settings-b")
    if args.paired is not None and (args.paired < 1 or not args.probe_b or args.seconds != 60
                                    or args.order != "ABBA" or args.settings_a or args.candidate):
        parser.error("--paired N needs N >= 1, --probe-b, 60s, one --release and optional --settings-b")
    if not args.order or set(args.order) - set("AB") or not 1 <= args.seconds <= 600 or args.warm < 0:
        parser.error("Invalid run order or duration")
    if not re.fullmatch(r"[1-9]\d*x[1-9]\d*", args.resolution):
        parser.error("Expected WIDTHxHEIGHT")
    args.game = args.game.resolve(strict=True)
    save = (args.game / "saves" / args.save).resolve(strict=True)
    if save.parent != args.game / "saves" or not save.name.startswith("save_"):
        parser.error("Expected a save folder")
    source, = (args.game / "mods").glob("*/jars/" + JAR)
    variants = {"A": args.release.resolve(strict=True), "B": (args.candidate or source).resolve(strict=True)}
    suite = ROOT / ".build/benchmark" / datetime.now().strftime("%Y%m%d-%H%M%S-%f")
    suite.mkdir(parents=True)
    probes = {}
    for spec in args.probe_b:
        name, sep, path = spec.partition("=")
        if not sep or not re.fullmatch(r"[a-z][a-z0-9_-]*", name) or name in probes:
            parser.error("Expected a unique lowercase probe name and JAR path")
        probes[name] = suite / f"probe-{name}.jar"
        shutil.copyfile(path, probes[name])
    args.probe_b = probes
    compile_agent(args.game, suite)
    # Freeze all shared inputs once, including saves/common. Each JVM gets its own writable copy.
    with tempfile.TemporaryDirectory(dir=suite) as temp:
        fixture = Path(temp)
        for folder in ("starsector-core", "mikohime", "mods", "saves/common", "saves/" + save.name):
            shutil.copytree(args.game / folder, fixture / folder,
                            ignore=shutil.ignore_patterns(".git", ".build", ".toolcache"))
        shutil.copyfile(args.game / "Miko_Simple.txt", fixture / "Miko_Simple.txt")
        if args.ceiling:
            raise_frame_cap(fixture, suite)
        if args.agent:
            shutil.copyfile(args.agent, fixture / "mods" / SPP / "agent/StarsectorPrepatcherAgent.jar")
        if args.agent_b:
            shutil.copyfile(args.agent_b, suite / "agent-B.jar")
        for variant, settings in (("A", args.settings_a), ("B", args.settings_b)):
            shutil.copyfile(variants[variant], suite / (variant + ".jar"))
            if settings:
                shutil.copyfile(settings, suite / (variant + ".properties"))
        plan = [(arm, None, False) for arm in args.order]
        if args.paired:
            plan = [("AA", None, False)]
            for _ in range(args.paired):
                plan.extend(("B", key, False) for key in probes)
                plan.extend(("B", key, True) for key in reversed(probes))
        groups = {key: ["01-AA"] for key in probes}
        for index, (arm, key, invert) in enumerate(plan, 1):
            label = f"{index:02}-{arm}"
            if key:
                args.probe_b = {key: probes[key]}
            shared = args.paired or args.fixed_arms
            variant = "A" if shared else arm
            settings = suite / ("B.properties" if shared else variant + ".properties")
            with tempfile.TemporaryDirectory(dir=suite) as work:
                run(args, suite, fixture, Path(work), source, suite / (variant + ".jar"),
                    settings if settings.exists() else None, save, label, invert)
            if key:
                groups[key].append(label)
            if invert:
                paired_report(suite, groups[key], f"effects-{key}.csv")
    if not args.paired:
        compare(suite)


if __name__ == "__main__":
    main()
