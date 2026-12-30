#!/usr/bin/env bash
# No game or graphics classes on either classpath.
set -euo pipefail
session=$(realpath "$(dirname "$0")/../../../../source/headless/com/starsector/prepatcher/headless")
here=$(cd "$(dirname "$0")" && pwd)
jdk="${1:?Pass the RC10 mod pack directory}/jdk-28+13-linux/bin"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
"$jdk/javac" -Xlint:all -Werror -proc:none -cp "$tmp" -d "$tmp" \
    "$here"/../../src/{FrameSampler,ViewPublisher}.java "$session"/{CombatEvent,CombatFrame,CombatView,client/{FrameArchive,LatestFrames}}.java \
    "$here"/{LatestCheck,ViewCheck}.java
"$jdk/java" -Xverify:all -XX:ActiveProcessorCount=2 -Xmx48m -cp "$tmp" LatestCheck
"$jdk/java" -Xverify:all -XX:ActiveProcessorCount=2 -Xmx48m -DliveView=true -cp "$tmp" ViewCheck "$tmp"
