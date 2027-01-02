#!/usr/bin/env bash
# Build the temporary market agent and exercise its public boundary with a synthetic sector.
set -euo pipefail
session=$(realpath "$(dirname "$0")/../../../../source/headless/com/starsector/prepatcher/headless")
game=$(realpath "${1:?expected game directory}")
lab=$(realpath "$(dirname "$0")/../..")
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
mkdir -p "$work/tmp" "$work/classes" "$work/mods/StarsectorPrepatcher/agent"
agent="$work/mods/StarsectorPrepatcher/agent/StarsectorPrepatcherAgent.jar"
bash "$lab/../../source/headless/campaign/build.sh" "$game" "$agent"
j="$game/jdk-28+13-linux/bin"
cp="$work/classes:$agent:$game/mods/CPG/jars/CPG.jar:$game/mods/MnemonicSensors-0.2.3/jars/MnemonicSensors.jar"
cp+=":$game/mods/QoL Pack-1.5.2/jars/QoLPack.jar:$game/mods/LazyLib/jars/LazyLib.jar"
stripe=("$game"/mods/*RedStripeKn*/jars/"Red Stripe.jar")
goat=("$game"/mods/Goat_Aviat*/jars/Goat_Aviation_Bureau_ss.jar)
jc=("$game"/mods/SF-*/jars/jc_asm.jar)
cp+=":${stripe[0]}:${goat[0]}:${jc[0]}"
cp+=":$game/mods/Legacy-of-Arkgneisis - ModpackVersion/jars/al_arkleg.jar"
cp+=":$game/mods/Magellan Protectorate Plus-v1.3/jars/Magellans.jar"
cp+=":$game/mods/Amazigh's Ship Foundry-1.7.1/jars/ASF.jar"
cp+=":$game/mods/HTE/jars/HTE.jar:$game/mods/Novum Agrum Extractions/jars/NAX.jar"
cp+=":$game/mods/Apex Design Collective (CRASHCODE FREE)/jars/ADC.jar:$game/mods/prv Library/jar/prvlib.jar"
cp+=":$game/mods/asteroid_mining-aicode/wfpasm.jar"
cp+=":$(python3 -B "$lab/tests/mod_jar.py" "$game" Nightcross nightcross.jar)"
cp+=":$game/mods/Known Skies-1.1.0/jars/KS.jar:$game/mods/Unknown Skies/jars/US.jar:$game/mods/LunaLib/jars/LunaLib.jar"
cp+=":$game/mods/TLL/jars/TLL.jar"
cp+=":$game/mods/Industrial.Evolution/jars/IndEvo.jar"
cp+=":$game/mods/DRAPE (PIRATE SHIP BLENDER)/jars/DRAPE.jar"
ef=("$game"/mods/EUROPA\ FEDERATION-*/jars/EF.jar)
cp+=":${ef[0]}"
cp+=":$game/mods/Stinger Shipyards - FIXED/jars/sex.jar"
cp+=":$(python3 -B "$lab/tests/mod_jar.py" "$game" uaf UAF.jar)"
cp+=":$game/mods/ApproLight/jars/ApproLightCore.jar:$game/mods/ApproLightPlus/jars/ApproLightPlusCore.jar"
cp+=":$game/mods/Second-in-Command-2.0.0/jars/SecondInCommand.jar"
cp+=":$(python3 -B "$lab/tests/mod_jar.py" "$game" SEEKER SEEKER.jar)"
cp+=":$game/mods/AoTD- Vaults of Knowledge-6.0.1/jars/Vok.jar"
cp+=":$game/mods/Roider Union/jars/RoiderUnion.jar"
cp+=":$game/mods/Landlordsector/jars/Landlordsector.jar"
cp+=":$game/mods/AoTD - Dreams of Past-3.1.0/jars/Cryos.jar"
cp+=":$game/mods/Knights of Ludd/jars/KnightsOfSelkie.jar:$game/mods/MagicLib/jars/MagicLib.jar"
cp+=":$game/mods/Lost.Sector1.0.b/jars/Lost.Sector.jar"
cp+=":$game/mods/Starlords_Temp-master/jars/StarLords.jar"
cp+=":$(python3 -B "$lab/tests/mod_jar.py" "$game" aotd_theory_of_toolbox AoTDToolboxTheory.jar)"
cp+=":$game/mods/JaydeeProficiencies-2.1.0/jars/JaydeeProficiencies.jar"
cp+=":$game/mods/Alkemia Armoury-1.0.1/jars/alkemia-armoury.jar"
cp+=":$game/mods/zz Tahlan Additions/jars/tahlanadditions.jar:$game/mods/LazyLib/jars/internal/Kotlin-Runtime.jar"
cp+=":$game/mods/tahlan-shipworks/jars/TahlanShipworks.jar"
cp+=":$game/mods/What we left behind-4.5.3/jars/niko_morePlanetaryConditions.jar"
cp+=":$(python3 -B "$lab/tests/mod_jar.py" "$game" assortment_of_things RandomAssortmentofThings.jar)"
cp+=":$game/mods/foiler_hydro/jars/Hydrofoil.jar"
cp+=":$game/mods/SpaceTruckin [v1.4a]/SpaceTruckin.jar"
cp+=":$game/mods/Unthemed Weapons Collection/jars/UnthemedWeaponsCollection.jar"
cp+=":$game/mods/RogueliteSector/jars/RogueliteSector.jar"
for jar in fs.common_obf log4j-1.2.9 lwjgl lwjgl_util json xstream-1.4.10 commons-compiler janino starfarer.api starfarer_obf; do
    cp="$cp:$game/starsector-core/$jar.jar"
