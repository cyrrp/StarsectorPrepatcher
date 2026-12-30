#!/usr/bin/env bash
# After build.sh, pass OUT_DIR, a 600-tick first-hit scene and a 180-tick Vayra scene.
set -euo pipefail
python3 -B "$(dirname "$0")/checks.py" "${1:?Pass build directory}/scene-vk" \
    "${2:?Pass first-hit scene.tsv}" "${3:?Pass Vayra scene.tsv}"
