"""Adversarial records for the same parser used by the live-JVM comparison."""
from contextlib import redirect_stdout
from io import BytesIO, StringIO
import json
import os
from pathlib import Path
import struct
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

from replay import FIELDS, bits, compare, compare_battle, event_seed, mix, parts, sampled, scene, states, stream_trace, validate_battle
from sector import STAGES, generators, check_campaign, check_encounter, check_view, random_table, compare_generators

HEADER = "SCENE\t1\t1\t60\nTICK\t0\t0.0\t0\n"
ASSET = "ASSET\t1\tship\t12\t16\t6\t5\n"
SURFACE = "SURFACE\t1\t5\t12\t16\t6\t5\t0\t0\t0.75\t1\n"
SHIP = "SHIP\t1\t0\tship\t0\t0\t0\t0\t90\t10\t0\t0\t0\t90\t0\t12\n"
PREFIX = HEADER + ASSET + SURFACE + SHIP
SHOT = "SHOT\t1\t0\tbullet\t0\t0\t0\t5\t90\n"
MARK = "SPLINTER\t0\t2\t4\t6\t45\t1"
BEAM = "MAGIC\tBEAM\t2\t0.4\t21\t12\t45\t60\t420\t-1\t65535"


def event(number, text, serial=0, source=1, tick=0):
    seed = event_seed(42, tick, source, number, serial)
    if seed >= 1 << 63:
        seed -= 1 << 64
    return f"EVENT\t{tick}\t{source}\t{serial}\t{seed}\t{text}\n"


def end(events=0):
    return f"END\t0\t{events}\n"


