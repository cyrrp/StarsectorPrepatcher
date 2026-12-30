"""Compare the headless and native RC10 projections at each recorded boundary."""
import argparse
import json
from pathlib import Path
import re
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from replay import FIELDS, plugin_order, rows, states, stream_records, require, validate


def summary(log, seed):
    pattern = r"^\[Probe\] RNG v(\d+) seed=(-?\d+) fingerprint=([a-f0-9]{16}) classes=(\d+) draws"
    (entry,) = re.findall(pattern, log, re.M)
    version, actual, digest, count = entry
    require(int(actual) == seed, "Wrong seed in final RNG report")
    return version, int(digest, 16), int(count)


def records(path, options, log, digest):
    steps = options["steps"]
    frame = rows(path / "state.tsv")
    require(tuple(next(frame)) == FIELDS, "Invalid state header")
    if options["finalState"]:
        require(not re.search(r"^\[(Streams|RngPhase|Visual)\]", log, re.M), "Unexpected intermediate RNG trace")
        (_, rng), = states(path / "state.tsv", steps)
        require(rng == digest, "Final RNG fingerprint does not match report")
        yield next(frame), {}
        return
    trace = stream_records(log.splitlines(), options["seed"])
    count = 0
    for (_, rng), (fingerprint, streams), row in zip(states(path / "state.tsv"), trace, frame, strict=True):
        require(rng == fingerprint, f"{path} inconsistent RNG at tick {count}")
        count += 1
        yield row, streams
    require(count == steps + 1, "Missing ticks")
    require(rng == digest, "Last recorded RNG fingerprint does not match report")


def sites(log, count):
    calls = {}
    for line in log.splitlines():
        if line.startswith("[Adapter] "):
            _, owner = line.split()
            require(owner not in calls, "Duplicate RNG adapter for " + owner)
            calls[owner] = []
        elif line.startswith("[Site] "):
            _, owner, site = line.split(" ", 2)
            require(owner in calls, "Missing RNG adapter for " + owner)
            calls[owner].append(site)
    require(len(calls) == count, "Incomplete adapter inventory")
    glow = "com/fs/starfarer/combat/entities/G$Oo"
    require(calls.get(glow) == ["<init>(Lcom/fs/starfarer/combat/entities/G;)V 1 engineGlowPhase()D ALOAD_0"],
            "Expected one engine glow draw")
    return calls


def check_sources(left, right):
    for key in ("starfarer_obf.jar", "starfarer.api.jar", "StarsectorPrepatcherAgent.jar", "prepatcher.properties",
                "order.txt", "classpath", "jdk"):
        require(left[key] == right[key], key)
    require(left.get("deployment") == right.get("deployment"), "Different initial fleets or placements")
    # The reference adds its harness and a separate JVM launcher. The actual
    # producers of the two state traces and all common adapters must be identical.
    common = {k for k in left["source"] if k.startswith(("headless/", "src/"))}
    # Require the RNG implementation in both the current layout and historical recordings.
    rng = "headless/com/starsector/prepatcher/headless/SimulationRandomStream.java"
    if rng not in common:
        rng = "src/SimulationRandomStream.java"
    for path in ("src/StateTrace.java", "src/CombatSetup.java", "src/SimulationRandom.java",
                 "src/SimulationRandomCalls.java", rng, "src/Boot.java"):
        require(path in common, "Missing source " + path)
    for path in common:
        require(left["source"][path] == right["source"].get(path), "Different source " + path)


def verify_native(path, log, options):
    n = options["steps"]
    require(not re.search(r"^\[StarsectorPrepatcher\].*\[ERROR\]", log, re.M), "Native Prepatcher error")
    for error in re.findall(r"^ERROR .*", log, re.M):
        print("Native loader:", error)
    (_, route, fr), = re.findall(r"^\[Reference\] PP=(\S+) (\S+) FR=(\S+)$", log, re.M)
    require((fr != "null") == options["frTest"] and route == ("FR_AGENT_CHAIN" if options["frTest"] else
            "JAVA27_STANDARD"), "Wrong native agent chain")
    require("[Reference] GL=llvmpipe" in log and log.count("[Reference] PASS") == 1, "Missing software GL capture")
    require(f"[Reference] steps={n} map={n} draws={n+1} swaps={n+1} image=true glError=0 " in log, "Invalid frames")
    split = str(options["split"]).lower()
    center = str(options["center"]).lower()
    require(f"[Reference] split={split} center={center}\n" in log, "Wrong starfield or viewport control")
    (stars,) = re.findall(r"^\[Reference\] stars=(\d+)$", log, re.M)
    (jitter, draws, seeds), = re.findall(r"^\[Reference\] jitter=(true|false) doubles=(\d+) seeds=(\d+)$", log, re.M)
    require((int(stars) > 0) == options["split"], "Starfield coverage")
    require((jitter == "true") == options["separateRender"] == (int(seeds) > 0), "Jitter coverage")
    require(options["separateRender"] or int(draws) == 0, "Unexpected jitter draws")
    captures = [(int(v), int(t)) for v, t in re.findall(r"^\[Reference\] RGB varied=(\d+) drawnBeforeStep=(\d+)$",
                                                        log, re.M) if int(v) > 1024]
    require(captures and captures[-1][1] == n, "Missing last draw")
    for name, (varied, _) in zip(("reference.rgb", "last.rgb"), (captures[0], captures[-1])):
        rgb = (path / name).read_bytes()
        require(len(rgb) == 1024 * 768 * 3, "Missing RGB readback " + name)
        require(sum(rgb[i:i+3] != rgb[:3] for i in range(0, len(rgb), 3)) == varied, "Invalid RGB readback " + name)


