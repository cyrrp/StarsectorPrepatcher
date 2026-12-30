#!/usr/bin/env bash
# Build the two opt-in market hooks against the staged agent. Never modify a source or installed JAR.
set -euo pipefail
here=$(realpath "$(dirname "$0")")
project=$(realpath "$here/../../..")
game=$(realpath "$1")
work=$(realpath "$2")
agent="$work/mods/StarsectorPrepatcher/agent/StarsectorPrepatcherAgent.jar"
if [[ "$work" == "$game" || "$work" == "$game/"* || "$work" == "$project" ||
      ! -d "$work/tmp" || "$(realpath "$agent")" != "$agent" || ! -f "$agent" ]]; then
    echo "Expected a disposable stage with its own agent copy" >&2
    exit 1
fi
build=$(mktemp -d "$work/tmp/campaign.XXXXXXXX")
src=source/agent/com/fs/starfarer/api
mkdir -p "$build/$src" "$build/classes"
for file in "$src"/StarsectorPrepatcher{Hooks,MarketScheduler}.java; do
    (cd "$project"; grep -F "  $file" SHA256SUMS.txt | sha256sum --check --status)
    cp "$project/$file" "$build/$file"
done
test "$(sha256sum "$agent" | cut -d' ' -f1)" = "$(awk '$2=="agent/StarsectorPrepatcherAgent.jar"{print $1}' "$project/SHA256SUMS.txt")"
patch --batch --fuzz=0 -p1 -d "$build" < "$here/market.patch"
j="$game/jdk-28+13-linux/bin"
flags=(-J-Xmx384m -J-XX:ActiveProcessorCount=2 -J-XX:-UsePerfData -J-Djava.io.tmpdir="$build")
"$j/javac" "${flags[@]}" --release 17 -encoding UTF-8 -proc:none -cp "$agent:$game/starsector-core/*" \
    -d "$build/classes" "$build/$src/"*.java
cp "$agent" "$build/agent.jar"
"$j/jar" "${flags[@]}" --update --file "$build/agent.jar" --date=2026-01-01T00:00:00Z -C "$build/classes" .
python3 -B - "$agent" "$build/agent.jar" <<'PY'
import os
import sys
import zipfile

original, trial = sys.argv[1:]
with zipfile.ZipFile(original) as a, zipfile.ZipFile(trial) as b:
    if sorted(a.namelist()) != sorted(b.namelist()):
        raise RuntimeError("Unexpected change to campaign agent inventory")
    delta = {k for k in a.namelist() if a.read(k) != b.read(k)}
    base = "com/fs/starfarer/api/StarsectorPrepatcher"
    expected = {base + name + ".class" for name in ("MarketScheduler", "Hooks")}
    if not expected <= delta or any(not k.startswith(base + "MarketScheduler$") for k in delta - expected):
        raise RuntimeError(f"Unexpected campaign overlay {delta}")
    print(f"[Probe] Campaign market overlay updated {len(delta)} classes in the temporary agent")
os.replace(trial, original)
PY
