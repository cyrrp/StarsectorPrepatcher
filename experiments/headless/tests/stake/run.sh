#!/usr/bin/env bash
set -euo pipefail
game="$(realpath "${1:?Pass the RC10 mod pack directory}")"
mod="$game/mods/Sephira Conclave-2.0d/jars/SConclave.jar"
source "$(dirname "$0")/check.sh" stake "${2:-}"
