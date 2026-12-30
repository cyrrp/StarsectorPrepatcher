# Shared isolated tracker test. No implementation JAR, mod bootstrap or graphics context.
session=$(realpath "$(dirname "${BASH_SOURCE[0]}")/../../../../source/headless/com/starsector/prepatcher/headless")
core="$game/starsector-core"
jdk="${JAVA_HOME:?Set JAVA_HOME to JDK 28}"
cd "$(dirname "${BASH_SOURCE[0]}")"
classes="$(mktemp -d)"
trap 'rm -rf -- "$classes"' EXIT
cp="$classes:$core/starfarer.api.jar:$core/lwjgl_util.jar:$core/json.jar:$core/log4j-1.2.9.jar"
cp+=":$game/mods/LazyLib/jars/LazyLib.jar:$mod"
"$jdk/bin/javac" -proc:none -sourcepath "$classes" -cp "$cp" -d "$classes" \
    "$session"/{SimulationRandomStream,core/ScriptHierarchy,core/ArcGeometry,core/*Random*,compat/ModRandom*}.java \
    "$session"/{CombatEvent,compat/{DamageTrackers,DelayedDamage,Splinter*,Stake*,VeritasTick}}.java \
    ../../src/SimulationRandom*.java TrackerCheck.java
"$jdk/bin/java" -Xverify:all -Djava.awt.headless=true -cp "$cp" TrackerCheck "$1"
