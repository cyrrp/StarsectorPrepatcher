#!/usr/bin/env bash
# Run the standard structural and linkage checks against the actual campaign agent.
set -euo pipefail
here=$(realpath "$(dirname "$0")")
project=$(realpath "$here/../../..")
game=$(realpath "${1:?Pass the RC10 root}")
lab=$(realpath -m "${2:?Pass a new temporary directory}")
case "$lab/" in
    "$game/"*|"$project/"*) echo "Choose a lab outside the checkout and game" >&2; exit 2 ;;
esac
export STARSECTOR_ROOT="$game"
export JAVA_HOME=${JAVA_HOME:-"$game/jdk-28+13-linux"}

cd "$project"
mkdir -- "$lab"
# Copy only release inputs, never the game or a previous work directory.
mapfile -t inputs < <(cut -c 67- SHA256SUMS.txt)
cp --parents -t "$lab" -- SHA256SUMS.txt "${inputs[@]}"
cp -R experiments "$lab/"
cd "$lab"
sha256sum --quiet --check SHA256SUMS.txt
campaign="$project/source/headless/campaign"
bash "$campaign/build.sh" "$game" "$lab/CampaignAgent.jar"
mv CampaignAgent.jar agent/StarsectorPrepatcherAgent.jar
cp -R "$campaign/agent" source/
for change in "$campaign"/{market,steps}.patch "$here/checks.patch"; do
    patch --batch --fuzz=0 -p1 < "$change"
done
for config in prepatcher.properties profiles/{safe,debug,aggressive}.properties; do
    cat "$campaign/prepatcher.properties" >> "$config"
done
probe=$(mktemp -d)
trap 'rm -rf -- "$probe"' EXIT
cp="agent/StarsectorPrepatcherAgent.jar:$game/starsector-core/starfarer.api.jar"
"$JAVA_HOME/bin/javac" -proc:none -cp "$cp" -d "$probe" "$here"/{GridComposition,StormGridCheck,TradeScope}.java
sed -e 's/^patch.hyperspaceGridSteps=true$/patch.hyperspaceGridSteps=false/' \
    -e 's/^patch.slipstreamGeometry=true$/patch.slipstreamGeometry=false/' prepatcher.properties >"$probe/control.properties"
"$JAVA_HOME/bin/java" -cp "$probe:$cp" com.starsector.prepatcher.agent.GridComposition prepatcher.properties "$probe/control.properties"
"$JAVA_HOME/bin/java" -cp "$probe:$cp" com.starsector.prepatcher.agent.StormGridCheck
nex=${NEX_JAR:-"$game/mods/Nexerelin/jars/ExerelinCore.jar"}
aotd=${AOTD_TOOLBOX_JAR:-"$game/mods/AoTD-Theory-Of-Toolbox-Scheduler-Fork/jars/AoTDToolboxTheory.jar"}
"$JAVA_HOME/bin/java" -cp "$probe:$cp:$nex:$aotd" com.starsector.prepatcher.agent.TradeScope prepatcher.properties
# The private tree has new sources, a different agent and changed profiles.
# Keep the full checksum gate in tools/Verify.java for this tree as well.
{ printf '%s\n' "${inputs[@]}"; find source/agent -type f; } |
    LC_ALL=C sort -u | xargs -d '\n' sha256sum -- > SHA256SUMS.txt
