#!/usr/bin/env bash
# Real RC10 VFS, MagicLib and SCVE searches, with a small settings facade.
set -euo pipefail
game=$(realpath "${1:?expected RC10 directory}")
lab=$(realpath "$(dirname "$0")/../..")
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
cd "$out"
python3 -B - "$lab" "$game" > mods.tsv <<'PY'
import sys
from pathlib import Path
sys.path.insert(0,sys.argv[1])
from stage import select_mods
for mid,path in select_mods(Path(sys.argv[2]) / 'mods','pack').items():
    print(mid, path, sep='\t')
PY
jdk="$game/jdk-28+13-linux/bin"
cp=classes
for jar in fs.common_obf log4j-1.2.9 lwjgl lwjgl_util json xstream-1.4.10 starfarer.api starfarer_obf; do
    cp="$cp:$game/starsector-core/$jar.jar"
done
cp+=":$game/mods/MagicLib/jars/MagicLib.jar:$game/mods/LazyLib/jars/internal/Kotlin-Runtime.jar"
cp+=":$(awk -F '\t' '$1=="ShipCatalogVariantEditor"{print $2}' mods.tsv)/jars/SCVE.jar"
"$jdk/javac" -proc:none -cp "$cp" -d classes "$lab"/../../source/headless/com/starsector/prepatcher/headless/{core/InitPaths,core/MountIndex,compat/ScopedLookup}.java "$lab"/tests/scoped/LookupCheck.java
echo 'Premain-Class: com.starsector.prepatcher.headless.core.LookupAgent' > premain.mf
"$jdk/jar" cfm probe.jar premain.mf -C classes .
for mode in original indexed owners suffix both; do
    agent=$mode
    owners=false
    suffix=false
    if [[ $mode == owners || $mode == both ]]; then agent=indexed; owners=true; fi
    if [[ $mode == suffix || $mode == both ]]; then agent=indexed; suffix=true; fi
    "$jdk/java" -Djava.awt.headless=true -Xverify:all -XX:ActiveProcessorCount=2 -Xmx512m \
        -Dlog4j.configuration="file:$lab/../../source/headless/quiet.properties" -DmountOwners="$owners" -DsuffixMisses="$suffix" \
        -javaagent:probe.jar="$agent" -cp "$cp" com.starsector.prepatcher.headless.core.LookupCheck "$agent" > "$mode.log" 2> "$mode.err" || { cat "$mode.err" >&2; exit 1; }
    cat "$mode.err" >&2
    grep '^RESULT' "$mode.log" > "$mode.results"
done
grep '^\[Probe\] scoped' indexed.log
grep -Eq 'misses=[1-9][0-9]+ candidates=[1-9]' indexed.log
diff -u original.results indexed.results
for mode in owners suffix both; do diff -u indexed.results "$mode.results"; done
for mode in suffix both; do grep -Eq '^\[Probe\] reused suffix misses=[1-9]' "$mode.err"; done
tail -1 indexed.results
