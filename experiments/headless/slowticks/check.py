#!/usr/bin/env python3
"""Compare a release-based campaign, the candidate and the same candidate with all switches off."""
import argparse
import difflib
from itertools import islice
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
HEADLESS = HERE.parents[2] / "source/headless"
sys.path.insert(0, str(HEADLESS))
import launch

MODS = {"core": (), "nex": ("nexerelin",),
        "aotd": ("ashlib", "bmo", "nexerelin", "aotd_theory_of_toolbox")}
KEYS = ("hyperspaceGridSteps", "tradeReputationMarkets", "aotdTradeDemand")


def run(game, candidate, scenario, variant, root):
    profile = "core" if scenario == "core" else "mini"
    with tempfile.TemporaryDirectory() as workdir:
        work, mounts, _ = launch.prepare(game, Path(workdir), profile, campaign=True, extra=MODS[scenario])
        agent = work / "mods/StarsectorPrepatcher"
        if variant != "baseline":
            shutil.copyfile(candidate, agent / "agent/StarsectorPrepatcherAgent.jar")
            with (agent / "prepatcher.properties").open("a") as props:
                for key in KEYS:
                    print(f"patch.{key}={'true' if variant == 'trial' else 'false'}", file=props)
        options = ["campaign"]
        if scenario == "aotd":
            options += ["indexed-assets", "workers=2", "fr-plugin-order"]
        cmd = launch.program(work, mounts, profile, HERE / "SlowTicks.java",
                             sources=(HERE / "DemandCheck.java", HEADLESS / "example/Sector.java"),
                             options=options, args=[scenario], output=root / variant,
                             vm_args=["-Xmx6g", "-XX:ActiveProcessorCount=2"])
        result = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace")
        if result.returncode:
            sys.stderr.write(result.stdout[-2200:])
            result.check_returncode()
        active = set(re.findall(r"\bAPPLIED (\w+) to [^:\s]+/(\w+):", result.stdout))
        active = {site for site in active if site[0] in KEYS}
        expected = set()
        if variant == "trial":
            expected.update({("hyperspaceGridSteps", "HyperspaceTerrainPlugin"),
                             ("hyperspaceGridSteps", "HyperspaceAutomaton"),
                             ("tradeReputationMarkets", "RepTrackerEvent")})
            if scenario != "core":
                expected.add(("tradeReputationMarkets", "NexRepTrackerEvent"))
            if scenario == "aotd":
                expected.add(("aotdTradeDemand", "AoTDTradeDemandEvent"))
        if active != expected:
            raise RuntimeError(f"Unexpected patch targets for {scenario}/{variant}: {active ^ expected}")
        return (root / variant / "state.txt").read_bytes()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("game", type=Path)
    parser.add_argument("lab", type=Path)
    parser.add_argument("scenario", choices=MODS)
    args = parser.parse_args()
    candidate = (args.lab / "out/CampaignAgent.jar").resolve(strict=True)
    with tempfile.TemporaryDirectory() as out:
        baseline = None
        for variant in ("baseline", "trial", "disabled"):
            state = run(args.game.resolve(), candidate, args.scenario, variant, Path(out))
            if baseline is not None and state != baseline:
                diff = difflib.unified_diff(baseline.decode().splitlines(), state.decode().splitlines(), n=1)
                raise AssertionError(f"{variant} diverged\n" + "\n".join(islice(diff, 8))[:1200])
            baseline = state
            print(f"{args.scenario} {variant} {len(state)} bytes", flush=True)
    print("PASS matching campaign states")


if __name__ == "__main__":
    main()