done
# A literal "!/" in the mod directory is also the nested JAR URL separator.
fox="$work/foxtwo.jar"
cp "$game/mods/(TESTING)(ANNOYING) FoxTwo Ship Pack!/src/gcsJar.jar" "$fox"
cd "$work"
"$j/javac" -proc:none -sourcepath "$session/../../../.." -d classes -cp "$cp:$fox" "$lab/src/"{Campaign*,OrbitPlacement,SectorWriter,RunPhase,Monitor}.java "$session"/{core/Campaign*,core/NewCampaign,compat/NexCampaign,compat/CampaignEuropa,core/GameResources,core/StartupDevice,core/PluginOrder,core/ScriptHierarchy,compat/ModCampaignRandom*,compat/CampaignTrade,compat/CampaignBudget,compat/CampaignDialogs,compat/CampaignModDevices,SimulationRandomStream}.java \
    "$lab/tests/random/RepairFixture.java" "$lab/tests/campaign/"*.java
"$j/java" -Djava.awt.headless=true -Xverify:all -cp "$cp" PromotionCheck
"$j/java" -Djava.awt.headless=true -Xverify:all -cp "$cp" CampaignBootCheck
for reload in false true; do
    "$j/java" -Djava.awt.headless=true -DcampaignSave=true -DcampaignReload="$reload" -Xverify:all -cp "$cp" \
        CampaignBootCheck "$lab/../../prepatcher.properties"
    "$j/java" -Djava.awt.headless=true -DsaveAt=120 -DcampaignReload="$reload" -Xverify:all -cp "$cp" \
        CampaignBootCheck "$lab/../../prepatcher.properties"
done
"$j/java" -Djava.awt.headless=true -DcampaignSave=true -DcampaignReload=true -DtraceCallers=true \
    -Xverify:all -cp "$cp" CampaignBootCheck "$lab/../../prepatcher.properties"
"$j/java" -Djava.awt.headless=true -DcampaignSave=true -DcampaignReload=true -DobserveReload=true \
    -Xverify:all -cp "$cp" CampaignBootCheck "$lab/../../prepatcher.properties"
"$j/java" -Xverify:all --enable-native-access=ALL-UNNAMED -Djava.io.tmpdir="$work/tmp" -cp "$cp" com.starsector.prepatcher.headless.core.CampaignSaveCheck
"$j/java" -Djava.awt.headless=true -Xverify:all -cp "$cp" CampaignReloadCheck
printf 'Premain-Class: CampaignObservationCheck$Agent\nCan-Retransform-Classes: true\n' > observation-manifest
"$j/jar" --create --file observation.jar --manifest observation-manifest -C classes .
"$j/java" -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -Xverify:all \
    -javaagent:observation.jar -cp "$cp" com.starsector.prepatcher.headless.core.DeploymentCheck
for trace in false true; do
    "$j/java" -Djava.awt.headless=true -DtraceCallers="$trace" -Dlog4j.defaultInitOverride=true -Xverify:all \
        -javaagent:observation.jar -cp "$cp" CampaignObservationCheck
