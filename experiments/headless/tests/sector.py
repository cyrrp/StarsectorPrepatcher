#!/usr/bin/env python3
"""Verify the campaign boundary and compare observed generation and scheduling. No game required."""
import argparse
from collections import Counter
import filecmp
from itertools import groupby, zip_longest
import math
from pathlib import Path
import re
import struct

from replay import bits, compare_battle, environment, require, rows, same_materials, validate_battle

STAGES = ("prepare", "generate", "onNewGame", "procgen", "onNewGameAfterProcGen",
          "onNewGameAfterEconomyLoad", "onNewGameAfterTimePass", "onGameLoad")
FIELDS = ("n", "stage", "owner", "systems", "procgen", "names", "shape", "stars", "starRng",
          "lazyFloat", "lazyInt")
REQUESTS = {
    "resume": ("PAUSE", "null", "none"),
    "confirm-faction": ("DIALOG", "FACTION_CONFIG", "none"),
    "cancel-faction": ("DIALOG", "FACTION_CONFIG", "none"),
    "confirm-message": ("DIALOG", "MESSAGE_WITH_ACTION", "none"),
    "cancel-message": ("DIALOG", "MESSAGE_WITH_ACTION", "none"),
    "apply-trucking": ("DIALOG", "INTERACTION", "ConfigMenu.ConfigIDP"),
    "confirm-roguelite-start": ("DIALOG", "INTERACTION", "data.campaign.interactions.RLS_StartupInteraction"),
}


def fields(line):
    return dict(word.split("=", 1) for word in line.split() if "=" in word)


def generators(log):
    callbacks = []
    for line in log.splitlines():
        if not line.startswith("[Generators] "):
            continue
        data = fields(line)
        require(tuple(data) == FIELDS and len(line.split()) == len(FIELDS) + 1, "Malformed generator snapshot")
        require(int(data["n"]) == len(callbacks) + 1 and data["owner"], "Missing generator callback")
        require(0 <= int(data["procgen"]) <= int(data["systems"]), "Invalid system counts")
        require(all(re.fullmatch("[a-f0-9]{1,16}", data[k]) for k in FIELDS[5:9]), "Invalid generator digest")
        require(all(int(data[k]) >= (int(callbacks[-1][k]) if callbacks else 0)
                    for k in FIELDS[9:]), "Invalid generator stream counts")
        callbacks.append(data)
    sequence = tuple(stage for stage, _ in groupby(row["stage"] for row in callbacks))
    require(sequence == STAGES, f"Unexpected generator stages {sequence}")
    require(callbacks[-1]["owner"] == "CampaignSetup$1", "Missing final onGameLoad observer")
    require(callbacks[0]["systems"] == "0" and int(callbacks[-1]["systems"]) > 0, "Empty or reused sector")
    return callbacks


def compare_generators(left, right):
    changed = {}
    for a, b in zip_longest(left, right):
        require(a and b and (a["stage"], a["owner"]) == (b["stage"], b["owner"]),
                f"Different callback order at {(a or b)['n']}")
        for key in FIELDS[3:]:
            if a[key] != b[key] and key not in changed:
                changed[key] = (a["n"], a["owner"], a[key], b[key])
    for key, (n, name, first, second) in changed.items():
        print(f"{key} first differs after n={n} {name}  {first} / {second}")
    return not changed


def check_europa(callbacks, log, opt):
    reports = [line for line in log.splitlines() if line.startswith("[Campaign] EF verified ")]
    phases = []
    if opt.get("efStationKey"):
        phases = ["created", "reloaded"] if opt.get("campaignReload") else ["created"]
        changes = [(row["stage"], int(row["systems"]) - int(prev["systems"]))
                   for prev, row in zip(callbacks, callbacks[1:]) if row["owner"] == "author.modname.EFModPlugin"
                   and row["stage"] in ("onNewGame", "onGameLoad")]
        require(changes == [("onNewGame", 2), ("onGameLoad", 0)], f"Unexpected EF generations {changes}")
    expected = [f"[Campaign] EF verified phase={phase} Europa=Aurelion,Lyra,EUS1 Carthage=Epona,freehold_station"
                for phase in phases]
    require(reports == expected, "Missing or unexpected Europa Federation verification")


