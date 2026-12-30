#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <limits>
#include <numbers>
#include <stdexcept>
#include <vector>

// SHD1 records follow ship order. The sample owns its angular opacity profile,
// so the simulation can advance while this frame is waiting for presentation.
struct Shields {
    // Logical CPU texture IDs are positive Java ints. Reserve the high bit for
    // client-only mip chains, never for a texture supplied by the host.
    static constexpr uint32_t mip = 0x80000000u;
    struct State {
        uint32_t ship, inner, line, innerArgb, ringArgb, additive, points;
        float x, y, facing, arc, radius, alpha, spin, wave, width, amplitude;
    };
    static_assert(sizeof(State) == 68);
    struct Sample : State { size_t first; };
    std::vector<Sample> samples;
    std::vector<float> opacity;
    bool present{};

    template<class Source, class Atlas>
    void read(Source& in, const Atlas& atlas, size_t limit) {
        samples.clear();
        opacity.clear();
        present = in.startsWith("SHD1");
        if (!present) return;
        uint32_t header[2];
        if (!in.read(reinterpret_cast<char*>(header), sizeof(header)) || header[1] > limit)
            throw std::runtime_error("Invalid SHD1 header");
        for (uint32_t i=0; i<header[1]; ++i) {
            State s;
            if (!in.read(reinterpret_cast<char*>(&s), sizeof(s)) || !s.ship || s.additive > 1 ||
                ((s.inner | s.line) & mip) || s.points < 2 || s.points > limit - opacity.size() ||
                !atlas.material(s.inner) || !atlas.material(s.line) || !(s.arc > 0 && s.radius > 0))
                throw std::runtime_error("Invalid SHD1 shield or missing texture");
            for (float v : {s.x,s.y,s.facing,s.arc,s.radius,s.alpha,s.spin,s.wave,s.width,s.amplitude})
                if (!std::isfinite(v)) throw std::runtime_error("Invalid SHD1 value");
            size_t first = opacity.size();
            samples.push_back({s, first});
            opacity.resize(first + s.points);
            if (!in.read(reinterpret_cast<char*>(opacity.data()+first), s.points*sizeof(float)))
                throw std::runtime_error("Truncated SHD1 profile");
            for (size_t j=first; j<opacity.size(); ++j)
                if (!std::isfinite(opacity[j])) throw std::runtime_error("Invalid SHD1 opacity");
        }
    }

    // Stock shield images are square powers of two. Pack the base at the
    // left and smaller levels vertically at the right, with independent wrap.
    static std::vector<uint32_t> pyramid(uint32_t side, const uint32_t* src, uint32_t pitch) {
        uint32_t stride = side + side/2;
        std::vector<uint32_t> pixels(stride*side);
        for (uint32_t y=0; y<side; ++y)
            std::copy_n(src+y*pitch,side,pixels.data()+y*stride);
        auto prev = pixels.data();
        for (uint32_t n=side/2; n; n/=2) {
            auto out = pixels.data() + (side-2*n)*stride + side;
            for (uint32_t y=0; y<n; ++y) for (uint32_t x=0; x<n; ++x) {
                auto p = prev + 2*(y*stride+x);
                uint32_t value = 0;
                for (int shift=0; shift<32; shift+=8) {
                    auto channel = [shift](uint32_t pixel) { return (pixel >> shift) & 255; };
                    auto sum = channel(p[0])+channel(p[1])+channel(p[stride])+channel(p[stride+1]);
                    value |= ((sum+2)/4) << shift;
                }
                out[y*stride+x] = value;
            }
            prev = out;
        }
        return pixels;
    }

    // One instance per fan triangle or strip quad. The vertex shader expands
    // these in RC10 draw order using the existing six-vertex instance layout.
    template<class Emit>
    void draw(size_t index, const Shields* next, size_t other, float t, Emit emit) const {
        auto s = samples[index];
        const Sample* goal = nullptr;
        constexpr double rad = std::numbers::pi / 180;
        constexpr float tau = 2 * std::numbers::pi_v<float>;
        if (next && other < next->samples.size()) {
            auto& p = next->samples[other];
            if (p.ship == s.ship && p.points == s.points && p.inner == s.inner && p.line == s.line) {
                goal = &p;
                s.x = std::lerp(s.x,p.x,t);
                s.y = std::lerp(s.y,p.y,t);
                s.facing += std::remainder(p.facing-s.facing,360.f)*t;
                s.arc = std::lerp(s.arc,p.arc,t);
                s.radius = std::lerp(s.radius,p.radius,t);
                s.alpha = std::lerp(s.alpha,p.alpha,t);
                s.spin += std::remainder(p.spin-s.spin,tau)*t;
                s.wave += std::remainder(p.wave-s.wave,tau)*t;
                s.width = std::lerp(s.width,p.width,t);
                s.amplitude = std::lerp(s.amplitude,p.amplitude,t);
            }
        }
        float start = s.facing - s.arc*.5f;
        float c = std::cos(start*rad), sn = std::sin(start*rad);
        struct Point { float x,y; };
        auto point = [&](float angle, float radius) {
            float x = radius*std::cos(angle), y = radius*std::sin(angle);
            return Point{s.x+(x*c-y*sn),s.y+(x*sn+y*c)};
        };
        auto alpha = [&](uint32_t i, float pos, float span, float edge, float scale) {
            float a = opacity[s.first+i];
            if (goal) a = std::lerp(a,next->opacity[goal->first+i],t);
            a *= s.alpha;
            float d = std::min(pos,span-pos);
            if (d < edge) a *= d/edge;
            // B.o00000(Color,int) narrows the product to an unsigned byte.
            float value = a*scale;
            if (value >= float(std::numeric_limits<int32_t>::max())) return 255;
            if (!(value > float(std::numeric_limits<int32_t>::min()))) return 0;
            return int(value) & 255;
        };
        float step = float(s.arc*rad)/(s.points-1);
        for (float spin : {s.spin,-s.spin}) {
            float phase = spin - float(s.arc*.5*rad);
            Point prev{};
            int last = 0;
            for (uint32_t i=0; i<s.points; ++i) {
                float a = step*i;
                auto p = point(a,1.07f*s.radius);
                int level = alpha(i,float(a/rad),s.arc,10,s.innerArgb >> 24);
                if (i) emit(s.inner,{{s.x,s.y,prev.x,prev.y},{p.x,p.y,21,-1},
                    {phase+step*(i-1),phase+a,float(s.innerArgb & 0xffffff),float(last+256*level)}});
                prev = p;
                last = level;
            }
        }

        // G.new applies Utils' degree wrap to the difference of two float
        // radians, even for arcs that exceed one revolution.
        float span = float((start+s.arc)*rad) - float(start*rad);
        span = std::fmod(std::fmod(span,360.f)+360.f,360.f);
        step = span/(s.points-1);
        Point outer{}, inner{};
        int last = 0;
        for (uint32_t i=0; i<s.points; ++i) {
            float a = step*i;
            float radius = s.radius + s.amplitude*std::sin(s.wave*10+a*10);
            auto u = point(a,radius), v = point(a,radius-s.width);
            int level = alpha(i,a,span,float(10*rad),255);
            if (i) emit(s.line,{{outer.x,outer.y,inner.x,inner.y},{v.x,v.y,22,s.additive ? -1.f : 0.f},
                {u.x,u.y,float(s.ringArgb & 0xffffff),float(last+256*level)}});
            outer = u;
            inner = v;
            last = level;
        }
    }
};
