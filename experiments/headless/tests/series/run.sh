#!/usr/bin/env bash
set -euo pipefail
game=$(realpath "${1:?Pass the RC10 mod pack directory}")
tests=$(cd "$(dirname "$0")" && pwd)
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT
cd "$temp"
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
cp="$core/starfarer.api.jar:$core/lwjgl_util.jar:$core/lwjgl.jar:$core/log4j-1.2.9.jar:$core/json.jar:$core/fs.common_obf.jar"
cp+=":$game/mikohime/janino-3.0.12.jar:$game/mikohime/commons-compiler-3.0.12.jar"
"$jdk/javac" -Xlint:all -Werror -proc:none -d classes -cp "$cp" "$tests"/../../../../source/headless/com/starsector/prepatcher/headless/compat/BattleStatics.java \
    "$tests"/{SeriesCheck,NA_SettingsListener}.java
main=com.starsector.prepatcher.headless.compat.SeriesCheck
echo "Premain-Class: $main" > agent.mf
"$jdk/jar" --create --file test.jar --manifest agent.mf -C classes .
java=("$jdk/java" -Djava.awt.headless=true -Xverify:all
    "-Dalarms=$game/mods/Combat Alarm Sounds/data/scripts/plugins/TheScriptTBH.java")
for mode in absent mismatch; do
    "${java[@]}" -javaagent:test.jar -DnextSeeds=99 -cp "test.jar:$cp" "$main" "$mode"
done
mods="$game/mods"
cp+=":$mods/(TESTING)(NEW) Jadeite_design_1.185/jars/Jadeite.jar"
for jar in "$mods"/{FarsightDrive*,ARC\ 0.3.0*,zz\ GraphicsLib*}/jars/{FarsightDrive,arc-mod,Graphics}.jar; do
    if [[ -f "$jar" ]]; then cp+=":$jar"; fi
done
cp+=":$mods/BoxUtil/jars/BoxUtilMod.jar:$mods/BoxUtil/jars/backends/BoxUtilImpl.jar"
cp+=":$mods/JP_RC/jars/JunkPirates.jar:$mods/FDS/jars/FDS.jar"
cp+=":$mods/Erexeus Tech Complex/jars/ETCMOD.jar"
cp+=":$mods/Yuki's Tactical Display-1.1.3/jars/yukistacticaldisplay.jar"
for jar in "$mods"/{United\ Aurora\ Federation*,Nightcross\ Armory*}/jars/{UAF,nightcross}.jar; do
    if [[ -f "$jar" ]]; then cp+=":$jar"; fi
done
for jar in "$mods"/*/jars/jkf.jar; do cp+=":$jar"; done
cp+=":$mods/MagicLib/jars/MagicLib.jar:$mods/LazyLib/jars/LazyLib.jar:$mods/LazyLib/jars/internal/Kotlin-Runtime.jar"
"${java[@]}" -javaagent:test.jar -cp "test.jar:$cp" "$main" unchanged
"${java[@]}" -javaagent:test.jar -DnextSeeds=99 -cp "test.jar:$cp" "$main" series
"${java[@]}" -javaagent:test.jar=library -cp "test.jar:$cp" "$main" series
