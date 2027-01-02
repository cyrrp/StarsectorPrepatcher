#!/usr/bin/env bash
# One-time developer setup. The window builds themselves run offline.
set -euo pipefail
cd "$(dirname "$0")"
target=${1:-linux}
case "$target" in
    linux) sys=() ;;
    win64)
        sys=(-DCMAKE_SYSTEM_NAME=Windows)
        export CC="${CC:-x86_64-w64-mingw32-gcc}" CXX="${CXX:-x86_64-w64-mingw32-g++}" ;;
    *) echo "Usage: $0 [linux|win64]" >&2; exit 2 ;;
esac
version=16.2.0
sha=01985335785c97906a91afe3cb5ee015997696181ec6c125bab5555602ba08e2
out=$(realpath -m "${GLSLANG_ROOT:-../../../.toolcache/headless/glslang-$version}/$target")
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
cd "$work"
curl -fsSL "https://codeload.github.com/KhronosGroup/glslang/tar.gz/refs/tags/$version" -o src.tar.gz
echo "$sha  src.tar.gz" | sha256sum -c
tar xzf src.tar.gz
cd "glslang-$version"
cmake -S . -B ../build "${sys[@]}" -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_LIBDIR=lib \
    -DBUILD_SHARED_LIBS=OFF -DBUILD_EXTERNAL=OFF -DENABLE_OPT=OFF -DENABLE_HLSL=OFF \
    -DGLSLANG_TESTS=OFF -DENABLE_GLSLANG_BINARIES=OFF -DENABLE_EXCEPTIONS=ON
cmake --build ../build --parallel "${CMAKE_BUILD_PARALLEL_LEVEL:-2}"
cmake --install ../build --prefix "$out"
{
    echo "Khronos glslang $version"
    grep -rhE 'Copyright *\([cC]\)' glslang SPIRV |
        sed -E 's|^[ /*#]+||;s/Foundation,$/Foundation, Inc./' | LC_ALL=C sort -u
    sed -n '1,/^\*\//p' glslang/MachineIndependent/gl_types.h
    cat LICENSE.txt
} >"$out/GLSLANG-LICENSE.txt"
