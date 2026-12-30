#!/usr/bin/env python3
"""Check completed RC10 combat records and optionally compare two runs, with no game dependency."""
from collections import Counter, deque
import argparse
import csv
from itertools import repeat, zip_longest
import json
from io import StringIO
import math
from pathlib import Path
import re
import struct

MASK = (1 << 64) - 1
EVENTS = {"TRAIL": (1, 13), "JET": (2, 13), "IMPACT": (3, 13),
          "DEBRIS": (4, 7), "BURST": (5, 12), "SPLINTER": (6, 6), "DROP": (7, 0), "MAGIC": (8, None),
          "ARC": (9, 11), "EXHAUST": (10, None)}
LAYOUT = {"ASSET": (7, 3), "SURFACE": (11, 2), "SHIP": (16, 4), "MOUNT": (11, 4),
          "SHOT": (9, 4), "MISSILE": (9, 4), "BEAM": (8, 2)}
FIELDS = ("tick", "elapsedBits", "rng", "ship", "armor", "weapon", "projectile", "missile", "beam")


def require(ok, message):
    if not ok:
        raise ValueError(message)


def mix(x):
    x &= MASK
    x = ((x ^ (x >> 30)) * 0xBF58476D1CE4E5B9) & MASK
    x = ((x ^ (x >> 27)) * 0x94D049BB133111EB) & MASK
    return x ^ (x >> 31)


def event_seed(seed, tick, source, kind, serial):
    combat = mix(mix(seed) + 1)
    scoped = mix(mix(mix(combat + 0x454646454354) + tick) + source)
    return mix(scoped + (kind << 32) + serial)


def bits(f):
    return struct.unpack(">I", struct.pack(">f", f))[0]


def rows(path):
    with path.open(encoding="utf-8") as file:
        yield from csv.reader(file, delimiter="\t", quoting=csv.QUOTE_NONE)


def states(path, start=0):
    trace = rows(path)
    require(tuple(next(trace, ())) == FIELDS, "Unexpected state header")
    clock = 0 if start else -1
    for tick, row in enumerate(trace, start):
        require(len(row) == len(FIELDS) and int(row[0]) == tick, f"Malformed state on tick {tick}")
        nums = [int(x, 16) for x in row[1:]]
        require(all(0 <= n <= MASK for n in nums), f"Invalid state hash on tick {tick}")
        require(clock < nums[0] < 0x7F800000 and (tick > 0 or nums[0] == 0), f"Invalid time on tick {tick}")
        clock = nums[0]
        yield nums[0], nums[1]


def stream_trace(path, seed):
    """Rebuild the complete fingerprint before comparing individual named streams."""
    with path.open(encoding="utf-8", errors="replace") as log:
        yield from stream_records(log, seed)


def stream_records(log, seed):
    previous = {}
    for tick, line in enumerate(line for line in log if line.startswith("[Streams] ")):
        parts = line.split()
        bad = f"Invalid RNG trace on tick {tick}"
        require(parts[:2] == ["[Streams]", f"tick={tick}"], bad)
        current = {}
        fingerprint = mix(seed)
        for entry in parts[2:]:
            match = re.fullmatch(r"([A-Z][A-Z_0-9]*(?:\.(?:seed|shuffle))?)=([1-9]\d*)/([0-9a-f]{1,16})", entry)
            require(match, bad)
            key, raw_count, raw_digest = match.groups()
            count, digest = int(raw_count), int(raw_digest, 16)
            require(key not in current and count < 2**63, bad)
            if key in previous:
                old_count, old_digest = previous[key]
                require(count > old_count or (count == old_count and digest == old_digest), bad)
            current[key] = count, digest
            fingerprint ^= mix(digest + count)
        require(previous.keys() <= current.keys(), bad)
        previous = current
        yield fingerprint, current


