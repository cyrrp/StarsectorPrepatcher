#pragma once
#include <cstdint>
#include <string>
#include <string_view>
#include <vector>

namespace glsl {
inline constexpr int textureUnits=8;
inline constexpr int vertexId=textureUnits+3; // position, color, normal and texture coordinates
inline constexpr int builtinBytes=(textureUnits+3)*64+16;
struct Uniform { std::string name; unsigned offset; unsigned count=1, stride=0, type=0; };
struct Sampler { std::string name; unsigned binding; bool oneD=false; };
struct Program {
    std::vector<std::uint32_t> vert, frag;
    std::vector<Uniform> uniforms;
    std::vector<Sampler> samplers;
    unsigned bytes=0, attributes=0;
};
Program compile(std::string_view vertex, std::string_view fragment);
}
