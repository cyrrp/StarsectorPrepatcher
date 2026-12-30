#!/usr/bin/env bash
# Build the Vulkan probe first. JDK 28, Python 3 and a Vulkan ICD suffice for this test.
set -euo pipefail
out="$(realpath "${1:?Pass the Vulkan build directory}")"
jdk="${JAVA_HOME:?Set JAVA_HOME to JDK 28}"
cd "$(dirname "$0")"
classes="$(mktemp -d)"
trap 'rm -rf -- "$classes"' EXIT
core=../../../source/headless/com/starsector/prepatcher/headless/core
"$jdk/bin/javac" -proc:none -d "$classes" "$core"/{CpuTextureStore,TextureExport}.java TextureFixture.java
"$jdk/bin/java" -Djava.awt.headless=true -cp "$classes" TextureFixture |
    python3 -B texture_checks.py "$out/scene-vk"
