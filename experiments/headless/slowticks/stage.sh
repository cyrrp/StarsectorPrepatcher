#!/usr/bin/env bash
# Stage the experiments in a new, private source tree. Normal client builds never apply them.
set -euo pipefail
here=$(realpath "$(dirname "$0")")
project=$(realpath "$here/../../..")
game=$(realpath "${1:?Pass the RC10 root}")
lab=$(realpath -m "${2:?Pass a new temporary directory}")
case "$lab/" in
    "$game/"*|"$project/"*) echo "Choose a lab outside the checkout and game" >&2; exit 2 ;;
esac
export STARSECTOR_ROOT="$game"
export JAVA_HOME=${JAVA_HOME:-"$game/jdk-28+13-linux"}

cd "$project"
mkdir -- "$lab"
# Copy only release inputs, never the game or a previous work directory.
mapfile -t inputs < <(cut -c 67- SHA256SUMS.txt)
cp --parents -t "$lab" -- SHA256SUMS.txt "${inputs[@]}"
cp -R experiments "$lab/"
cd "$lab"
sha256sum --quiet --check SHA256SUMS.txt
cp -R "$here/source/." source/
patch --batch --fuzz=0 -p1 < "$here/bindings.patch"
bash build-agent.sh
bash source/headless/campaign/build.sh "$game" "$lab/out/CampaignAgent.jar"
