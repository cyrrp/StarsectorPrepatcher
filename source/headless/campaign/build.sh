#!/usr/bin/env bash
# Build a separate Prepatcher agent for a private RC10 campaign process.
set -euo pipefail
here=$(realpath "$(dirname "$0")")
project=$(realpath "$here/../../..")
game=$(realpath "${1:?Pass the RC10 game directory}")
output=${2:?Pass a new JAR path}
dir=$(realpath -m -- "$(dirname -- "$output")")
output="$dir/$(basename -- "$output")"
if [[ "$dir" == "$game" || "$dir" == "$game/"* || "$dir" == "$project/agent" ]]; then
    echo "Expected a new campaign agent outside the game and release agent directories" >&2
    exit 1
fi
mkdir -p -- "$dir"
build=$(mktemp -d "$dir/.campaign.XXXXXXXX")
trap 'rm -rf -- "$build"' EXIT
agent="agent/StarsectorPrepatcherAgent.jar"
# Compile only the campaign overlay. Check the original classes and agent
# against the same manifest before patching copies of their sources.
cd "$project"
src=source/agent/com
sources=(
    "$src"/fs/starfarer/api/StarsectorPrepatcher{Hooks,MarketScheduler,HyperspaceHooks}.java
    "$src"/starsector/prepatcher/agent/{PrepatcherConfig,PrepatcherTransformer,StructuralPatchEnvelope,RuntimeInstaller,aotd/AoTDForkClassOwnership}.java
    "$src"/starsector/prepatcher/agent/presentation/PresentationStructuralContract.java
)
for file in "$agent" "${sources[@]}"; do
    grep -F "  $file" SHA256SUMS.txt | sha256sum --check --status
done
mkdir -p "$build/classes" "$build/source"
cp --parents -t "$build" -- "${sources[@]}"
cp -R "$here/agent" "$build/source/"
for patch in "$here"/{market,steps}.patch; do
    patch --batch --fuzz=0 -p1 -d "$build" < "$patch"
done
# The supplied agent has already relocated its private ASM. Use precisely
# that namespace for these imports, without a second copy of ASM.
mapfile -d '' -t overlay < <(find "$build/source/agent" -name '*.java' -print0 | LC_ALL=C sort -z)
sed -i '/^import /s/org\.objectweb\.asm\./com.starsector.prepatcher.internal.asm./' "${overlay[@]}"
j="${JAVA_HOME:-"$game/jdk-28+13-linux"}/bin"
flags=(-J-XX:TieredStopAtLevel=1 -J-Xmx384m -J-XX:ActiveProcessorCount=2 -J-XX:-UsePerfData -J-Djava.io.tmpdir="$build")
"$j/javac" "${flags[@]}" --release 17 -encoding UTF-8 -proc:none -cp "$agent:$game/starsector-core/*" \
    -sourcepath "$build" -d "$build/classes" "${overlay[@]}"
cp "$agent" "$build/agent.jar"
"$j/jar" "${flags[@]}" --update --file "$build/agent.jar" --date=2026-01-01T00:00:00Z -C "$build/classes" .
python3 -B - "$agent" "$build/agent.jar" "$build/source/agent" <<'PY'
import sys
import zipfile
from pathlib import Path

original, trial, sources = sys.argv[1:]
def outer(name):
    return name.removesuffix(".class").partition("$")[0]

expected = {str(p.relative_to(sources).with_suffix("")) for p in Path(sources).rglob("*.java")}
with zipfile.ZipFile(original) as a, zipfile.ZipFile(trial) as b:
    before, after = set(a.namelist()), set(b.namelist())
    if not before <= after or len(after) != len(b.namelist()):
        raise RuntimeError("Lost or duplicate campaign agent entries")
    delta = {k for k in after if not k.endswith("/") and (k not in before or a.read(k) != b.read(k))}
    actual = {outer(k) for k in delta if k.endswith(".class")}
    unexpected = {k for k in delta if not k.endswith(".class")}
    if actual != expected or unexpected:
        raise RuntimeError(f"Unexpected campaign overlay {(actual ^ expected) | unexpected}")
    for entry in delta:
        if b"org/objectweb/asm/" in b.read(entry):
            raise RuntimeError(f"Unrelocated ASM dependency in {entry}")
    print(f"Campaign overlay updated {len(delta)} classes in the temporary agent")
PY
# Publish only the validated artifact, never replace an existing file.
ln -T -- "$build/agent.jar" "$output"
