"""Resolve a test dependency in the active copy of a mod, including versioned folders."""
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[3]))
from source.headless.launch import select_mods


if __name__ == "__main__":
    game, mid, name = sys.argv[1:]
    folder = select_mods(Path(game).resolve() / "mods", "core", [mid])[mid]
    # SEEKER moved from jar/ to jars/. Ignore JARs in disabled copies of the mod.
    matches = [p for p in folder.glob("*/" + name) if p.is_file()]
    if len(matches) != 1:
        sys.exit(f"Expected one {name} in active {mid} at {folder}, found {len(matches)}")
    print(matches[0])
