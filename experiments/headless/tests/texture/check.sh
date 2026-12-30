#!/usr/bin/env bash
# Usage: bash check.sh /path/to/RC10
set -euo pipefail
game=$(realpath "${1:?expected game directory}")
lab=$(realpath "$(dirname "$0")/../..")
session="$lab/../../source/headless/com/starsector/prepatcher/headless"
out=$(mktemp -d)
echo "Temporary output $out"
mounts=()
for jar in fs.common_obf log4j-1.2.9 lwjgl lwjgl_util json xstream-1.4.10 starfarer.api starfarer_obf; do
    mounts+=(--ro-bind "$game/starsector-core/$jar.jar" "/libgame/$jar.jar")
done
pp="$game/mods/StarsectorPrepatcher"
bwrap --unshare-all --die-with-parent --new-session --cap-drop ALL --clearenv --tmpfs /tmp --proc /proc --dev /dev \
    --ro-bind /usr /usr --ro-bind /lib /lib --ro-bind /lib64 /lib64 --ro-bind /bin /bin --ro-bind /etc/ld.so.cache /etc/ld.so.cache \
    --ro-bind "$game/jdk-28+13-linux" /jdk "${mounts[@]}" \
    --ro-bind "$game/mods/foiler_hydro/jars/Hydrofoil.jar" /hydro.jar \
    --ro-bind "$game/mods/HaloDynamicsShipIndustry_EN-master/jars/HaloDynamicsShipIndustry.jar" /hsi.jar \
    --ro-bind "$game/mods/free_cam_2025-0.3.2/free_cam_2025.jar" /camera.jar \
    --ro-bind "$game/mods/Combat Radar/jars/lw_Radar.jar" /radar.jar \
    --ro-bind "$game/mods/QoL Pack-1.5.2/jars/QoLPack.jar" /qol.jar \
    --ro-bind "$game/mods/ApproLight/jars/ApproLightCore.jar" /appro.jar \
    --ro-bind "$game/mods/zz GraphicsLib-1.12.4/jars/Graphics.jar" /graphics.jar \
    --ro-bind "$game/mods/LazyLib/jars/LazyLib.jar" /lazy.jar \
    --ro-bind "$game/mods/LazyLib/jars/internal/Kotlin-Runtime.jar" /kotlin.jar \
    --ro-bind "$game/mods/BoxUtil/jars/BoxUtilMod.jar" /box.jar \
    --ro-bind "$game/starsector-core/graphics/illustrations/urban00.jpg" /urban.jpg \
    --ro-bind "$game/starsector-core/graphics/ships/astral/astral.png" /astral.png \
    --ro-bind "$pp/agent/StarsectorPrepatcherAgent.jar" /pp.jar --ro-bind "$pp/prepatcher.properties" /pp.properties \
    --ro-bind "$lab/src" /src --ro-bind "$lab/tests/texture" /tests --ro-bind "$lab/tests/images/C.java" /C.java \
    --ro-bind "$session/core" /core --ro-bind "$session/compat" /compat \
    --bind "$out" /output \
    --setenv LANG C.UTF-8 --chdir /output /bin/bash -euo pipefail <<'CHECK'
/jdk/bin/javac -proc:none -d classes /core/{CpuTextureLoader,CpuTextureStore,RasterStatistics,ImageDecodeQueue,TextureCatalog}.java
cp="core:classes:/libgame/fs.common_obf.jar:/libgame/log4j-1.2.9.jar"
/jdk/bin/javac -proc:none -cp "$cp" -d core /tests/core/CoreTextureCheck.java
for main in PrepareCore CoreTextureCheck; do
    /jdk/bin/java -Djava.awt.headless=true -Xverify:all -cp "$cp" "$main"
done
/jdk/bin/javac -proc:none -cp "classes:/libgame/fs.common_obf.jar" -d classes /core/DirectImages.java /tests/core/{CoreImages,CatalogCheck}.java
/jdk/bin/java -Djava.awt.headless=true -Xverify:all -cp "classes:/libgame/fs.common_obf.jar:/libgame/log4j-1.2.9.jar" PrepareFast
/jdk/bin/java -Djava.awt.headless=true -Xverify:all -cp "fast:$cp" CoreImages
catalog=(/jdk/bin/java -Djava.awt.headless=true -Xverify:all -cp "fast:$cp")
"${catalog[@]}" CatalogCheck off > off.log
for mode in write read; do
    /jdk/bin/java -Djava.awt.headless=true -Xverify:all -cp "classes:/libgame/fs.common_obf.jar:/libgame/log4j-1.2.9.jar" PrepareFast "$mode"
    "${catalog[@]}" CatalogCheck "$mode" > "$mode.log"
    diff -u <(grep '^RESULT' off.log) <(grep '^RESULT' "$mode.log")
