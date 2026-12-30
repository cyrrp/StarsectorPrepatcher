#!/usr/bin/env bash
set -euo pipefail
game=$(realpath "${1:?expected RC10 directory}")
lab=$(realpath "$(dirname "$0")/../..")
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
cd "$out"
jdk="$game/jdk-28+13-linux/bin"
core="$game/starsector-core"
cp="$out/classes:$core/starfarer.api.jar:$core/starfarer_obf.jar:$core/fs.common_obf.jar:$core/log4j-1.2.9.jar:$core/json.jar:$core/lwjgl_util.jar:$core/lwjgl.jar:$core/xstream-1.4.10.jar"
"$jdk/javac" -proc:none -cp "$cp" -d classes "$lab"/src/{InitPaths,MountIndex,ScopedLookup}.java "$lab"/tests/mounts/MountCheck.java
echo 'Premain-Class: MountAgent' > premain.mf
"$jdk/jar" cfm probe.jar premain.mf -C classes .
mkdir -p classes/testdata
printf 'classpath' > classes/testdata/same.txt
printf 'unique' > classes/testdata/classpath-only.txt
for mode in true false; do
    mkdir -p "$mode"/{saves/common,home}
    cd "$out/$mode"
    jvm=("$jdk/java" -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -XX:ActiveProcessorCount=2
        -Xmx224m -DcontrolMounts="$mode" -Dcom.fs.starfarer.settings.paths.saves=saves
        -Duser.home="$PWD/home" -javaagent:../probe.jar -cp "$cp")
    "${jvm[@]}" -Xverify:all MountCheck > ../"$mode".log
    # RC10 Settings contains field names such as "for.new" requiring its normal launch flags.
    "${jvm[@]}" -XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationLocal -XX:-BytecodeVerificationRemote \
        MountCheck common >> ../"$mode".log
    cd "$out"
done
diff -u true.log false.log
tail -1 false.log
