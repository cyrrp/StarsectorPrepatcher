#pragma once
#include <algorithm>
#include <bit>
#include <cstdint>
#include <vector>

// The high bit of a positive Java texture ID addresses a client-only strip.
// Native textures with padding include a reconstructed level zero in the strip.
namespace mip {
constexpr uint32_t flag = 0x80000000u;

inline bool padded(uint32_t w, uint32_t h) {
    return !std::has_single_bit(w) || !std::has_single_bit(h);
}

inline uint32_t stripWidth(uint32_t w, uint32_t h) {
    return padded(w,h) ? std::bit_ceil(w) : w/2;
}

inline std::vector<uint32_t> pyramid(uint32_t width, uint32_t height, const uint32_t* src, uint32_t pitch) {
    uint32_t w=std::bit_ceil(width), h=std::bit_ceil(height);
    uint32_t stride=stripWidth(width,height), rows=padded(width,height) ? h : 0;
    for (uint32_t n = std::max(w,h), y = h; n>1; n/=2) {
        y = std::max(1u, y/2);
        rows += y;
    }
    std::vector<uint32_t> pixels(stride*rows);
    auto out = pixels.data();
    auto original = src;
    if (padded(width,height)) {
        // RC10 puts the active rectangle at the lower left. TXR1 rows run downward.
        // TextureLoader leaves fully transparent pixels zero before generating mip levels.
        for (uint32_t y=0;y<height;y++) for (uint32_t x=0;x<width;x++) {
            auto texel=src[y*pitch+x];
            if (texel >> 24) out[(y+h-height)*stride+x]=texel;
        }
        src=out;
        pitch=stride;
        out+=h*stride;
    }
    while (w>1 || h>1) {
        uint32_t dx = w>1, dy = h>1 ? pitch : 0;
        w = std::max(1u,w/2);
        h = std::max(1u,h/2);
        for (uint32_t y=0; y<h; ++y) for (uint32_t x=0; x<w; ++x) {
            auto p = src + 2*(y*pitch+x);
            uint32_t value = 0;
            for (int shift=0; shift<32; shift+=8) {
                // TextureLoader skips writes for alpha zero. Leave the file-backed level zero
                // intact and apply that rule to its samples only when generating the first level.
                auto channel = [&](uint32_t pixel) {
                    return src == original && !(pixel >> 24) ? 0u : (pixel >> shift) & 255;
                };
                auto sum = channel(p[0])+channel(p[dx])+channel(p[dy])+channel(p[dy+dx]);
                value |= ((sum+2)/4) << shift;
            }
            out[y*stride+x] = value;
        }
        src = out;
        pitch = stride;
        out += h*stride;
    }
    return pixels;
}
}
