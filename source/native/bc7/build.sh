#!/usr/bin/env bash
# Build the two x86-64 JNI libraries on Linux. Output goes to .build/bc7/out/.
# Tested on Ubuntu 26.04 x86-64 with OpenJDK 17, GNU C++ 15.2, binutils 2.46,
# bash, curl, tar, gzip, dpkg-deb, sha256sum and the standard LLVM runtime
# dependencies (libedit, libffi8, libtinfo6, libzstd, liblzma and zlib).
# Everything downloaded is verified before use and unpacked under build/.
# No root, game installation, Python, Windows SDK or system cross compiler needed.
# Reuses the cache at BC7_CACHE (default build/cache), including for offline builds.
# Copy the three files under out/ to lib/bc7/ for packaging.
set -euo pipefail
export LC_ALL=C
src=$(cd -- "$(dirname -- "$0")" && pwd)
mkdir -p "$src/../../../.build/bc7"
cd -- "$src/../../../.build/bc7"
jdk=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
cache=${BC7_CACHE:-"$PWD/build/cache"}
mkdir -p "$cache" build/{linux,windows,tools} out
export TMPDIR="$PWD/build"

fetch() {
    local url="$1" digest="$2" file="$cache/${1##*/}"
    if [[ ! -f $file ]]; then
        curl --proto '=https' --proto-redir '=https' --retry 3 -fsSL "$url" -o "$file.part"
        printf '%s  %s\n' "$digest" "$file.part" | sha256sum -c -
        mv "$file.part" "$file"
    else
        printf '%s  %s\n' "$digest" "$file" | sha256sum -c -
    fi
}

# Upstream ISPCTextureCompressor revision used by the alpha_basic reference.
source_url=https://raw.githubusercontent.com/GameTechDev/ISPCTextureCompressor/cd0ef2cf78a80db293d7609100f027960f9e7205
fetch "$source_url/ispc_texcomp/ispc_texcomp.h" 6cc6541b086aad4848b581da6deff7acad7e749fec4d3985759d3dbcb98018b9
fetch "$source_url/ispc_texcomp/ispc_texcomp.cpp" dc79ef177d66f01034905019d296915ceaa5021b5d776ce668979523d92d79fe
fetch "$source_url/ispc_texcomp/kernel.ispc" 9562c59daf23621917ce91f6fb2f100343f3fc64ea4036202f3c5258ece4f479
fetch "$source_url/license.txt" c3b1335b5988cd4eb61994987f1f2b01002c88734c727d76a973b1722634757a
fetch https://raw.githubusercontent.com/openjdk/jdk17u/jdk-17.0.13%2B11/src/java.base/windows/native/include/jni_md.h dbf96659c4c840b15ef40237db0c65657eca7a70904225fc984deb38999df515
cp "$cache"/{ispc_texcomp.h,ispc_texcomp.cpp,kernel.ispc} build/
cp "$cache"/jni_md.h build/windows/

# The compiler uses LLVM 18.1.8. Use the same backend for Windows COFF.
fetch https://github.com/ispc/ispc/releases/download/v1.26.0/ispc-v1.26.0-linux.tar.gz a50e1d504a6e9bd719188ee57257d76475c8abee957ff9160307756c2a1bbe17
tar -xzf "$cache/ispc-v1.26.0-linux.tar.gz" -C build/tools
ispc=build/tools/ispc-v1.26.0-linux
# Checksums from signed package indexes at apt.llvm.org (bookworm 18)
# and archive.ubuntu.com (Resolute and Noble). Extract without installing.
while read -r digest url; do
    fetch "$url" "$digest"
    dpkg-deb -x "$cache/${url##*/}" build/tools
