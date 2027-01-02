#!/usr/bin/env python3
"""Compare the release-based campaign with the client and exercise its independent switches."""
import argparse
import difflib
from itertools import islice
from pathlib import Path
import re
from zipfile import ZipFile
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


def baseline_agent(agent):
    # The control needs only the same manual market clock as the client.
    # All transformer bindings and other runtime classes come from the release.
    path = Path("agent/StarsectorPrepatcherAgent.jar")
    runtime = "com/fs/starfarer/api/StarsectorPrepatcher"
    hooks = runtime + "Hooks.class"
    scheduler = runtime + "MarketScheduler"
    control = agent / "baseline.jar"
    with ZipFile(launch.PROJECT / path) as release, ZipFile(agent / path) as campaign, ZipFile(control, "x") as out:
        for name in release.namelist():
            jar = campaign if name == hooks or name.startswith(scheduler + "$") or name == scheduler + ".class" else release
            out.writestr(jar.getinfo(name), jar.read(name))
    control.replace(agent / path)


def run(game, scenario, variant, enabled, root):
    profile = "core" if scenario == "core" else "mini"
    with tempfile.TemporaryDirectory() as workdir:
        work, mounts, _ = launch.prepare(game, Path(workdir), profile, campaign=True, extra=MODS[scenario])
        agent = work / "mods/StarsectorPrepatcher"
        if variant == "baseline":
            baseline_agent(agent)
        for key in set(KEYS) - enabled:
            launch.configure(agent / "prepatcher.properties", rb"(?m)^patch\." + key.encode() + rb"=true$",
                             f"patch.{key}=false".encode())
        options = ["campaign"]
        if scenario == "aotd":
            options += ["indexed-assets", "workers=2", "fr-plugin-order"]
        cmd = launch.program(work, mounts, profile, HERE / "SlowTicks.java",
                             sources=(HERE / "DemandCheck.java", HERE / "ExecutionProbe.java",
                                      HEADLESS / "example/Sector.java"),
                             options=options, args=[scenario], output=root / variant,
                             vm_args=["-Xmx6g", "-XX:ActiveProcessorCount=2"])
        result = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace")
        if result.returncode:
            sys.stderr.write(result.stdout[-2200:])
            result.check_returncode()
        active = set(re.findall(r"\bAPPLIED (\w+) to [^:\s]+/(\w+):", result.stdout))
        active = {site for site in active if site[0] in KEYS}
        executed = set(re.findall(r"^EXECUTED (\S+)$", result.stdout, re.MULTILINE))
        required = set()
        expected = set()
        if "hyperspaceGridSteps" in enabled:
            required.update({"advanceColumn", "advanceStormColumns", "copyStormColumns", "clearDistantCells"})
            expected.update({("hyperspaceGridSteps", "HyperspaceTerrainPlugin"),
                             ("hyperspaceGridSteps", "HyperspaceAutomaton")})
        if "tradeReputationMarkets" in enabled:
            required.add("RepTrackerEvent.group" if scenario == "core" else "NexRepTrackerEvent.group")
            expected.add(("tradeReputationMarkets", "RepTrackerEvent"))
            if scenario != "core":
                expected.add(("tradeReputationMarkets", "NexRepTrackerEvent"))
        if "aotdTradeDemand" in enabled and scenario == "aotd":
            expected.add(("aotdTradeDemand", "AoTDTradeDemandEvent"))
            for event in ("AoTDTradeDemandEvent", "AoTDContrabandDemandEvent"):
                for scope in ("MARKET", "FACTION", "SECTOR"):
                    required.update(f"{event}.{scope}.{path}" for path in (
                        "available", "accepted", "rejected", "weighted", "late.rejected", "late.accepted"))
        if active != expected:
            raise RuntimeError(f"Unexpected patch targets for {scenario}/{variant}: {active ^ expected}")
        if executed != required:
            raise RuntimeError(f"Unexpected execution paths for {scenario}/{variant}: {executed ^ required}")
        if executed:
            print(f"{scenario} {variant} executed {' '.join(sorted(executed))}", flush=True)
        return (root / variant / "state.txt").read_bytes()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("game", type=Path)
    parser.add_argument("scenario", choices=MODS)
    args = parser.parse_args()
    variants = {"baseline": set(), "client": set(KEYS), "disabled": set()}
    if args.scenario == "aotd":
        variants.update({f"without-{key}": set(KEYS) - {key} for key in KEYS})
    with tempfile.TemporaryDirectory() as out:
        baseline = None
        for variant, enabled in variants.items():
            state = run(args.game.resolve(), args.scenario, variant, enabled, Path(out))
            if baseline is not None and state != baseline:
                diff = difflib.unified_diff(baseline.decode().splitlines(), state.decode().splitlines(), n=1)
                raise AssertionError(f"{variant} diverged\n" + "\n".join(islice(diff, 8))[:1200])
            baseline = state
            print(f"{args.scenario} {variant} {len(state)} bytes", flush=True)
    print("PASS matching campaign states")


if __name__ == "__main__":
    main()