def random_table(folder, log, reloaded=False):
    names = {}
    table = rows(folder / "world-streams.tsv")
    require(next(table, None) == ["phase", "method", "calls", "digest"], "Invalid world stream header")
    counts = Counter()
    for phase, method, count, digest in table:
        require((phase in ("generation", "simulation") or (reloaded and phase == "reload"))
                and method and (phase, method) not in names,
                "Invalid world stream")
        require(0 < int(count) < 2**63 and re.fullmatch("[0-9a-f]{1,16}", digest), "Invalid stream values")
        counts[phase] += 1
        names[phase, method] = (int(count), digest)
    require(f"[Campaign] independent random streams generation={counts['generation']} simulation={counts['simulation']}\n"
            in log, "Incomplete world stream table")
    reloads = [x for x in log.splitlines() if x.startswith("[Campaign] reload random streams=")]
    expected = [f"[Campaign] reload random streams={counts['reload']}"] if reloaded else []
    require(reloads == expected, "Unexpected reload streams")
    return names


def check_encounter(log, options, ticks):
    events = [line[12:] for line in log.splitlines() if line.startswith("[Encounter] ")]
    if not options.get("encounter"):
        require(not events, "Unrequested combat")
        return []
    require([e.split(" ", 1)[0] for e in events] == ["begin", "deploy", "result", "returned"],
            "Incomplete engagement")
    start, deployment, losses, end = map(fields, events)
    before = int(start["before"])
    require(before == options["encounterTick"] and 1 <= before <= ticks + 1 and start["enemy"] == "1"
            and int(start["player"]) >= 1, "Wrong campaign encounter")
    require(deployment["paused"] == "false" and int(deployment["live"]) >= 2, "No live combatants")
    require(end["callbacks"] == "1" and end["timestamp"] == start["timestamp"]
            and 1 <= int(end["steps"]) <= options["encounterLimit"] and end["paused"] in ("true", "false"),
            "Invalid battle return")
    counts = [int(losses[k]) for k in ("ownDisabled", "ownDestroyed", "disabled", "destroyed")]
    require(losses["playerWon"] in ("true", "false") and min(counts) >= 0 and sum(counts) > 0
            and int(start["player"]) - sum(counts[:2]) == int(end["player"]) >= 0
            and int(start["enemy"]) - sum(counts[2:]) == int(end["enemy"]) >= 0,
            "Battle result does not match the two source fleets")
    random = re.findall(r"^\[Probe\] RNG v\d+ seed=(-?\d+) fingerprint=([0-9a-f]{16}) classes=\d+ draws(.*)$",
                        log, re.M)
    require(len(random) == 1 and random[0][-1].strip(), "Missing combat stream report")
    seed, fingerprint, calls = random[0]
    return ["encounter " + line for line in events] + [f"encounter rng seed={seed} hash={fingerprint}{calls}"]


