#!/usr/bin/env bash
# Read raw entries, without initializing mod classes. Output is diagnostic, not an isolation test.
set -euo pipefail
game=$(realpath "${1:?Pass the RC10 mod pack directory}")
run=$(realpath "${2:?Pass a run directory containing loaded-mods.tsv}")
tests=$(cd "$(dirname "$0")" && pwd)
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT
cd "$temp"
jdk="$game/jdk-28+13-linux/bin"
"$jdk/javac" -Xlint:all -Werror -proc:none -d classes "$tests"/StaticScan.java
"$jdk/java" -Xmx512m -XX:ActiveProcessorCount=2 -cp classes StaticScan \
    "$game/mods" "$run" "$(realpath "$tests/../../../..")"
