#pragma once

#include <algorithm>
#include <array>
#include <bit>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <istream>
#include <limits>
#include <numbers>
#include <span>
#include <stdexcept>
#include <vector>

constexpr unsigned capacity = 65536;
struct Instance { float rect[4], orientation[4], rgba[4]; };
static_assert(std::endian::native == std::endian::little && std::numeric_limits<float>::is_iec559 &&
              sizeof(Instance) == 48);

// Both formats contain complete snapshots. HLV2 adds the current logical
// texture binding and UVs to each ship. An atlas belongs only to the client.
class Views {
    struct Header {
        char magic[4];
        uint32_t size;
        int32_t tick;
        float elapsed;
        uint64_t rng;
        uint32_t ships, mounts, shots, beams;
    } header{};
    struct Ship {
        uint32_t id;
        int32_t owner;
        float x, y, facing, w, h, cx, cy;
        uint32_t flags;
        float shieldFacing, arc, radius, hp, flux;
    };
    struct Mount { uint32_t ship; float x, y, angle; };
    struct Binding { uint32_t id; float u, v, du, dv; };
    struct Rect { uint32_t id, x, y, w, h; };
    using UV = std::array<float, 4>;
    struct Textured { Instance item; UV uv; };
    struct Shot { uint64_t id; int32_t owner; uint32_t missile; float x, y, facing; uint32_t pad; };
    struct Beam { uint64_t id; float x, y, toX, toY, width, brightness; };
    static_assert(sizeof(Header) == 40 && sizeof(Ship) == 60 && sizeof(Mount) == 16 &&
                  sizeof(Shot) == 32 && sizeof(Beam) == 32 && sizeof(Binding) == 20 &&
                  sizeof(Rect) == 20 && sizeof(Textured) == 64);

    std::vector<char> body;
    std::vector<uint32_t> ids;
    std::vector<Instance> batch;
    std::vector<Textured> sampled;
    std::vector<Rect> textures;
    uint32_t atlasW{}, atlasH{};
    size_t shipStride{};
    int32_t lastTick = -1;
    float lastElapsed = 0;

    template<typename T>
    T at(size_t offset) const {
        T value;
        std::memcpy(&value, body.data() + offset, sizeof(T));
        return value;
    }

    static void validate(std::initializer_list<float> values) {
        for (auto v : values)
            if (!std::isfinite(v)) throw std::runtime_error("Non-finite HLV1 value");
    }

    struct RGB { float r, g, b; };
    static RGB team(int32_t owner) { return owner == 0 ? RGB{.21f,.86f,.98f} : RGB{1,.33f,.24f}; }
    static constexpr double radians = std::numbers::pi / 180;

    bool region(Binding b, UV& result) const {
        auto it = std::lower_bound(textures.begin(), textures.end(), b.id,
            [](const Rect& r, uint32_t id) { return r.id < id; });
        if (it == textures.end() || it->id != b.id) return false;
        // RC10 computes UVs on power-of-two extents. Only the original rectangle
        // goes into the atlas. Keep the signs of both deltas for mirrored sprites.
        double tw = std::bit_ceil(std::max(2u, it->w)), th = std::bit_ceil(std::max(2u, it->h));
        auto axis = [](double value, uint32_t offset, uint32_t extent, uint32_t span) {
            if (value < -.001 || value > extent + .001)
                throw std::runtime_error("HLV2 surface outside its texture");
            return float((offset + value) / span);
        };
        result = {axis(b.u * tw, it->x, it->w, atlasW),
                  axis(it->h - (double(b.v) + b.dv) * th, it->y, it->h, atlasH),
                  axis((double(b.u) + b.du) * tw, it->x, it->w, atlasW),
                  axis(it->h - b.v * th, it->y, it->h, atlasH)};
        return true;
    }

    void sprite(float x, float y, float w, float h, double angle, RGB color, float alpha,
                float glyph = 0, float arc = 0, UV uv = {}) {
        if (batch.size() + sampled.size() == capacity) throw std::runtime_error("Live instance limit exceeded");
        validate({x, y, w, h, arc, alpha});
        Instance item{{x,y,w,h}, {float(std::cos(angle)),float(std::sin(angle)),glyph,arc},
                      {color.r,color.g,color.b,alpha}};
        if (!atlasW) batch.push_back(item);
        else sampled.push_back({item, uv});
    }

public:
    void materials(std::istream& source, uint32_t width, uint32_t height) {
        uint32_t count;
        if (!width || !height || !source.read(reinterpret_cast<char*>(&count), sizeof(count)) ||
            (!count && (width != 1 || height != 1)) || count > 256)
            throw std::runtime_error("Invalid live atlas index");
        atlasW = width;
        atlasH = height;
        textures.resize(count);
        if (count && !source.read(reinterpret_cast<char*>(textures.data()), count * sizeof(Rect)))
            throw std::runtime_error("Truncated live atlas index");
        uint32_t last = 0;
        for (auto r : textures) {
            if (r.id <= last || !r.w || !r.h || r.w > width || r.h > height ||
                r.x > width - r.w || r.y > height - r.h)
                throw std::runtime_error("Invalid live atlas rectangle");
            last = r.id;
        }
    }