class Records(unittest.TestCase):
    def test_device_sources(self):
        from runpy import run_path
        stage = run_path(str(Path(__file__).resolve().parents[1] / "stage.py"))["stage_sources"]
        for original in (True, False):
            with TemporaryDirectory() as work:
                root = Path(work)
                stage(root, original)
                self.assertTrue((root / "src/Monitor.java").is_file())
                for name in ("stubs", "StubBackend.java", "StubSymbols.java", "Counts.java"):
                    self.assertEqual((root / "src" / name).exists(), not original, name)

    def test_native_splinter_boundary(self):
        from runpy import run_path
        impact = run_path(str(Path(__file__).parent / "native/match.py"))["impact"]
        log = (f"IMPACT plugin=data.scripts.plugins.VayraSplinterPlugin originalResourceSHA256={'b'*64}\n"
               "IMPACT start armor=100.0 hp=200.0\n"
               "IMPACT step=122 phase=draw.new time=2.016665 type=HIGH_EXPLOSIVE "
               "armorDamage=25.0 hullDamage=0.0 shield=0.0\n"
               "IMPACT draw=123 afterStep=121 dt=0.016666668 armorBefore=100.0 hpBefore=200.0 "
               "armorAfter=75.0 hpAfter=200.0\n"
               "IMPACT afterAdvance=122 armor=75.0 hp=200.0\n"
               "[Probe] first HE damage at step=122\n"
               "IMPACT end calls=1 armor=75.0 hp=200.0 lostArmor=25.0 lostHP=0.0\n")
        with redirect_stdout(StringIO()):
            self.assertEqual(impact(log, "draw.new", 360)[1], 122)
        for field, altered in (("draw.new", "sim"), ("afterStep=121", "afterStep=122"),
                               ("afterAdvance=122", "afterAdvance=121"), ("calls=1", "calls=2"),
                               ("armorAfter=75", "armorAfter=100"), ("dt=0.016666668", "dt=0.0")):
            with self.assertRaises(ValueError):
                impact(log.replace(field, altered), "draw.new", 360)

    def test_plugin_order(self):
        from replay import plugin_order
        log = "[PluginOrder] size=2\n[Plugin] b.Second\n[Plugin] a.First\n"
        self.assertEqual(plugin_order(log), ["b.Second", "a.First"])
        self.assertEqual(plugin_order("[PluginOrder] size=0\n"), [])
        for bad in ("", log + log, log.splitlines()[0], log + "[Plugin] unexpected\n"):
            with self.assertRaises(ValueError):
                plugin_order(bad)

    def test_graphics_reference_profile(self):
        from runpy import run_path
        root = Path(__file__).resolve().parents[1]
        mini = run_path(str(root / "stage.py"))["MINI"]
        check = run_path(str(root / "tests/native/match.py"))["check_profile"]
        with TemporaryDirectory() as work:
            path = Path(work)
            table = path / "loaded-mods.tsv"
            table.write_text("".join(f"{key}\t{key}\n" for key in sorted(mini)))
            files = {"shaderLib/" + key: "a" * 64 for key in ("GRAPHICS_OPTIONS.ini", "data/config/LunaSettings.csv")}
            sim = dict(profile="mini", mods=len(mini), hashes={"configured": files})
            ref = dict(sim, hashes={"fr-linux.jar": "b" * 64, "configured": dict(files)}, options={"frTest": True})
            check(path, sim, ref, True)
            larger = [dict(record, mods=len(mini) + 1) for record in (sim, ref)]
            table.write_text(table.read_text() + "additional\tpath\n")
            check(path, *larger, True, ["additional"])
            for wrong in ([], ["other"]):
                with self.assertRaises(ValueError):
                    check(path, *larger, True, wrong)
            table.write_text("".join(f"{key}\t{key}\n" for key in sorted(mini)))
            for other, original in [(ref, False), (dict(ref, profile="core"), True),
                                    (dict(ref, options={"frTest": False}), True),
                                    (dict(ref, hashes=sim["hashes"]), True)]:
                with self.assertRaises(ValueError):
                    check(path, sim, other, original)
            ref["hashes"]["configured"].pop("shaderLib/GRAPHICS_OPTIONS.ini")
            with self.assertRaises(ValueError):
                check(path, sim, ref, True)
            files.pop("shaderLib/GRAPHICS_OPTIONS.ini")
            with self.assertRaises(ValueError):
                check(path, sim, ref, True)

    def test_original_lwjgl(self):
        from runpy import run_path
        verify = run_path(str(Path(__file__).resolve().parents[1] / "stage.py"))["verify_original"]
        log = ("[Probe] Original LWJGL class bytes checked=14 stub counters unavailable\n"
               "[Probe] no native LWJGL/GL mappings at exit\n")
        events = ("Initializing 'Boot'\nInitializing 'org/lwjgl/util/vector/Vector2f'\n"
                  "Initializing 'org/lwjgl/opengl/GL11'(no method)\nLoaded library /jdk/lib/libinstrument.so\n"
                  "Initializing 'OriginalClasses$Checked'\n")
        verify(log, events)
        for bad_log, bad_events in [
                (log.replace("checked=14", "checked=0"), events),
                (log + "[Probe] setup GL=0 Display=0 Sys=0 input=0\n", events),
                (log + "[Call] advance Keyboard.isKeyDown 1800\n", events),
                (log + "[Origin] advance Mouse.getNativeCursor [test.Input.advance@3]\n", events),
                (log, ""), (log, events.replace("libinstrument", "unknown")),
                (log, events.split("Initializing 'OriginalClasses$Checked'")[0]),
                (log, events + "Loaded library /tmp/liblwjgl64.so"),
                (log, events + "Failed to find JNI_OnLoad_lwjgl64 in library"),
                (log, events + "Initializing 'org/lwjgl/input/OpenGLPackageAccess'"),
                (log, events + "Initializing 'org/lwjgl/opengl/Display'"),
                (log, events + "Initializing 'org/lwjgl/Sys'"),
                (log, events + "Loaded library /tmp/libGL.so"),
                (log, events + "Failed to find Java_org_lwjgl_opengl_CallbackUtil_getDebugCallbackKHR")]:
            with self.assertRaises(ValueError):
                verify(bad_log, bad_events)

    def test_profile_subset(self):
        from runpy import run_path
        stage = run_path(str(Path(__file__).resolve().parents[1] / "stage.py"))
        select = stage["select_mods"]
        minimal = sorted(stage["MINI"])
        ids = ["first", *minimal, "other", "last"]
        (self.root / "enabled_mods.json").write_text(json.dumps({"enabledMods": ids}))
        for mid in [*ids, "disabled"]:
            folder = self.root / mid
            folder.mkdir()
            (folder / "mod_info.json").write_text(f'{{\n"id": "{mid}"\n}}')
        extra = ["last", "first"]
        self.assertEqual(list(select(self.root, "mini", extra)), ["first", *minimal, "last"])
        core = select(self.root, "core", extra)
        self.assertEqual(list(core), ["first", stage["PP"], "last"])
        self.assertEqual(core[stage["PP"]], stage["PROJECT"])
        self.assertEqual(list(select(self.root, "pack")), ids)
        for profile, requested in (("pack", extra), ("mini", ["disabled"]), ("core", ["unknown"])):
            with self.assertRaises(ValueError):
                select(self.root, profile, requested)

    def test_slow_consumer(self):
        source = [(bits(float(i)), i, i + 1) for i in range(12)]
        header = "first\tlast\tlostTicks\tlostSignals\tsignals\tpreviousElapsed\telapsed\trng\n"
        first = "0\t1\t0\t0\t3\t0.0\t1.0\t1\n"
        tail = "4\t11\t2\t7\t68\t3.0\t11.0\tb\n"
        log = "[Sampler] samples=2 received=10 missed=2 signals=71 lost=7"
        with TemporaryDirectory() as work:
            path = Path(work) / "frames.tsv"
            path.write_text(header + first + tail)
            self.assertEqual(list(sampled(source, path, log)), [item[:2] for item in source])
            self.assertEqual(len(list(sampled([(None, None)] * 12, path, log))), 12)
            for bad in ("", tail.replace("68", "69"), tail.replace("7", "6"), tail.replace("3.0", "1.0"),
                        tail.replace("4\t11", "3\t11"), tail.replace("b", "c"), tail + tail):
                path.write_text(header + first + bad)
                with self.assertRaises(ValueError):
                    list(sampled(source, path, log))

    def test_live_without_archive(self):
        opts = dict(scenario="campaign", scene=False, traceState=False, sampleFrames=8,
                    liveView=True, seed=42, steps=11)
        run = dict(profile="core", mods=1)
        log = "[Sampler] samples=2 received=10 missed=2 signals=71 lost=7"
        index = ("first\tlast\tlostTicks\tlostSignals\tsignals\tpreviousElapsed\telapsed\trng\n"
                 "0\t1\t0\t0\t3\t0.0\t1.0\t1\n"
                 "4\t11\t2\t7\t68\t3.0\t11.0\tb\n")
        with TemporaryDirectory() as work, redirect_stdout(StringIO()) as output:
            root = Path(work)
            (root / "frames.tsv").write_text(index)
            with self.assertRaises(FileNotFoundError):
                validate_battle(run, root, opts, log)
            for tick, elapsed, rng in ((10, 11., 11), (11, 10., 11), (11, 11., 10), (11, 11., 11)):
                raw = struct.pack("<4sIifQ4I", b"HLV1", 40, tick, elapsed, rng, 0, 0, 0, 0)
                (root / "view.hlv").write_bytes(raw)
                if (tick, elapsed, rng) != (11, 11., 11):
                    with self.assertRaises(ValueError):
                        validate_battle(run, root, opts, log)
            validate_battle(run, root, opts, log)
            self.assertIn("no physics trace", output.getvalue())
            for bad in (index.replace("11.0", "0.5"), index.replace("3.0", "0.9"),
                        index.replace("2\t7", "1\t7"), index.replace("2\t7", "2\t6")):
                (root / "frames.tsv").write_text(bad)
                with self.assertRaises(ValueError):
                    validate_battle(run, root, opts, log)

    def test_live_effects(self):
        from view import HEADER as record, WINDOW, ARC, check
        opts = dict(scenario="combat", scene=False, traceState=False, sampleFrames=8,
                    liveView=True, liveEffects=True, seed=42, steps=3)
        run = dict(profile="core", mods=1)
        log = "[Sampler] samples=2 received=3 missed=1 signals=3 lost=1"
        index = ("first\tlast\tlostTicks\tlostSignals\tsignals\tpreviousElapsed\telapsed\trng\n"
                 "0\t0\t0\t0\t1\t0\t0\t0\n2\t3\t1\t1\t2\t0.1\t0.3\t3\n")
        text = "ARC\t1\t2\t3\t4\t-1\t0\t7\t1\t0\t1\t1"
        arc = ARC.pack(2, .2, event_seed(42, 2, 0, 9, 0), 1, 2, 3, 4, 0xffffffff, 0, 7, 1, 0, 1, 1, 0)
        head = record.pack(b"HLV3", 144, 3, .3, 3, 0, 0, 0, 0)
        frame = head + WINDOW.pack(0, 2, .1, 1, 2, 4, 1) + arc
        plain = record.pack(b"HLV1", 40, 3, .3, 3, 0, 0, 0, 0)

        def changed(offset, fmt, value):
            data = bytearray(frame)
            struct.pack_into("<" + fmt, data, offset, value)
            return data

        with TemporaryDirectory() as work, redirect_stdout(StringIO()):
            root = Path(work)
            (root / "frames.tsv").write_text(index)

            def verify(data, **updates):
                (root / "view.hlv").write_bytes(data)
                validate_battle(run, root, opts | updates, log)

            verify(frame)
            with self.assertRaises(ValueError):
                verify(frame, liveEffects=False)
            for bad in (plain, changed(40, "I", 1), changed(44, "i", 1), changed(48, "f", .11),
                        changed(56, "Q", 1), changed(64, "Q", 5), changed(72, "Q", 2),
                        changed(84, "f", float("nan")), changed(84, "f", .3), changed(140, "I", 1)):
                with self.assertRaises(ValueError):
                    verify(bad)
            trace = "\t".join(FIELDS) + "\n"
            trace += "".join(f"{i}\t{bits(i / 10):x}\t{i}\t0\t0\t0\t0\t0\t0\n" for i in range(4))
            (root / "state.tsv").write_text(trace)
            verify(frame, traceState=True)
            with self.assertRaisesRegex(ValueError, "Invalid live effect"):
                verify(changed(84, "f", .21), traceState=True)
            archive = root / "scene.tsv"
            archive.write_text(HEADER + event(8, BEAM) + end(1)
                               + "TICK\t1\t0.1\t1\n" + event(9, text, source=0, tick=1) + "END\t1\t1\n"
                               + "TICK\t2\t0.2\t2\n" + event(9, text, source=0, tick=2) + "END\t2\t1\n"
                               + "TICK\t3\t0.3\t3\n" + event(8, BEAM, tick=3) + "END\t3\t1\n")
            verify(frame, scene=True)
            initial = record.pack(b"HLV3", 80, 0, 0, 0, 0, 0, 0, 0) + WINDOW.pack(0, 0, 0, 0, 0, 1, 0)
            self.assertEqual(check(archive, BytesIO(initial + frame)), 2)
            prior = record.pack(b"HLV3", 144, 2, .2, 2, 0, 0, 0, 0) + WINDOW.pack(0, 2, .1, 1, 2, 3, 1) + arc
            self.assertEqual(check(archive, BytesIO(initial + prior + frame)), 3)
            log = log.replace("samples=2", "samples=3")
            (root / "frames.tsv").write_text(index.rsplit("\n", 2)[0] + "\n"
                + "2\t2\t1\t1\t1\t0.1\t0.2\t2\n3\t3\t0\t0\t1\t0.2\t0.3\t3\n")
            verify(frame, scene=True)
            for bad in (changed(88, "Q", 0), changed(96, "f", 2)):
                with self.assertRaisesRegex(ValueError, "Different live view"):
                    verify(bad, scene=True)

    def test_live_sprite_clock(self):
        from view import HEADER as record, WINDOW, TAG, FIELDS as payloads, committed
        clocks = {i: bits(i / 60) for i in range(4)}

        def verify(start, times, prior=False):
            sprite = payloads[8].pack(0, 0, 150, 150, 0, 0, 0, 0, .05, start, 0xffffffff, 31)
            history = b""
            if prior:
                # Keep the window open through the silent second tick.
                old = payloads[8].pack(0, 0, 150, 150, 0, 0, 0, 0, .5, 0, 0xffffffff, 31)
                history = TAG.pack(1, 1 / 60, 1, 0, 8, len(old)) + old
            n = 2 if prior else 1
            body = WINDOW.pack(1, 1, 0, n, 0, n, n) + history + TAG.pack(3, 3 / 60, 1, 0, 8, len(sprite)) + sprite
            data = record.pack(b"HLV5", record.size + len(body), 3, 3 / 60, 0, 0, 0, 0, 0) + body
            if prior:
                body = WINDOW.pack(1, 1, 0, 1, 0, 1, 1) + history
                data = record.pack(b"HLV5", record.size + len(body), 2, 2 / 60, 0, 0, 0, 0, 0) + body + data
            self.assertEqual(len(list(committed(BytesIO(data), times))), n)

        verify(2 / 60, clocks)
        verify(2 / 60, {2: None, 3: clocks[3]})
        with self.assertRaisesRegex(ValueError, "Invalid live sprite start time"):
            verify(.01, clocks)
        verify(2 / 60, None, prior=True)
        with self.assertRaisesRegex(ValueError, "Invalid live sprite start time"):
            verify(.04, None, prior=True)

    def test_live_debris(self):
        from view import HEADER as record, WINDOW, check
        head = record.pack(b"HLV4", 224, 0, 0, 0, 0, 0, 0, 0) + WINDOW.pack(0, 0, 0, 2, 0, 2, 2)
        hit = struct.pack("<ifQ7f20xII", 0, 0, event_seed(42, 0, 0, 4, 0), 1, 2, 3, 4, 5, 6, 7, 0, 4)
        burst = struct.pack("<ifQ4fIi5fiII", 0, 0, event_seed(42, 0, 0, 5, 0), 1, 2, 3, 4, 2, 3, 4, 5, 6, 7, 8,
                            1234, 0, 5)
        with TemporaryDirectory() as work:
            archive = Path(work) / "scene.tsv"
            archive.write_text(HEADER + event(4, "DEBRIS\t1\t2\t3\t4\t5\t6\t7", source=0)
                               + event(5, "BURST\t1\t2\t3\t4\tLARGE\t3\t4\t5\t6\t7\t8\t1234", source=0) + end(2))
            self.assertEqual(check(archive, BytesIO(head + hit + burst)), 1)
            for offset in (53, 124, 148, 184, 212, 216):
                data = bytearray(head + hit + burst)
                data[offset] ^= 1
                with self.assertRaises(ValueError):
                    check(archive, BytesIO(data))

    def test_battle_lifetimes(self):
        opts = dict(steps=123, seed=-1, nextSeeds="82,-1")
        log = "".join(f"[Battle] begin index={i} seed={seed}\n"
                      f"[Streams] 0\ncalls CombatEngine.advance={123*i} visualOrTraverse=0\n"
                      f"[Battle] end index={i} seed={seed}\n"
                      for i, seed in enumerate((-1, 82, -1), 1))
        directory = Path("series")
        runs = list(parts(directory, opts, log))
        self.assertEqual([(p.name, arg["seed"]) for p, arg, section in runs],
                         [("series", -1), ("battle-2", 82), ("battle-3", -1)])
        for bad in (log[:-7], log.replace("begin index=2", "begin index=1"),
                    log.replace("end index=2", "begin index=2"), log.replace("seed=82", "seed=81"),
                    log.replace("advance=246", "advance=123"), log.replace("visualOrTraverse=0", "visualOrTraverse=1"),
                    "[Streams] 1\n" + log, log + "[Streams] 1\n"):
            with self.assertRaises(ValueError):
                list(parts(directory, opts, bad))

    def test_sector(self):
        snapshots = "".join(f"[Generators] n={n} stage={stage} owner=CampaignSetup$1 systems={n-1} procgen=0 "
                            f"names=f shape=bc stars=a starRng=123 lazyFloat={n} lazyInt=0\n"
                            for n, stage in enumerate(STAGES, 1))
        record = generators(snapshots)
        with redirect_stdout(StringIO()):
            self.assertTrue(compare_generators(record, record))
            self.assertFalse(compare_generators(record, generators(snapshots.replace("stars=a", "stars=b"))))
        for bad in (snapshots.replace("n=2", "n=3"), snapshots.replace("names=f", "names=n"),
                    snapshots.replace("stage=procgen", "stage=generate"), snapshots.replace("procgen=0", "procgen=1"),
                    snapshots.replace("CampaignSetup$1", "Unit"), snapshots.replace("lazyFloat=7", "lazyFloat=0"),
                    "".join(snapshots.splitlines(keepends=True)[:5])):
            with self.assertRaises(ValueError):
                generators(bad)
        plan = {"steps": 1, "seed": 123}
        log = "".join(f"[Campaign] stage={stage} seed=123 ccSeed=123\n"
                      for stage in ("onNewGame", "onNewGameAfterProcGen", "onGameLoad"))
        row = "elapsedMs=144000 generation=3 groups=1 ticks=1 inputs=2 full=1\n"
        log += "[Campaign] reached onGameLoad before initial save\n"
        log += "[Campaign] generation complete, isGeneratingNewGame=false\n"
        log += "[Campaign] systems=7 markets=1 ships=2\n[Campaign] " + row
        log += "[Campaign] stop=limit awaitingInput=false paused=false dialog=null plugin=none " + row
        self.assertEqual(len(check_campaign(log, plan)), 3)
        save = ("[Campaign] beforeGameSave isGeneratingNewGame=true\n"
                "[Campaign] afterGameSave isGeneratingNewGame=true\n"
                "[Campaign] initial save verified before=1 after=1 failed=0 format=zip bytes=100 descriptor=9\n")
        marker = "[Campaign] generation complete"
        saved = log.replace(marker, save + marker)
        with_save = dict(plan, campaignSave=True)
        for fmt in ("zip", "xml", "zstd"):
            self.assertEqual(check_campaign(saved.replace("format=zip", f"format={fmt}"), with_save),
                             check_campaign(log, plan))
        with self.assertRaises(ValueError):
            check_campaign(saved, plan)
        active = dict(plan, saveAt=1)
        checkpoint = ("[Checkpoint] beforeGameSave isGeneratingNewGame=false\n"
                      "[Checkpoint] afterGameSave isGeneratingNewGame=false\n"
                      "[Checkpoint] save verified before=1 after=1 failed=0 format=zstd bytes=100 descriptor=9\n"
                      "[SaveMarkets] steps=2 runs=1 flushed=1 pending=0 errors=0\n"
                      "[Checkpoint] tick=1 elapsedMs=144000 inputs=2 fullBefore=0 fullAfter=1\n")
        mark = "[Campaign] elapsedMs="
        live = log.replace(mark, checkpoint + mark)
        self.assertIn("checkpoint tick=1", check_campaign(live, active)[-3])
        for bad in (log, log + checkpoint, live + checkpoint, live.replace("tick=1 ", "tick=2 "),
                    live.replace("afterGameSave", "beforeGameSave"), live.replace("bytes=100", "bytes=0"),
                    live.replace("failed=0", "failed=1"), live.replace("fullBefore=0", "fullBefore=2"),
                    live.replace("pending=0", "pending=1"), live.replace("runs=1", "runs=3"),
                    live.replace("fullAfter=1", "fullAfter=2"), live.replace("144000 inputs", "144001 inputs"),
                    live.replace("inputs=2 fullBefore", "inputs=3 fullBefore"), live.replace("false", "true", 2),
                    live.replace(mark, "[Campaign] move=1 x=00000000 y=00000000\n" + mark)):
            with self.assertRaises(ValueError):
                check_campaign(bad, active)
        with self.assertRaises(ValueError):
            check_campaign(live, plan)
        for bad in (log, log + save, saved.replace("failed=0", "failed=1"), saved.replace("bytes=100", "bytes=0"),
                    saved.replace("afterGameSave", "beforeGameSave"), saved.replace("format=zip", "format=?")):
            with self.assertRaises(ValueError):
                check_campaign(bad, with_save)
        reload_options = dict(with_save, campaignReload=True)
        reload_log = ("[Campaign] reload reset hasInstance=false\n"
                      "[Campaign] reload onGameLoad newGame=false loading=true\n"
                      "[Campaign] reload verified callbacks=1 loading=false systems=7 markets=1 ships=2 "
                      "timestamp=0 credits=12badbad x=00000000 y=00000000\n")
        reloaded = saved.replace("[Campaign] systems=", reload_log + "[Campaign] systems=")
        self.assertIn("reload verified", check_campaign(reloaded, reload_options)[1])
        resume = dict(active, campaignReload=True)
        sequence = ("[Resume] leaving generation=3 groups=1 ticks=1 inputs=2 full=1\n" +
                    reload_log.replace("x=00000000", "x=3f800000")
                    .replace("[Campaign] reload verified",
                             "[ResumeMotion] before=40000000,00000000 velocity=42700000,00000000 "
                             "module=3f800000,00000000\n[Campaign] reload verified") +
                    "[Resume] claimed generation=6 groups=1 ticks=1 inputs=2 full=1\n")
        restored = live[:live.index("[Campaign] stop=")] + sequence + live[live.index("[Campaign] stop="):].replace(
            "generation=3", "generation=6")
        self.assertIn("claimed generation=6", check_campaign(restored, resume)[-2])
        for bad in (live, restored + sequence, restored.replace("claimed generation=6", "claimed generation=3"),
                    restored.replace("leaving generation=3", "leaving generation=4"),
                    restored.replace("ticks=1 inputs=2 full=1\n[Campaign] stop", "ticks=1 inputs=1 full=1\n[Campaign] stop"),
                    restored.replace("x=3f800000", "x=3f800001"), restored.replace("module=3f800000", "module=3f000000"),
                    restored.replace("velocity=42700000", "velocity=42710000"), restored.replace("before=4", "before=5")):
            with self.assertRaises(ValueError):
                check_campaign(bad, resume)
        with self.assertRaises(ValueError):
            check_campaign(restored, active)
        for bad in (saved, saved + reload_log, reloaded.replace("callbacks=1", "callbacks=2"),
                    reloaded.replace("ships=2 timestamp", "ships=3 timestamp"), reloaded.replace("credits=12", "credits=gg")):
            with self.assertRaises(ValueError):
                check_campaign(bad, reload_options)
        with self.assertRaises(ValueError):
            check_campaign(reloaded, with_save)
        notice = ("[Campaign] message step=1 notice=true text=Information\n"
                  "[Campaign] command=confirm-message step=1 dialogBefore=MESSAGE_WITH_ACTION "
                  "dialogAfter=null paused=false notice=true\n")
        notice_log = log.replace("[Campaign] stop=", notice + "[Campaign] stop=")
        with_notice = dict(plan, acknowledgeNotices=True)
        self.assertIn("command=confirm-message", check_campaign(notice_log, with_notice)[2])
        for bad in (notice_log.replace("notice=true text=", "notice=false text="),
                    notice_log.replace("step=1 notice", "step=0 notice"),
                    notice_log.replace("command=confirm-message", "command=cancel-message")):
            with self.assertRaises(ValueError):
                check_campaign(bad, with_notice)
        with self.assertRaises(ValueError):
            check_campaign(notice_log, plan)
        for bad in (log.replace("groups=1", "groups=0"), log.replace("144000", "144001"),
                    log.replace("ccSeed=123", "ccSeed=1"), log.replace("awaitingInput=false", "awaitingInput=true"),
                    log.replace("isGeneratingNewGame=false", "isGeneratingNewGame=true")):
            with self.assertRaises(ValueError):
                check_campaign(bad, plan)
        with TemporaryDirectory() as work:
            path = Path(work) / "world-streams.tsv"
            header = "phase\tmethod\tcalls\tdigest\n"
            stream = "generation\tA.f\t2\tf\n"
            path.write_text(header + stream)
            info = "[Campaign] independent random streams generation=1 simulation=0\n"
            self.assertEqual(random_table(path.parent, info), {("generation", "A.f"): (2, "f")})
            path.write_text(header + stream + stream.replace("generation", "reload"))
            extra = info + "[Campaign] reload random streams=1\n"
            self.assertEqual(random_table(path.parent, extra, True)["reload", "A.f"], (2, "f"))
            with self.assertRaises(ValueError):
                random_table(path.parent, info, True)
            with self.assertRaises(ValueError):
                random_table(path.parent, extra)
            for content in ("", stream + stream, stream.replace("A.f", ""), stream.replace("2", "0")):
                path.write_text(header + content)
                with self.assertRaises(ValueError):
                    random_table(path.parent, info)

    def test_encounter(self):
        opts = dict(encounter=True, encounterTick=9, encounterLimit=81)
        log = ("[Encounter] begin before=9 timestamp=-100 player=2 enemy=1\n"
               "[Encounter] deploy live=3 paused=false map=18000.0 x 18000.0\n"
               "[Probe] RNG v13 seed=1111 fingerprint=0123456701234567 classes=27 draws ID=4\n"
               "[Encounter] result playerWon=true ownDisabled=1 ownDestroyed=0 disabled=0 destroyed=1\n"
               "[Encounter] returned steps=81 timestamp=-100 callbacks=1 player=1 enemy=0 paused=false\n")
        self.assertEqual(len(check_encounter(log, opts, 9)), 5)
        with self.assertRaises(ValueError):
            check_encounter(log, {}, 9)
        for old, new in (("callbacks=1", "callbacks=2"), ("-100 callbacks", "-99 callbacks"),
                         ("steps=81", "steps=82"), ("destroyed=1", "destroyed=0"),
                         ("ownDisabled=1", "ownDisabled=0"), ("player=1", "player=0"), ("paused=false", "paused=true"),
                         ("before=9", "before=8"), ("fingerprint=", "fault="), ("returned", "begin")):
            with self.assertRaises(ValueError):
                check_encounter(log.replace(old, new), opts, 9)

    def test_strategic_view(self):
        events = ["systems=1 markets=1 ships=2", "command=resume step=0 dialogBefore=null dialogAfter=null paused=false",
                  "elapsedMs=144000 ticks=1 inputs=2 full=1",
                  "stop=limit ticks=1 inputs=2 full=1 paused=false dialog=null plugin=none"]
        world = ("SECTOR\t1\t60\t144000\n"
                 "FRAME\t0\t0\tinitial\t0\tPAUSE\ttrue\t-\t-\t0\t0\t1\t1\nPLAYER\n"
                 "SYSTEM\t0\t=A%25a\ttrue\t0.0\t5.0\n"
                 "MARKET\t0\t=id\t=M\t=A%25a\t=f\t4\tfalse\ttrue\nEND\t0\n"
                 "FRAME\t1\t0\tresume\t0\tREADY\tfalse\t-\t-\t0\t0\t1\t1\nPLAYER\nEND\t1\n"
                 "FRAME\t2\t1\tadvance\t144000\tREADY\tfalse\t-\t-\t2\t1\t1\t0\n"
                 "PLAYER\t=A%25a\t0\t0\t1\t2\t90\nEND\t2\n")
        with TemporaryDirectory() as work:
            path = Path(work) / "sector.tsv"
            path.write_text(world)
            self.assertEqual(check_view(path, events), 3)
            ship = "MEMBER\t0\t=member\t=type\t=loadout\t0.5\t0.75\n"
            extended = world.replace("SECTOR\t1", "SECTOR\t2").replace("90\n", "90\t232\t1\n" + ship)
            path.write_text(extended)
            self.assertEqual(check_view(path, events), 3)
            fleet = (extended.replace("SECTOR\t2", "SECTOR\t3").replace("232\t1", "232\t106\t1")
                     .replace("0.75\n", "0.75\t=hull\t2\t=permanent\t=dmod\n"))
            path.write_text(fleet)
            self.assertEqual(check_view(path, events), 3)
            for bad in (fleet.replace("106", "-1"), fleet.replace("=hull", "hull"), fleet.replace("=dmod", "-"),
                        fleet.replace("=dmod", "=permanent"), fleet.replace("\t=dmod", "")):
                path.write_text(bad)
                with self.assertRaises(ValueError):
                    check_view(path, events)
            for bad in (extended.replace(ship, ""), extended.replace("232", "inf"),
                        extended.replace("0.75", "NaN"), extended.replace("MEMBER\t0", "MEMBER\t1"),
                        extended.replace("=loadout", "loadout")):
                path.write_text(bad)
                with self.assertRaises(ValueError):
                    check_view(path, events)
            for bad in (world[:-3], world.replace("resume", "advance"), world.replace("SYSTEM\t0", "SYSTEM\t1"),
                        world.replace("%25", "%FF"), world.replace("5.0", "NaN"),
                        world.replace("144000\tREADY", "100\tREADY"), world.replace("PAUSE", "MENU"),
                        world.replace("READY\tfalse", "READY\ttrue"), world.replace("resume\t0", "resume\t1")):
                path.write_text(bad)
                with self.assertRaises(ValueError):
                    check_view(path, events)
            path.write_text(world)
            for old, new in (("markets=1", "markets=2"), ("dialogBefore=null", "dialogBefore=INTERACTION"),
                             ("dialogAfter=null", "dialogAfter=FACTION_CONFIG"), ("plugin=none", "plugin=missing"),
                             ("paused=false", "paused=true"), ("elapsedMs=144000 ticks=1 inputs=2",
                                                               "elapsedMs=144000 ticks=1 inputs=3")):
                with self.assertRaises(ValueError):
                    check_view(path, [line.replace(old, new) for line in events])

    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def decode(self, text):
        path = self.root / "scene.tsv"
        path.write_text(text)
        with redirect_stdout(StringIO()):
            return list(scene(path, 42))

    def test_commit_and_lifetimes(self):
        body = PREFIX + event(6, MARK) + event(7, "DROP") + event(8, BEAM) + end(3)
        self.assertEqual(self.decode(body), [(0, 0)])
        for bad in [body.removesuffix(end(3)), body + end(), body.replace("END\t0\t3", "END\t0\t4"),
                    body.replace(ASSET, ""), body.replace(ASSET, 2 * ASSET), body.replace(SHIP, SHIP * 2),
                    body.replace(SURFACE, 2 * SURFACE), body.replace(SURFACE, ""),
                    body.replace("SPLINTER\t0", "SPLINTER\tnan"),
                    PREFIX + event(7, "DROP") + end(1),
                    PREFIX + event(6, MARK) + event(7, "DROP") + event(7, "DROP", 1) + end(3),
                    PREFIX + event(6, MARK, 1) + end(1), PREFIX + event(7, MARK) + end(1),
                    PREFIX + event(8, BEAM + "\t0") + end(1),
                    PREFIX + event(8, "MAGIC\tUNKNOWN") + end(1),
                    PREFIX + SHOT * 2 + end(), PREFIX + SHOT + end()
                    + "TICK\t1\t0.01\t1\nEND\t1\t0\nTICK\t2\t0.02\t2\n" + SHOT + "END\t2\t0\n"]:
            with self.subTest(case=bad):
                if bad == body.replace(SURFACE, ""):
                    # Texture binding is optional in captures made without decoded pixels.
                    self.assertEqual(self.decode(bad), [(0, 0)])
                else:
                    with self.assertRaises(ValueError):
                        self.decode(bad)

    def test_state_projection(self):
        path = self.root / "state.tsv"
        header = "\t".join(FIELDS) + "\n"
        row = "0\t0\t0\t1\t2\t3\t4\t5\t6\n"
        path.write_text(header + row)
        self.assertEqual(compare(states(path), self.decode(PREFIX + end()), "trace"), 1)
        for bad in [row, header + row * 2, header + row.replace("0\t0\t0", "0\t1\t0"),
                    header + row.replace("0\t0\t0", "0\t0\t-1")]:
            path.write_text(bad)
            with self.assertRaises(ValueError):
                list(states(path))
        with self.assertRaises(ValueError):
            compare([(0, 0)], [], "trace")
        with self.assertRaises(ValueError):
            compare([(0, 0)], [(0, 1)], "trace")

    def test_final_state(self):
        opts = dict(steps=1, seed=7, scenario="combat", scene=False, traceState=False, finalState=True)
        full = dict(opts, traceState=True, finalState=False)
        other = self.root / "other"
        other.mkdir()
        header = "\t".join(FIELDS) + "\n"
        zero = "0\t0\t0\t1\t2\t3\t4\t5\t6\n"
        one = "1\t3c888889\t0\t1\t2\t3\t4\t5\t6\n"
        (other / "state.tsv").write_text(header + zero + one)
        path = self.root / "state.tsv"
        run = dict(mods=1)
        for bad in ("", zero, one + one, one.replace("3c888889", "0")):
            path.write_text(header + bad)
            with self.assertRaises(ValueError):
                validate_battle(run, self.root, opts, "")
        path.write_text(header + one)
        validate_battle(run, self.root, opts, "")
        compare_battle(other, self.root, full, opts, "", "")
        with self.assertRaises(ValueError):
            validate_battle(run, self.root, full, "")
        path.write_text(header + one.replace("\t5\t", "\t9\t"))
        with self.assertRaisesRegex(ValueError, "missile"):
            compare_battle(self.root, other, opts, full, "", "")

    def test_streams(self):
        path = self.root / "simulation.log"
        origin = "[Streams] tick=0 ENGINE=1/e MOD.seed=8/3a\n"
        key = mix(42) ^ mix(15) ^ mix(66)
        path.write_text("unrelated line\n" + origin + "[Streams] tick=1 ENGINE=1/e MOD.seed=8/3a ARC_GEOMETRY=4/f\n")
        trace = list(stream_trace(path, 42))
        self.assertEqual(trace[0], (key, {"ENGINE": (1, 14), "MOD.seed": (8, 58)}))
        self.assertEqual(trace[1][0], key ^ mix(19))
        for bad in ["", "ENGINE=1/e", "ENGINE=1/f MOD.seed=8/3a", "ENGINE=1/e MOD.seed=7/3a",
                    "ENGINE=1/e MOD.seed=8/3a MOD.seed=9/a", "ENGINE=1/e MOD.seed=8/fgh"]:
            with self.subTest(case=bad):
                path.write_text(origin + f"[Streams] tick=1 {bad}\n")
                with self.assertRaises(ValueError):
                    list(stream_trace(path, 42))

    def test_arc(self):
        stroke = "ARC\t0\t1\t2\t3\t-1\t16\t5\t1\t1\t1\t1"
        def append(payload):
            return PREFIX + event(9, payload, source=0) + end(1)
        self.assertEqual(self.decode(append(stroke)), [(0, 0)])
        for bad in [append(stroke + "\t0"), append(stroke.replace("-1", "3.5")),
                    append(stroke.replace("-1", str(2**31))), PREFIX + event(9, stroke) + end(1)]:
            with self.assertRaises(ValueError):
                self.decode(bad)

    def test_exhaust(self):
        begin = "START\t1\t-1\t11\t1.5\t15\t50\t2\tWIDEN\tSMOKE"
        sample = "POINT\t1\t27\t-678\t0\t-5\t0.4"
        stop = "STOP\t1"
        def append(*commands):
            return PREFIX + "".join(event(10, "EXHAUST\t" + t, i, 0) for i, t in enumerate(commands)) + end(len(commands))
        self.assertEqual(self.decode(append(begin, sample, "BREAK\t1", sample, stop)), [(0, 0)])
        for bad in [append(sample), append(begin, begin), append(begin, stop, sample),
                    append(begin, "BREAK\t2"), append(begin, "END\t1"), append(begin, sample + "\t0"),
                    append(begin.replace("SMOKE", "OTHER")), append(begin.replace("-1", "3.5"))]:
            with self.assertRaises(ValueError):
                self.decode(bad)


