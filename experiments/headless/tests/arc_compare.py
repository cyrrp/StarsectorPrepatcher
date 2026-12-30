#!/usr/bin/env python3
"""Compare --defer-arcs with the original geometry builder in the same experiment."""
import argparse
from itertools import zip_longest
import json
from pathlib import Path
import re

from replay import FIELDS, require, stream_trace, validate


def compare_geometry(base, deferred):
    normal = validate(base)
    fast = validate(deferred)
    require(normal.get("deferArcs") is False and fast.get("deferArcs") is True
            and fast == dict(normal, deferArcs=True), "Expected identical options apart from --defer-arcs")
    require(normal["traceStreams"] and normal["scene"] and normal["traceState"],
            "Supply --trace-streams --trace-state --scene on both runs")
    runs = [json.loads((d / "run.json").read_text()) for d in (base, deferred)]
    for key in ("profile", "mods", "hashes", "sample"):
        require(runs[0][key] == runs[1][key], f"Different {key}")
    for path in ("loaded-mods.tsv", "loaded-jars.tsv"):
        require((base / path).read_bytes() == (deferred / path).read_bytes(), f"Different {path}")
    builds = []
    for path, enabled in ((base, "false"), (deferred, "true")):
        text = (path / "simulation.log").read_text(errors="replace")
        counts = re.findall(rf"^\[Probe\] arc geometry deferred={enabled} builds=(\d+)$", text, re.M)
        require(len(counts) == 1 and int(counts[0]) > 0, "No EMP geometry workload")
        builds.append(int(counts[0]))
    require(builds[0] == builds[1], "Different number of geometry requests")

    # validate() already checked every fingerprint, including the geometry stream, against both
    # state and scene. Require exactly one independently named stream to account for the change.
    traces = [stream_trace(d / "simulation.log", normal["seed"]) for d in (base, deferred)]
    calls = 0
    for tick, (a, b) in enumerate(zip(*traces, strict=True)):
        other = dict(a[1])
        calls = other.pop("ARC_GEOMETRY", (0, 0))[0]
        if other != b[1]:
            changed = sorted(k for k in other.keys() | b[1].keys() if other.get(k) != b[1].get(k))
            raise ValueError(f"Unexpected RNG divergence at tick {tick}: {changed}")
    require(calls > 0, "Unexercised ARC_GEOMETRY stream")

    arcs = 0
    for name in ("state.tsv", "scene.tsv"):
        tick = 0
        with (base / name).open("rb") as a, (deferred / name).open("rb") as b:
            for i, (left, right) in enumerate(zip_longest(a, b), 1):
                require(left and right, f"Length mismatch in {name}")
                if name == "state.tsv" and i > 1:
                    tick = i - 2
                    left, right = (row.split(b"\t") for row in (left, right))
                    for row in left, right:
                        del row[FIELDS.index("rng")]
                elif left.startswith(b"TICK\t"):
                    tick = int(left.split(b"\t")[1])
                    left, right = left.rsplit(b"\t", 1)[0], right.rsplit(b"\t", 1)[0]
                elif left.startswith(b"EVENT\t") and left.split(b"\t", 6)[5] == b"ARC":
                    arcs += 1
                require(left == right, f"{name} differs on tick {tick}, line {i}")
    require(0 < arcs <= builds[0], "Missing or duplicated arc events")
    print(f"PASS {normal['steps'] + 1} commits, {arcs} arcs, {builds[0]} builds, {calls} geometry draws removed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("original", type=Path)
    parser.add_argument("deferred", type=Path)
    args = parser.parse_args()
    compare_geometry(args.original, args.deferred)