def check_profile(a, data, ref, original, extra=()):
    if data["profile"] != "mini":
        require(not extra, "--with-mod requires --profile mini")
        require(data["profile"] == ref["profile"] == "core" and data["mods"] == ref["mods"] == 1, "Expected core")
        return
    from runpy import run_path
    mini = run_path(str(Path(__file__).resolve().parents[2] / "stage.py"))["MINI"].union(extra)
    require(ref["profile"] == "mini" and data["mods"] == ref["mods"] == len(mini), "Expected mini")
    require(original and ref["options"]["frTest"], "Mini requires original LWJGL and FR")
    require(re.fullmatch(r"[a-f0-9]{64}", ref["hashes"].get("fr-linux.jar", "")), "Missing FR jar digest")
    mods = {row[0]: row[1] for row in rows(a / "loaded-mods.tsv")}
    require(set(mods) == mini, "Different mini mod set")
    configured = data["hashes"]["configured"]
    require(configured == ref["hashes"]["configured"], "Different staged mod settings")
    for name in ("GRAPHICS_OPTIONS.ini", "data/config/LunaSettings.csv"):
        key = mods["shaderLib"] + "/" + name
        require(re.fullmatch(r"[a-f0-9]{64}", configured.get(key, "")), "Missing GraphicsLib configuration " + key)


def impact(log, phase, steps):
    (plugin,) = re.findall(r"^IMPACT plugin=data\.scripts\.plugins\.VayraSplinterPlugin "
                           r"originalResourceSHA256=([0-9a-f]{64})$", log, re.M)
    (start,) = re.findall(r"^IMPACT start armor=([0-9.]+ hp=[0-9.]+)$", log, re.M)
    (event,) = re.findall(r"^IMPACT step=(\d+) phase=(\S+) time=(\d+\.\d+) type=HIGH_EXPLOSIVE "
                          r"armorDamage=(\d+\.\d+) hullDamage=(\d+\.\d+) shield=(\d+\.\d+)$", log, re.M)
    step = int(event[0])
    require(1 <= step <= steps and event[1] == phase and log.count("IMPACT step=") == 1, "Invalid HE callback")
    require(re.findall(r"^\[Probe\] first HE damage at step=(\d+)$", log, re.M) == [str(step)], "First HE step")
    require(float(event[2]) > 0 and float(event[3]) > 0, "Missing elapsed time or HE armor damage")
    (end,) = re.findall(r"^IMPACT end calls=1 (armor=\d+\.\d+ hp=\d+\.\d+ lostArmor=-?\d+\.\d+ lostHP=-?\d+\.\d+)$",
                        log, re.M)
    if phase == "draw.new":
        (draw,) = re.findall(r"^IMPACT draw=(\d+) afterStep=(\d+) dt=(\d+\.\d+) armorBefore=(\d+\.\d+) "
                             r"hpBefore=(\d+\.\d+) armorAfter=(\d+\.\d+) hpAfter=(\d+\.\d+)$", log, re.M)
        (after,) = re.findall(r"^IMPACT afterAdvance=(\d+) armor=(\d+\.\d+) hp=(\d+\.\d+)$", log, re.M)
        require(int(draw[0]) == step + 1 and int(draw[1]) == step - 1 and int(after[0]) == step,
                "Invalid render/advance sequence")
        require(float(draw[2]) > 0 and float(draw[3]) > float(draw[5]), "No armor change during world draw")
        require(float(after[1]) < float(draw[3]), "No recorded armor loss after the next advance")
        print("World draw", draw, "after advance", after)
    print("Vayra HE", phase, "first state", step, "time", event[2], "damage (armor/hull/shields)", event[3:], end)
    return (plugin, start), step, event[2:], end