class NativeReference(unittest.TestCase):
    def test_adapter_inventory(self):
        from native.match import sites
        glow = "com/fs/starfarer/combat/entities/G$Oo"
        row = f"[Site] {glow} <init>(Lcom/fs/starfarer/combat/entities/G;)V 1 engineGlowPhase()D ALOAD_0\n"
        log = f"[Adapter] {glow}\n" + row
        self.assertIn(glow, sites(log, 1))
        for bad in (row, log + log, log + row, log.replace("engineGlowPhase", "draw"), log.removesuffix(row)):
            with self.assertRaises(ValueError):
                sites(bad, 1)
        with self.assertRaises(ValueError):
            sites(log, 2)

    def test_capture(self):
        from native.match import verify_native
        with TemporaryDirectory() as tmp:
            path = Path(tmp)
            opts = dict(steps=12, frTest=True, center=True, split=True, separateRender=True)
            text = ("[Reference] PP=1 FR_AGENT_CHAIN FR=v1\n[Reference] GL=llvmpipe\n"
                    "[Reference] split=true center=true\n[Reference] stars=1\n"
                    "[Reference] jitter=true doubles=0 seeds=1\n"
                    "[Reference] RGB varied=1025 drawnBeforeStep=12\n"
                    "[Reference] steps=12 map=12 draws=13 swaps=13 image=true glError=0 time=0.2\n"
                    "[Reference] PASS\n")
            blank = bytes(1024 * 768 * 3)
            image = blank[:-3075] + b"\x01" * 3075
            for name in ("reference.rgb", "last.rgb"):
                (path / name).write_bytes(image)
            verify_native(path, text, opts)
            for bad in (text.replace("seeds=1", "seeds=0"), text.replace("split=true", "split=false"),
                        text.replace("swaps=13", "swaps=12"), text.replace("drawnBeforeStep=12", "drawnBeforeStep=11"),
                        text.replace("glError=0", "glError=1"), text + "[StarsectorPrepatcher] [ERROR] failed\n"):
                with self.assertRaises(ValueError):
                    verify_native(path, bad, opts)
            for name in ("reference.rgb", "last.rgb"):
                (path / name).write_bytes(blank)
                with self.assertRaises(ValueError):
                    verify_native(path, text, opts)
                (path / name).write_bytes(image)


