#!/usr/bin/env bash
set -euo pipefail
game="$(realpath "${1:?Pass the RC10 mod pack directory}")"
mod="$game/mods/sylphon (UNOBTAINABLE OUTSIDE THE MODPACK)/jars/SylphonRnD.jar"
source "$(dirname "$0")/../stake/check.sh" veritas "${2:-}"
