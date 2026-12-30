#!/usr/bin/env bash
# Only the VFS, CSV parser and merge routine. No game entry point or agents.
set -euo pipefail
game=$(realpath "${1:?expected game directory}")
lab=$(realpath "$(dirname "$0")/../..")
temp=$(mktemp -d)
echo "Temporary output $temp"
session=$(realpath "$lab/../../source/headless/com/starsector/prepatcher/headless/core")
cd "$temp"
python3 -B - "$lab" "$game" > mods.txt <<'PY'
import sys
from pathlib import Path
sys.path.insert(0, sys.argv[1])
from stage import select_mods
for folder in select_mods(Path(sys.argv[2]) / "mods", "pack").values():
    print(folder)
PY
ln -s "$game/starsector-core/data" data
jdk="$game/jdk-28+13-linux/bin"
cp=classes
for jar in fs.common_obf log4j-1.2.9 lwjgl lwjgl_util json xstream-1.4.10 starfarer.api starfarer_obf; do
    cp="$cp:$game/starsector-core/$jar.jar"
done
"$jdk/javac" -proc:none -cp "$cp" -d classes "$session"/{Spreadsheet,TextScratch}.java "$lab/tests/spreadsheet/SpreadsheetCheck.java"
"$jdk/java" -Xverify:all -XX:ActiveProcessorCount=2 -Xmx768m -Dlog4j.configuration="file:$lab/../../source/headless/quiet.properties" \
    -cp "$cp" com.starsector.prepatcher.headless.core.SpreadsheetCheck