done
python3 -B "$lab/tests/campaign/ObserveReloadCheck.py"
"$j/java" -Djava.awt.headless=true -Xverify:all -cp "$cp" CampaignEuropaCheck
echo 'Premain-Class: CampaignBootCheck' > manifest
"$j/jar" --create --file actions.jar --manifest manifest -C classes .
"$j/java" -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -Xverify:all -Xmx256m -javaagent:actions.jar \
    -cp "$cp" com.starsector.prepatcher.headless.core.CampaignActionCheck
for encounter in false true; do
    "$j/java" -Djava.awt.headless=true -javaagent:actions.jar -Dencounter="$encounter" -Xverify:all -cp "$cp" CampaignEncounterCheck "$lab/../../prepatcher.properties"
done
"$j/java" -Djava.awt.headless=true -Xverify:all -cp "$cp" WorldCheck
"$j/java" -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -Xverify:all \
    -cp "$cp:$(python3 -B "$lab/tests/mod_jar.py" "$game" ashlib ashlib.jar)" WorldEconomyCheck
"$j/java" -Djava.awt.headless=true -Xverify:all -cp "$cp" WorldLoadCheck
"$j/java" -Djava.awt.headless=true -Xverify:all -cp "$cp" WorldCachesCheck
"$j/java" -Djava.awt.headless=true -Xverify:all -cp "$cp" WorldRelationsCheck
"$j/java" -Djava.awt.headless=true -Xverify:all -cp "$cp" WorldOffersCheck
"$j/java" -Djava.awt.headless=true -Xverify:all -cp "$cp" WorldMeteorCheck
"$j/java" -Djava.awt.headless=true -Xverify:all -cp "$cp:$game/mods/Bultach Coalition - Test/jars/ORKS.jar:$game/mods/JaydeePiracy-6.1.0/jars/JaydeePiracy.jar" WorldWrecksCheck
"$j/java" -Djava.awt.headless=true -Xverify:all -cp "$cp:$fox" WorldFoxTwoCheck
"$j/java" -Djava.awt.headless=true -Dlog4j.defaultInitOverride=true -Xverify:all \
    -cp "$cp:$game/mods/(UNTESTED) Starpocalypse/starpocalypse.jar" WorldDamageCheck
"$j/java" -Djava.awt.headless=true -Xverify:all \
    -cp "$cp:$game/mods/StarsectorPolaris-master/jars/Polaris_Prime.jar" WorldPolarisCheck
"$j/java" -Djava.awt.headless=true -Xverify:all --add-opens=java.base/java.util=ALL-UNNAMED \
    --add-opens=java.base/java.lang.reflect=ALL-UNNAMED --add-opens=java.base/java.text=ALL-UNNAMED \
    --add-opens=java.desktop/java.awt.font=ALL-UNNAMED -cp "$cp" WorldSalvageYardsCheck
"$j/java" -Djava.awt.headless=true -Xverify:all -cp "$cp" WorldPropertyCheck
"$j/java" -Djava.awt.headless=true -Xverify:all -cp "$cp" WorldTradeCheck
printf 'Premain-Class: CampaignTradeCheck$Agent\nCan-Retransform-Classes: true\n' > exchange-manifest
"$j/jar" --create --file exchange.jar --manifest exchange-manifest -C classes .
for trace in false true; do
    "$j/java" -Xverify:all -DworldStreams=true -DtraceCallers="$trace" -javaagent:exchange.jar -cp "$cp" CampaignTradeCheck
done
"$j/java" -Djava.awt.headless=true -DtraceCallers=true -Xverify:all -cp "$cp" WorldLordsCheck \
    "$game"/mods/avali_explorer*/data/scripts/world/AvaliModMarketGen.java
"$j/java" -Djava.awt.headless=true -Xverify:all -cp "$cp" EmptyStreamCheck
"$j/java" -Djava.awt.headless=true -DtraceCallers=true -DtraceUidCallbacks=907,925 -DcampaignSave=true -DcampaignReload=true \
    -Xverify:all -cp "$cp" StarAuditCheck "$lab/../../prepatcher.properties"
for flags in -DworldStreams=true -DtraceCallers=true '-DworldStreams=true -DtraceCallers=true'; do
    "$j/java" -Djava.awt.headless=true -Xverify:all $flags -cp "$cp" WorldIdsCheck
done
for streams in false true; do
    "$j/java" -Djava.awt.headless=true -DworldStreams="$streams" -Xverify:all -cp "$cp" \
        com.starsector.prepatcher.headless.core.CampaignCheck "$lab/../../prepatcher.properties"
done
