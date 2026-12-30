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
"$jdk/javac" -proc:none -cp "$cp" -d classes "$lab"/src/{InitPaths,MountIndex,ScopedLookup}.java "$lab"/tests/scoped/LookupCheck.java
echo 'Premain-Class: LookupAgent' > premain.mf
"$jdk/jar" cfm probe.jar premain.mf -C classes .
for mode in original indexed; do
    "$jdk/java" -Djava.awt.headless=true -Xverify:all -XX:ActiveProcessorCount=2 -Xmx512m \
        -Dlog4j.configuration="file:$lab/src/quiet.properties" -javaagent:probe.jar="$mode" -cp "$cp" LookupCheck "$mode" > "$mode.log"
    grep '^RESULT' "$mode.log" > "$mode.results"
done
grep '^\[Probe\] scoped' indexed.log
grep -Eq 'misses=[1-9][0-9]+ candidates=[1-9]' indexed.log
diff -u original.results indexed.results
tail -1 indexed.results
