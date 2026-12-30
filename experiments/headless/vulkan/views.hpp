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
#include <ostream>
#include <random>
#include <stdexcept>
#include <vector>

constexpr unsigned capacity = 65536;
struct Instance { float rect[4], orientation[4], rgba[4]; };
static_assert(std::endian::native == std::endian::little && std::numeric_limits<float>::is_iec559 &&
              sizeof(Instance) == 48);

// All formats contain complete snapshots. HLV2 adds the current logical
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
public:
    struct Rect { uint32_t id, x, y, w, h; };
private:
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
        auto it = material(b.id);
        if (!it) return false;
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

    // One contiguous window from LatestFrames. Counters span the whole battle,
    // including other signal types and files missed by a slow native reader.
    struct Window {
        uint32_t bound;
        int32_t first;
        float previous;
        uint32_t count;
        uint64_t before, through, total;
    };
    struct Arc {
        int32_t tick;
        float time;
        uint64_t seed;
        float x, y, tx, ty;
        uint32_t fringe, core;
        float width, length, reduction, zigzag, flicker;
        uint32_t ordinal;
    };
    static_assert(sizeof(Window) == 40 && sizeof(Arc) == 64);
    static constexpr size_t maxArcs = 256;
    static constexpr double lifetime = .18;
    bool effects{}, clipped{};
    uint64_t signals{}, received{}, lostTicks{}, lostSignals{}, dropped{};
    std::vector<Arc> active;

    template<typename Source>
    void advance(Source& source, Window w) {
        if (w.first <= lastTick || w.first > header.tick || header.tick - w.first >= 8 ||
            !std::isfinite(w.previous) || w.previous < lastElapsed || w.previous > header.elapsed ||
            (w.first <= 1) != (w.previous == 0) || (header.tick == 0) != (header.elapsed == w.previous) ||
            w.before < signals ||
            w.before > w.through || w.total > w.through - w.before ||
            w.count != std::min<uint64_t>(w.total, maxArcs))
            throw std::runtime_error("Invalid HLV3 window");
        auto gap = int64_t(w.first) - lastTick - 1;
        if (gap ? (lastTick >= 0 && w.previous == lastElapsed) : (w.before != signals || w.previous != lastElapsed))
            throw std::runtime_error("Inconsistent HLV3 cursor");
        if (gap) active.clear();
        lostTicks += gap;
        lostSignals += w.before - signals;
        signals = w.through;
        received += w.count;
        dropped += w.total - w.count;
        std::erase_if(active, [&](auto& a) { return double(header.elapsed) - a.time >= lifetime; });
        Arc prev{}, arcs[maxArcs];
        if (w.count && !source.read(reinterpret_cast<char*>(arcs), sizeof(Arc) * w.count))
            throw std::runtime_error("Truncated HLV3 arc");
        for (size_t i = 0; i < w.count; i++) {
            const Arc& a = arcs[i];
            validate({a.time,a.x,a.y,a.tx,a.ty,a.width,a.length,a.reduction,a.zigzag,a.flicker});
            const bool sameTick = i && prev.tick == a.tick;
            const float previous = i ? prev.time : w.previous;
            if (a.tick < w.first || a.tick > header.tick || a.time < previous || a.time > header.elapsed ||
                (a.tick == header.tick) != (a.time == header.elapsed) || (a.tick == 0) != (a.time == 0) ||
                (i && a.tick < prev.tick) ||
                (sameTick ? a.time != previous || a.ordinal != uint64_t(prev.ordinal) + 1
                          : (a.tick && a.time == previous) || a.ordinal > (i ? 0 : w.total - w.count)))
                throw std::runtime_error("Invalid HLV3 arc order");
            prev = a;
            if (double(header.elapsed) - a.time < lifetime) active.push_back(a);
        }
        if (active.size() > maxArcs) {
            dropped += active.size() - maxArcs;
            active.erase(active.begin(), active.end() - maxArcs);
        }
    }

    // Same bounds, fade and two layers as frame.py. Jitter is native to this
    // renderer. Rebuilding the same tick never consumes the event again.
    void draw(const Arc& a) {
        double age = double(header.elapsed) - a.time;
        double dx = double(a.tx) - a.x, dy = double(a.ty) - a.y, dist = std::hypot(dx, dy);
        if (!dist || a.width <= 0) return;
        dx /= dist;
        dy /= dist;
        dist = std::min(dist, 8192.);
        int n = std::clamp(int(std::ceil(dist / std::max(4., 28. * a.length))), 2, 32);
        auto layers = int(a.fringe >> 24 != 0) + int(a.core >> 24 != 0);
        if (batch.size() + sampled.size() + n * layers > capacity) { clipped = true; return; }
        double spread = std::min(100., dist * .12) * std::clamp(a.zigzag, 0.f, 3.f) *
                        std::max(0.f, 1 - std::abs(a.reduction));
        uint32_t phase = uint32_t(age * 24 * std::clamp(a.flicker, 0.f, 8.f));
        std::minstd_rand rng(uint32_t(a.seed ^ (a.seed >> 32)) + phase);
        struct Point { double x, y; };
        Point p[33]{{a.x, a.y}};
        for (int i = 1; i <= n; i++) {
            double at = dist * i / n;
            double offset = i == n ? 0 : (2. * rng() / rng.max() - 1) * spread * std::sin(std::numbers::pi * i / n);
            p[i] = {a.x + dx * at - dy * offset, a.y + dy * at + dx * offset};
        }
        for (int layer = 0; layer < 2; layer++) {
            uint32_t color = layer ? a.core : a.fringe;
            if (!(color >> 24)) continue;
            RGB tint{((color >> 16) & 255) / 255.f, ((color >> 8) & 255) / 255.f, (color & 255) / 255.f};
            for (int i = 1; i <= n; i++) {
                auto from = p[i-1], to = p[i];
                sprite((from.x + to.x)/2, (from.y + to.y)/2, std::hypot(to.x-from.x, to.y-from.y),
                       std::min(a.width, 256.f) * (layer ? .32 : 1), std::atan2(to.y-from.y, to.x-from.x),
                       tint, (color >> 24) / 255. * (1 - age/lifetime));
            }
        }
    }

