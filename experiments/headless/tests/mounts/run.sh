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
"$jdk/javac" -proc:none -cp "$cp" -d classes "$lab"/../../source/headless/com/starsector/prepatcher/headless/{core/InitPaths,core/MountIndex,compat/ScopedLookup}.java "$lab"/tests/mounts/MountCheck.java
echo 'Premain-Class: com.starsector.prepatcher.headless.core.MountAgent' > premain.mf
"$jdk/jar" cfm probe.jar premain.mf -C classes .
mkdir -p classes/testdata
printf 'classpath' > classes/testdata/same.txt
printf 'unique' > classes/testdata/classpath-only.txt
for mode in true false owners; do
    control=false
    owners=false
    if [[ $mode == true ]]; then control=true; fi
    if [[ $mode == owners ]]; then owners=true; fi
    mkdir -p "$mode"/{saves/common,home}
    cd "$out/$mode"
    jvm=("$jdk/java" -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -XX:ActiveProcessorCount=2
        -Xmx224m -DcontrolMounts="$control" -DmountOwners="$owners" -Dcom.fs.starfarer.settings.paths.saves=saves
        "-Dcom.fs.starfarer.settings.paths.mods=fixture/путь с пробелами/mods"
        -Duser.home="$PWD/home" -javaagent:../probe.jar -cp "$cp")
    "${jvm[@]}" -Xverify:all com.starsector.prepatcher.headless.core.MountCheck > ../"$mode".log 2> ../"$mode".err || { cat ../"$mode".err >&2; exit 1; }
    cat ../"$mode".err >&2
    # RC10 Settings contains field names such as "for.new" requiring its normal launch flags.
    "${jvm[@]}" -XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationLocal -XX:-BytecodeVerificationRemote \
        com.starsector.prepatcher.headless.core.MountCheck common >> ../"$mode".log
    cd "$out"
done
grep -Eq '^\[Index\] skipped directory probes=[1-9]' owners.err
diff -u true.log false.log
diff -u false.log owners.log
tail -1 false.log
