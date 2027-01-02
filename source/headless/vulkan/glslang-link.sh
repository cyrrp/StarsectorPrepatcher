# Source from either window build or the standalone panel oracle.
vk_src=$(realpath "$(dirname "${BASH_SOURCE[0]}")")
glslang="${GLSLANG_ROOT:-$vk_src/../../../.toolcache/headless/glslang-16.2.0}/$1"
if [[ ! -f "$glslang/lib/libglslang.a" ]]; then
    echo "Install the static GLSL compiler first: bash $vk_src/glslang.sh $1" >&2
    exit 2
fi
compiler=(-isystem "$glslang/include" "$vk_src/glsl.cpp" "$glslang"/lib/libglslang{,-default-resource-limits}.a)