def check_checkpoint(log, options, ticks):
    rows = log.splitlines()
    marked = [(i, s.removeprefix("[Checkpoint] ")) for i, s in enumerate(rows) if s.startswith("[Checkpoint]")]
    at = options.get("saveAt")
    if at is None:
        require(not marked and not re.search(r"^\[SaveMarkets\]", log, re.M), "Unrequested checkpoint")
        return []
    require(type(at) is int and 1 <= at <= ticks and not options.get("campaignSave")
            and len(marked) == 4, "Missing or unexpected checkpoint")
    (begin, before), (_, after), (_, receipt), (end, counters) = marked
    require(before == "beforeGameSave isGeneratingNewGame=false"
            and after == "afterGameSave isGeneratingNewGame=false", "Invalid checkpoint callbacks")
    require(re.fullmatch(r"save verified before=1 after=1 failed=0 format=(zip|xml|zstd) "
                         r"bytes=[1-9]\d* descriptor=[1-9]\d*", receipt), "Invalid checkpoint files")
    require(re.fullmatch(r"tick=\d+ elapsedMs=\d+ inputs=\d+ fullBefore=\d+ fullAfter=\d+", counters),
            "Invalid checkpoint counters")
    saved = fields(counters)
    count, old, full = (int(saved[k]) for k in ("inputs", "fullBefore", "fullAfter"))
    require(int(saved["tick"]) == at and int(saved["elapsedMs"]) == 144000 * at
            and old <= full, "Invalid checkpoint time or deliveries")
    debt = [(i, s) for i, s in enumerate(rows) if s.startswith("[SaveMarkets]")]
    require(len(debt) == 1 and marked[2][0] < debt[0][0] < end
            and re.fullmatch(r"\[SaveMarkets\] steps=\d+ runs=\d+ flushed=\d+ pending=0 errors=0", debt[0][1]),
            "Unverified market flush")
    flushed = fields(debt[0][1])
    require(int(flushed["runs"]) <= int(flushed["steps"])
            and bool(int(flushed["steps"])) == bool(int(flushed["runs"])), "Invalid market debt")
    # A checkpoint is inside the completed tick, before its public frame. No
    # command or combat can interleave the save hooks and the final receipt.
    for i, line in enumerate(rows):
        if line.startswith(("[Campaign] elapsedMs=", "[Campaign] stop=")):
            data = fields(line)
            step, inputs, deliveries = (int(data[k]) for k in ("ticks", "inputs", "full"))
            if step < at:
                require(i < begin and inputs <= count and deliveries <= old, "Early checkpoint")
            elif step == at:
                require(i > end and (inputs, deliveries) == (count, full), "Checkpoint boundary mismatch")
            else:
                require(i > end and inputs >= count and deliveries >= full, "Late checkpoint")
        elif line.startswith("[Campaign] systems="):
            require(i < begin, "Checkpoint before campaign")
        elif line.startswith(("[Campaign] command=", "[Campaign] move=", "[Encounter] ")):
            require(i < begin or i > end, "Interrupted checkpoint")
            if line.startswith("[Campaign] command="):
                require((int(fields(line)["step"]) < at) == (i < begin), "Wrong checkpoint command")
            if line.startswith("[Campaign] move="):
                require((int(fields(line)["move"]) <= at) == (i < begin), "Wrong checkpoint order")
            if line.startswith("[Encounter] "):
                require((options.get("encounterTick", 0) <= at) == (i < begin), "Wrong checkpoint encounter")
    return ["checkpoint " + counters, debt[0][1]]


def check_resume(log, options, reloads):
    rows = log.splitlines()
    markers = [(i, line) for i, line in enumerate(rows) if line.startswith("[Resume]")]
    motion = [(i, line) for i, line in enumerate(rows) if line.startswith("[ResumeMotion]")]
    at = options.get("saveAt")
    if not (options.get("campaignReload") and at):
        require(not markers and not motion, "Unrequested resume")
        return []
    require(len(markers) == 2 and len(motion) == 1, "Incomplete resume")
    (start, leaving), (end, claimed) = markers
    for kind, line in (("leaving", leaving), ("claimed", claimed)):
        require(re.fullmatch(rf"\[Resume\] {kind} generation=\d+ groups={at} ticks={at} inputs=\d+ full=\d+", line),
                "Invalid resume boundary")
    before, after = fields(leaving), fields(claimed)
    require(before.pop("generation") != after.pop("generation") and before == after, "Invalid scheduler claim")
    receipt = next((i for i, row in enumerate(rows) if row.startswith(f"[Checkpoint] tick={at} ")), None)
    index, projected = motion[0]
    require(receipt is not None and receipt < start < rows.index("[Campaign] " + reloads[0])
            < rows.index("[Campaign] " + reloads[-2]) < index
            < rows.index("[Campaign] " + reloads[-1]) < end, "Reload out of order")
    pair = r"[a-f0-9]{8},[a-f0-9]{8}"
    require(re.fullmatch(rf"\[ResumeMotion\] before={pair} velocity={pair} module={pair}", projected),
            "Invalid motion receipt")
    vectors = fields(projected)
    def unpack(key):
        return [struct.unpack(">f", bytes.fromhex(x))[0] for x in vectors[key].split(",")]
    def rounded(f):
        return struct.unpack(">f", struct.pack(">f", f))[0]
    for pos, velocity, center in zip(*(unpack(key) for key in ("before", "velocity", "module"))):
        require(all(map(math.isfinite, (pos, velocity, center)))
                and bits(pos) == bits(center + rounded(velocity * rounded(1 / 60))), "Wrong public fleet location")
    for source, target in [(reloads[-1], "module")] + ([(reloads[1], "before")] if options.get("observeReload") else []):
        require(",".join(fields(source)[axis] for axis in ("x", "y")) == vectors[target], "Wrong loaded coordinates")
    saved = fields(rows[receipt])
    require(before["inputs"] == saved["inputs"] and before["full"] == saved["fullAfter"], "Lost market counters")
    for i, row in enumerate(rows):
        if row.startswith(("[Campaign] elapsedMs=", "[Campaign] stop=")):
            expected = leaving if int(fields(row)["ticks"]) <= at and "stop=" not in row else claimed
            require((i < start if expected == leaving else i > end)
                    and fields(row)["generation"] == fields(expected)["generation"], "Wrong market generation")
        elif row.startswith(("[Campaign] command=", "[Campaign] move=", "[Encounter] ")):
            require(i < receipt or i > end, "Action inside reload")
    return [leaving, projected, claimed]