done
/jdk/bin/javac -proc:none -cp classes -d classes /core/{StartupDevice,PluginOrder,TextureExport,ScriptHierarchy}.java /compat/{CampaignModDevices,LazyFontBuffers,CpuTextureHydro,NoGpuBoxUtil,ModDevices}.java /src/{RunPhase,Counts}.java
/jdk/bin/javac --release 17 -proc:none -cp classes -d stubs /src/stubs/opengl/GL11.java
/jdk/bin/javac --release 17 -proc:none -d caps /src/stubs/opengl/ContextCapabilities.java
/jdk/bin/javac -proc:none -cp "classes:stubs:/libgame/*" -d classes /core/TextureCapture.java /src/{CpuTexture*,DirectImages,ImagePrefetch,LoadTiming,BootGraphics*,ResourceOrder,StubSymbols}.java /tests/*.java
/jdk/bin/javac -proc:none -cp "classes:/libgame/*" -d fixture /C.java /tests/worker/WorkerCheck.java
for mode in rows packed workers verify; do
    jvm=(/jdk/bin/java -Djava.awt.headless=true -DpixelScan="$mode" -DimageWorkers=2 -Xverify:all)
    "${jvm[@]}" -cp "fixture:classes:/libgame/*" PrepareWorkers
    "${jvm[@]}" -cp "worker:fixture:classes:/libgame/*" WorkerCheck | tee "worker-$mode.log"
    grep -q ' workers=2 reads=5 hits=5 .* submitted=6 ' "worker-$mode.log"
    case "$mode" in
        packed)  grep -q ' images=5 pixels=1280 verified=0 reused=0$' "worker-$mode.log" ;;
        workers) grep -q ' images=5 pixels=1280 verified=0 reused=2$' "worker-$mode.log" ;;
        verify)  grep -q ' images=5 pixels=1280 verified=5 reused=2$' "worker-$mode.log" ;;
    esac
done
/jdk/bin/java -Xverify:all -cp "classes:/libgame/*:/hydro.jar" HydroCheck
/jdk/bin/javac --release 17 -proc:none -cp "classes:stubs:/libgame/*" -d hydro-stubs /src/stubs/opengl/{Display,GL30}.java
for mode in control cpu; do
    /jdk/bin/java -Djava.awt.headless=true -Xverify:all -cp "classes:hydro-stubs:stubs:/libgame/*:/hydro.jar" DistantCheck "$mode" > "hydro-$mode.log"
done
diff -u hydro-control.log hydro-cpu.log
/jdk/bin/java -Xverify:all -cp "classes:/libgame/*:/hydro.jar:/hsi.jar:/camera.jar:/box.jar:/radar.jar:/appro.jar:/graphics.jar:/lazy.jar:/kotlin.jar:/qol.jar" BootCheck
echo 'Premain-Class: TextureCheck' > agent.mf
/jdk/bin/jar cfm patch.jar agent.mf -C classes .
for mode in vanilla cpu; do
    mkdir -p "$mode/agent"
    cp /pp.jar "$mode/agent/StarsectorPrepatcherAgent.jar"
    sed '/^patch.graphicsLibPerSpriteNormalCache=/d' /pp.properties > "$mode/prepatcher.properties"
    echo -e '\npatch.graphicsLibPerSpriteNormalCache=false' >> "$mode/prepatcher.properties"
    /jdk/bin/java --add-opens=java.base/java.nio=ALL-UNNAMED --add-opens=java.base/jdk.internal.ref=ALL-UNNAMED \
        -Djava.awt.headless=true -DpixelScan=verify -Xverify:all -Xmx512m -XX:ActiveProcessorCount=2 \
        "-javaagent:patch.jar=$mode" "-javaagent:$mode/agent/StarsectorPrepatcherAgent.jar" \
        -cp "classes:/libgame/*" TextureCheck "$mode" > "$mode.log"
    grep -E '^\[Call|^\[Probe|median [0-9]|^CASE load' "$mode.log"
done
if grep '^\[Call' cpu.log | grep -vE ' GL11\.(glGetInteger|glGetTexLevelParameteri|glIsTexture) '; then exit 1; fi
test "$(grep -c ^CASE cpu.log)" -eq 103
grep -qE '^\[Probe\] pixel scan mode=verify images=[1-9][0-9]* pixels=[1-9][0-9]* verified=[1-9][0-9]* reused=[1-9]' cpu.log
diff -u <(grep '^CASE' vanilla.log) <(grep '^CASE' cpu.log)
echo "Identical cases $(grep -c ^CASE cpu.log)"
mkdir capture
cd capture
ln -s ../stubs stubs
for mode in disabled name pixels storage limit export; do
    enabled=true
    if [[ $mode == disabled ]]; then enabled=false; fi
    /jdk/bin/java -Djava.awt.headless=true -Xverify:all -Xmx224m -XX:ActiveProcessorCount=2 \
        -DcaptureTextures="$enabled" -javaagent:../patch.jar=cpu -cp "../classes:/libgame/*" CaptureCheck "$mode"
done
CHECK
