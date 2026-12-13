"""Offline checks for paired analysis. Run with python -B tools/benchmark/test_run.py."""
import csv
import json
from pathlib import Path
import tempfile
import unittest

import run


def table(path):
    with path.open() as stream:
        return list(csv.DictReader(stream))


class PairedTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.suite = Path(temp.name)

    def simulate(self, name, inverted=False, delta=0):
        out = self.suite / name
        out.mkdir()
        (out / "inputs.json").write_text(json.dumps({
            "invert": inverted, "counts": True, "stages": True, "placebo": name == "control",
            "probes": {} if name == "control" else {"probe": "abc"}
        }))
        rows = []
        with (out / "crossover.csv").open("w", newline="") as sched, \
                (out / "stages.csv").open("w", newline="") as stages, \
                (out / "counts.csv").open("w", newline="") as counts:
            sched.write("frame,block,arm,steady\n")
            stages.write("frame,relay_ns,relay_calls,relay_bytes\n")
            counts.write("frame,entity_has_tag\n")
            for block in range(30):
                arm = ("ABABAB" + "ABBABAAB" * 3)[block]
                if inverted:
                    arm = "B" if arm == "A" else "A"
                for slot in range(20):
                    i = len(rows)
                    steady = block >= 6 and slot >= 3
                    sched.write(f"{i},{block},{arm},{str(steady).lower()}\n")
                    effect = (delta if arm == "B" else 0) if steady else 10000
                    stages.write(f"{i},{2000+effect},2,{1000+effect}\n")
                    counts.write(f"{i},{5000+effect}\n")
                    rows.append(dict(frame_ns=100000000, advance_ns=40000000+effect,
                                     thread_bytes=1000, thread_cpu_ns=99000000))
        run.observe_rows(out, rows)
        run.crossover(out, rows)
        return out, rows

    def test_isolated_ceiling(self):
        suite = self.suite / "suite"
        fixture = suite / "fixture"
        source = self.suite / "installed"
        path = Path("starsector-core/data/config/settings.json")
        raw = b'{"vsync":true,"fps":60,"extra":0}'
        for root in (fixture, source):
            (root / path).parent.mkdir(parents=True)
            (root / path).write_bytes(raw)
        with self.assertRaises(ValueError):
            run.raise_frame_cap(source, suite)
        run.raise_frame_cap(fixture, suite)
        self.assertEqual((fixture / path).read_bytes(), b'{"vsync":false,"fps":240,"extra":0}')
        self.assertEqual((source / path).read_bytes(), raw)
        with self.assertRaises(ValueError):
            run.raise_frame_cap(fixture, suite)

    def test_inversion_and_control(self):
        self.simulate("control")
        self.simulate("normal", delta=-500)
        self.simulate("reverse", inverted=True, delta=-300)
        run.paired_report(self.suite, ["control", "normal", "reverse"])
        data = {(r["metric"], r["run"]): r for r in table(self.suite / "effects.csv")}
        for key in ("relay_ns", "relay_bytes", "entity_has_tag_calls", "advance_ns"):
            self.assertEqual(float(data[key, "control"]["mean_B_minus_A"]), 0)
            combined = data[key, "treatment"]
            self.assertEqual(int(combined["negative"]), 24)
            self.assertEqual(float(combined["mean_B_minus_A"]), -400)
            self.assertEqual(combined["bootstrap_low95"], "")
            self.assertNotEqual(data[key, "normal"]["bootstrap_low95"], "")
        self.assertEqual(float(data["outside_advance_ns", "reverse"]["mean_B_minus_A"]), 300)

    def test_incomplete_or_different_flights(self):
        names = ["control", "normal", "other"]
        for name in names:
            self.simulate(name)
        with self.assertRaises(RuntimeError):
            run.paired_report(self.suite, names[:2])
        with self.assertRaises(RuntimeError):
            run.paired_report(self.suite, names)
        path = self.suite / "other" / "inputs.json"
        meta = json.loads(path.read_text())
        meta.update(invert=True, probes={"probe": "different"})
        path.write_text(json.dumps(meta))
        with self.assertRaises(RuntimeError):
            run.paired_report(self.suite, names)
        self.assertFalse((self.suite / "effects.csv").exists())

    def test_bad_schedule(self):
        out, rows = self.simulate("control")
        with self.assertRaises(ValueError):
            run.crossover(out, rows[:-1])
        path = out / "crossover.csv"
        path.write_text(path.read_text().replace("123,6,A,true", "123,6,B,true"))
        with self.assertRaises(RuntimeError):
            run.crossover(out, rows)

    def test_bad_stage(self):
        out, rows = self.simulate("control")
        path = out / "stages.csv"
        path.write_text(path.read_text().replace("0,12000,2", "7,12000,2", 1))
        with self.assertRaises(RuntimeError):
            run.observe_rows(out, rows)

    def test_stage_bytes(self):
        out, rows = self.simulate("control")
        report, = table(out / "stage-means.csv")
        self.assertAlmostEqual(float(report["bytes_per_frame"]),
                               sum(int(r["relay_bytes"]) for r in rows) / len(rows))
        pairs = table(out / "paired.csv")
        self.assertEqual(sum(r["metric"] == "thread_bytes" for r in pairs), 13)

    def test_only_shared_complete_strips(self):
        labels = ["01-A", "02-B", "03-B", "04-A"]
        (self.suite / "summary.csv").write_text("run,crossover\n" + "".join(f"{r},0\n" for r in labels))
        for i, label in enumerate(labels):
            out = self.suite / label
            out.mkdir()
            duration = (10, 7, 9, 12)[i]
            rows = [dict(x=i, y=y, frame_ns=duration*1000000, advance_ns=4000000)
                    for y in range(0, 5000 if i == 2 else 8000, 500)]
            run.route_segments(out, rows, rows[-1]["y"])
        run.compare(self.suite)
        frame, advance = table(self.suite / "segment-comparison.csv")
        self.assertEqual(frame["north_to"], "3000")
        self.assertEqual(float(frame["x_gap"]), 3)
        self.assertEqual(float(frame["B_minus_A"]), -3)
        self.assertEqual(float(advance["B_minus_A"]), 0)

    def test_pauses_exclude_loading_and_concurrent_work(self):
        (self.suite / "uptime.txt").write_text("1000 3000")
        log = self.suite / "gc.log"
        log.write_text("[3ms] Using G1\n"
                       "[1000ms] GC(0) Pause Full (System.gc()) 189M->94M(16384M) 333.000ms\n"
                       "[1245ms] GC(1) Pause Young (Normal) 32M->16M(128M) 3.125ms\n"
                       "[2800ms] GC(2) Concurrent Mark Cycle 89.300ms\n"
                       "[3000ms] GC(2) Pause Remark 16M->12M(128M) 1.500ms\n"
                       "[3020ms] GC(2) Pause Cleanup 12M->12M(128M) 0.051ms\n")
        self.assertEqual(run.gc_pauses(self.suite),
                         dict(gc_pauses=2, gc_pause_sum_ms=4.625, gc_pause_max_ms=3.125))
        (self.suite / "uptime.txt").write_text("1300 2900")
        self.assertEqual(run.gc_pauses(self.suite), dict(gc_pauses=0, gc_pause_sum_ms=0, gc_pause_max_ms=0))
        log.write_text("[3ms] Using G1\n[2000ms] GC(1) Pause Young (Normal) truncated")
        with self.assertRaises(ValueError):
            run.gc_pauses(self.suite)

    def test_allocation_rate_uses_actual_duration(self):
        (self.suite / "inputs.json").write_text("{}")
        (self.suite / "activity.json").write_text('{"north":0}')
        (self.suite / "frames.csv").write_text(
            "frame_ns,advance_ns,thread_cpu_ns,thread_bytes,x,y\n"
            "20000000,15000000,19000000,300000,0,0\n"
            "30000000,20000000,29000000,700000,0,0\n")
        result = run.summarize(self.suite)
        self.assertEqual(result["bytes_per_frame"], 500000)
        self.assertEqual(result["thread_mb_per_second"], 20)


if __name__ == "__main__":
    unittest.main()