def scene(path, seed, with_events=False):
    data = rows(path)
    require(next(data, None) == ["SCENE", "1", "1", "60"], "Unexpected scene header")
    assets, previous, active = set(), set(), set()
    emitters, next_emitter = set(), 1
    serial, kinds = Counter(), Counter()
    tick, clock, max_id = 0, -1.0, 0
    opened = False
    for index, row in enumerate(data, 2):
        bad = f"{path.name} line {index}, tick {tick}"
        require(row, bad)
        tag = row[0]
        if tag == "TICK":
            require(not opened and len(row) == 4 and int(row[1]) == tick, bad)
            elapsed, rng = float(row[2]), int(row[3], 16)
            require(clock < elapsed < math.inf and (tick != 0 or elapsed == 0) and 0 <= rng <= MASK, bad)
            opened, clock = True, elapsed
            serial.clear()
            shots, ships, bindings = set(), set(), set()
            continue
        require(opened, bad)
        if tag == "END":
            require(row == ["END", str(tick), str(sum(serial.values()))], bad)
            yield (bits(clock), rng, int(row[2])) if with_events else (bits(clock), rng)
            previous = shots
            if shots:
                max_id = max(max_id, max(shots))
            tick += 1
            opened = False
        elif tag == "EVENT":
            require(len(row) >= 6 and int(row[1]) == tick and row[5] in EVENTS, bad)
            source, order, code = map(int, row[2:5])
            kind, n = EVENTS[row[5]]
            require(0 <= source < 2**31 and order == serial[source, kind] and (n is None or len(row) == n + 6), bad)
            require(-(2**63) <= code < 2**63 and code & MASK == event_seed(seed, tick, source, kind, order),
                    "Effect seed " + bad)
            numbers = row[6:]
            if row[5] == "MAGIC":
                if row[6:7] == ["BEAM"]:
                    require(len(numbers) == 10, bad)
                    numbers = numbers[1:]
                else:
                    require(len(numbers) == 45 and numbers[0] in ("SINGLE", "OBJECT", "BATTLE", "SCREEN"), bad)
                    require(all(numbers[index] in ("0", "1") for index in (27, 28, 40)), bad)
                    numbers = numbers[4:]
            elif row[5] == "BURST":
                require(row[10] in ("SMALL", "MEDIUM", "LARGE") and int(row[11]) > 0, bad)
                require(row[17] == "null" or -(2**31) <= int(row[17]) < 2**31, bad)
                numbers = row[6:10] + row[11:17]
            elif row[5] == "ARC":
                require(source == 0 and all(-(2**31) <= int(x) < 2**31 for x in row[10:12]), bad)
            elif row[5] == "EXHAUST":
                require(source == 0 and len(numbers) >= 2, bad)
                action, emitter = numbers[0], int(numbers[1])
                if action == "START":
                    require(emitter == next_emitter and len(numbers) == 10, bad)
                    require(-(2**31) <= int(numbers[2]) < 2**31, bad)
                    require(numbers[8] in ("WIDEN", "NARROW", "CONSTANT") and numbers[9] in ("GLOW", "SMOKE"), bad)
                    emitters.add(emitter)
                    next_emitter += 1
                    numbers = numbers[2:8]
                else:
                    require(emitter in emitters and action in ("BREAK", "STOP", "POINT"), bad)
                    require(len(numbers) == (7 if action == "POINT" else 2), bad)
                    if action == "STOP":
                        emitters.remove(emitter)
                    numbers = numbers[2:]
            require(all(math.isfinite(float(x)) for x in numbers), bad)
            if row[5] == "SPLINTER":
                active.add(source)
            if row[5] == "DROP":
                require(source in active, "Orphan splinter drop " + bad)
                active.remove(source)
            serial[source, kind] += 1
            kinds[row[5]] += 1
        else:
            require(tag in LAYOUT, bad)
            length, start = LAYOUT[tag]
            require(len(row) == length and all(math.isfinite(float(x)) for x in row[start:]), bad)
            key = int(row[1])
            require(key > 0, bad)
            if tag == "SHIP":
                require(key not in ships, "Duplicate ship " + bad)
                require(key in assets, "Missing asset declaration " + bad)
                ships.add(key)
            elif tag == "ASSET":
                require(key not in assets, "Duplicate declaration " + bad)
                assets.add(key)
            elif tag == "SURFACE":
                require(key in assets and key not in ships and key not in bindings, "Invalid texture change " + bad)
                require(0 <= int(row[2]) < 2**31, bad)
                bindings.add(key)
            elif tag == "MOUNT":
                require(key in ships, "Orphan mount " + bad)
            else:
                require(key not in shots and (key in previous or key > max_id), "Reused transient ID " + bad)
                shots.add(key)
    require(not opened and tick > 0, "Truncated scene")
    print(f"{path.parent.name} snapshots={tick} assets={len(assets)} events={dict(kinds)}")