public:
    void report(std::ostream& out) const {
        if (effects) out << "arcs=" << received << " lostTicks=" << lostTicks << " lostSignals=" << lostSignals
                         << " droppedArcs=" << dropped << " clipped=" << clipped << '\n';
    }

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

    const Rect* material(uint32_t id) const {
        auto it = std::lower_bound(textures.begin(), textures.end(), id,
            [](const Rect& r, uint32_t key) { return r.id < key; });
        return it == textures.end() || it->id != id ? nullptr : &*it;
    }

    bool emptyAtlas() const { return textures.empty(); }

    bool bound() const { return shipStride > sizeof(Ship); }
    std::span<const Rect> regions() const { return textures; }

    // Shared by native startup and growth past the device limits. Same shelf
    // order and width candidates as capture.py. Return previous positions for the copy.
    std::vector<Rect> repack(std::vector<Rect> items, uint32_t limit, uint32_t& width, uint32_t& height) {
        items.insert(items.end(), textures.begin(), textures.end());
        if (items.size() > 256) throw std::runtime_error("Too many live textures");
        if (items.empty()) {
            atlasW = atlasH = width = height = 1;
            return {};
        }
        std::sort(items.begin(), items.end(), [](auto a, auto b) {
            if (a.h != b.h) return a.h > b.h;
            if (a.w != b.w) return a.w > b.w;
            return a.id < b.id;
        });
        auto widest = std::max_element(items.begin(), items.end(), [](auto a, auto b){ return a.w < b.w; })->w;
        std::vector<Rect> best;
        auto score = [](uint32_t w, uint32_t h) { return std::array{w*h, std::max(w,h), w}; };
        for (auto w = widest; w <= limit; w = std::bit_ceil(w+1)) {
            struct Shelf { uint32_t used, y; };
            std::vector<Shelf> rows;
            uint32_t h = 0;
            for (auto& r : items) {
                auto p = std::find_if(rows.begin(), rows.end(), [&](auto row){ return row.used + r.w <= w; });
                if (p == rows.end()) {
                    rows.push_back({0,h});
                    p = rows.end()-1;
                    h += r.h;
                }
                r.x = p->used;
                r.y = p->y;
                p->used += r.w;
            }
            if (h <= limit && w*h <= (32u<<20) && (best.empty() || score(w,h) < score(width,height))) {
                best = items;
                width = w;
                height = h;
            }
        }
        if (best.empty()) throw std::runtime_error("Live atlas exceeds capacity");
        std::sort(best.begin(), best.end(), [](auto a, auto b){ return a.id < b.id; });
        textures.swap(best);
        atlasW = width;
        atlasH = height;
        return best;
    }

    void append(Rect r, uint32_t width, uint32_t height) {
        if (textures.size() >= 256) throw std::runtime_error("Too many live textures");
        atlasW = width;
        atlasH = height;
        textures.insert(std::lower_bound(textures.begin(), textures.end(), r.id,
            [](const Rect& r, uint32_t key) { return r.id < key; }), r);
    }

    int32_t tick() const { return lastTick; }
    uint32_t size() const { return header.size; }

    template<typename Source>
    void read(Source& source) {
        if (!source.read(reinterpret_cast<char*>(&header), sizeof(header)))
            throw std::runtime_error("Truncated HLV1 header");
        // The layout is fixed and only valid on the little-endian 64-bit target.
        const bool extended = !std::memcmp(header.magic, "HLV3", 4);
        Window w{};
        if (extended && (!source.read(reinterpret_cast<char*>(&w), sizeof(w)) || w.bound > 1 || w.count > maxArcs))
            throw std::runtime_error("Invalid HLV3 header");
        const bool bound = extended ? w.bound : !std::memcmp(header.magic, "HLV2", 4);
        const size_t stride = sizeof(Ship) + (bound ? sizeof(Binding) : 0);
        if ((!bound && ((!extended && std::memcmp(header.magic, "HLV1", 4)) || atlasW)) ||
            (shipStride && (shipStride != stride || effects != extended)))
            throw std::runtime_error("Unexpected live format");
        shipStride = stride;
        const uint64_t bytes = sizeof(Header) + uint64_t(header.ships) * stride
                + uint64_t(header.mounts) * sizeof(Mount) + uint64_t(header.shots) * sizeof(Shot)
                + uint64_t(header.beams) * sizeof(Beam);
        size_t extra = extended ? sizeof(w) + sizeof(Arc) * w.count : 0;
        if (bytes + extra != header.size || bytes > sizeof(Header) + capacity * stride)
            throw std::runtime_error("Invalid live layout");
        if (header.tick <= lastTick || !std::isfinite(header.elapsed) || header.elapsed < lastElapsed)
            throw std::runtime_error("Invalid HLV1 tick or time");
        body.resize(bytes - sizeof(Header));
        if (!body.empty() && !source.read(body.data(), body.size()))
            throw std::runtime_error("Truncated HLV1 body");
        effects = extended;
        if (extended) advance(source, w);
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
        for (const auto& arc : active) draw(arc);
        if (!atlasW) return std::as_bytes(std::span(batch));
        return std::as_bytes(std::span(sampled));
    }
};