done <<'PACKAGES'
11d913210f42ba98c0da0293c237d463f2e0aabd2baf22539bcd89b1a46fb6fc https://apt.llvm.org/bookworm/pool/main/l/llvm-toolchain-18/libllvm18_18.1.8~++20240731024826+3b5b5c1ec4a3-1~exp1~20240731144843.145_amd64.deb
20ce55d2cda820f9a012064c0df4b25dcff18ad63869efa8744dc840799a88a7 https://apt.llvm.org/bookworm/pool/main/l/llvm-toolchain-18/llvm-18_18.1.8~++20240731024826+3b5b5c1ec4a3-1~exp1~20240731144843.145_amd64.deb
0855fa1d4a618550faac3a3e4352aa3226833b28184ad3c3b496a68a22c4eda2 https://archive.ubuntu.com/ubuntu/pool/universe/g/gcc-mingw-w64/gcc-mingw-w64-x86-64-posix_13.2.0-6ubuntu1+26.1_amd64.deb
52c3613f386e462ae71105d1a0b2a48d866ccb048ad253acff629c5a2291252d https://archive.ubuntu.com/ubuntu/pool/universe/g/gcc-mingw-w64/g++-mingw-w64-x86-64-posix_13.2.0-6ubuntu1+26.1_amd64.deb
f835050ed5b7fedf8f3242610fda1eb55b5472b72624f9a88de90c610b465552 https://archive.ubuntu.com/ubuntu/pool/universe/b/binutils-mingw-w64/binutils-mingw-w64-x86-64_2.45.90.20260125-1ubuntu1+13.3_amd64.deb
da40b9e2ae89d98d44b547a9e4fd01862858edb176bade9f12ad143e7ae7efe4 https://archive.ubuntu.com/ubuntu/pool/universe/m/mingw-w64/mingw-w64-x86-64-dev_13.0.0-2ubuntu1_all.deb
da9b2cb14134ca0ef3a31302df50295a2dd6fee7aa4fd888b11c6f72f8ab939e https://archive.ubuntu.com/ubuntu/pool/universe/m/mingw-w64/mingw-w64-common_13.0.0-2ubuntu1_all.deb
aca6b438e0b55b11cedcf1170a1ee26e7979e34192e34f6e6389e560908a5bfc https://archive.ubuntu.com/ubuntu/pool/universe/g/gcc-mingw-w64/gcc-mingw-w64-x86-64-posix-runtime_13.2.0-6ubuntu1+26.1_amd64.deb
d29c97a21a3e3254731cfac186e4d4e611e5e67d2c9a0430f6acfbd9acaefa2e https://archive.ubuntu.com/ubuntu/pool/main/i/icu/libicu74_74.2-1ubuntu3_amd64.deb
8c4efd7abe155df3cf0f9b64d659f2d866215785f8e8c44234fbb341d58cc967 https://archive.ubuntu.com/ubuntu/pool/main/libx/libxml2/libxml2_2.9.14+dfsg-1.3ubuntu3_amd64.deb
40390573227a6965210a477554d6c9aa0ab51edcc0daad51db9352a6b9bfdeb4 https://archive.ubuntu.com/ubuntu/pool/universe/z/z3/libz3-4_4.13.3-1build1_amd64.deb
PACKAGES

export PATH="$PWD/build/tools/usr/bin:$PATH"
options=(-O2 --opt=fast-math --pic --arch=x86-64 '--target=sse2-i32x4,avx2-i32x4' --wno-perf)
kernel() {
    local os="$1"
    shift
    "$ispc/bin/ispc" "${options[@]}" build/kernel.ispc -o "build/$os/kernel.${1}" \
        -h "build/$os/kernel_ispc.h" "${@:2}" 2>"build/$os/ispc.log" ||
        { cat "build/$os/ispc.log" >&2; exit 1; }
}
kernel linux o
# ISPC for Linux cannot target Windows directly. Select each variant's ISA
# when lowering bitcode. The JNI bridge calls the selected variant directly.
kernel windows bc --emit-llvm
for variant in '' _sse2 _avx2; do
    case "$variant" in
        _avx2) cpu=haswell ;;
        *)     cpu=x86-64 ;;
    esac
    LD_LIBRARY_PATH="$PWD/build/tools/usr/lib/x86_64-linux-gnu" llc-18 \
        -mtriple=x86_64-w64-windows-gnu -mcpu="$cpu" -fp-contract=fast -O2 -filetype=obj \
        "build/windows/kernel$variant.bc" -o "build/windows/kernel$variant.o"
done

entry=Java_com_starsector_prepatcher_agent_Bc7Encoder_encode
printf '{ global: %s; local: *; };\n' "$entry" >build/linux/exports
common=(-std=c++17 -O3 -Wall -Wextra -fno-exceptions -fno-rtti -Ibuild -I"$jdk/include"
        -shared -s "$src/bc7.cpp" build/ispc_texcomp.cpp)
g++ "${common[@]}" -Ibuild/linux -I"$jdk/include/linux" -fPIC \
    -Wl,-z,defs,--version-script=build/linux/exports -o out/libbc7.so build/linux/kernel{,_sse2,_avx2}.o
x86_64-w64-mingw32-g++-posix "${common[@]}" -Ibuild/windows -static \
    -Wl,--no-insert-timestamp -o out/bc7.dll build/windows/kernel{,_sse2,_avx2}.o

{
    echo "ISPCTextureCompressor"
    echo "https://github.com/GameTechDev/ISPCTextureCompressor/tree/${source_url##*/}"
    printf '\nkernel.ispc\n'
    head -n 14 build/kernel.ispc
    printf '\nispc_texcomp.cpp and ispc_texcomp.h\n'
    head -n 21 build/ispc_texcomp.cpp
    printf '\nlicense.txt\n'
    cat "$cache/license.txt"
    printf '\nISPC 1.26.0\n'
    cat "$ispc/LICENSE.txt"
    printf '\nMinGW-w64\n'
    cat build/tools/usr/share/doc/mingw-w64-common/copyright
} | sed 's/[[:space:]]*$//' >out/BC7-LICENSES.txt
nm -D --defined-only out/libbc7.so
objdump -p out/bc7.dll | grep -E 'DLL Name|Java_'
sha256sum out/libbc7.so out/bc7.dll