    int32_t tick() const { return lastTick; }
    uint32_t size() const { return header.size; }

    template<typename Source>
    void read(Source& source) {
        if (!source.read(reinterpret_cast<char*>(&header), sizeof(header)))
            throw std::runtime_error("Truncated HLV1 header");
        // The layout is fixed and only valid on the little-endian 64-bit target.
        const bool bound = !std::memcmp(header.magic, "HLV2", 4);
        const size_t stride = sizeof(Ship) + (bound ? sizeof(Binding) : 0);
        if ((!bound && (std::memcmp(header.magic, "HLV1", 4) || atlasW)) ||
            (shipStride && shipStride != stride))
            throw std::runtime_error("Unexpected live format");
        shipStride = stride;
        const uint64_t bytes = sizeof(Header) + uint64_t(header.ships) * stride
                + uint64_t(header.mounts) * sizeof(Mount) + uint64_t(header.shots) * sizeof(Shot)
                + uint64_t(header.beams) * sizeof(Beam);
        if (bytes != header.size || bytes > sizeof(Header) + capacity * stride)
            throw std::runtime_error("Invalid live layout");
        if (header.tick <= lastTick || !std::isfinite(header.elapsed) || header.elapsed < lastElapsed)
            throw std::runtime_error("Invalid HLV1 tick or time");
        body.resize(bytes - sizeof(Header));
        if (!body.empty() && !source.read(body.data(), body.size()))
            throw std::runtime_error("Truncated HLV1 body");
        lastTick = header.tick;
        lastElapsed = header.elapsed;
    }

    std::span<const std::byte> instances() {
        batch.clear();
        sampled.clear();
        ids.clear();
        if (!atlasW) batch.reserve(capacity);
        else sampled.reserve(capacity);
        const size_t mounts = header.ships * shipStride;
        const size_t shots = mounts + header.mounts * sizeof(Mount);
        const size_t beams = shots + header.shots * sizeof(Shot);
        size_t next = mounts;
        for (size_t i = 0; i < mounts; i += shipStride) {
            const auto s = at<Ship>(i);
            ids.push_back(s.id);
            validate({s.x,s.y,s.facing,s.w,s.h,s.cx,s.cy,s.shieldFacing,s.arc,s.radius,s.hp,s.flux});
            if (s.flags & ~3u) throw std::runtime_error("Invalid HLV1 ship flags");
            auto color = team(s.owner);
            UV uv{};
            bool mapped = false;
            if (shipStride > sizeof(Ship)) {
                const Binding b = at<Binding>(i + sizeof(Ship));
                validate({b.u, b.v, b.du, b.dv});
                // A zero-size sprite does not sample the atlas. Its shield and mounts can still be visible.
                mapped = s.w && s.h && region(b, uv);
            }
            if (s.w && s.h) {
                double a = (s.facing - 90.) * radians, dx = s.w * .5 - s.cx, dy = s.h * .5 - s.cy;
                float x = s.x + (dx*std::cos(a) - dy*std::sin(a));
                float y = s.y + (dx*std::sin(a) + dy*std::cos(a));
                float alpha = s.flags & 1 ? .36f : 1;
                if (mapped) sprite(x,y,s.w,s.h,a,{1,1,1},alpha,5,0,uv);
                else sprite(x,y,s.h,s.w,s.facing*radians,color,alpha,1);
            }
            if (s.flags & 2)
                sprite(s.x,s.y,2*s.radius,2*s.radius,s.shieldFacing*radians,color,.7f,2,s.arc*radians);
            // Restore SceneWriter's overlap order. Each ship's mounts follow its shield.
            while (next < shots) {
                const auto m = at<Mount>(next);
                if (m.ship != s.id) break;
                validate({m.angle});
                sprite(m.x,m.y,7,3,m.angle*radians,{.85f,.95f,1},.8f);
                next += sizeof(Mount);
            }
        }
        if (next != shots) throw std::runtime_error("Unmatched or unordered HLV1 mounts");
        std::sort(ids.begin(), ids.end());
        if (std::adjacent_find(ids.begin(), ids.end()) != ids.end())
            throw std::runtime_error("Duplicate HLV1 ship");
        for (size_t i = shots; i < beams; i += sizeof(Shot)) {
            const auto s = at<Shot>(i);
            if (s.missile > 1 || s.pad) throw std::runtime_error("Invalid HLV1 shot");
            validate({s.facing});
            float length = s.missile ? 20 : 10;
            sprite(s.x,s.y,length,length/4,s.facing*radians,team(s.owner),1);
        }
        for (size_t i = beams; i < body.size(); i += sizeof(Beam)) {
            const auto b = at<Beam>(i);
            validate({b.x,b.y,b.toX,b.toY});
            double dx = double(b.toX) - b.x, dy = double(b.toY) - b.y;
            sprite((double(b.x)+b.toX)/2, (double(b.y)+b.toY)/2, std::hypot(dx,dy), b.width,
                   std::atan2(dy,dx), {.68f,.93f,1}, b.brightness);
        }
        if (!atlasW) return std::as_bytes(std::span(batch));
        return std::as_bytes(std::span(sampled));
    }
};
