#!/usr/bin/env bash
# After build.sh, pass OUT_DIR, a 600-tick first-hit scene and a 180-tick Vayra scene.
set -euo pipefail
here=$(dirname "$0")
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
"${CXX:-c++}" -std=c++20 -O2 -Wall -Wextra -Werror -I"$here/../../../source/headless/vulkan" \
    "$here/motion.cpp" -o "$scratch/motion"
"$scratch/motion"
python3 -B "$here/checks.py" "${1:?Pass build directory}/scene-vk" \
    "${2:?Pass first-hit scene.tsv}" "${3:?Pass Vayra scene.tsv}"