def check_campaign(log, options):
    lines = [line[11:] for line in log.splitlines() if line.startswith("[Campaign] ")]
    stages = [fields(line) for line in lines if line.startswith("stage=")]
    require([r["stage"] for r in stages] == ["onNewGame", "onNewGameAfterProcGen", "onGameLoad"],
            "Missing campaign stage")
    for record in stages:
        require(int(record["seed"]) == int(record["ccSeed"]) == options["seed"], "Campaign seed mismatch")
    require("reached onGameLoad before initial save" in lines, "Unexpected campaign start")
    require(lines.count("generation complete, isGeneratingNewGame=false") == 1, "Unfinished generation")
    saves = [s for s in lines if s.startswith("initial save verified")]
    expected_save = bool(options.get("campaignSave"))
    require(len(saves) == int(expected_save), "Unexpected number of saves")
    hooks = [s for s in lines if s.startswith(("beforeGameSave ", "afterGameSave ", "onGameSaveFailed "))]
    require(hooks == (["beforeGameSave isGeneratingNewGame=true", "afterGameSave isGeneratingNewGame=true"]
                      if expected_save else []), "Unexpected save callbacks")
    if expected_save:
        require(re.fullmatch(r"initial save verified before=1 after=1 failed=0 format=(zip|xml|zstd) "
                             r"bytes=[1-9]\d* descriptor=[1-9]\d*", saves[0]), "Invalid initial save")
        require(lines.index("reached onGameLoad before initial save") < lines.index(hooks[0])
                < lines.index(hooks[1]) < lines.index(saves[0])
                < lines.index("generation complete, isGeneratingNewGame=false"), "Initial save out of order")
    selected = [line for line in lines if line.startswith(("systems=", "command=", "elapsedMs=", "stop="))]
    require(len(selected) >= 2 and selected[0].startswith("systems=") and selected[-1].startswith("stop=")
            and sum(x.startswith("systems=") for x in selected) == 1, "Missing campaign boundaries")
    reloads = [s for s in lines if s.startswith("reload ") and not s.startswith("reload random streams=")]
    observe = options.get("observeReload", False)
    resume = options.get("campaignReload") and options.get("saveAt")
    if options.get("campaignReload"):
        require((expected_save or resume) and len(reloads) == (4 if observe else 3)
                and reloads[0] == "reload reset hasInstance=false"
                and reloads[-2] == "reload onGameLoad newGame=false loading=true", "Incomplete reload")
        order = [lines.index(item) for item in reloads]
        require(lines.index("generation complete, isGeneratingNewGame=false") < order[0]
                and order == sorted(order) and (resume or order[-1] < lines.index(selected[0])), "Reload out of order")
        tail = (r" systems=\d+ markets=\d+ ships=\d+ timestamp=-?\d+ "
                r"credits=[a-f0-9]{8} x=[a-f0-9]{8} y=[a-f0-9]{8}")
        status = "observed" if observe else "verified"
        require(re.fullmatch(f"reload {status} callbacks=1 loading=false" + tail, reloads[-1]),
                "Unexpected reload result")
        initial, read = fields(selected[0]), fields(reloads[-1])
        if not resume:
            require(all(initial[key] == read[key] for key in ("systems", "markets", "ships")), "Post-load world changed")
        selected.insert(1, reloads[-1])
        if observe:
            require(re.fullmatch("reload verified beforePlugins loading=true" + tail, reloads[1]),
                    "Missing verification before plugins")
            before = fields(reloads[1])
            same = ("ships", "timestamp") if resume else ("ships", "timestamp", "x", "y")
            require(all(before[key] == read[key] for key in same),
                    "Player or clock changed during reload")
            values = [struct.unpack(">f", bytes.fromhex(row["credits"]))[0] for row in (before, read)]
            require(all(map(math.isfinite, values)), "Invalid reload credits")
            print(f"reload verified before plugins, observed after load  "
                  f"systems {before['systems']} -> {read['systems']}  markets {before['markets']} -> {read['markets']}  "
                  f"credits {values[0]} -> {values[1]}")
            selected.insert(1, reloads[1])
    else:
        require(not observe and not reloads, "Unexpected campaign reload")
    commands = [fields(x) for x in selected if x.startswith("command=")]
    require(all(c.get("notice", "false") in ("true", "false") for c in commands), "Invalid command origin")
    supplied = [c["command"] for c in commands if c.get("notice", "false") == "false"]
    require(",".join(supplied) == options.get("campaignCommands", ""),
            "Different campaign commands")
    for action in commands:
        if action.get("notice") == "true":
            require(options.get("acknowledgeNotices") and action["command"] == "confirm-message"
                    and f"message step={action['step']} notice=true" in
                    (s.partition(" text=")[0] for s in lines if s.startswith("message step=")),
                    "Unverified acknowledgement")
    final, = [fields(x) for x in selected if x.startswith("stop=")]
    frames = [fields(x) for x in selected if x.startswith("elapsedMs=")]
    ticks = int(final["ticks"])
    stop = final["stop"]
    require(stop in ("limit", "dialog", "menu", "pause", "transition"), "Invalid campaign stop")
    require(0 <= ticks <= options["steps"] and (stop != "limit" or ticks == options["steps"]), "Early end")
    selected[-1:-1] = check_encounter(log, options, ticks)
    selected[-1:-1] = check_checkpoint(log, options, ticks)
    selected[-1:-1] = check_resume(log, options, reloads)
    require([int(f["ticks"]) for f in frames] == ([1] if ticks else []) + list(range(60, ticks + 1, 60)),
            "Missing campaign progress")
    require(final["awaitingInput"] == ("false" if stop in ("limit", "transition") else "true"), "Pending input")
    require(all(0 <= int(c["step"]) <= ticks for c in commands), "Invalid action time")
    moves, last = [], 0
    for move in filter(None, options.get("campaignMoves", "").split(";")):
        step, x, y = move.split(",")
        require(last < int(step) <= ticks, "Invalid destination tick")
        last = int(step)
        moves.append(f"move={last} x={bits(float(x)):08x} y={bits(float(y)):08x}")
    require([line for line in lines if line.startswith("move=")] == moves, "Different destination orders")
    for action in commands:
        expected = REQUESTS.get(action["command"])
        require(expected and action["dialogBefore"] == expected[1] and action["paused"] in ("true", "false")
                and action["dialogAfter"], "Invalid campaign action")
    previous = (0, 0)
    for row in [*frames, final]:
        step = int(row["ticks"])
        require((resume or row["generation"] == final["generation"]) and int(row["groups"]) == step,
                "Broken market group")
        require(int(row["elapsedMs"]) == 144000 * step, "Unexpected campaign time")
        counts = int(row["inputs"]), int(row["full"])
        require(all(now >= before for before, now in zip(previous, counts)), "Non-monotone market counts")
        previous = counts
    return selected


