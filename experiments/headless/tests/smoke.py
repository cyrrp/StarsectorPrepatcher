#!/usr/bin/env python3
"""Fresh sandboxed JVMs to exercise the simulation with and without a scene subscriber."""
import argparse
import filecmp
import shutil
import subprocess
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
import sys
import tempfile

from replay import identical, require, validate, rows
from sector import validate as validate_sector

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from run import campaign_inputs, check_moves, main as simulate
from stage import check_empty_saves, prepare, sandbox, verify_devices


def embedded(game, out, extra=(), profile="core", options=(), encounter=None, props=(), steps=None, *, materials=False):
    """Boot the core without the diagnostic agent, its Java sources or replacements for LWJGL."""
    out.mkdir()
    with tempfile.TemporaryDirectory(dir=out, prefix="stage-") as folder:
        campaign = "campaign" in options
        host = "EmbeddedCampaign" if campaign else "Embedded"
        sources = ["StateTrace", "SectorWriter", "TestContact", "CampaignOrders"] if campaign else ["StateTrace"]
        work, mounts, _, mods = prepare(game, Path(folder), profile, campaign=campaign, extra=extra, no_stubs=True)
        if "checkpoints" in options:
            check_empty_saves(work, folder)
        mounts = [(source, dest) for source, dest in mounts if dest != "/lab/src"]
        mounts.append((ROOT / f"tests/{host}.java", f"/lab/{host}.java"))
        if campaign and len(mods) > 1:
            host = "EmbeddedModCampaign"
            mounts.append((ROOT / f"tests/{host}.java", f"/lab/{host}.java"))
        elif materials:
            host = "EmbeddedLive"
            mounts.append((ROOT / f"tests/{host}.java", f"/lab/{host}.java"))
        mounts.extend((ROOT / f"src/{name}.java", f"/lab/{name}.java") for name in sources)
        with (out / "build.log").open("w") as log:
            command = [*sandbox(work, mounts, profile), "embedded-campaign" if campaign else "embedded"]
            if encounter:
                command.extend([",".join([*options, "encounters"]), f"-DencounterEnemy={encounter}"])
            elif options:
                command.append(",".join(options))
            if steps is not None:
                command.append(f"-DcampaignSteps={steps}")
            if materials and "events" in options:
                command.append("-DliveEffects=true")
            result = subprocess.run([*command, *props], stdout=log, stderr=subprocess.STDOUT)
        for name in ("embedded.log", "original.log", "order.txt"):
            if (work / name).is_file():
                shutil.copyfile(work / name, out / name)
        result.check_returncode()
        events = (out / "original.log").read_text()
        require(f"Initializing '{host}'" in events and "Initializing 'org/lwjgl/util/vector/Vector2f'" in events
                and "Loaded library /jdk/lib/libinstrument.so" in events, "Missing class or library audit")
        verify_devices(events)
        if campaign:
            shutil.copyfile(work / "sector.tsv", out / "sector.tsv")
            # Mods write preferences and achievement data to saves/common even on startup.
            saves = work / "saves"
            slots = [entry for entry in saves.iterdir() if entry.name != "common"]
            require(len(slots) == int("checkpoints" in options), f"Unexpected campaign slots {slots}")
            for entry in saves.iterdir():
                require(entry.is_dir() and not entry.is_symlink(), f"Unexpected save entry {entry.name}")
            for slot in slots:
                require(slot.name.startswith("save_") and (slot / "descriptor.xml").is_file()
                        and sum((slot / name).is_file() for name in ("campaign.xml", "campaign.zip")) == 1,
                        "Expected one complete private sector")
            for item in saves.rglob("*"):
                require(not item.name.endswith(".inprogress"), "Unfinished save")
                if item.name in {"campaign.xml", "campaign.zip", "descriptor.xml"}:
                    require(item.parent in slots, f"Unexpected sector file {item}")
            end = (out / "embedded.log").read_text().splitlines()
            summary = [line for line in end if line.startswith("Sector tick=")]
            require(len(summary) == 1, "Missing final sector step")
            if encounter:
                shutil.copyfile(work / "state.tsv", out / "state.tsv")
            elif profile != "pack" and not extra and "checkpoints" not in options:
                expected = steps if steps is not None else 600
                require(f"tick={expected} stop=READY elapsedMs={expected * 144000} " in summary[0],
                        f"Expected {expected} uninterrupted sector steps")
            print("Embedded campaign passed", summary[0], flush=True)
            return
        counts = [int(line.rsplit("events=", 1)[1]) for line in (out / "embedded.log").read_text().splitlines()
                  if line.startswith("Completed seed=")]
        require(len(counts) == 3 and all((count > 0) == ("events" in options) for count in counts),
                f"Unexpected combat event subscription: {counts}")
        if materials:
            sys.path.insert(0, str(ROOT / "vulkan"))
            from capture import CapturedAtlas
            from live import unpack
            (work / "textures").rename(out / "textures")
            CapturedAtlas(out / "textures")
        for battle in (".", "battle-2", "battle-3"):
            src, dest = work / battle, out / battle
            dest.mkdir(exist_ok=True)
            shutil.copyfile(src / "state.tsv", dest / "state.tsv")
            if materials:
                data = (src / "view.hlv").read_bytes()
                tick, _, rng, window = unpack(data, with_window=True)
                last = (dest / "state.tsv").read_text().splitlines()[-1].split("\t")
                require(tick == int(last[0]) and rng == int(last[2], 16), "Incomplete live battle")
                require((window and window[0] == 1) if "events" in options else data.startswith(b"HLV2"),
                        "Expected a live view with ship bindings")
                for name in ("view.hlv", "frames.tsv"):
                    (src / name).rename(dest / name)
    require(filecmp.cmp(out / "state.tsv", out / "battle-3/state.tsv", shallow=False), "Embedded repeat differs")
    require(not filecmp.cmp(out / "state.tsv", out / "battle-2/state.tsv", shallow=False), "Embedded seed ignored")
    print("Embedded combat passed", flush=True)


