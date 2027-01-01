#!/usr/bin/env bash
# check.sh supplies a prebuilt JAR. A single suite builds the same library in its own scratch directory.
set -euo pipefail
if [[ -n ${3:-} ]]; then
    realpath -e "$3"
else
    bash "$(dirname "$0")/../../../source/headless/build.sh" "$1" "$2/${4:-session}.jar" "${4:-all}" >&2
    printf '%s\n' "$2/${4:-session}.jar"
fi