def sampled(records, path, log, options=None):
    """Reconcile a slow reader with every commit, including the signals in missed frames."""
    data = rows(path)
    require(next(data, None) == "first last lostTicks lostSignals signals previousElapsed elapsed rng".split(),
            "Frame sample header")
    frame = iter(records)
    previous, cursor = bits(0), 0
    last_sample = -1
    missed = lost = signals = samples = 0
    clocks, starts = {}, {}
    final_tick = options["steps"] if options and options.get("liveEffects") else -1
    for row in data:
        bad = f"Invalid frame sample after tick {cursor - 1}"
        require(len(row) == 8, bad)
        first, last, gap, skipped, delivered = map(int, row[:5])
        require(0 <= gap == first - cursor and first <= last < first + 8 and min(skipped, delivered) >= 0, bad)
        require(gap or not skipped, bad)
        before, now = map(float, row[5:7])
        require(math.isfinite(before) and math.isfinite(now) and 0 <= before <= now
                and (before == 0) == (first <= 1) and (now == 0) == (last == 0)
                and (before < now or last == 0) and re.fullmatch(r"[a-f0-9]{1,16}", row[7]), bad)
        if cursor:
            require(before > last_sample if gap else before == last_sample, bad)
        last_sample = now
        if 0 <= final_tick - first < 8:
            if gap:
                starts.clear()
            starts[first] = bits(before), signals + lost + skipped
        unseen = seen = 0
        while cursor <= last:
            record = next(frame, None)
            require(record is not None, bad)
            elapsed, rng, *events = record
            if 0 <= final_tick - cursor < 8 and cursor >= first:
                clocks[cursor] = elapsed
            if cursor == first and previous is not None:
                require(previous == bits(float(row[5])), f"Missing previous clock at tick {first}")
            if events:
                if cursor < first:
                    unseen += events[0]
                else:
                    seen += events[0]
            yield elapsed, rng
            previous, cursor = elapsed, cursor + 1
        if events:
            require((unseen, seen) == (skipped, delivered), f"Incorrect signal counts at tick {last}")
        require((elapsed is None or elapsed == bits(now)) and (rng is None or rng == int(row[7], 16)),
                f"Wrong frame at tick {last}")
        missed += gap
        lost += skipped
        signals += delivered
        samples += 1
    require(samples and next(frame, None) is None, "Frame sampler lost final commit")
    expected = f"[Sampler] samples={samples} received={cursor-missed} missed={missed} signals={signals} lost={lost}"
    require([line for line in log.splitlines() if line.startswith("[Sampler]")] == [expected],
            "Incorrect frame sampling summary")
    if options and options.get("liveView"):
        from view import check, committed
        with path.with_name("view.hlv").open("rb") as live:
            (tick, record, window), = committed(live, clocks)
            bound = bool(options.get("captureTextures"))
            if options.get("liveMagic"):
                require(bound and options.get("liveEffects") and record[:4] == b"HLV5", "Wrong MagicRender format")
            else:
                formats = (b"HLV3", b"HLV4") if options.get("liveEffects") else (b"HLV2" if bound else b"HLV1",)
                require(record[:4] in formats, "Wrong live format")
            require(tick == last and struct.unpack_from("<IQ", record, 12) == (bits(now), int(row[7], 16)),
                    "Live snapshot does not match final sample")
            if window:
                require(window[0] == bound and starts.get(window[1]) == (bits(window[2]), window[4])
                        and window[5] == signals + lost and (window[1] == first or 0 < window[3] == window[6]),
                        "Wrong live event window")
            if options["scene"]:
                live.seek(0)
                require(check(path.with_name("scene.tsv"), live, trails=options.get("liveTrails")) == 1,
                        "Unexpected live history")