def check_view(path, observations):
    """Check all commits, including commands that update a dialog without advancing time."""
    data = rows(path)
    header = next(data, None)
    require(header and len(header) == 4 and header[0] == "SECTOR" and header[1] in ("1", "2", "3")
            and header[2:] == ["60", "144000"], "Unknown sector format")
    version = int(header[1])
    final = fields(observations[-1])
    initial = fields(observations[0])
    checkpoints = {int(x["ticks"]): (int(x["inputs"]), int(x["full"])) for x in
                   (fields(line) for line in observations if line.startswith("elapsedMs="))}
    for line in observations:
        if line.startswith("checkpoint "):
            saved = fields(line)
            checkpoints[int(saved["tick"])] = int(saved["inputs"]), int(saved["fullAfter"])
    actions = [fields(line) for line in observations if line.startswith("command=")]
    meeting = next((int(fields(x)["before"]) for x in observations if x.startswith("encounter begin ")), None)
    resume = next((int(fields(x)["ticks"]) for x in observations if x.startswith("[Resume] claimed ")), None)
    motion = next((fields(x) for x in observations if x.startswith("[ResumeMotion] ")), None)
    returned = next((fields(x) for x in observations if x.startswith("encounter returned ")), None)
    previous = {"SYSTEM": 0, "MARKET": 0}
    counters = (0, 0)
    tick = sequence = 0
    expected = "initial"
    stop = dialog = plugin = paused = None
    boolean = ("true", "false")

    def label(s):
        return s == "-" or s.startswith("=") and re.search(r"%(?!09|0A|0D|25)", s) is None

    for frame in data:
        bad = f"Invalid sector frame {sequence}"
        require(len(frame) == 13 and frame[0] == "FRAME" and int(frame[1]) == sequence, bad)
        action = None
        if sequence:
            if stop == "READY" and resume == tick:
                expected = "reload"
                resume = None
            elif stop == "READY" and meeting == tick + 1:
                expected = "encounter"
                meeting = None
            elif stop == "READY":
                expected = "advance"
                tick += 1
            else:
                require(actions and int(actions[0]["step"]) == tick, bad)
                action = actions.pop(0)
                expected = action["command"]
                require(REQUESTS.get(expected) == (stop, dialog, plugin)
                        and dialog == action["dialogBefore"], bad)
        require(frame[3] == expected and int(frame[2]) == tick and int(frame[4]) == 144000 * tick, bad)
        stop = frame[5]
        paused = frame[6]
        require(stop in ("READY", "DIALOG", "PAUSE", "MENU", "TRANSITION") and paused in boolean, bad)
        require(label(frame[7]) and label(frame[8]), bad)
        dialog = "null" if frame[7] == "-" else frame[7][1:]
        plugin = "none" if frame[8] == "-" else frame[8][1:]
        if stop in ("READY", "PAUSE"):
            require((paused == "true") == (stop == "PAUSE") and frame[7:9] == ["-", "-"], bad)
        if stop == "DIALOG":
            require(dialog != "null" or plugin != "none", bad)
        if action:
            require(dialog == action["dialogAfter"] and paused == action["paused"], bad)
        now = int(frame[9]), int(frame[10])
        require(all(a >= b for a, b in zip(now, counters)), bad)
        if expected == "encounter":
            require(returned and returned["paused"] == paused, bad)
        if not sequence or action or expected in ("encounter", "reload"):
            require(now == counters, bad)
        if tick in checkpoints:
            require(now == checkpoints[tick], bad)
        counters = now
        sizes = {"SYSTEM": int(frame[11]), "MARKET": int(frame[12])}
        require(min(sizes.values()) >= 0, bad)
        if not sequence:
            require(sizes == {"SYSTEM": int(initial["systems"]), "MARKET": int(initial["markets"])}, bad)
        player = next(data, None)
        require(player == ["PLAYER"] or player and len(player) == {1: 7, 2: 9, 3: 10}[version] and player[0] == "PLAYER"
                and label(player[1]) and all(math.isfinite(float(x)) for x in player[2:]), bad)
        if expected == "reload" or expected == "advance" and tick == resume:
            require(motion and len(player) > 1, bad)
            actual = [f"{bits(float(value)):08x}" for value in player[2:6]]
            require(",".join(actual[:2]) == motion["module" if expected == "reload" else "before"]
                    and ",".join(actual[2:]) == motion["velocity"], bad)
        if version >= 2 and len(player) > 1:
            if version == 3:
                require(int(player[8]) >= 0, bad)
            count = int(player[-1])
            require(count >= 0 and (sequence or count == int(initial["ships"])), bad)
            for i in range(count):
                ship = next(data, None)
                require(ship and (len(ship) == 7 if version == 2 else len(ship) >= 9) and ship[:2] == ["MEMBER", str(i)]
                        and all(label(name) for name in ship[2:5])
                        and all(x == "-" or math.isfinite(float(x)) for x in ship[5:7]), bad)
                if version == 3:
                    require(label(ship[7]) and int(ship[8]) == len(ship) - 9 == len(set(ship[9:]))
                            and all(mod.startswith("=") and label(mod) for mod in ship[9:]), bad)
        last = {"SYSTEM": -1, "MARKET": -1}
        added = Counter()
        for row in data:
            if row == ["END", str(sequence)]:
                break
            require(len(row) >= 2 and row[0] in sizes, bad)
            kind, index = row[0], int(row[1])
            require(last[kind] < index < sizes[kind], bad)
            last[kind] = index
            added[kind] += index >= previous[kind]
            if kind == "SYSTEM":
                require(len(row) == 6 and last["MARKET"] == -1 and label(row[2]) and row[3] in boolean
                        and all(math.isfinite(float(x)) for x in row[4:]), bad)
            else:
                require(len(row) == 9 and all(label(s) for s in row[2:6]) and row[6].lstrip("-").isdigit()
                        and all(s in boolean for s in row[7:]), bad)
        else:
            raise ValueError(f"Incomplete sector frame {sequence}")
        for kind in sizes:
            require(added[kind] == max(0, sizes[kind] - previous[kind]), f"Missing {kind} update")
        previous = sizes
        sequence += 1
    require(sequence and not actions and meeting is None and resume is None and tick == int(final["ticks"]),
            "Incomplete sector trace")
    require(stop == ("READY" if final["stop"] == "limit" else final["stop"].upper()), "Final stop mismatch")
    require((paused, dialog, plugin) == (final["paused"], final["dialog"], final["plugin"]),
            "Final dialog mismatch")
    require(counters == (int(final["inputs"]), int(final["full"])), "Final market counts mismatch")
    return sequence