class LiveReader(unittest.TestCase):
    def test_effect_archive_roots(self):
        from view import HEADER as record, WINDOW, check
        head = record.pack(b"HLV5", record.size + WINDOW.size, 0, 0, 0, 0, 0, 0, 0)
        frame = head + WINDOW.pack(1, 0, 0, 0, 0, 0, 0)
        with TemporaryDirectory() as tmp:
            for name in ("battle-test", "battle-42"):
                root = Path(tmp) / name
                textures = root / "textures"
                textures.mkdir(parents=True)
                (textures / "index.tsv").write_text("31\t1\t1\tfixture.png\n")
                (textures / "31.txr").write_bytes(struct.pack("<4s4I", b"TXR1", 31, 1, 1, 0))
                (root / "battle-2").mkdir()
                for folder in (root, root / "battle-2"):
                    archive = folder / "scene.tsv"
                    archive.write_text(HEADER + end())
                    self.assertEqual(check(archive, BytesIO(frame)), 1)

    def test_atlas_stream(self):
        from view import HEADER as record, check
        from live import upload
        with TemporaryDirectory() as tmp:
            directory = Path(tmp)
            archive = directory / "scene.tsv"
            archive.write_text(HEADER + "END\t0\n")
            materials = directory / "textures"
            materials.mkdir()
            (materials / "index.tsv").write_text("31\t2\t1\tfixture.png\n")
            pixels = struct.pack("<4sIII8B", b"TXR1", 31, 2, 1, *range(8))
            (materials / "31.txr").write_bytes(pixels)
            prefix = struct.pack("<4sIII", b"TXR1", 1, 2, 1) + pixels[16:] + struct.pack("<6I", 1, 31, 0, 0, 2, 1)
            frame = record.pack(b"HLV2", record.size, 0, 0, 0, 0, 0, 0, 0)
            self.assertEqual(upload(directory, frame), prefix)
            script = Path(__file__).resolve().parents[1] / "vulkan" / "live.py"
            options = {"liveView": True, "mode": "combat", "steps": 2}
            (directory / "run.json").write_text(json.dumps({"options": options}))
            (directory / "view.hlv").write_bytes(frame)
            cmd = [sys.executable, "-B", str(script), tmp, "--atlas-only", "--timeout", "2"]
            atlas = subprocess.run(cmd, check=True, capture_output=True, timeout=5)
            self.assertEqual(atlas.stdout, prefix)
            conflict = subprocess.run(cmd + ["--atlas"], capture_output=True, timeout=5)
            self.assertNotEqual(conflict.returncode, 0)
            (directory / "view.hlv").write_bytes(b"HLV1" + frame[4:])
            missing = subprocess.run(cmd, capture_output=True, timeout=5)
            self.assertNotEqual(missing.returncode, 0)
            self.assertIn(b"requires --texture", missing.stderr)
            self.assertEqual(check(archive, BytesIO(prefix + frame), materials), 1)
            self.assertEqual(check(archive, BytesIO(frame)), 1)
            (materials / "live-index.tsv").write_text((materials / "index.tsv").read_text())
            (materials / "index.tsv").write_text("31\t2\t1\tfixture.png\n99\t2\t1\tlate.png\n")
            (materials / "99.txr").write_bytes(pixels[:4] + struct.pack("<I", 99) + pixels[8:])
            self.assertEqual(upload(directory, frame), prefix)
            self.assertEqual(check(archive, BytesIO(prefix + frame), materials), 1)
            for bad in (frame, prefix, prefix[:-1] + frame, prefix + b"HLV1" + frame[4:],
                        prefix[:17] + b"X" + prefix[18:] + frame,
                        prefix[:28] + b"Y" + prefix[29:] + frame,
                        prefix + frame + frame):
                with self.assertRaises(ValueError):
                    check(archive, BytesIO(bad), materials)
            (materials / "live-index.tsv").write_text("")
            empty = struct.pack("<4sIIIII", b"TXR1", 1, 1, 1, 0, 0)
            self.assertEqual(upload(directory, frame), empty)
            self.assertEqual(check(archive, BytesIO(empty + frame), materials), 1)
            staging = directory / "stage-live" / "set"
            staging.mkdir(parents=True)
            materials.rename(staging / "textures")
            self.assertEqual(upload(directory, frame), empty)

    def test_disconnect_and_interrupted_run(self):
        script = Path(__file__).resolve().parents[1] / "vulkan" / "live.py"
        with TemporaryDirectory() as tmp:
            directory = Path(tmp)
            options = {"liveView": True, "mode": "combat", "steps": 2}
            (directory / "run.json").write_text(json.dumps({"options": options}))
            (directory / "simulation.log").touch()
            record = struct.Struct("<4sIifQ4I")
            def at(tick):
                data = record.pack(b"HLV1", record.size, tick, tick / 60, 42, 0, 0, 0, 0)
                (directory / "view.hlv").write_bytes(data)
                return data

            cmd = [sys.executable, "-B", str(script), tmp, "--timeout", "2"]
            at(1)
            lost = subprocess.run(cmd, capture_output=True, timeout=5)
            self.assertNotEqual(lost.returncode, 0)
            self.assertIn(b"ended at tick 1", lost.stderr)
            end = at(2)
            lost = subprocess.run(cmd, capture_output=True, timeout=5)
            self.assertNotEqual(lost.returncode, 0)
            self.assertIn(b"ended at tick 2", lost.stderr)
            (directory / "frames.tsv").touch()
            completed = subprocess.run(cmd, capture_output=True, timeout=5, check=True)
            self.assertEqual(completed.stdout, end)
            reader, writer = os.pipe()
            os.close(reader)
            with os.fdopen(writer, "wb") as pipe:
                stopped = subprocess.run(cmd, stdout=pipe, stderr=subprocess.PIPE, timeout=5)
            self.assertEqual(stopped.returncode, 0, stopped.stderr)
            options.update(mode="campaign", encounter=True, steps=1, encounterLimit=20)
            (directory / "run.json").write_text(json.dumps({"options": options}))
            campaign = subprocess.run(cmd, capture_output=True, timeout=5, check=True)
            self.assertEqual(campaign.stdout, end)


if __name__ == "__main__":
    unittest.main()
