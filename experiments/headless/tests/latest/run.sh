#!/usr/bin/env bash
# No game or graphics classes on either classpath.
set -euo pipefail
library=$(realpath "$(dirname "$0")/../../../../source/headless/build.sh")
here=$(cd "$(dirname "$0")" && pwd)
jdk="${1:?Pass the RC10 mod pack directory}/jdk-28+13-linux/bin"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
bash "$library" "$1" "$tmp/client.jar" client
"$jdk/javac" --limit-modules java.base -Xlint:all -Werror -proc:none -cp "$tmp/client.jar" -d "$tmp" \
    "$here"/{LatestCheck,ViewCheck}.java
for test in LatestCheck com.starsector.prepatcher.headless.client.ViewCheck; do
    "$jdk/java" --limit-modules java.base -Xverify:all -XX:ActiveProcessorCount=2 -Xmx48m \
        -cp "$tmp:$tmp/client.jar" "$test" "$tmp"
done
