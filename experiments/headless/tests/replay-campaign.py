#!/usr/bin/env python3
"""Replay a trusted local --refit run. Recreate saves from input in a fresh private directory."""
import argparse
from pathlib import Path
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
HEADLESS = HERE.parents[2] / "source/headless"
sys.path.insert(0, str(HEADLESS))
import launch
import play


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("game", type=Path)
    parser.add_argument("run", type=Path, help="The run directory containing sector-N/ and campaign.tsv")
    parser.add_argument("--profile", choices=["core", "mini", "pack"], default="core")
    parser.add_argument("--with-mod", action="append", default=[])
    parser.add_argument("--library", type=Path)
    opt = parser.parse_args()
    logs = sorted(opt.run.glob("sector-*/campaign.tsv"), key=lambda p: int(p.parent.name.removeprefix("sector-")))
    if (opt.run / "campaign.tsv").is_file():
        logs.append(opt.run / "campaign.tsv")
    if not logs:
        parser.error("No campaign journals in this run")
    with tempfile.TemporaryDirectory(prefix="rc10-replay-") as root:
        work, mounts, _ = launch.prepare(opt.game.expanduser().resolve(strict=True), Path(root), opt.profile,
                                         campaign=True, extra=opt.with_mod)
        sources = [HEADLESS / "example" / (name + ".java")
                   for name in ("CampaignPlay", "CampaignFlight", "Play", "HudSnapshot")]
        cmd = launch.program(work, mounts, opt.profile, HERE / "ReplayCampaign.java", sources=sources,
                             options=play.CAMPAIGN_OPTIONS, client=True, library=opt.library)
        for log in logs:
            print("Replaying", log, flush=True)
            with log.open("rb") as stream:
                # Only the active owner can have been interrupted mid-write. Archived logs
                # are already closed and the next owner depends on their exact contents.
                if log.parent == opt.run and stream.seek(0, 2):
                    stream.seek(-1, 2)
                    partial = stream.read(1) != b"\n"
                    stream.seek(0)
                    if partial:
                        with tempfile.TemporaryFile() as complete:
                            for row in stream:
                                if row.endswith(b"\n"):
                                    complete.write(row)
                            print("Interrupted campaign journal, excluding the unterminated final row", file=sys.stderr)
                            complete.seek(0)
                            subprocess.run(cmd, stdin=complete, check=True)
                        continue
                subprocess.run(cmd, stdin=stream, check=True)


if __name__ == "__main__":
    main()
