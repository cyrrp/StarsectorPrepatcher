"""Verify the opt-in reload protocol without staging or running a game."""
from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

lab = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(lab), str(lab / "tests")]
import run
import sector


class Observation(unittest.TestCase):
    def test_cli(self):
        def args(*options):
            with patch.object(sys, "argv", ["run.py", str(lab), *options]), redirect_stderr(StringIO()):
                return run.arguments()

        campaign = ("--scenario", "campaign")
        observed = args(*campaign, "--observe-reload")
        self.assertTrue(observed.campaign_save and observed.campaign_reload and observed.observe_reload)
        self.assertFalse(args(*campaign, "--campaign-save", "--campaign-reload").observe_reload)
        self.assertTrue(args(*campaign, "--observe-reload", "--ef-station-key").ef_station_key)
        for invalid in [("--observe-reload",), (*campaign, "--campaign-reload"),
                        ("--ef-station-key",), (*campaign, "--profile", "core", "--ef-station-key"),
                        (*campaign, "--campaign-save", "--campaign-reload", "--observe-reload")]:
            with self.assertRaises(SystemExit):
                args(*invalid)

    def test_station(self):
        opts = {"efStationKey": True, "campaignReload": True}
        log = "".join(f"[Campaign] EF verified phase={phase} Europa=Aurelion,Lyra,EUS1 Carthage=Epona,freehold_station\n"
                      for phase in ("created", "reloaded"))
        plugin = "author.modname.EFModPlugin"
        records = [dict(owner="previous", systems=131), dict(owner=plugin, stage="onNewGame", systems=133),
                   dict(owner=plugin, stage="onGameLoad", systems=133)]
        sector.check_europa(records, log, opts)
        for bad in (records[1:], [*records[:-1], dict(records[-1], systems=135)]):
            with self.assertRaises(ValueError):
                sector.check_europa(bad, log, opts)
        with self.assertRaises(ValueError):
            sector.check_europa(records, log.replace("reloaded", "created"), opts)

    def test_log(self):
        options = dict(steps=1, seed=42, campaignSave=True, campaignReload=True, observeReload=True)
        before = "reload verified beforePlugins loading=true systems=514 markets=1046 ships=2 "
        after = "reload observed callbacks=1 loading=false systems=516 markets=1048 ships=2 "
        position = "timestamp=-10 credits=00000000 x=00000000 y=00000000"
        row = "elapsedMs=144000 generation=3 groups=1 ticks=1 inputs=2 full=1"
        log = "".join("[Campaign] " + line + "\n" for line in [
            *("stage=" + stage + " seed=42 ccSeed=42" for stage in ("onNewGame", "onNewGameAfterProcGen", "onGameLoad")),
            "reached onGameLoad before initial save", "beforeGameSave isGeneratingNewGame=true",
            "afterGameSave isGeneratingNewGame=true",
            "initial save verified before=1 after=1 failed=0 format=zstd bytes=100 descriptor=9",
            "generation complete, isGeneratingNewGame=false", "reload reset hasInstance=false", before + position,
            "reload onGameLoad newGame=false loading=true", after + position.replace("credits=00000000", "credits=4787f380"),
            "systems=516 markets=1048 ships=2", row,
            "stop=limit awaitingInput=false paused=false dialog=null plugin=none " + row,
        ])
        with redirect_stdout(StringIO()):
            markers = sector.check_campaign(log, options)
            self.assertTrue(markers[1].startswith(before) and markers[2].startswith(after))
            for key in ("observeReload", "campaignSave", "campaignReload"):
                with self.assertRaises(ValueError):
                    sector.check_campaign(log, {**options, key: False})
            for old, new in ((before, ""), ("observed", "verified"), ("ships=2", "ships=3"),
                             ("timestamp=-10", "timestamp=0"), ("x=00000000", "x=80000000"),
                             ("credits=00000000", "credits=7f800000"), ("systems=516", "systems=517")):
                with self.assertRaises(ValueError):
                    sector.check_campaign(log.replace(old, new, 1), options)


if __name__ == "__main__":
    unittest.main()
