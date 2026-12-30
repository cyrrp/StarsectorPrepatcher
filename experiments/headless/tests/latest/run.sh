#!/usr/bin/env bash
# No game or graphics classes on either classpath.
set -euo pipefail
library=$(realpath "$(dirname "$0")/../../../../source/headless/build.sh")
here=$(cd "$(dirname "$0")" && pwd)
game=$(realpath "${1:?Pass the RC10 mod pack directory}")
jdk="$game/jdk-28+13-linux/bin"
tmp=$(realpath "$(mktemp -d)")
trap 'rm -rf -- "$tmp"' EXIT
bash "$library" "$game" "$tmp/client.jar" client
"$jdk/javac" --limit-modules java.base -Xlint:all -Werror -proc:none -cp "$tmp/client.jar" -d "$tmp" \
    "$here"/../{ArchiveCheck,SignalsCheck}.java "$here"/{LatestCheck,ViewCheck}.java
cd "$tmp"
for test in ArchiveCheck SignalsCheck LatestCheck com.starsector.prepatcher.headless.client.ViewCheck; do
    "$jdk/java" --limit-modules java.base -Xverify:all -XX:ActiveProcessorCount=2 -Xmx48m \
        -cp "$tmp:$tmp/client.jar" "$test" "$tmp"
done
