#!/usr/bin/env bash
# Execute the RC10 movement instructions without loading a sector or invoking a game save.
set -euo pipefail
game=$(realpath "${1:?Pass the RC10 mod pack directory}")
here=$(cd "$(dirname "$0")" && pwd)
core="$game/starsector-core"
jdk="$game/jdk-28+13-linux/bin"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
cp="$core/starfarer_obf.jar:$core/starfarer.api.jar:$core/fs.common_obf.jar:$core/lwjgl_util.jar:$core/lwjgl.jar:$core/log4j-1.2.9.jar:$core/json.jar:$core/xstream-1.4.10.jar"
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$cp" -d "$tmp/classes" "$here"/*.java \
    "$here"/../random/RepairFixture.java "$here"/../../../../source/agent/com/starsector/prepatcher/agent/IllegalObfuscatedMemberNameRepair.java
echo "Premain-Class: MovementFixture" > "$tmp/m"
"$jdk/jar" --create --file "$tmp/test.jar" --manifest "$tmp/m" -C "$tmp/classes" .
"$jdk/java" -Djava.awt.headless=true -Xverify:all -Xmx192m -XX:ActiveProcessorCount=2 \
    -javaagent:"$tmp/test.jar" -cp "$tmp/test.jar:$cp" MovementCheck