def battle_options(opt, observed):
    seed = int(next(fields(x)["seed"] for x in observed if x.startswith("encounter rng ")))
    count = int(next(fields(x)["steps"] for x in observed if x.startswith("encounter returned ")))
    return dict(opt, seed=seed, steps=count)


def validate(folder):
    run, log = environment(folder, "campaign")
    opt = run["options"]
    callbacks = generators(log)
    check_europa(callbacks, log, opt)
    observations = check_campaign(log, opt)
    generated = observations[1] if opt.get("observeReload") else observations[0]
    require(fields(generated)["systems"] == callbacks[-1]["systems"], "Different generated sector")
    streams = random_table(folder, log, opt.get("campaignReload")) if opt.get("worldStreams") else {}
    if opt["scene"]:
        print(f"{folder.name} sector frames={check_view(folder / 'sector.tsv', observations)}")
    if opt.get("encounter") and any(opt.get(k) for k in ("scene", "traceState", "finalState", "sampleFrames", "traceStreams")):
        validate_battle(run, folder, battle_options(opt, observations), log)
    print(f"{folder.name} mods={run['mods']} seed={opt['seed']} callbacks={len(callbacks)} "
          f"streams={len(streams)} {observations[-1]}")
    return opt, callbacks, observations, streams


def compare(left, right):
    opt, a, checkpoints, streams = validate(left)
    other, b, observed, rerun = validate(right)
    same_materials(left, right)
    for name in ("seed", "worldStreams", "campaignSave", "saveAt", "campaignReload", "observeReload", "campaignCommands", "acknowledgeNotices",
                 "campaignMoves", "efStationKey", "encounterTick", "encounterEnemy", "encounterLimit", "marketTasks", "steps"):
        require(opt.get(name) == other.get(name), f"Different inputs {name}")
    same = compare_generators(a, b)
    for phase in (("generation", "reload", "simulation") if opt.get("campaignReload") else ("generation", "simulation")):
        changed = sorted(name for name in streams.keys() | rerun.keys()
                         if name[0] == phase and streams.get(name) != rerun.get(name))
        print(f"{phase} changed streams={len(changed)}")
        for key in changed[:5]:
            print(" ", key[1], streams.get(key), rerun.get(key))
    if checkpoints != observed:
        print("First different sector checkpoint", next(pair for pair in zip_longest(checkpoints, observed)
                                                        if pair[0] != pair[1]))
    if opt.get("encounter") and (opt["scene"] and other["scene"] or
                                 all(o.get("traceState") or o.get("finalState") for o in (opt, other))):
        compare_battle(left, right, battle_options(opt, checkpoints), battle_options(other, observed),
                       (left / "simulation.log").read_text(errors="replace"),
                       (right / "simulation.log").read_text(errors="replace"))
    if opt["scene"] and other["scene"]:
        require(filecmp.cmp(left / "sector.tsv", right / "sector.tsv", shallow=False), "Different sector.tsv")
    require(same and checkpoints == observed and streams == rerun, "Campaign observations differ")
    print("Matching generator summaries, campaign checkpoints and recorded streams")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("first", type=Path)
    parser.add_argument("second", nargs="?", type=Path)
    args = parser.parse_args()
    try:
        compare(args.first, args.second) if args.second else validate(args.first)
    except ValueError as exc:
        parser.exit(1, f"{exc}\n")
