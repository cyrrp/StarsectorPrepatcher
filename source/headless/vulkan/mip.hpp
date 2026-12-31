#pragma once
#include <algorithm>
#include <cstdint>
#include <vector>

// The high bit of a positive Java texture ID addresses a client-only strip.
// Leave level zero in place. Each dimension stops shrinking at one texel.
namespace mip {
constexpr uint32_t flag = 0x80000000u;

inline std::vector<uint32_t> pyramid(uint32_t w, uint32_t h, const uint32_t* src, uint32_t pitch) {
    uint32_t stride = w/2, rows = 0;
    for (uint32_t n = std::max(w,h), y = h; n>1; n/=2) {
        y = std::max(1u, y/2);
        rows += y;
    }
    std::vector<uint32_t> pixels(stride*rows);
    auto out = pixels.data();
    while (w>1 || h>1) {
        uint32_t dx = w>1, dy = h>1 ? pitch : 0;
        w = std::max(1u,w/2);
        h = std::max(1u,h/2);
        for (uint32_t y=0; y<h; ++y) for (uint32_t x=0; x<w; ++x) {
            auto p = src + 2*(y*pitch+x);
            uint32_t value = 0;
            for (int shift=0; shift<32; shift+=8) {
                auto channel = [shift](uint32_t pixel) { return (pixel >> shift) & 255; };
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