def compare(first, second, what):
    n = 0
    for left, right in zip_longest(first, second):
        if left != right:
            if what == "RNG streams" and left is not None and right is not None:
                a, b = left[1], right[1]
                changed = sorted(k for k in a.keys() | b.keys() if a.get(k) != b.get(k))
                detail = ", ".join(f"{k} {a.get(k)} vs {b.get(k)}" for k in changed[:3])
                raise ValueError(f"{what} differ at tick {n} ({len(changed)} changed): {detail or 'fingerprint'}")
            raise ValueError(f"{what} differs at tick {n}: {left} vs {right}")
        n += 1
    return n


def plugin_order(log):
    sizes = re.findall(r"^\[PluginOrder\] size=(\d+)$", log, re.M)
    plugins = re.findall(r"^\[Plugin\] (\S+)$", log, re.M)
    require(sizes == [str(len(plugins))], "Incomplete plugin order")
    return plugins


def environment(folder, mode):
    run = json.loads((folder / "run.json").read_text())
    opt = run["options"]
    log = (folder / "simulation.log").read_text(errors="replace")
    steps = opt["steps"] * len(seeds(opt)) if mode == "combat" else 0
    if mode == "campaign":
        returns = re.findall(r"^\[Encounter\] returned steps=([1-9]\d*) ", log, re.M)
        if opt.get("encounter"):
            require(len(returns) == 1 and int(returns[0]) <= opt["encounterLimit"], "Missing battle return")
            steps = int(returns[0])
        else:
            require(not returns and not re.search(r"^\[Encounter\] ", log, re.M), "Unexpected battle in campaign")
    require(opt["mode"] == mode, f"{mode} record required")
    require(not re.search(r"^\[StarsectorPrepatcher\].*\[ERROR\]", log, re.M), "Prepatcher error")
    require("[Probe] PASS" in log and f"calls CombatEngine.advance={steps} visualOrTraverse=0" in log,
            f"Missing successful monitor result for {folder}")
    require("[Probe] FR loaded classes = 0" in log and "[Probe] no native LWJGL/GL mappings at exit" in log,
            "Missing native library check")
    selection = re.findall(r"^\[Probe\] FR plugin order queued=\d+ plugins=\d+$", log, re.M)
    require(len(selection) == int(opt.get("frPluginOrder", False)), "Wrong plugin registration mode")
    if opt.get("tracePluginOrder"):
        plugin_order(log)
    if opt.get("noStubs"):
        from runpy import run_path
        require(opt["cpuTextures"] and not opt["strictTick"] and not opt.get("traceCallers")
                and bool(opt.get("heldInput")) == ("held-input" in run["hashes"]), "Incompatible original LWJGL record")
        verify = run_path(str(Path(__file__).resolve().parents[1] / "stage.py"))["verify_original"]
        verify(log, (folder / "original.log").read_text())
    else:
        phases = re.findall(r"^\[Probe\] (\w+) GL=(\d+) Display=(\d+) Sys=(\d+) input=(\d+)$", log, re.M)
        require([p[0] for p in phases] == ["boot", "setup", "damage", "advance", "after"], "Missing counts")
        for p, gl, display, time, keys in phases:
            if opt["cpuTextures"] or p in ("damage", "advance"):
                require(gl == display == "0", f"Graphics during {p}")
            if opt["strictTick"] and p == "advance":
                require(time == keys == "0", "Legacy input during strict tick")
    mods = list(rows(folder / "loaded-mods.tsv"))
    loaded = [r[0] for r in mods]
    require(loaded == (folder / "order.txt").read_text().splitlines() and len(loaded) == run["mods"], "Mod order")
    if "classpath" in run["hashes"]:
        scripts = list(rows(folder / "loaded-jars.tsv"))
        declared = [r[1] + "/" + jar for r in reversed(mods) for jar in r[4].split("|") if jar]
        require(len(scripts) == len(declared) and all(len(r) == 2 and re.fullmatch(r"[a-f0-9]{64}", r[0])
                and r[1].endswith("/" + expected) for r, expected in zip(scripts, declared)), "Script classpath")
        require(re.search(r"campaign=5 campaignState=(0|2) viewportCallbacks=[1-9]\d* ", log), "Viewport monitor")
    return run, log