def compare(a, b, original=False, extra=()):
    options = validate(a)
    data, ref = [json.loads((p / "run.json").read_text()) for p in (a, b)]
    other = ref["options"]
    check_profile(a, data, ref, original, extra)
    for key in ("mode", "scenario", "a", "b", "steps", "seed", "distance", "mapSize", "traceState",
                "traceStreams", "traceRngSites", "noHudChecks", "deferArcs", "finalState"):
        require(options[key] == other[key], "Different option " + key)
    require(options.get("traceRng", 0) == other.get("traceRng", 0), "Different RNG diagnostics")
    require(options.get("tracePluginOrder", False) == other.get("tracePluginOrder", False),
            "Different plugin diagnostics")
    require(not options.get("nextSeeds"), "Expected one simulation")
    if original:
        # validate() also checked the byte audit, the VM library log and lack of stub counters.
        require(options.get("noStubs") and not options["strictTick"], "Expected original LWJGL audit")
    else:
        require(options["strictTick"] and not options.get("noStubs"), "Expected strict tick diagnostics")
    check_sources(data["hashes"], ref["hashes"])
    for name in ("loaded-mods.tsv", "loaded-jars.tsv", "order.txt"):
        require((a / name).read_bytes() == (b / name).read_bytes(), name)
    logs = [(p / "simulation.log").read_text(errors="replace") for p in (a, b)]
    verify_native(b, logs[1], other)
    print("Controls", {k: other[k] for k in ("split", "center", "frTest", "separateRender", "finalState")})
    reports = [summary(log, options["seed"]) for log in logs]
    require(reports[0][0] == reports[1][0], "Different RNG versions")
    reordered = False
    if options.get("tracePluginOrder"):
        first, second = map(plugin_order, logs)
        reordered = first != second
        prefix = next((i for i, pair in enumerate(zip(first, second)) if pair[0] != pair[1]),
                      min(len(first), len(second)))
        print("Plugin order", len(first), len(second), "common prefix", prefix)
        if reordered:
            print("First different registration", first[prefix:prefix+1], second[prefix:prefix+1])
    changed = []
    impacts = []
    if options["scenario"] == "splinter":
        require(data["profile"] == "mini" and options["distance"] == 2400 and options["steps"] >= 180
                and options["traceRngSites"] and not options["finalState"], "Expected traced mini splinter")
        impacts = [impact(log, phase, options["steps"]) for log, phase in zip(logs, ("sim", "draw.new"))]
        require(impacts[0][0] == impacts[1][0], "Different Vayra class resource or initial armor/HP")
        for line in logs[1].splitlines():
            if line.startswith("[RngPhase] ") and " phase=draw.new " in line:
                print(line)
    if options["traceRngSites"]:
        left, right = [sites(log, report[2]) for log, report in zip(logs, reports)]
        shared = left.keys() & right.keys()
        if impacts:
            owner = "data/scripts/plugins/VayraSplinterPlugin"
            require(owner in shared and left[owner] and right[owner], "Missing Vayra RNG sites")
        changed = sorted(k for k in shared if left[k] != right[k])
        print("Common RNG adapters", len(shared), "shared invocations", sum(len(left[k]) for k in shared))
        print("Headless only", sorted(left.keys() - shared), "native only", sorted(right.keys() - shared))
        if data["profile"] == "core":
            require(not changed, f"Changed RNG sites {changed}")
        # A relocated call is still a mismatch. Show each changed sequence and
        # complete the state comparison before rejecting a mini record.
        for owner in changed:
            print("Changed RNG sites in", owner)
            print("  simulation", left[owner])
            print("  native", right[owner])
    final = other["finalState"]
    require(other["traceStreams"] == other["traceState"] == (not final), "Ambiguous record format")
    fields, streams = {}, {}
    if impacts:
        if impacts[0][1:] != impacts[1][1:]:
            fields["HE"] = (impacts[0][1:], impacts[1][1:])
        checkpoints = {0, 1, options["steps"]} | {t for _, tick, *_ in impacts for t in (tick - 1, tick)}
    batches = [records(p, options, log, report[1]) for p, log, report in zip((a, b), logs, reports)]
    for tick, ((r1, s1), (r2, s2)) in enumerate(zip(*batches, strict=True), options["steps"] if final else 0):
        if impacts and tick in checkpoints:
            for label, row, calls in (("simulation", r1, s1), ("native", r2, s2)):
                counts = {key: calls.get(key, (0,))[0] for key in
                          ("TIMER", "SPLINTER_ARC", "SPLINTER_MUZZLE", "MOD", "ARC_GEOMETRY", "PICKER", "RENDER")}
                print(label, tick, "armor", row[FIELDS.index("armor")], "RNG calls", counts)
        for f, x, y in zip(FIELDS, r1, r2, strict=True):
            if x != y:
                fields.setdefault(f, (tick, x, y))
        for k in sorted(s1.keys() | s2.keys()):
            if s1.get(k) != s2.get(k):
                streams.setdefault(k, (tick, s1.get(k), s2.get(k)))
    if not final:
        print("Draw calls changing named streams", len(re.findall(r"^\[Visual\]", logs[1], re.M)))
    if fields or streams:
        print("First differences by field", fields)
        print("First differences by stream", streams)
    if changed:
        print("Compared", 1 if final else options["steps"] + 1, "state projections", flush=True)
        raise ValueError(f"Changed RNG sites {changed}")
    require(not reordered, "Different plugin registration order")
    if fields or streams:
        return 1
    print("Final state identical" if final else f"{options['steps'] + 1} state and RNG projections identical")
    return 0


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("simulation", type=Path)
    cli.add_argument("reference", type=Path)
    cli.add_argument("--original", action="store_true", help="require the original LWJGL audit on the simulation")
    cli.add_argument("--with-mod", action="append", default=[], metavar="ID", help="extra mod required in both runs")
    args = cli.parse_args()
    sys.exit(compare(args.simulation, args.reference, args.original, args.with_mod))