def smoke(game, out):
    builds = {}

    def run(name, *args):
        path = out / name
        print("Starting", path, flush=True)
        with (out / (name + ".log")).open("w") as log, redirect_stdout(log), redirect_stderr(log):
            simulate([str(game), "--out", str(path), *map(str, args)], builds=builds)
        return path

    mission = ("--profile", "core", "--scenario", "damage", "--strict-tick", "--steps", "1800")
    common = (*mission, "--trace-state")
    silent = run("silent", *common)
    final = run("final", *mission, "--final-state")
    identical(final, silent)
    scene = run("scene", *common, "--scene")
    repeat = run("repeat", *common, "--scene", "--sample-frames", "250", "--live-view")
    identical(silent, scene)
    identical(scene, repeat)
    live = run("reader", *common, "--sample-frames", "100", "--live-view")
    identical(silent, live)
    other = run("other-seed", *common, "--scene", "--seed", "99")
    validate(other)
    require(not filecmp.cmp(scene / "state.tsv", other / "state.tsv", shallow=False), "Seed ignored")

    series = run("series", "--profile", "core", "--scenario", "combat", "--steps", "1200",
                 "--strict-tick", "--trace-state", "--trace-streams", "--scene", "--seed", "42",
                 "--next-seed", "99", "--next-seed", "42", "--next-seed", "42")
    validate(series)
    require(not filecmp.cmp(series / "state.tsv", series / "battle-2/state.tsv", shallow=False),
            "The second engine ignored its new seed")
    embedded(game, out / "embedded")
    for battle in (".", "battle-2", "battle-3"):
        require(filecmp.cmp(series / battle / "state.tsv", out / "embedded" / battle / "state.tsv", shallow=False),
                f"Embedded and instrumented combat differ in {battle}")

    splinter = run("splinter", "--profile", "mini", "--scenario", "splinter", "--steps", "180",
                   "--trace-state", "--scene", "--strict-tick")
    validate(splinter)
    events = [(r[1], r[5]) for r in rows(splinter / "scene.tsv") if r[0] == "EVENT" and r[5] in ("SPLINTER", "DROP")]
    require(events == [("0", "SPLINTER"), ("122", "DROP")], f"Unexpected Vayra lifetime {events}")

    commands = out / "manual.tsv"
    commands.write_text("".join(f"{n}\t{index}\tACCELERATE\t0\t0\t0\n" for n in range(1, 121) for index in (0, 2)))
    held = out / "buttons.tsv"
    held.write_text("1\t310\t256\tLSHIFT\t1\n50\t500\t256\t-\t-\n")
    trial = run("manual", "--profile", "core", "--steps", "120", "--strict-tick", "--scene", "--trace-state",
                "--add-ship", "0", "lasher_Standard", "-1800", "-1400", "90",
                "--add-ship", "1", "hammerhead_Balanced", "-1800", "1400", "270",
                "--orders", commands, "--held-input", held)
    validate(trial)
    ships = [r for r in rows(trial / "scene.tsv") if r[0] == "SHIP" and r[2] == "0"]
    require(len(ships) == 2 * 121 and len({r[1] for r in ships}) == 2, "Missing controlled ships")
    for ship in {r[1] for r in ships}:
        poses = [r for r in ships if r[1] == ship]
        require(float(poses[-1][5]) - float(poses[0][5]) > 200, "No acceleration")
        require(float(poses[-1][7]) > 0 and abs(float(poses[-1][8]) - 90) < 0.1, "Manual control lost")

    campaign = run("campaign", "--profile", "core", "--scenario", "campaign", "--steps", "600",
                   "--strict-tick", "--seed", "123456", "--world-streams", "--scene")
    validate_sector(campaign)
    autonomous = out / "embedded-campaign"
    embedded(game, autonomous, options=("campaign",))
    require(filecmp.cmp(campaign / "sector.tsv", autonomous / "sector.tsv", shallow=False),
            "Embedded campaign differs from the instrumented run")
    log = (campaign / "simulation.log").read_text(errors="replace")
    require("[Campaign] stop=limit" in log and "elapsedMs=86400000 " in log and "groups=600 ticks=600 " in log,
            "The 600 campaign groups must complete one day")
    moves = ("--profile", "core", "--scenario", "campaign", "--steps", "600",
             "--strict-tick", "--seed", "123456", "--world-streams", "--scene",
             "--move", "1", "8000", "0", "--move", "301", "-8000", "-4000")
    travel = run("travel", *moves)
    validate_sector(travel)
    positions = [list(map(float, r[2:4])) for r in rows(travel / "sector.tsv") if r[0] == "PLAYER"]
    require(len(positions) == 601 and positions[300][0] > positions[0][0]
            and positions[-1][0] < positions[300][0] and positions[-1][1] < positions[300][1],
            "The player fleet must follow both movement orders")
    saved = run("checkpoint", *moves, "--save-at", "120")
    validate_sector(saved)
    require(positions == [list(map(float, r[2:4])) for r in rows(saved / "sector.tsv") if r[0] == "PLAYER"],
            "The moving player fleet must retain its course through the save")
    resumed = run("resumed", *moves, "--save-at", "120", "--campaign-reload", "--campaign-command", "resume")
    validate_sector(resumed)
    def movement(path):
        track = []
        action = None
        for row in rows(path / "sector.tsv"):
            if row[0] == "FRAME":
                action = row[3]
            elif row[0] == "PLAYER" and action == "advance":
                track.append(row[2:6])
        return track
    require(len(movement(resumed)) == 600 and movement(resumed) == movement(saved),
            "The resumed campaign must follow the same course on every regular tick")
    standalone = out / "embedded-resumed"
    embedded(game, standalone, options=("campaign", "checkpoints"),
             props=("-DsaveAt=120", "-DcampaignReload=true", "-DcampaignCommands=resume",
                    "-DcampaignMoves=1,8000,0;301,-8000,-4000"))
    require(filecmp.cmp(resumed / "sector.tsv", standalone / "sector.tsv", shallow=False),
            "The standalone campaign must restore the moving fleet and its orders")
    reloaded = run("reloaded", "--profile", "core", "--scenario", "campaign", "--steps", "600",
                   "--strict-tick", "--seed", "123456", "--world-streams", "--scene",
                   "--campaign-save", "--campaign-reload", "--campaign-command", "resume")
    validate_sector(reloaded)
    log = (reloaded / "simulation.log").read_text(errors="replace")
    require("[Campaign] stop=limit" in log and "elapsedMs=86400000 " in log and "groups=600 ticks=600 " in log,
            "A native save and reload must preserve progression")
    engagement = ("--profile", "core", "--scenario", "campaign", "--steps", "60", "--seed", "123456",
                  "--world-streams", "--encounter", "12", "kite_Standard", "24000", "--strict-tick")
    meeting = (*engagement, "--trace-streams", "--trace-state")
    from sector import compare as compare_sectors
    with_view = run("meeting", *meeting, "--scene", "--live-view")
    without = run("meeting-silent", *meeting)
    compare_sectors(with_view, without)
    endpoint = run("meeting-final", *engagement, "--final-state")
    compare_sectors(with_view, endpoint)
    log = (without / "simulation.log").read_text(errors="replace")
    require("[Campaign] stop=limit" in log and "groups=60 ticks=60 " in log
            and "callbacks=1 player=1 enemy=0" in log, "Expected one loss and campaign resumption")
    defeat = run("defeat", *(arg if arg != "kite_Standard" else "onslaught_Elite" for arg in meeting), "--scene")
    validate_sector(defeat)
    log = (defeat / "simulation.log").read_text(errors="replace")
    require("callbacks=1 player=0 enemy=1" in log and "dialog=SHUTTLE" in log
            and "elapsedMs=1584000 " in log and "groups=11 ticks=11 " in log,
            "The shuttle dialog must open at the battle boundary, before market tick 12")
    for reference, enemy in ((with_view, "kite_Standard"), (defeat, "onslaught_Elite")):
        target = out / f"embedded-{reference.name}"
        embedded(game, target, options=("campaign",), encounter=enemy)
        for name in ("sector.tsv", "state.tsv"):
            require(filecmp.cmp(reference / name, target / name, shallow=False),
                    f"Embedded encounter differs in {reference.name}/{name}")
    print("Headless smoke passed", flush=True)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("game", type=Path)
    cli.add_argument("--out", type=Path, help="new directory outside the game")
    cli.add_argument("--embedded-only", action="store_true", help="only run the standalone agent")
    cli.add_argument("--materials", action="store_true", help="publish live views with visible ship sprites")
    campaign_inputs(cli)
    cli.add_argument("--steps", type=int, help="sector ticks, default 600 or 60 with an encounter")
    cli.add_argument("--save-at", type=int, metavar="TICK", help="save a private slot after this sector step")
    cli.add_argument("--campaign-reload", action="store_true", help="reopen the checkpoint before stepping again")
    cli.add_argument("--ef-station-key", action="store_true", help="use the existing Europa Station market on reload")
    cli.add_argument("--encounter", metavar="VARIANT", help="engage this opponent before a sector step")
    cli.add_argument("--encounter-tick", type=int, metavar="TICK", help="sector step before which to fight, default 12")
    cli.add_argument("--profile", choices=["core", "mini", "pack"], help="base mod set for the embedded agent")
    cli.add_argument("--with-mod", action="append", default=[], metavar="ID", help="extra mod for the embedded agent")
    cli.add_argument("--image-workers", type=int, choices=range(4), default=0, help="decode ahead during embedded startup")
    for option, description in (
            ("fr-plugin-order", "use FR's combat plugin order"),
            ("campaign", "create and advance a new sector in the standalone agent"),
            ("codex-links", "index blueprint tags when the campaign initializes the Codex"),
            ("relation-keys", "reuse faction relation lookup strings"),
            ("hostility", "reuse consecutive campaign hostility sums"),
            ("queries", "enable accelerated combat lookups"),
            ("projectile-scan", "share mod projectile filters in the all agent"),
            ("defer-trails", "omit simulation-side engine trail geometry"),
            ("defer-arcs", "omit simulation-side electrical arc geometry"),
            ("events", "collect the current tick's effects for all embedded battles"),
            ("indexed-assets", "index immutable assets and resolve Linux case aliases")):
        cli.add_argument("--" + option, dest="options", action="append_const", const=option, help=description)
    args = cli.parse_args()
    if args.materials and ("indexed-assets" not in (args.options or []) or "campaign" in args.options):
        cli.error("--materials requires --indexed-assets and standalone combat")
    if args.ef_station_key and (args.profile != "pack" or "campaign" not in (args.options or [])):
        cli.error("--ef-station-key requires --campaign --profile pack")
    if (args.steps is not None or args.save_at is not None or args.encounter is not None or args.encounter_tick is not None or
            args.move or args.campaign_command or args.acknowledge_notices or args.market_tasks or args.trace_market_tasks):
        if "campaign" not in (args.options or []):
            cli.error("Campaign inputs require --campaign")
    if args.encounter == "" or (args.encounter_tick is not None and not args.encounter):
        cli.error("Expected --encounter VARIANT")
    steps = args.steps if args.steps is not None else (60 if args.encounter else 600)
    check_moves(cli, args.move, steps)
    before = args.encounter_tick if args.encounter_tick is not None else 12
    if not 1 <= steps <= 2**31 - 1 or (args.encounter and not 1 <= before <= steps):
        cli.error("Expected positive sector steps and an encounter within the requested interval")
    if args.campaign_reload and args.save_at is None:
        cli.error("--campaign-reload requires --save-at")
    if args.save_at is not None and not 1 <= args.save_at <= steps:
        cli.error("--save-at must identify an active step of the campaign")
    if (args.market_tasks or args.trace_market_tasks) and (args.profile != "pack" or not 0 <= args.market_tasks <= 2**31 - 1):
        cli.error("A market task quota requires --profile pack and a non-negative Java int")
    if (args.profile or args.with_mod or args.image_workers or args.options) and not args.embedded_only:
        cli.error("The selected host options require --embedded-only")
    base = args.game.expanduser().resolve(strict=True)
    if args.out:
        dest = args.out.expanduser().resolve()
        require(not dest.is_relative_to(base), "Keep test output outside the installation")
        dest.mkdir(parents=True)
    else:
        folder = ROOT / ".build"
        folder.mkdir(exist_ok=True)
        dest = Path(tempfile.mkdtemp(prefix="smoke-", dir=folder))
    if args.embedded_only:
        options = args.options or []
        if args.image_workers:
            options.append(f"workers={args.image_workers}")
        props = []
        if args.ef_station_key:
            props.append("-DefStationKey=true")
        if args.save_at is not None:
            options.append("checkpoints")
            props.append(f"-DsaveAt={args.save_at}")
        if args.campaign_reload:
            props.append("-DcampaignReload=true")
        if args.encounter_tick is not None:
            props.append(f"-DencounterTick={args.encounter_tick}")
        if args.move:
            props.append("-DcampaignMoves=" + ";".join(args.move))
        if args.campaign_command:
            props.append("-DcampaignCommands=" + ",".join(args.campaign_command))
        if args.acknowledge_notices:
            props.append("-DacknowledgeNotices=true")
        if args.market_tasks:
            props.append(f"-DmarketTasks={args.market_tasks}")
        if args.trace_market_tasks:
            props.append("-DtraceMarketTasks=true")
        embedded(base, dest / "embedded", args.with_mod, args.profile or "core", options, args.encounter, props, args.steps,
                 materials=args.materials)
    else:
        smoke(base, dest)