def seeds(opt):
    extra = opt.get("nextSeeds", "")
    return [opt["seed"]] + ([int(x) for x in extra.split(",")] if extra else [])


def parts(folder, opt, log):
    """Split only at completed engine lifetimes. One failed step invalidates its session."""
    plan = seeds(opt)
    markers = list(re.finditer(r"^\[Battle\] (begin|end) index=(\d+) seed=(-?\d+)$", log, re.M))
    if not markers and len(plan) == 1:
        yield folder, opt, log
        return
    require(len(markers) == len(plan) * 2, "Unfinished battle lifetimes")
    cursor = 0
    for i, seed in enumerate(plan, 1):
        a, b = markers[2*i-2:2*i]
        require(a.groups() == ("begin", str(i), str(seed)) and b.groups() == ("end", str(i), str(seed)),
                "Different battle plan")
        require("[Streams] " not in log[cursor:a.start()], "Stream outside a battle")
        section = log[a.end():b.start()]
        require(f"calls CombatEngine.advance={i * opt['steps']} visualOrTraverse=0" in section,
                "Unexpected number of combat advances")
        yield (folder if i == 1 else folder / f"battle-{i}"), dict(opt, seed=seed), section
        cursor = b.end()
    require("[Streams] " not in log[cursor:], "Stream after teardown")


def validate(folder):
    run, log = environment(folder, "combat")
    opt = run["options"]
    seen = {}
    for directory, current, section in parts(folder, opt, log):
        validate_battle(run, directory, current, section)
        seed = current["seed"]
        if seed in seen:
            first, first_log = seen[seed]
            print(f"Repeated seed {seed}: {first.name} / {directory.name}")
            compare_battle(first, directory, current, current, first_log, section)
        else:
            seen[seed] = directory, section
    return opt


def validate_battle(run, folder, opt, log):
    steps = opt["steps"]
    if opt["scenario"] == "splinter" and run["profile"] == "mini":
        require("[Probe] first HE damage at step=122\n" in log and "IMPACT end calls=1 " in log, "Vayra detonation")
    if opt["scenario"] == "mixed":
        require("[Live] PASS 18 damage inputs and callbacks, 9 matched thrust pairs, 117 events" in log, "Mixed effects")
    if opt["scenario"] == "damage":
        require("[Probe] firstHit input=150.0 callbacks=1/1" in log, "First hit")
    streams = []
    sampling = bool(opt.get("sampleFrames"))
    require(not opt.get("liveView") or sampling, "Live output needs an active frame consumer")
    require(not opt.get("liveEffects") or opt.get("liveView"), "Live effects need a live view")
    if opt.get("finalState"):
        require(not opt.get("traceState"), "Ambiguous state trace")
        final = list(states(folder / "state.tsv", steps))
        require(len(final) == 1, "Expected exactly one final combat state")
        if not (opt["scene"] or sampling or opt.get("traceStreams")):
            print(f"{folder.name} steps={steps} mods={run['mods']} seed={opt['seed']} OK final state only")
            return
    if opt["scene"]:
        streams.append(scene(folder / "scene.tsv", opt["seed"], with_events=sampling))
    if opt.get("traceState"):
        streams.append(states(folder / "state.tsv"))
    # A live observer can run without a lossless trace. Still verify the closed
    # index, step count, clock progression, RNG samples and final HLV snapshot.
    full_trace = bool(streams)
    if not full_trace and opt.get("traceStreams"):
        streams.append(((None, digest) for digest, _ in stream_records(StringIO(log), opt["seed"])))
    if not streams and sampling:
        streams.append(repeat((None, None), steps + 1))
    require(streams, "Enable --trace-state, --scene, --sample-frames or --trace-streams")
    if sampling:
        streams[0] = sampled(streams[0], folder / "frames.tsv", log, opt)
    if full_trace and opt.get("traceStreams"):
        def verify_streams(records):
            dumps = stream_records(StringIO(log), opt["seed"])
            for tick, (record, dump) in enumerate(zip_longest(records, dumps)):
                require(record is not None and dump is not None and record[1] == dump[0],
                        f"Stream fingerprint differs from record at tick {tick}")
                yield record
        streams[0] = verify_streams(streams[0])
    count = compare(*streams, "Camera and trace") if len(streams) == 2 else sum(1 for _ in streams[0])
    require(count == steps + 1, f"Expected {steps + 1} records, got {count}")
    if opt.get("finalState") and opt.get("traceStreams"):
        last, _ = deque(stream_records(StringIO(log), opt["seed"]), maxlen=1)[0]
        require(last == final[0][1], "Final RNG fingerprint does not match the trace")
    scope = "" if full_trace else " diagnostics only, no physics trace"
    print(f"{folder.name} steps={steps} mods={run['mods']} seed={opt['seed']} OK{scope}")


