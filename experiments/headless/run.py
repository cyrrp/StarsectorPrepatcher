#!/usr/bin/env python3
"""Start a headless RC10 simulation from a temporary mount namespace."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

from stage import (HERE, check_deployment, check_empty_saves, deployment_args, digest, prepare, sandbox,
                   stage_deployment, verify_original)


def campaign_inputs(parser):
    parser.add_argument("--move", action="append", nargs=3, default=[], metavar=("TICK", "X", "Y"),
                        help="campaign direct movement destination in the current location, at a one-based tick")
    parser.add_argument("--campaign-command", action="append",
                        choices=["confirm-faction", "cancel-faction", "apply-trucking", "confirm-roguelite-start",
                                 "confirm-message", "cancel-message", "resume"],
                        default=[], help="respond at the next campaign stop, repeat in order")
    parser.add_argument("--acknowledge-notices", action="store_true",
                        help="acknowledge single-button campaign notices only if neither choice runs a script")
    parser.add_argument("--market-tasks", type=int, default=0, metavar="N",
                        help="optional regular AoTD batches per campaign step, 0 retains its elapsed-time budget")
    parser.add_argument("--trace-market-tasks", action="store_true", help="trace AoTD economy scheduling")


def check_moves(parser, moves, steps):
    last = 0
    for index, (tick, x, y) in enumerate(moves):
        try:
            tick, x, y = int(tick), float(x), float(y)
        except ValueError:
            parser.error("--move requires an integer tick and two coordinates")
        if not (last < tick <= steps and all(abs(v) <= float.fromhex("0x1.fffffep+127") for v in (x, y))):
            parser.error("Use increasing --move ticks in [1, steps] and finite float coordinates")
        moves[index] = f"{tick},{x},{y}"
        last = tick


def arguments(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("game", type=Path, help="Starsector Linux install with its JDK 28")
    parser.add_argument("--out", type=Path, help="new directory for log and simulation output")
    parser.add_argument("--profile", choices=["core", "mini", "pack"], default="pack")
    parser.add_argument("--with-mod", action="append", default=[], metavar="ID",
                        help="include an enabled mod in core or mini, repeat for each required dependency")
    parser.add_argument("--steps", type=int, default=180)
    parser.add_argument("--seed", type=int, default=42, help="seed for separated simulation streams")
    parser.add_argument("--next-seed", type=int, action="append", default=[],
                        help="run another independent combat with these materials in the same JVM, repeat in order")
    parser.add_argument("--a", default="lasher_Standard", help="first variant ID")
    parser.add_argument("--b", default="hammerhead_Balanced", help="second variant ID")
    parser.add_argument("--distance", type=int, default=800)
    deployment_args(parser)
    parser.add_argument("--contours", choices=["off", "verify", "compare", "fast"], default="off")
    parser.add_argument("--trace-callers", action="store_true", help="trace device callers and changes to generated star systems")
    parser.add_argument("--trace-uid", type=int, action="append", default=[], metavar="CALLBACK",
                        help="trace the first game IDs in a numbered sector generator callback, repeatable")
    parser.add_argument("--sample", action="store_true", help="record a bounded JFR from JVM start through final tick")
    parser.add_argument("--no-stubs", action="store_true", help="load original LWJGL classes and audit native device access")
    parser.add_argument("--strict-tick", action="store_true", help="reject all LWJGL stub calls during ticks")
    catalog = parser.add_mutually_exclusive_group()
    catalog.add_argument("--write-catalog", action="store_true", help="record verified startup texture metadata")
    catalog.add_argument("--read-catalog", type=Path, help="reuse a trusted local catalog with a single read per file")
    parser.add_argument("--control-textures", action="store_true", help="reference decoding into instrumented GL stubs")
    parser.add_argument("--pixel-scan", choices=("rows", "verify", "packed", "workers"), default="rows",
                        help="calculate BGR/ABGR statistics on the main thread or during decode, or verify both paths")
    parser.add_argument("--control-lookup", action="store_true", help="run the original MagicLib and SCVE per-mod lookups")
    parser.add_argument("--control-scratch", action="store_true", help="allocate a fresh RC10 text buffer on every read")
    parser.add_argument("--literal-cr", action="store_true", help="remove carriage returns without compiling a regex per text file")
    parser.add_argument("--control-mounts", action="store_true", help="search each VFS mount and eagerly build loader diagnostics")
    parser.add_argument("--mount-owners", action="store_true", help="skip directory opens for indexed non-owners of a path")
    parser.add_argument("--suffix-misses", action="store_true", help="remember nonmatching immutable mount suffixes during loading")
    parser.add_argument("--image-workers", type=int, default=0, choices=range(4),
                        help="CPU prefetch workers, 0 selects synchronous decoding")
    parser.add_argument("--scenario", choices=["combat", "damage", "mixed", "splinter", "campaign"], default="combat")
    parser.add_argument("--orders", type=Path, help="TSV orders by deployment index. Only addressed ships lose their AI")
    parser.add_argument("--held-input", type=Path, help="TSV of logical keys, mouse buttons and pointer for legacy mod polling")
    campaign_inputs(parser)
    parser.add_argument("--campaign-save", action="store_true",
                        help="run the initial RC10 save and mod hooks in the disposable campaign directory")
    parser.add_argument("--save-at", type=int, metavar="TICK",
                        help="quicksave once after an active campaign tick, optionally reopen with --campaign-reload")
    reload_mode = parser.add_mutually_exclusive_group()
    reload_mode.add_argument("--campaign-reload", action="store_true",
                        help="reopen the verified slot from --campaign-save or --save-at")
    reload_mode.add_argument("--observe-reload", action="store_true",
                             help="save and reload, verify the start before mod callbacks and observe later changes "
                                  "to system and market counts and credits")
    parser.add_argument("--ef-station-key", action="store_true",
                        help="check the real Europa Federation station market ID on pack campaign load")
    parser.add_argument("--encounter", nargs=3, metavar=("TICK", "VARIANT", "BATTLE_LIMIT"),
                        help="exercise a campaign battle with one test attacker before TICK (combat limit in ticks)")
    parser.add_argument("--world-streams", action="store_true",
                        help="seed implicit campaign RNG calls by phase and method, export world-streams.tsv")
    parser.add_argument("--scene", action="store_true", help="write combat scene.tsv or strategic sector.tsv")
    parser.add_argument("--sample-frames", type=int, default=0, metavar="MS",
                        help="poll an independent combat reader every MS milliseconds (1..1000), with or without --scene")
    parser.add_argument("--live-view", action="store_true",
                        help="atomically publish the latest combat view, implies --sample-frames 8 unless specified")
    parser.add_argument("--live-effects", action="store_true", help="include EMP arcs and debris in --live-view snapshots (HLV4)")
    parser.add_argument("--live-magic", action="store_true",
                        help="send additive MagicRender sprites and MagicFakeBeam events in HLV5")
    parser.add_argument("--live-trails", action="store_true",
                        help="include sampled engine trails in HLV5, implies --live-view --live-effects --live-magic")
    parser.add_argument("--texture", action="append", default=[], metavar="RESOURCE",
                        help="copy selected sprite pixels to TXR1, repeat per resource, implies --scene unless --live-view")
    trace = parser.add_mutually_exclusive_group()
    trace.add_argument("--trace-state", action="store_true", help="record combat checksums for every tick")
    trace.add_argument("--final-state", action="store_true", help="read combat checksums once after the last tick")
    parser.add_argument("--trace-facing", action="store_true", help="trace excessive ship angles and their angular velocity writers")
    parser.add_argument("--defer-arcs", action="store_true", help="transfer EMP arc tessellation to the renderer")
    parser.add_argument("--spec-source", action="store_true", help="skip impossible source-mod regex matches")
    parser.add_argument("--mod-index", action="store_true", help="verify positive mod ID hints in combat runs")
    parser.add_argument("--grid-snapshot", action="store_true", help="compact small combat grid query results")
    parser.add_argument("--ai-cells", action="store_true", help="reuse candidate snapshots for RC10 AI polls with --ray-cells")
    parser.add_argument("--ray-cells", choices=("off", "verify", "fast"), default="off",
                        help="collect ordered collision pairs and reuse beam candidates until the grid changes")
    parser.add_argument("--identity-removal", action="store_true", help="scan for stock entities by identity in ObjectRepository.remove")
    parser.add_argument("--range-snapshots", action="store_true", help="avoid list copies for empty and single range modifier queries")
    parser.add_argument("--projectile-scan", action="store_true", help="skip proven no-match projectile loops in eleven handlers")
    parser.add_argument("--relation-keys", action="store_true", help="reuse faction lookup strings in campaign runs")
    parser.add_argument("--codex-links", nargs="?", const="index", choices=("engine", "index"), default="off",
                        help="measure native Codex linking or index blueprint tags for the campaign pack")
    parser.add_argument("--hostility", choices=("off", "verify", "fast"), default="off",
                        help="check or reuse repeated faction hostility sums during campaign economics")
    parser.add_argument("--dmod-index", action="store_true", help="scan the native hullmod registry in Veteran Standard")
    parser.add_argument("--demand-sources", action="store_true", help="avoid copying empty AoTD production sources")
    parser.add_argument("--contrails", choices=["engine", "trace", "defer"],
                        help="trace emits engine exhaust, defer also moves the point history out of the simulation")
    parser.add_argument("--trace-rng", type=int, default=0, metavar="N", help="show active streams for initial state and first N combat ticks")
    parser.add_argument("--trace-rng-sites", action="store_true", help="list transformed RNG calls when each combat class is loaded")
    parser.add_argument("--fr-plugin-order", action="store_true", help="register RC10 plugins in Fast Rendering script order")
    parser.add_argument("--patchlib-classes", action="store_true", help="select PatchLib's class file backend by input version")
    parser.add_argument("--trace-streams", action="store_true", help="record counts and digests for every stream at every combat step")
    opt = parser.parse_args(argv)
    if opt.live_trails:
        if not opt.texture or opt.contrails == "engine":
            parser.error("--live-trails needs --texture and contrail events (trace or defer)")
        opt.live_view = opt.live_effects = opt.live_magic = True
    if opt.contrails is None:
        opt.contrails = "trace" if opt.live_trails else "engine"
    if opt.no_stubs:
        if opt.strict_tick or opt.trace_callers or opt.control_textures:
            parser.error("--no-stubs has no stub diagnostics or GL texture control")
    if opt.mount_owners and opt.control_mounts:
        parser.error("--mount-owners conflicts with --control-mounts")
    if opt.suffix_misses and opt.control_lookup:
        parser.error("--suffix-misses requires scoped lookup")
    opt.game = opt.game.expanduser().resolve(strict=True)
    if opt.control_textures and opt.pixel_scan != "rows":
        parser.error("--pixel-scan requires CPU textures")
    if (opt.read_catalog or opt.write_catalog) and (opt.texture or opt.control_textures or opt.pixel_scan == "verify"):
        parser.error("texture catalogs require CPU textures without capture or pixel verification")
    if opt.write_catalog and opt.image_workers and opt.pixel_scan != "workers":
        parser.error("--write-catalog with --image-workers requires --pixel-scan workers")
    if opt.pixel_scan == "workers" and not opt.image_workers:
        parser.error("--pixel-scan workers requires --image-workers 1, 2 or 3")
    if opt.texture:
        opt.texture = list(dict.fromkeys(opt.texture))
        if opt.control_textures or any(not item or any(c in item for c in "\t\r\n\x00") for item in opt.texture):
            parser.error("--texture requires a single-line CPU resource name")
        if len(opt.texture) > 256 or sum(len(item.encode()) + 1 for item in opt.texture) > 256 * 1024:
            parser.error("Texture selection exceeds 256 names or 256 KiB")
        if not opt.live_view:
            opt.scene = True
    if any(not -(2**63) <= seed < 2**63 for seed in [opt.seed, *opt.next_seed]):
        parser.error("Seed must be a signed 64-bit integer")
    if opt.next_seed and (opt.scenario == "campaign" or (len(opt.next_seed) + 1) * opt.steps >= 2**31):
        parser.error("--next-seed requires combat and a total step count in the Java int range")
    if opt.scenario == "campaign" and opt.seed <= 0:
        parser.error("RC10 sector generation applies a seed only when positive")
    if opt.mod_index and opt.scenario == "campaign":
        parser.error("--mod-index requires a combat scenario")
    if opt.live_magic and not (opt.live_effects and opt.texture):
        parser.error("--live-magic requires --live-effects and --texture")
    if opt.live_effects and not opt.live_view:
        parser.error("--live-effects requires --live-view")
    if opt.live_view and not opt.sample_frames:
        opt.sample_frames = 8
    if not 0 <= opt.sample_frames <= 1000 or opt.sample_frames and opt.scenario == "campaign" and not opt.encounter:
        parser.error("--sample-frames requires combat and an interval in [0, 1000] ms (0 disables)")
    if opt.grid_snapshot and opt.scenario == "campaign":
        parser.error("--grid-snapshot requires a combat scenario")
    if opt.ai_cells and opt.ray_cells == "off":
        parser.error("--ai-cells requires --ray-cells verify or fast")
    if opt.ray_cells != "off" and opt.scenario == "campaign" and not opt.encounter:
        parser.error("--ray-cells requires a combat scenario or an encounter")
    if opt.identity_removal and opt.scenario == "campaign":
        parser.error("--identity-removal requires a combat scenario")
    if opt.range_snapshots and opt.scenario == "campaign" and not opt.encounter:
        parser.error("--range-snapshots requires combat or an encounter")
    if opt.projectile_scan and (opt.profile != "pack" or opt.scenario == "campaign" and not opt.encounter):
        parser.error("--projectile-scan requires combat with the full mod pack")
    if opt.relation_keys and opt.scenario != "campaign":
        parser.error("--relation-keys requires --scenario campaign")
    if (opt.hostility != "off" or opt.dmod_index) and opt.scenario != "campaign":
        parser.error("--hostility and --dmod-index require --scenario campaign")
    if opt.demand_sources and (opt.scenario != "campaign" or opt.profile != "pack"):
        parser.error("--demand-sources requires a full mod pack campaign")
    if opt.ef_station_key and (opt.scenario != "campaign" or opt.profile != "pack"):
        parser.error("--ef-station-key requires --scenario campaign --profile pack")
    if opt.codex_links != "off" and (opt.scenario != "campaign" or opt.profile != "pack"):
        parser.error("--codex-links requires --scenario campaign --profile pack")
    if opt.observe_reload:
        if opt.scenario != "campaign":
            parser.error("--observe-reload requires --scenario campaign")
        opt.campaign_save = opt.save_at is None
        opt.campaign_reload = True
    if opt.campaign_save and opt.scenario != "campaign":
        parser.error("--campaign-save requires --scenario campaign")
    if opt.save_at is not None and (opt.scenario != "campaign" or opt.campaign_save
                                    or not 1 <= opt.save_at <= opt.steps):
        parser.error("--save-at needs an in-range campaign tick and a fresh slot without --campaign-save")
    if opt.campaign_reload and not opt.campaign_save and opt.save_at is None:
        parser.error("--campaign-reload requires --campaign-save or --save-at")
    if opt.trace_uid and (not opt.world_streams or any(not 1 <= i < 2**31 for i in opt.trace_uid)):
        parser.error("--trace-uid needs a positive callback number and --world-streams")
    if opt.encounter:
        when, enemy, limit = opt.encounter
        if (opt.scenario != "campaign" or not re.fullmatch(r"[A-Za-z0-9._-]+", enemy)
                or not when.isdecimal() or not 1 <= int(when) <= opt.steps
                or not limit.isdecimal() or not 1 <= int(limit) <= 10_000_000):
            parser.error("--encounter needs a valid campaign tick, enemy variant ID and a positive battle limit")
    if opt.move and opt.scenario != "campaign":
        parser.error("--move requires --scenario campaign")
    check_moves(parser, opt.move, opt.steps)
    if not 0 <= opt.trace_rng <= opt.steps:
        parser.error("--trace-rng must be in [0, steps]")
    if opt.scenario == "campaign" and (opt.trace_state or opt.trace_streams or opt.final_state or opt.trace_rng_sites) and not opt.encounter:
        parser.error("Campaign combat traces require --encounter")
    if opt.scenario == "campaign" and opt.texture and not opt.encounter:
        parser.error("--texture requires a combat scenario or a campaign encounter")
    if opt.scenario == "campaign" and (opt.trace_facing or opt.trace_rng or opt.orders or opt.held_input or opt.defer_arcs
                                       or opt.add_ship or opt.contours != "off" or opt.contrails != "engine"):
        parser.error("trace-rng, trace-facing, add-ship, orders, held-input, contours, contrails and defer-arcs require a mission")
    if (opt.campaign_command or opt.world_streams or opt.acknowledge_notices) and opt.scenario != "campaign":
        parser.error("--campaign-command, --acknowledge-notices and --world-streams require --scenario campaign")
    if not 0 <= opt.market_tasks <= 2**31 - 1:
        parser.error("--market-tasks must be a non-negative Java int")
    if (opt.market_tasks or opt.trace_market_tasks) and (opt.scenario != "campaign" or opt.profile != "pack"):
        parser.error("AoTD scheduling requires --scenario campaign --profile pack")
    if opt.with_mod and opt.profile == "pack":
        parser.error("--with-mod requires --profile core or mini")
    if opt.scenario == "mixed":
        if opt.profile != "pack" and not {"ApproLight", "blackrock_driveyards"}.issubset(opt.with_mod):
            parser.error("mixed requires the pack or --with-mod ApproLight --with-mod blackrock_driveyards")
        opt.a, opt.b, opt.distance = "AL_scholar_s_Standard", "hammerhead_Balanced", 2400
    if opt.scenario == "splinter":
        if opt.profile == "core" or opt.steps < 180:
            parser.error("splinter requires --profile mini or pack and at least 180 steps")
        opt.distance = 2400
    if not 0 < opt.steps <= 10_000_000:
        parser.error("Expected 1..10000000 steps")
    check_deployment(parser, opt)
    return opt


def smoke_build(builds, key, work, cmd, flags, log):
    # Only the smoke parent holds these bytes. Never collect files from a game process.
    core = work / "starsector-core"
    if key not in builds:
        subprocess.run([*cmd, "compile", *flags], stdout=log, stderr=subprocess.STDOUT, check=True)
        files = [core / "StarsectorPrepatcherHeadless.jar", core / "backend.jar"]
        for directory in ("classes", "nullgl"):
            files.extend((core / directory).rglob("*.class"))
        builds[key] = {p.relative_to(core): p.read_bytes() for p in files}
    else:
        print("Reusing smoke compilation", file=log, flush=True)
        for relative, data in builds[key].items():
            target = core / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)


def run(opt, out, *, builds=None):
    with tempfile.TemporaryDirectory(prefix="stage-", dir=out) as tmp:
        campaign = opt.scenario == "campaign"
        work, mounts, hashes, mods = prepare(opt.game, Path(tmp), opt.profile, campaign, opt.with_mod,
                                              no_stubs=opt.no_stubs)
        props = {"mode": "campaign" if campaign else "combat", "steps": opt.steps, "seed": opt.seed, "a": opt.a, "b": opt.b,
                 "distance": opt.distance, "mapSize": opt.map_size, "scenario": opt.scenario,
                 "imageWorkers": opt.image_workers, "scopedLookup": not opt.control_lookup,
                 "pixelScan": opt.pixel_scan,
                 "controlScratch": opt.control_scratch, "literalCR": opt.literal_cr, "controlMounts": opt.control_mounts,
                 "mountOwners": opt.mount_owners, "suffixMisses": opt.suffix_misses,
                 "contours": opt.contours != "off", "contourVerify": opt.contours == "verify",
                 "contourCompare": opt.contours == "compare",
                 "traceCallers": opt.trace_callers, "strictTick": opt.strict_tick, "cpuTextures": not opt.control_textures, "scene": opt.scene,
                 "traceState": opt.trace_state, "finalState": opt.final_state, "traceFacing": opt.trace_facing, "traceRng": opt.trace_rng,
                 "traceRngSites": opt.trace_rng_sites, "frPluginOrder": opt.fr_plugin_order,
                 "patchlibClasses": opt.patchlib_classes,
                 "tracePluginOrder": opt.trace_rng_sites,
                 "traceStreams": opt.trace_streams, "marketTasks": opt.market_tasks, "traceMarketTasks": opt.trace_market_tasks,
                 "worldStreams": opt.world_streams,
                 "sampleFrames": opt.sample_frames, "liveView": opt.live_view, "liveEffects": opt.live_effects,
                 "liveMagic": opt.live_magic, "liveTrails": opt.live_trails,
                 "specSource": opt.spec_source, "modIndex": opt.mod_index, "relationKeys": opt.relation_keys,
                 "codexLinks": opt.codex_links,
                 "hostility": opt.hostility, "dmodIndex": opt.dmod_index, "demandSources": opt.demand_sources,
                 "gridSnapshot": opt.grid_snapshot, "aiCells": opt.ai_cells,
                 "rayCells": opt.ray_cells != "off", "rayCellsVerify": opt.ray_cells == "verify",
                 "identityRemoval": opt.identity_removal,
                 "rangeSnapshots": opt.range_snapshots,
                 "projectileScan": opt.projectile_scan,
                 "contrails": opt.contrails,
                 "resourceOrder": True, "noHudChecks": True, "captureTextures": bool(opt.texture), "deferArcs": opt.defer_arcs}
        if opt.write_catalog or opt.read_catalog:
            props["imageCatalog"] = "read" if opt.read_catalog else "write"
            if opt.read_catalog:
                shutil.copyfile(opt.read_catalog, work / "image-catalog.in")
        if opt.texture:
            (work / "textures.txt").write_text("".join(item + "\n" for item in opt.texture), encoding="utf-8")
        if opt.campaign_command:
            props["campaignCommands"] = ",".join(opt.campaign_command)
        if opt.trace_uid:
            props["traceUidCallbacks"] = ",".join(map(str, sorted(set(opt.trace_uid))))
        if opt.move:
            props["campaignMoves"] = ";".join(opt.move)
        if opt.encounter:
            when, enemy, limit = opt.encounter
            props.update(encounter=True, encounterTick=int(when), encounterEnemy=enemy, encounterLimit=int(limit))
        if opt.acknowledge_notices:
            props["acknowledgeNotices"] = True
        if opt.ef_station_key:
            props["efStationKey"] = True
        if opt.next_seed:
            props["nextSeeds"] = ",".join(map(str, opt.next_seed))
        if opt.campaign_save or opt.save_at is not None:
            check_empty_saves(work, tmp)
            if opt.save_at is not None:
                props["saveAt"] = opt.save_at
            else:
                props["campaignSave"] = True
            if opt.campaign_reload:
                props["campaignReload"] = True
            if opt.observe_reload:
                props["observeReload"] = True
        stage_deployment(opt, work, hashes)
        for key, path in (("orders", opt.orders), ("held-input", opt.held_input)):
            if path:
                if not path.is_file() or path.stat().st_size > 16 * 1024 * 1024:
                    raise ValueError(f"Expected a {key} file up to 16 MiB")
                target = work / (key + ".tsv")
                shutil.copyfile(path, target)
                hashes[key] = digest(target)
        if opt.no_stubs:
            props["noStubs"] = True
            props["heldInput"] = bool(opt.held_input)
        cores = sorted(os.sched_getaffinity(0))[:4]
        flags = [f"-D{k}={str(v).lower() if isinstance(v, bool) else v}" for k, v in props.items()]
        if opt.sample:
            flags.append("-XX:StartFlightRecording=settings=profile,maxsize=192m,dumponexit=true,filename=../samples.jfr")
        cmd = ["taskset", "-c", ",".join(map(str, cores)), *sandbox(work, mounts, opt.profile)]
        staged = work.parent
        source = [p for tree in ("src", "headless") for p in (staged / tree).rglob("*") if p.is_file()]
        source.append(staged / "jvm.sh")
        hashes["source"] = {str(f.relative_to(staged)): digest(f) for f in sorted(source)}
        if builds is not None:
            # Campaign overlays and mods never enter javac's classpath.
            key = (opt.game, opt.no_stubs, hashes["jdk"], tuple(hashes["classpath"]), tuple(hashes["source"].items()))
        scripts = [HERE / f for f in ("stage.py", "run.py")]
        hashes["source"].update({str(f.relative_to(HERE)): digest(f) for f in sorted(scripts)})
        metadata = dict(profile=opt.profile, mods=len(mods), options=props, hashes=hashes, cores=cores, sample=opt.sample)
        (out / "run.json").write_text(json.dumps(metadata, indent=2, ensure_ascii=False) + "\n")
        print(f"Starting {opt.profile} ({len(mods)} mods), {opt.steps} ticks", flush=True)
        with (out / "build.log").open("w") as stream:
            launch = "simulation"
            if builds is not None:
                smoke_build(builds, key, work, cmd, flags, stream)
                launch = "prepared"
            result = subprocess.run([*cmd, launch, *flags], stdout=stream, stderr=subprocess.STDOUT)
        for file in ("simulation.log", "original.log", "scene.tsv", "sector.tsv", "state.tsv", "frames.tsv", "view.hlv", "world-streams.tsv", "order.txt", "samples.jfr",
                     "tmp/loaded-mods.tsv", "tmp/loaded-jars.tsv", "textures.txt", "image-catalog.bin"):
            src = work / file
            if src.is_file() and src.resolve().is_relative_to(work):
                shutil.move(src, out / src.name)
        if opt.texture and (work / "textures").is_dir():
            if (work / "textures").is_symlink():
                raise ValueError("Unexpected texture directory")
            for src in (work / "textures").iterdir():
                if (src.is_symlink() or not src.is_file() or src.resolve().parent != work / "textures"
                        or not re.fullmatch(r"[1-9]\d*\.txr|(?:(?:live|late)-)?index\.tsv|missing\.txt", src.name)):
                    raise ValueError(f"Unexpected texture artifact {src.name}")
            (work / "textures").rename(out / "textures")
        for index in range(2, 2 + len(opt.next_seed)):
            relative = f"battle-{index}"
            directory = work / relative
            if not directory.is_dir():
                break
            if directory.is_symlink() or directory.resolve().parent != work:
                raise ValueError(f"Unexpected run directory {relative}")
            (out / relative).mkdir()
            for name in ("scene.tsv", "state.tsv", "frames.tsv", "view.hlv"):
                item = directory / name
                if item.is_file() and not item.is_symlink():
                    shutil.move(item, out / relative / name)
        log = out / "simulation.log"
        if not log.is_file():
            raise RuntimeError((out / "build.log").read_text(errors="replace")[-2400:])
        text = log.read_text(errors="replace")
        if opt.no_stubs and result.returncode == 0:
            verify_original(text, (out / "original.log").read_text())
        for line in text.splitlines():
            if line.startswith(("[Probe]", "[Timing]", "[Campaign]", "[Encounter]", "[Live] PASS", "IMPACT end", "[Scene]", "[Sampler]", "[Hostility]")):
                print(line[:280])
        if result.returncode or "[Probe] PASS" not in text or "JAVA27_STANDARD" not in text:
            print(text[-2400:])
            raise RuntimeError(f"Simulation exited with status {result.returncode}. See {log}")
        if opt.save_at is not None and (text.count("[Checkpoint] save verified before=1 after=1 failed=0 format=") != 1
                                        or text.count(f"[Checkpoint] tick={opt.save_at} ") != 1):
            raise RuntimeError(f"Quicksave was not verified. See {log}")
        if opt.campaign_save and text.count("[Campaign] initial save verified before=1 after=1 failed=0 format=") != 1:
            raise RuntimeError(f"Initial campaign save was not verified. See {log}")
        if opt.campaign_reload:
            reports = [line for line in text.splitlines()
                       if line.startswith(("[Campaign] reload verified ", "[Campaign] reload observed "))]
            expected = (["[Campaign] reload verified beforePlugins loading=true",
                         "[Campaign] reload observed callbacks=1 loading=false"] if opt.observe_reload else
                        ["[Campaign] reload verified callbacks=1 loading=false"])
            if len(reports) != len(expected) or any(not line.startswith(prefix + " systems=")
                                                   for line, prefix in zip(reports, expected)):
                raise RuntimeError(f"Incomplete campaign reload. See {log}")
        if re.search(r"^\[StarsectorPrepatcher\].*\[ERROR\]", text, re.M):
            raise RuntimeError(f"Prepatcher error. See {log}")


def main(argv=None, *, builds=None):
    opt = arguments(argv)
    out = opt.out or HERE / ".build"
    out = out.expanduser().resolve()
    if out.is_relative_to(opt.game):
        raise SystemExit("Keep simulation output outside the installation")
    out.mkdir(exist_ok=not opt.out, parents=True)
    if not opt.out:
        out = Path(tempfile.mkdtemp(prefix=opt.profile + "-", dir=out))
    print("Output", out, flush=True)
    run(opt, out, builds=builds)


if __name__ == "__main__":
    main()
