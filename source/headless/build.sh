#!/usr/bin/env bash
# Build the experimental session library without the runner, client or any game payload.
set -euo pipefail
game=$(realpath "${1:?Pass the RC10 game directory}")
output=${2:?Pass a new JAR path}
src=$(realpath "$(dirname "$0")")
jdk="${JAVA_HOME:-"$game/jdk-28+13-linux"}/bin"
core="$game/starsector-core"
cp="$core/starfarer.api.jar:$core/starfarer_obf.jar:$core/fs.common_obf.jar:$core/json.jar:$game/mikohime/lwjgl_util.jar"
mkdir -p "$(dirname "$output")"
tmp=$(mktemp -d "$(dirname "$output")/.headless.XXXXXXXX")
trap 'rm -rf -- "$tmp"' EXIT

"$jdk/javac" --release 28 -encoding UTF-8 -proc:none -Xlint:all -Werror -cp "$cp" -d "$tmp/classes" \
    "$src"/com/starsector/prepatcher/headless/{,compat/}*.java
"$jdk/jar" --create --file "$tmp/session.jar" --date=2026-01-01T00:00:00Z -C "$tmp/classes" .
# Publish only a complete artifact. An existing output belongs to the caller.
ln -T "$tmp/session.jar" "$output"