def same_materials(left, right):
    first, second = [json.loads((root / "run.json").read_text())["hashes"] for root in (left, right)]
    for key in (first.keys() | second.keys()) - {"source"}:
        require(first.get(key) == second.get(key), f"Different input digest: {key}")
    for file in ("loaded-mods.tsv", "loaded-jars.tsv"):
        if file == "loaded-jars.tsv" and "classpath" not in first:
            continue
        require((left / file).read_bytes() == (right / file).read_bytes(), f"Different {file}")
    if first.get("source") != second.get("source"):
        print("Different experimental code revisions, comparing observed outputs only")


def identical(left, right):
    a, b = validate(left), validate(right)
    for key in ("seed", "steps", "scenario", "a", "b", "distance", "mapSize"):
        require(a[key] == b[key], f"Different simulation inputs: {key}")
    same_materials(left, right)
    require(seeds(a) == seeds(b), "Different battle seeds")
    first = parts(left, a, (left / "simulation.log").read_text(errors="replace"))
    second = parts(right, b, (right / "simulation.log").read_text(errors="replace"))
    for (x, ax, logs), (y, by, other) in zip(first, second, strict=True):
        compare_battle(x, y, ax, by, logs, other)


def compare_battle(left, right, a, b, logs, other):
    if a.get("traceStreams") and b.get("traceStreams"):
        compare(stream_records(StringIO(logs), a["seed"]), stream_records(StringIO(other), b["seed"]), "RNG streams")
    common = False
    if (a.get("finalState") or b.get("finalState")) and all(
            opt.get("traceState") or opt.get("finalState") for opt in (a, b)):
        x, y = (deque(rows(path / "state.tsv"), maxlen=1)[0] for path in (left, right))
        changed = [key for key, l, r in zip(FIELDS, x, y, strict=True) if l != r]
        require(not changed, f"Final state differs: {', '.join(changed)}")
        print(f"Final state identical at tick {x[0]} (no comparison of intermediate states)")
        common = True
    for option, name in [("traceState", "state.tsv"), ("scene", "scene.tsv")]:
        if not (a.get(option) and b.get(option)):
            continue
        common = True
        tick = 0
        with (left / name).open("rb") as x, (right / name).open("rb") as y:
            for i, (l, r) in enumerate(zip_longest(x, y), 1):
                if l and l.startswith(b"TICK\t"):
                    tick = int(l.split(b"\t")[1])
                if name == "state.tsv":
                    tick = i - 2
                if l != r:
                    fields = ""
                    if name == "state.tsv" and l and r:
                        fields = ", ".join(f for f, u, v in zip(FIELDS, l.split(), r.split()) if u != v)
                    raise ValueError(f"{name} first difference tick {tick}, line {i} {fields}")
        print(f"{name} identical")
    require(common, "No common stream to compare")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("first", type=Path)
    cli.add_argument("second", type=Path, nargs="?")
    args = cli.parse_args()
    if args.second:
        identical(args.first, args.second)
    else:
        validate(args.first)
