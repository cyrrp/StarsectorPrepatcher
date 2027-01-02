#pragma once

#include "exhaust.hpp"
#include "shields.hpp"
#include <algorithm>
#include <array>
#include <bit>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <istream>
#include <limits>
#include <map>
#include <numbers>
#include <optional>
#include <span>
#include <ostream>
#include <random>
#include <stdexcept>
#include <utility>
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
    struct Rect {
        uint32_t id, x, y, w, h;
        // File captures contain active extents only. Live images carry the actual GL storage.
        uint32_t storageW=std::bit_ceil(std::max(2u,w)), storageH=std::bit_ceil(std::max(2u,h));
    };
    using UV = std::array<float, 4>;
    struct Textured { Instance item; UV uv; };
    struct OverlaySprite {
        uint32_t id, argb, additive;
        float x, y, angle, width, height, u, v, du, dv;
        bool full() const { return u==0 && v==0 && du==1 && dv==1; }
    };
private:
    struct Shot { uint64_t id; int32_t owner; uint32_t missile; float x, y, facing; uint32_t pad; };
    struct Beam { uint64_t id; float x, y, toX, toY, width, brightness; };
    static_assert(sizeof(Header) == 40 && sizeof(Ship) == 60 && sizeof(Mount) == 16 &&
                  sizeof(Shot) == 32 && sizeof(Beam) == 32 && sizeof(Binding) == 20 &&
                  sizeof(Textured) == 64);

    std::vector<char> body;
    std::vector<uint32_t> ids;
    std::vector<Instance> batch;
    std::vector<Textured> sampled;
    // A live endpoint may never be shown. Count slots for the same validation
    // and clipping decisions, but leave actual geometry to the displayed pose.
    std::optional<size_t> counted;
    size_t texturedSlots() const { return counted.value_or(sampled.size()); }
    size_t slots() const { return batch.size() + texturedSlots(); }

    std::vector<Rect> textures;

    uint32_t atlasW{}, atlasH{};
    size_t shipStride{};
    int32_t lastTick = -1;
    float lastElapsed = 0;
    double previousPose = 0;

    // Only populate the tables in interpolation mode. Zero and ambiguous IDs
    // are not evidence of continuity. Each kind has a separate namespace.
    template<typename T>
    struct Poses {
        std::map<uint64_t, T> values;
        void add(T item) {
            auto [it, fresh] = values.emplace(item.id, item);
            if (!fresh) it->second.id = 0;
        }
        const T* match(uint64_t id, const Poses& target) const {
            auto it = target.values.find(id);
            if (it == target.values.end() || !it->second.id || !values.at(id).id) return nullptr;
            return &it->second;
        }
    };
    // WPN1 is separate from the HLV body. Slots are local to a ship, and one slot
    // can emit the base, independently recoiling barrels and indexed missiles above or below them.
    struct Weapon {
        uint32_t ship, mount, id, flags, argb;
        float x, y, angle, w, h, cx, cy, u, v, du, dv;
        static constexpr uint32_t damage=1u<<20, glow=1u<<21, charge=1u<<22;
        // Zero for ordinary parts. Indexed layers rotate about the mount rather than the ship.
        uint32_t layer() const { return flags >> 3; }
    };
    static_assert(sizeof(Weapon) == 64);
    std::vector<Weapon> weapons;
    struct Jet {
        uint32_t ship, slot, flags, argb;
        float x, y, angle, width, length, power, spread, peak, phase, bend, sway, halo, core, light;
        uint32_t tint, strip, flame, glow;
    };
    static_assert(sizeof(Jet) == 88);
    std::vector<Jet> jets, plumes;
    Shields shields;
    struct Round {
        uint64_t id;
        uint32_t kind, argb;
        float x, y, angle, cycles, offset;
        uint32_t texture;
        float w, h, u, v, du, dv;
    };
    static_assert(sizeof(Round) == 64);
    std::vector<Round> ordnance, lights;
    bool pilot{}, mixed{}, hasShots{};
    struct ShipPose : Ship { uint32_t firstWeapon, firstJet, firstShield; };
    Poses<ShipPose> ships;
    struct ShotPose : Shot { uint32_t firstJet, jetKey; };
    Poses<ShotPose> shotsById;
    Poses<Beam> beamsById;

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
    static RGB rgb(uint32_t color) {
        return {((color >> 16) & 255) / 255.f, ((color >> 8) & 255) / 255.f, (color & 255) / 255.f};
    }
    static RGB team(int32_t owner) { return owner == 0 ? RGB{.21f,.86f,.98f} : RGB{1,.33f,.24f}; }
    static constexpr double radians = std::numbers::pi / 180;

    bool region(Binding b, UV& result) const {
        auto it = material(b.id);
        if (!it) return false;
        // Keep the signs of both deltas for mirrored sprites.
        double tw = it->storageW, th = it->storageH;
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
        if (slots() == capacity) throw std::runtime_error("Live instance limit exceeded");
        validate({x, y, w, h, arc, alpha});
        if (counted) { ++*counted; return; }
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
    enum : uint32_t { hit = 4, burst = 5, magic = 8, arc = 9, fakeBeam = 11, single = 12 }; // HLV tags
    struct Arc {
        float x, y, tx, ty;
        uint32_t fringe, core;
        float width, length, reduction, zigzag, flicker;
        uint32_t unused;
    };
    struct Hit {
        float x, y, vx, vy, angle, hp, damage;
        std::array<uint32_t,5> unused;
    };
    struct Burst {
        float x, y, vx, vy;
        uint32_t size;
        int32_t count;
        float angle, cone, speed, spread, spin;
        int32_t rgb;
    };
    // MagicRender BATTLE advances by the full creation tick before the first draw.
    // Phase boundaries are cumulative. A skipped presentation never restarts the age.
    struct GrowingSprite {
        float x, y, gx, gy, angle, spin, fadeIn, full, fadeOut, start;
        uint32_t argb, id;

        void check(float time) const {
            validate({x,y,gx,gy,angle,spin,fadeIn,full,fadeOut,start});
            if (!id || id > INT32_MAX || gx <= 0 || gy <= 0 || fadeIn < 0 || full < fadeIn ||
                fadeOut <= full || start < 0 || start > time || (time && start == time))
                throw std::runtime_error("Invalid growing sprite");
        }
        struct Pose { double width, height, degrees, alpha; };
        Pose sample(double time) const {
            double age = time - start;
            double fade = age < fadeIn ? age / fadeIn : age > full ? (fadeOut - age) / (double(fadeOut) - full) : 1;
            return {age * gx, age * gy, angle + age * spin, (argb >> 24) / 255. * fade};
        }
    };
    struct SingleSprite {
        float x, y, width, height, angle;
        uint32_t argb, id, unused[5];

        GrowingSprite::Pose sample(double) const {
            return {width, height, angle, (argb >> 24) / 255.};
        }
    };
    void drawSprite(auto s, double time, const Views* target) {
        auto p = s.sample(time);
        if (p.alpha <= 0 || p.width <= 0 || p.height <= 0) return;
        // A repacked atlas has new UVs. Never substitute another texture by name.
        UV uv;
        // A full UV rectangle is only captured when it fills RC10's padded texture.
        auto image = material(s.id);
        if (!image || image->w < 2 || image->h < 2 ||
            !std::has_single_bit(image->w) || !std::has_single_bit(image->h)) return;
        if (!(target ? target : this)->region({s.id,0,0,1,1}, uv)) return;
        if (slots() == capacity) { clipped = true; return; }
        sprite(s.x, s.y, p.width, p.height, p.degrees*radians, rgb(s.argb), p.alpha, 5, -1, uv);
    }
    // MagicFakeBeam samples before decrementing its timer. Fade follows the full phase.
    struct FakeBeam {
        float full, fade, width, x, y, angle, length;
        uint32_t core, fringe, unused[3];
    };
    void drawBeam(FakeBeam b, double age) {
        if (age >= double(b.full) + b.fade) return;
        double alpha = age <= b.full ? 1 : 1 - (age - b.full) / b.fade;
        double angle = b.angle * radians;
        float x = b.x + std::cos(angle) * b.length / 2, y = b.y + std::sin(angle) * b.length / 2;
        auto layer = [&](uint32_t argb, double level, double width) {
            if (level <= 0) return;
            if (slots() == capacity) { clipped = true; return; }
            sprite(x, y, b.length, b.width * width * alpha, angle, rgb(argb), (argb >> 24) / 255. * level, 0, -1);
        };
        layer(b.core, 2 * alpha - 1, .52);
        layer(b.fringe, alpha, 1);
    }
    struct EventHeader {
        int32_t tick;
        float time;
        uint64_t seed;
        uint32_t ordinal;
        uint16_t code, length;
    };
    static_assert(sizeof(EventHeader) == 24);
    struct Effect {
        int32_t tick;
        float time;
        uint64_t seed;
        std::array<uint32_t,12> data;
        uint32_t ordinal, kind;

        // HLV5 has no alignment between records. Normalize known forms to the existing replay layout.
        bool decode(std::span<const char>& tail) {
            EventHeader h;
            if (tail.size() < sizeof(h)) throw std::runtime_error("Truncated event header");
            std::memcpy(&h, tail.data(), sizeof(h));
            tail = tail.subspan(sizeof(h));
            if (!h.code || h.length > tail.size()) throw std::runtime_error("Invalid event header");
            *this = {h.tick, h.time, h.seed, {}, h.ordinal, h.code};
            auto payload = tail.first(h.length);
            tail = tail.subspan(h.length);
            size_t expected = kind == hit || kind == single ? 28 : kind == arc ? 44 : kind == fakeBeam ? 36
                              : kind == burst || kind == magic ? 48 : 0;
            if (!expected) return false;
            if (payload.size() != expected) throw std::runtime_error("Invalid event length");
            std::memcpy(data.data(), payload.data(), expected);
            return true;
        }

        double lifetime() const {
            if (kind == magic) {
                auto s = std::bit_cast<GrowingSprite>(data);
                return double(s.start) + s.fadeOut - time;
            }
            if (kind == fakeBeam) {
                auto b = std::bit_cast<FakeBeam>(data);
                return double(b.full) + b.fade;
            }
            return kind == arc ? .18 : kind == burst ? 2 + std::bit_cast<Burst>(data).size : 2;
        }
        bool visible(double now, double previous = -1) const {
            return kind == single ? now == time || (previous >= 0 && previous < time && time < now)
                                  : now - time < lifetime();
        }
        void check() const {
            if (kind == arc) {
                auto a = std::bit_cast<Arc>(data);
                validate({a.x,a.y,a.tx,a.ty,a.width,a.length,a.reduction,a.zigzag,a.flicker});
                if (a.unused) throw std::runtime_error("Invalid arc padding");
            } else if (kind == magic) {
                std::bit_cast<GrowingSprite>(data).check(time);
            } else if (kind == single) {
                auto s = std::bit_cast<SingleSprite>(data);
                validate({s.x,s.y,s.width,s.height,s.angle});
                if (!s.id || s.id > INT32_MAX || s.width <= 0 || s.height <= 0)
                    throw std::runtime_error("Invalid single sprite");
            } else if (kind == fakeBeam) {
                auto b = std::bit_cast<FakeBeam>(data);
                validate({b.full,b.fade,b.width,b.x,b.y,b.angle,b.length});
                if (b.full < 0 || b.fade < 0 || (b.full == 0 && b.fade == 0) || b.width <= 0 || b.length <= 0)
                    throw std::runtime_error("Invalid fake beam");
            } else if (kind == hit) {
                auto h = std::bit_cast<Hit>(data);
                validate({h.x,h.y,h.vx,h.vy,h.angle,h.hp,h.damage});
                if (h.unused != decltype(h.unused){}) throw std::runtime_error("Invalid debris padding");
            } else if (kind == burst) {
                auto b = std::bit_cast<Burst>(data);
                validate({b.x,b.y,b.vx,b.vy,b.angle,b.cone,b.speed,b.spread,b.spin});
                if (b.size > 2 || b.count <= 0 || b.rgb < -1 || b.rgb > 0xffffff)
                    throw std::runtime_error("Invalid burst");
            } else throw std::runtime_error("Unknown live effect");
        }
    };
    static_assert(sizeof(Window) == 40 && sizeof(Effect) == 72);
    static constexpr size_t maxEffects = 256;
    char version{};
    bool clipped{};
    uint64_t signals{}, received[single + 1]{}, lostTicks{}, lostSignals{}, dropped{}, other{};
    std::vector<Effect> active;
    struct Head {
        int32_t emitter, segment;
        float x, y, vx, vy, alpha;
        uint32_t argb;
        float width, ttl, minimum, maximum, mult;
        uint32_t flags;
        float time;
    };
    static_assert(sizeof(Head) == 60);

    // Delay only the new heads between retained poses. The first step can
    // advance immediately: its history already covers both ends of that step.
    struct TrailStep {
        float from, to;
        bool gap;
        size_t first;
    };
    struct Interval {
        Header first;
        std::vector<Effect> events;
        std::vector<TrailStep> steps;
        std::vector<Head> heads;
        mutable size_t consumed = 0;
    };
    std::optional<Interval> interval;

    static bool within(const Header& from, const Header& to) {
        return to.tick > from.tick && int64_t(to.tick) - from.tick <= 8 && to.elapsed > from.elapsed && to.elapsed - from.elapsed <= .15f;
    }

    mutable std::optional<Exhaust> exhaust;

    void push(const Head& h) const {
        exhaust->point(h.emitter,h.segment,h.argb,h.width,h.ttl,h.minimum,h.mult,
                       h.flags & 3, !(h.flags & 4), h.x,h.y,h.vx,h.vy,h.alpha,h.time,h.flags & 24);
    }

    bool beginTrails(bool gap) {
        if (interval && lastTick > interval->first.tick) {
            interval->steps.push_back({lastElapsed,header.elapsed,gap,interval->heads.size()});
            return true;
        }
        exhaust->begin(header.elapsed,gap);
        return false;
    }

    const Exhaust* trailsAt(double time) const {
        if (interval) {
            const auto& i = *interval;
            while (i.consumed < i.steps.size() && time > i.steps[i.consumed].from) {
                auto& step = i.steps[i.consumed++];
                exhaust->begin(step.to,step.gap);
                size_t end = i.consumed < i.steps.size() ? i.steps[i.consumed].first : i.heads.size();
                for (auto k = step.first; k < end; ++k) push(i.heads[k]);
            }
        }
        return exhaust ? &*exhaust : nullptr;
    }
    uint64_t trailHeads = 0;
    uint32_t previousHeads = 0;

    // The effect replay window can hide a missing batch. Tag 14 links nonempty
    // batches via their end tick + 1. Old tag 13 has no such information.
    void heads(const Effect& e, Window w, std::span<const char> records,
               std::array<float,8> times, uint64_t signalsLeft) {
        if (e.tick != header.tick || (e.kind == 13 ? e.ordinal != 0 : e.ordinal > e.seed) || e.seed < uint64_t(w.first) ||
            e.seed > uint64_t(e.tick) || int64_t(e.seed) <= lastTick || w.total != w.count)
            throw std::runtime_error("Invalid exhaust batch");

        if (records.empty() || records.size() % sizeof(Head) || records.size()/sizeof(Head) > signalsLeft)
            throw std::runtime_error("Invalid exhaust length");

        trailHeads += records.size()/sizeof(Head);
        if (!exhaust) exhaust.emplace();
        bool gap = e.kind == 14 ? !e.ordinal || e.ordinal != previousHeads : e.seed != previousHeads;
        bool deferred = beginTrails(gap);
        previousHeads = uint32_t(e.tick) + 1;
        std::map<int32_t,Head> seen;
        while (!records.empty()) {
            Head h;
            std::memcpy(&h, records.data(), sizeof(h));
            records = records.subspan(sizeof(h));
            validate({h.x,h.y,h.vx,h.vy,h.alpha,h.width,h.ttl,h.minimum,h.maximum,h.mult,h.time});
            auto offset = h.flags >> 8;
            if (h.time > header.elapsed || h.emitter <= 0 || h.segment < 0 || h.alpha <= 0 || (h.flags & 3) == 3 ||
                (h.flags & ~0x71fu) || offset > header.tick-e.seed ||
                (offset == uint32_t(header.tick) ? h.time != 0 : h.time <= std::max(lastElapsed,w.previous)) ||
                (times[offset] >= 0 && times[offset] != h.time))
                throw std::runtime_error("Invalid exhaust point");
            times[offset] = h.time;
            auto& prev = seen[h.emitter];
            if (prev.emitter && (h.segment <= prev.segment || offset > prev.flags >> 8 || (prev.flags & 24) != 8))
                throw std::runtime_error("Invalid exhaust sequence");
            prev = h;
            if (deferred) interval->heads.push_back(h);
            else push(h);
        }
        double upper = std::numeric_limits<double>::infinity();
        for (float time : times) if (time >= 0) {
            if (time >= upper) throw std::runtime_error("Invalid exhaust time");
            upper = time;
        }
    }

    template<typename Source>
    void advance(Source& source, Window w, size_t length) {
        if (w.first < 0 || w.first > header.tick || header.tick - w.first >= 8 ||
            !std::isfinite(w.previous) || w.previous < 0 || w.previous > header.elapsed ||
            (w.first <= 1) != (w.previous == 0) || (header.tick == 0) != (header.elapsed == w.previous) ||
            (lastTick >= 0 && header.elapsed <= lastElapsed) || w.through < signals ||
            w.before > w.through || w.total > w.through - w.before ||
            w.count != std::min<uint64_t>(w.total, maxEffects))
            throw std::runtime_error("Invalid live window");
        auto gap = int64_t(w.first) - lastTick - 1;
        if (gap > 0) {
            if (w.before < signals || (lastTick >= 0 && w.previous <= lastElapsed))
                throw std::runtime_error("Invalid live gap");
            if (version == '3') active.clear(); // HLV4 and later keep known effects until their own expiry.
            lostTicks += gap;
            lostSignals += w.before - signals;
        } else if (gap == 0 ? (w.before != signals || w.previous != lastElapsed)
                            : (w.before > signals || (lastTick > 0 && w.previous >= lastElapsed) || w.total != w.count))
            throw std::runtime_error("Inconsistent live cursor");

        std::erase_if(active, [&](auto& a) { return !a.visible(header.elapsed); });
        // The producer repeats whole batches. Verify the still-visible overlap
        // and only apply events strictly newer than the last accepted snapshot.
        size_t retained = active.size(), cursor = gap < 0 ? 0 : retained, repeated = 0;
        while (cursor < retained && active[cursor].tick < w.first) ++cursor;
        char bytes[maxEffects * sizeof(Effect)];
        if (length && !source.read(bytes, length)) throw std::runtime_error("Truncated live effects");
        std::span<const char> tail(bytes, length);
        int32_t tick = -1;
        float previous = w.previous, start = -1, lower = previous;
        std::array<uint64_t,single + 1> next{};
        std::array<float,8> times;
        times.fill(-1);
        if (interval && (gap > 0 || !within(interval->first, header))) {
            trailsAt(lastElapsed);
            interval.reset();
        }
        bool hasHeads = false;
        auto omitted = w.total - w.count;
        auto fresh = w.through - std::max(w.before, signals);
        for (size_t i = 0; i < w.count; i++) {
            auto record = tail;
            Effect a;
            bool known = true;
            if (version == '5') known = a.decode(tail);
            else {
                size_t stride = version == '4' ? sizeof(Effect) : 64;
                std::memcpy(&a, tail.data(), stride);
                tail = tail.subspan(stride);
                if (version == '3') { // An HLV3 arc ends with the ordinal in place of its padding.
                    a.kind = arc;
                    a.ordinal = std::exchange(a.data.back(), 0);
                } else if (a.kind == magic || a.kind == fakeBeam || a.kind == single) throw std::runtime_error("Unknown HLV4 effect");
            }
            if (known) a.check();
            if (!std::isfinite(a.time) || a.tick < w.first || a.tick > header.tick || a.time < previous || a.time > header.elapsed ||
                (a.tick == header.tick) != (a.time == header.elapsed) || (a.tick == 0) != (a.time == 0) ||
                a.tick < tick || (a.tick == tick ? a.time != previous : a.tick && a.time == previous))
                throw std::runtime_error("Invalid live effect order");
            times[header.tick - a.tick] = a.time;
            if (version == '5' && (a.kind == 13 || a.kind == 14)) {
                if (i+1 != w.count || !tail.empty() || i-repeated >= fresh)
                    throw std::runtime_error("Invalid exhaust batch");
                heads(a, w, record.subspan(sizeof(EventHeader)), times, fresh - (i-repeated));
                hasHeads = true;
            }
            if (tick != a.tick) {
                next.fill(0);
                if (i) omitted = 0;
                lower = previous;
                start = a.tick == w.first || a.tick <= 1 || a.tick == tick + 1 ? previous : -1;
                // A window can overlap a previously accepted snapshot even
                // when nothing was emitted on that snapshot's last tick.
                if (start < 0 && a.tick > lastTick) {
                    if (a.tick - 1 == lastTick) start = lastElapsed;
                    else lower = std::max(lower, lastElapsed);
                }
            }
            if (a.kind == magic) {
                // All growth curves in a tick start on the same boundary. A silent
                // intervening tick can only move this boundary forward.
                auto origin = std::bit_cast<GrowingSprite>(a.data).start;
                if (start >= 0 ? origin != start : origin <= lower)
                    throw std::runtime_error("Invalid sprite start time");
                start = origin;
            }
            // Only the first retained tick can start mid-sequence. Its kinds
            // share the budget of missing records, but have separate ordinals.
            if (known) {
                auto& order = next[a.kind];
                if (!order && a.ordinal <= omitted) {
                    omitted -= a.ordinal;
                    order = a.ordinal;
                }
                if (a.ordinal != order++) throw std::runtime_error("Invalid live effect ordinal");
            }
            tick = a.tick;
            previous = a.time;
            bool live = known && a.visible(header.elapsed);
            if (a.tick <= lastTick) {
                ++repeated;
                if (a.time > lastElapsed || (a.tick == lastTick) != (a.time == lastElapsed) ||
                    (live && (cursor == retained || std::memcmp(&active[cursor++], &a, sizeof(a)))))
                    throw std::runtime_error("Changed live replay");
            } else {
                if (lastTick >= 0 && a.time <= lastElapsed) throw std::runtime_error("Late live event");
                if (known) ++received[a.kind];
                else ++other;
                // This endpoint can become an intermediate tick before the next presentation.
                if (known && interval) interval->events.push_back(a);
                if (live) active.push_back(a);
            }
        }
        if (!tail.empty()) throw std::runtime_error("Trailing live effects");
        if (cursor != retained || (gap < 0 && (!repeated || repeated > signals - w.before)) ||
            w.total - repeated > fresh)
            throw std::runtime_error("Invalid live replay counts");
        // A newly received snapshot without heads can mean a pause. The link on
        // the next sample tells us whether an intervening point batch was lost.
        if (exhaust && !hasHeads) beginTrails(false);
        other += fresh - (w.total - repeated);
        signals = w.through;
        dropped += w.total - w.count;
        if (active.size() > maxEffects) {
            dropped += active.size() - maxEffects;
            active.erase(active.begin(), active.end() - maxEffects);
        }
    }

    // Same bounds, fade and two layers as frame.py. Jitter is native to this
    // renderer. Rebuilding the same tick never consumes the event again.
    void draw(const Effect& e, double time) {
        double age = time - e.time, lifetime = e.lifetime();
        if (age >= lifetime) return;
        auto seed = uint32_t(e.seed ^ (e.seed >> 32));
        if (e.kind != arc) {
            std::minstd_rand rng(seed);
            auto random = [&] { return double(rng()) / rng.max(); };
            Burst b;
            if (e.kind == hit) {
                auto h = std::bit_cast<Hit>(e.data);
                double count = std::trunc((double(h.hp) + std::min(h.damage, 1000.f))/20) - std::trunc(h.hp/20.);
                b = {h.x,h.y,h.vx,h.vy,0,int(std::clamp(count,0.,50.)),h.angle,float(30+30*random()),5,50,720,-1};
            } else b = std::bit_cast<Burst>(e.data);
            RGB tint = b.rgb == -1 ? RGB{1,.58f,.2f} : rgb(b.rgb);
            int n = std::min({b.count,4096,int(capacity - slots())});
            if (n < b.count) clipped = true;
            for (int i = 0; i < n; ++i) {
                double speed = b.speed + b.spread * random();
                double angle = (b.angle + (random() - .5) * b.cone) * radians;
                float side = (4 + 2 * b.size) * (1 + random());
                double spin = (b.angle + age * (2 * random() - 1) * b.spin) * radians;
                sprite(b.x + age * (b.vx + speed * std::cos(angle)), b.y + age * (b.vy + speed * std::sin(angle)),
                       side, side, spin, tint, 1 - age/lifetime, 4);
            }
            return;
        }
        auto a = std::bit_cast<Arc>(e.data);
        double dx = double(a.tx) - a.x, dy = double(a.ty) - a.y, dist = std::hypot(dx, dy);
        if (!dist || a.width <= 0) return;
        dx /= dist;
        dy /= dist;
        dist = std::min(dist, 8192.);
        int n = std::clamp(int(std::ceil(dist / std::max(4., 28. * a.length))), 2, 32);
        auto layers = int(a.fringe >> 24 != 0) + int(a.core >> 24 != 0);
        if (slots() + n * layers > capacity) { clipped = true; return; }
        double spread = std::min(100., dist * .12) * std::clamp(a.zigzag, 0.f, 3.f) *
                        std::max(0.f, 1 - std::abs(a.reduction));
        uint32_t phase = uint32_t(age * 24 * std::clamp(a.flicker, 0.f, 8.f));
        std::minstd_rand rng(seed + phase);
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
            RGB tint = rgb(color);
            for (int i = 1; i <= n; i++) {
                auto from = p[i-1], to = p[i];
                sprite((from.x + to.x)/2, (from.y + to.y)/2, std::hypot(to.x-from.x, to.y-from.y),
                       std::min(a.width, 256.f) * (layer ? .32 : 1), std::atan2(to.y-from.y, to.x-from.x),
                       tint, (color >> 24) / 255. * (1 - age/lifetime));
            }
        }
    }

public:
    // Resolve both origins after repacking. A negative width marks a mip chain.
    // Each axis stores log2(size) and a 14-bit strip coordinate exactly in a float.
    UV mipRegion(uint32_t id) const {
        auto r = material(id);
        if (!r) throw std::runtime_error("Missing mip texture");
        if (auto strip = material(id | mip::flag)) {
            auto w=r->storageW, h=r->storageH;
            auto base=mip::padded(r->w,r->h) ? strip : r;
            uint32_t y=strip->y+(base==strip ? h : 0);
            return {float(base->x),float(base->y),-float((std::countr_zero(w)<<14) | strip->x),
                    float((std::countr_zero(h)<<14) | y)};
        }
        return {float(r->x),float(r->y),float(r->w),float(r->h)};
    }

    void report(std::ostream& out) const {
        if (version < '3') return;
        bool mixed = version >= '4';
        if (trailHeads) out << "trailHeads=" << trailHeads << ' ';
        if (received[fakeBeam]) out << "fakeBeams=" << received[fakeBeam] << ' ';
        if (received[single]) out << "singles=" << received[single] << ' ';
        if (received[magic]) out << "sprites=" << received[magic] << ' ';
        out << "arcs=" << received[arc] << " lostTicks=" << lostTicks << " lostSignals=" << lostSignals
            << (mixed ? " droppedEffects=" : " droppedArcs=") << dropped << " clipped=" << clipped;
        if (mixed) out << " debris=" << received[hit] << " bursts=" << received[burst] << " otherSignals=";
        else out << " nonArcSignals=";
        out << other << '\n';
    }

    // Resolve the original ID at presentation time. Atlas growth may have moved it.
    Textured overlay(const OverlaySprite& s) const {
        UV uv;
        float glyph=5;
        if (material(s.id | mip::flag)) {
            if (!s.full()) {
                // A cropped sheet still minifies over the complete texture.
                return {{{s.x,s.y,s.width,s.height}, {float(s.angle*radians),s.u,26,s.v},
                         {s.du,s.dv,float(s.argb&0xffffff),(s.argb>>24)/255.f}},mipRegion(s.id)};
            }
            glyph=23;
            uv=mipRegion(s.id);
        } else if (!region({s.id,s.u,s.v,s.du,s.dv},uv))
            throw std::runtime_error("Missing SPR1 texture");
        auto color=rgb(s.argb);
        double a=s.angle*radians;
        return {{{s.x,s.y,s.width,s.height}, {float(std::cos(a)),float(std::sin(a)),glyph,0},
                 {color.r,color.g,color.b,(s.argb>>24)/255.f}},uv};
    }

    void materials(std::istream& source, uint32_t width, uint32_t height) {
        uint32_t count;
        if (!width || !height || !source.read(reinterpret_cast<char*>(&count), sizeof(count)) ||
            (!count && (width != 1 || height != 1)) || count > 256)
            throw std::runtime_error("Invalid live atlas index");
        atlasW = width;
        atlasH = height;
        textures.clear();
        textures.reserve(count);
        uint32_t last = 0;
        for (uint32_t i=0; i<count; i++) {
            std::array<uint32_t,5> entry;
            if (!source.read(reinterpret_cast<char*>(entry.data()), sizeof(entry)))
                throw std::runtime_error("Truncated live atlas index");
            auto [id,x,y,w,h]=entry;
            if (id<=last || !w || !h || w>width || h>height || x>width-w || y>height-h)
                throw std::runtime_error("Invalid live atlas rectangle");
            textures.push_back({id,x,y,w,h});
            last=id;
        }
    }

    const Rect* material(uint32_t id) const {
        auto it = std::lower_bound(textures.begin(), textures.end(), id,
            [](const Rect& r, uint32_t key) { return r.id < key; });
        return it == textures.end() || it->id != id ? nullptr : &*it;
    }

    void removeMaterial(uint32_t id) {
        std::erase_if(textures,[id](Rect r) { return (r.id & ~mip::flag)==id; });
    }

    bool emptyAtlas() const { return textures.empty(); }

    bool bound() const { return shipStride > sizeof(Ship); }
    std::span<const Rect> regions() const { return textures; }

    // Shared by native startup and growth past the device limits. Same shelf
    // order and width candidates as capture.py. Return previous positions for the copy.
    std::vector<Rect> repack(std::vector<Rect> items, uint32_t limit, uint32_t& width, uint32_t& height) {
        items.insert(items.end(), textures.begin(), textures.end());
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
        atlasW = width;
        atlasH = height;
        textures.insert(std::lower_bound(textures.begin(), textures.end(), r.id,
            [](const Rect& r, uint32_t key) { return r.id < key; }), r);
    }

    int32_t tick() const { return lastTick; }
    uint32_t size() const { return header.size; }
    template<typename Visitor>
    void contacts(Visitor visit) const {
        for (size_t i = 0; i < header.ships; ++i) visit(at<Ship>(i * shipStride));
    }

    template<typename Visitor>
    void projectiles(Visitor visit) const {
        size_t start = header.ships * shipStride + header.mounts * sizeof(Mount);
        for (size_t i = 0; i < header.shots; ++i) visit(at<Shot>(start + i * sizeof(Shot)));
    }

    template<typename Visitor>
    void shieldImages(Visitor visit) const {
        for (auto& s : shields.samples) {
            visit(s.inner);
            visit(s.line);
        }
    }

    // Peek at the HLV5 endpoint before replacing the retained pose.
    bool covers(std::span<const char> packet) const {
        if (!shipStride || packet.size()<sizeof(Header)) return false;
        Header next;
        std::memcpy(&next,packet.data(),sizeof next);
        return within(header,next);
    }

    template<typename Source>
    void readParts(Source& source) {
        if (version != '5') throw std::runtime_error("Expected pilot HLV5");
        uint32_t prefix[2];
        if (!source.read(reinterpret_cast<char*>(prefix), sizeof(prefix)) || prefix[0] != 0x314e5057 ||
            prefix[1] > capacity) throw std::runtime_error("Invalid WPN1 header");
        weapons.resize(prefix[1]);
        if (!weapons.empty() && !source.read(reinterpret_cast<char*>(weapons.data()), weapons.size()*sizeof(Weapon)))
            throw std::runtime_error("Truncated WPN1");
        mixed = false;
        for (const auto& p : weapons) {
            validate({p.x,p.y,p.angle,p.w,p.h,p.cx,p.cy,p.u,p.v,p.du,p.dv});
            if (p.layer()) {
                auto i = p.flags >> 4;
                bool missile = (p.flags & 8) && i < capacity;
                bool damage = (p.flags & Weapon::damage) && (p.flags & 12) == 0 &&
                    i < (Weapon::damage >> 4) + 8 && (p.flags & 1) == (i & 1);
                bool glow = (p.flags & Weapon::glow) && (p.flags & 13) == 1 && i < 3*capacity &&
                            (i & 3) != 3 && (i & 7) != 4;
                bool charge = (p.flags & ~80u) == (Weapon::charge | 1);
                if ((p.flags & 2) || !(missile || damage || glow || charge))
                    throw std::runtime_error("Invalid WPN1 layer");
            }
            if (!p.ship || !p.id || !(p.argb >> 24) || !p.w || !p.h || !material(p.id))
                throw std::runtime_error("Invalid WPN1 part or missing texture");
            mixed |= p.flags & 1;
        }
        jets.clear();
        if (source.peek() == 'J') {
            if (!source.read(reinterpret_cast<char*>(prefix), sizeof(prefix)) || prefix[0] != 0x3254454a ||
                prefix[1] > capacity) throw std::runtime_error("Invalid JET2 header");
            jets.resize(prefix[1]);
            if (!jets.empty() && !source.read(reinterpret_cast<char*>(jets.data()), jets.size()*sizeof(Jet)))
                throw std::runtime_error("Truncated JET2");
            const Jet* previous = nullptr;
            for (const auto& j : jets) {
                if (previous && previous->ship == j.ship && previous->slot >= j.slot)
                    throw std::runtime_error("Unordered JET2 slots");
                previous = &j;
                validate({j.x,j.y,j.angle,j.width,j.length,j.power,j.spread,j.peak,j.phase,j.bend,j.sway,
                          j.halo,j.core,j.light});
                if (!j.ship || j.flags > 5 || !(j.argb >> 24) || j.width <= 0 || j.length <= 0 ||
                    j.power <= 0 || j.power > 1 || j.spread < 0 || j.peak <= 0 || j.peak > j.length/4 ||
                    j.light < 0 || j.light > 1 || j.halo < 0 || j.core < 0 ||
                    (j.strip && !material(j.strip)) || (j.flame && !material(j.flame)) || (j.glow && !material(j.glow)))
                    throw std::runtime_error("Invalid JET2 nozzle");
            }
        }
        shields.read(source,*this,capacity);
        mixed |= !shields.samples.empty();
        ordnance.clear();
        hasShots = source.startsWith("SHOT");
        if (hasShots) {
            if (!source.read(reinterpret_cast<char*>(prefix),sizeof(prefix)) || prefix[0] != 0x544f4853 ||
                prefix[1] > capacity) throw std::runtime_error("Invalid SHOT header");
            ordnance.resize(prefix[1]);
            if (!ordnance.empty() && !source.read(reinterpret_cast<char*>(ordnance.data()),ordnance.size()*sizeof(Round)))
                throw std::runtime_error("Truncated SHOT");
            for (const auto& r : ordnance) {
                validate({r.x,r.y,r.angle,r.cycles,r.offset,r.w,r.h,r.u,r.v,r.du,r.dv});
                mixed |= r.kind == 7 || r.kind == 10 || r.kind == 11;
                if (r.kind > 12 || (r.kind == 12 && (r.cycles < 0 || r.cycles > 1)) ||
                    (r.kind == 5 || (r.kind >= 8 && r.kind <= 10)) != !r.id || !(r.argb >> 24) || r.w<=0 || r.h<=0 ||
                    !r.du || !r.dv || !material(r.texture)) throw std::runtime_error("Invalid SHOT sprite");
            }
        }
        pilot = true;
    }

    template<typename Source>
    void read(Source& source) {
        pilot = false;
        if (!source.read(reinterpret_cast<char*>(&header), sizeof(header)))
            throw std::runtime_error("Truncated HLV1 header");
        // The layout is fixed and only valid on the little-endian 64-bit target.
        const char format = header.magic[3];
        if (std::memcmp(header.magic, "HLV", 3) || format < '1' || format > '5' || (version && format != version))
            throw std::runtime_error("Unexpected live format");
        version = format;
        const bool extended = version >= '3';
        Window w{};
        if (extended && (header.size < sizeof(Header) + sizeof(w) || !source.read(reinterpret_cast<char*>(&w), sizeof(w))
                         || w.bound > 1 || w.count > maxEffects))
            throw std::runtime_error("Invalid live header");
        const bool bound = extended ? w.bound : version == '2';
        const size_t stride = sizeof(Ship) + (bound ? sizeof(Binding) : 0);
        if ((!bound && (version == '5' || atlasW)) || (shipStride && shipStride != stride))
            throw std::runtime_error("Unexpected live format");
        shipStride = stride;
        const uint64_t bytes = sizeof(Header) + uint64_t(header.ships) * stride
                + uint64_t(header.mounts) * sizeof(Mount) + uint64_t(header.shots) * sizeof(Shot)
                + uint64_t(header.beams) * sizeof(Beam);
        const auto start = bytes + (extended ? sizeof(w) : 0);
        if (start > header.size || bytes > sizeof(Header) + capacity * stride)
            throw std::runtime_error("Invalid live layout");
        const size_t length = header.size - start;
        if (version == '5' ? length > maxEffects * sizeof(Effect) || length < w.count * sizeof(EventHeader)
                           : length != w.count * (version == '4' ? sizeof(Effect) : 64))
            throw std::runtime_error("Invalid live layout");
        if (header.tick <= lastTick || !std::isfinite(header.elapsed) || header.elapsed < lastElapsed)
            throw std::runtime_error("Invalid HLV1 tick or time");
        body.resize(bytes - sizeof(Header));
        if (!body.empty() && !source.read(body.data(), body.size()))
            throw std::runtime_error("Truncated HLV1 body");
        if (extended) advance(source, w, length);
        lastTick = header.tick;
        lastElapsed = header.elapsed;
    }

    // Retain just the old scene for presentation. Parsing, event cursors and
    // material updates remain with the reader and advance once per input.
    void retain(Views& current) {
        current.clipped |= clipped; // Include overflow while presenting intermediate frames.
        lostTicks = current.lostTicks;
        header = current.header;
        lastTick = header.tick;
        lastElapsed = previousPose = header.elapsed;
        shipStride = current.shipStride;
        body.swap(current.body);
        pilot = current.pilot;
        mixed = current.mixed;
        weapons.swap(current.weapons);
        jets.swap(current.jets);
        std::swap(shields,current.shields);
        ordnance.swap(current.ordnance);
        hasShots = current.hasShots;
        active = current.active;
        if (current.version == '5') {
            current.trailsAt(header.elapsed);
            if (!current.interval) current.interval.emplace();
            current.interval->first = header;
            current.interval->events.clear();
            current.interval->steps.clear();
            current.interval->heads.clear();
            current.interval->consumed = 0;
        }
        textures = current.textures;
        atlasW = current.atlasW;
        atlasH = current.atlasH;
        ships.values.swap(current.ships.values);
        shotsById.values.swap(current.shotsById.values);
        beamsById.values.swap(current.beamsById.values);
    }

    bool continuous(const Views& target) const {
        return shipStride && lostTicks == target.lostTicks && within(header, target.header);
    }

    struct Packet {
        std::span<const std::byte> data;
        uint32_t additive, strips;
        bool mixed;
    };
    struct Pose {
        const Views* target;
        double t, time;
        std::span<const Effect> incoming;
    };
    Pose pose(const Views* target = nullptr, double t = 0) const {
        if (!target) return {nullptr, 0, header.elapsed, {}};
        double time = std::lerp(double(header.elapsed), double(target->header.elapsed), t);
        // The target also retains surviving events from this snapshot. Only add
        // later ticks already reached, keeping the newest maxEffects in time order.
        const auto& events = target->interval ? target->interval->events : target->active;
        auto first = std::partition_point(events.begin(), events.end(), [&](auto& a) { return a.tick <= header.tick; });
        // RC10 rounds each clock addition to binary32. Reconstruct silent
        // whole ticks at CombatSession's rate only if the endpoint agrees.
        const auto span = target->header.tick - header.tick;
        const double offset = span * t;
        if (target->interval && offset == int(offset)) {
            const auto stop = target->header.elapsed;
            float clock = header.elapsed, pose = clock;
            for (int step = 1; step <= span; ++step) {
                clock += 1.f / 60;
                if (step == offset) pose = clock;
            }
            if (clock == stop) time = pose;
            else {
                // Time multipliers can change the step. Snap to a recorded
                // event only within the accumulated rounding of interpolation.
                const auto tick = header.tick + int(offset);
                auto event = std::lower_bound(first, events.end(), tick, [](auto& a, int key) { return a.tick < key; });
                const double ulp = stop - std::nextafter(stop, 0.f);
                if (event != events.end() && event->tick == tick && std::abs(event->time - time) <= ulp * span * .25)
                    time = event->time;
            }
        }
        // Extending a pair across a time multiplier change can lower the
        // interpolated game time even when the presentation tick advanced.
        time = std::max(time, previousPose);
        auto end = std::partition_point(first, events.end(), [&](auto& a) { return a.time <= time; });
        return {target, t, time, {first, end}};
    }
    Packet instances(bool index = false, const Views* target = nullptr, double t = 0, float flightPixel = 0) {
        return instances(pose(target, t), flightPixel, index);
    }
    void indexPose() {
        counted = 0;
        prepare(pose(), 0, true);
    }
    Packet instances(Pose frame, float flightPixel, bool index = false) {
        counted.reset();
        return prepare(frame, flightPixel, index);
    }
private:
    Packet prepare(Pose frame, float flightPixel, bool index) {
        auto [target, t, time, incoming] = frame;
        if (index) {
            ships.values.clear();
            shotsById.values.clear();
            beamsById.values.clear();
        }
        auto mix = [t](float x, float y) { return float(std::lerp(double(x), double(y), t)); };
        auto angle = [t](float x, float y) { return float(x + std::remainder(double(y)-x, 360.) * t); };
        auto colorAt = [t](uint32_t a, uint32_t b) {
            if (a == b) return a;
            uint32_t result = 0;
            for (int bit = 0; bit < 32; bit += 8)
                result |= uint32_t(std::round(std::lerp(double((a >> bit) & 255), double((b >> bit) & 255), t))) << bit;
            return result;
        };
        // Presentation guard against teleports in world units. Shots and beam tips can travel farther.
        auto near = [](float x, float y, float u, float v, double limit) {
            return std::hypot(double(u)-x, double(v)-y) <= limit;
        };
        batch.clear();
        sampled.clear();
        ids.clear();
        if (!counted) {
            if (!atlasW) batch.reserve(capacity);
            else sampled.reserve(capacity);
        }
        const size_t mounts = header.ships * shipStride;
        const size_t shots = mounts + header.mounts * sizeof(Mount);
        const size_t beams = shots + header.shots * sizeof(Shot);
        size_t next = mounts;
        uint32_t part = 0, jet = 0, shield = 0;
        size_t round = 0;
        lights.clear();
        plumes.clear();
        auto engines = [&](const auto& old, const auto& s, uint32_t key, uint32_t nextKey, uint32_t other) {
            if (pilot && jet < jets.size() && jets[jet].ship == key) {
                // Slots can go dark independently. Rotate each mouth rigidly with its parent,
                // interpolating thrust only between observations of the same engine.
                double turn = double(s.facing) - old.facing;
                double c = std::cos(turn*radians), sn = std::sin(turn*radians);
                do {
                    auto j = jets[jet++];
                    if (!flightPixel) continue;
                    if (nextKey && target->pilot) {
                        double x = double(j.x)-old.x, y = double(j.y)-old.y;
                        j.x = s.x + x*c - y*sn;
                        j.y = s.y + x*sn + y*c;
                        j.angle += turn;
                        auto& to = target->jets;
                        while (other < to.size() && to[other].ship == nextKey && to[other].slot < j.slot) ++other;
                        if (other < to.size() && to[other].ship == nextKey && to[other].slot == j.slot) {
                            const auto& p = to[other];
                            j.argb = colorAt(j.argb,p.argb);
                            j.tint = colorAt(j.tint,p.tint);
                            j.width = mix(j.width,p.width);
                            j.length = mix(j.length,p.length);
                            j.power = mix(j.power,p.power);
                            j.spread = mix(j.spread,p.spread);
                            j.peak = mix(j.peak,p.peak);
                            j.phase += t*std::remainder(p.phase-j.phase,1.f);
                            j.bend = mix(j.bend,p.bend);
                            j.sway = mix(j.sway,p.sway);
                            j.halo = mix(j.halo,p.halo);
                            j.core = mix(j.core,p.core);
                            j.light = mix(j.light,p.light);
                        } else {
                            j.argb = (j.argb & 0xffffff) | (uint32_t((j.argb >> 24)*(1-t)) << 24);
                            j.light *= 1-t;
                        }
                    }
                    plumes.push_back(j);
                } while (jet < jets.size() && jets[jet].ship == key);
            }
        };
        for (size_t i = 0; i < mounts; i += shipStride) {
            const auto old = at<Ship>(i);
            auto s = old;
            if (index) ships.add({s, part, jet, shield});
            const ShipPose* goal = nullptr;
            if (target) {
                auto p = ships.match(s.id, target->ships);
                if (p && p->owner == s.owner && near(s.x,s.y,p->x,p->y,128)) {
                    goal = p;
                    s.x = mix(s.x,p->x);
                    s.y = mix(s.y,p->y);
                    s.facing = angle(s.facing,p->facing);
                    if (s.flags & p->flags & 2) s.shieldFacing = angle(s.shieldFacing,p->shieldFacing);
                }
            }
            ids.push_back(s.id);
            validate({s.x,s.y,s.facing,s.w,s.h,s.cx,s.cy,s.shieldFacing,s.arc,s.radius,s.hp,s.flux});
            if (s.flags & ~3u) throw std::runtime_error("Invalid HLV1 ship flags");
            engines(old,s,s.id,goal ? goal->id : 0,goal ? goal->firstJet : 0);
            auto color = team(s.owner);
            UV uv{};
            bool mapped = false;
            if (shipStride > sizeof(Ship)) {
                const Binding b = at<Binding>(i + sizeof(Ship));
                validate({b.u, b.v, b.du, b.dv});
                // A zero-size sprite does not sample the atlas. Its shield and mounts can still be visible.
                // Keep the earlier binding set even if a late upload repacked the atlas.
                if (s.w && s.h) mapped = target ? material(b.id) && target->region(b, uv) : region(b, uv);
            }
            // Phase coils glow above hulls and missiles. Their opacity for the hull continues through OUT.
            float alpha = s.flags & 1 ? .36f : 1;
            if (pilot && round < ordnance.size() && ordnance[round].id == s.id && ordnance[round].kind == 12) {
                alpha = ordnance[round].cycles;
                double a = (s.facing-old.facing)*radians, c = std::cos(a), sn = std::sin(a);
                do {
                    auto g = ordnance[round++];
                    float x = g.x, y = g.y;
                    g.x = s.x+x*c-y*sn;
                    g.y = s.y+x*sn+y*c;
                    g.angle += s.facing-old.facing;
                    lights.push_back(g);
                } while (round < ordnance.size() && ordnance[round].id == s.id && ordnance[round].kind == 12);
            }
            const size_t hull = texturedSlots();
            if (s.w && s.h) {
                double a = (s.facing - 90.) * radians, dx = s.w * .5 - s.cx, dy = s.h * .5 - s.cy;
                float x = s.x + (dx*std::cos(a) - dy*std::sin(a));
                float y = s.y + (dx*std::sin(a) + dy*std::cos(a));
                if (mapped) sprite(x,y,s.w,s.h,a,{1,1,1},alpha,5,0,uv);
                else sprite(x,y,s.h,s.w,s.facing*radians,color,alpha,1);
            }
            // The first SHOT runs follow ship order. Their centres are local to the hull.
            while (pilot && round < ordnance.size() && ordnance[round].id == s.id &&
                   (ordnance[round].kind == 6 || ordnance[round].kind == 7)) {
                const auto& d = ordnance[round++];
                if (!mapped) continue;
                UV tile;
                if (!(target ? target : this)->region({d.texture,d.u,d.v,d.du,d.dv},tile))
                    throw std::runtime_error("Missing SHOT decal");
                double a = (s.facing-90.)*radians, c = std::cos(a), sn = std::sin(a);
                sprite(s.x+d.x*c-d.y*sn,s.y+d.x*sn+d.y*c,d.w,d.h,a+d.angle*radians,
                       rgb(d.argb),(d.argb>>24)/255.f,9+d.kind,float(hull),tile);
            }
            if ((!pilot || !shields.present) && (s.flags & 2))
                sprite(s.x,s.y,2*s.radius,2*s.radius,s.shieldFacing*radians,color,.7f,2,s.arc*radians);
            // Legacy glyphs retain SceneWriter order. RC10 draws the shield after weapons.
            uint32_t mount = 0, other = goal ? goal->firstWeapon : 0;
            while (next < shots) {
                auto m = at<Mount>(next);
                if (m.ship != s.id) break;
                next += sizeof(Mount);
                if (pilot) {
                    validate({m.x,m.y,m.angle});
                    bool base = false;
                    uint32_t lastTube = 0, lastEffect = 0;
                    size_t mask = texturedSlots();
                    while (part < weapons.size() && weapons[part].ship == s.id && weapons[part].mount == mount) {
                        auto v = weapons[part++];
                        if (v.layer()) {
                            auto& last = (v.flags & 8) ? lastTube : lastEffect;
                            if (v.layer() <= last) throw std::runtime_error("Unordered WPN1 layers");
                            last = v.layer();
                        } else if (v.angle != m.angle || (!(v.flags & 2) && std::exchange(base, true)))
                            throw std::runtime_error("Inconsistent WPN1 mount");
                        float alpha = (v.argb >> 24) / 255.f;
                        if (goal && target->pilot) {
                            // Walk the same slot and section in draw order. A skipped slot or
                            // animated texture must not shift the following gun onto its neighbour.
                            auto& parts = target->weapons;
                            while (other < parts.size() && parts[other].ship == s.id && parts[other].mount < mount) ++other;
                            // A fired missile can leave a hole in the rack. Match only its original tube.
                            auto same = [&] { return other < parts.size() && parts[other].ship == s.id &&
                                    parts[other].mount == mount; };
                            auto saved = other;
                            while (same() && parts[other].layer() && parts[other].layer()!=v.layer()) ++other;
                            const Weapon* p = same() && parts[other].layer() == v.layer() ? &parts[other++] : nullptr;
                            if (!p) other = saved;
                            double turn = double(s.facing) - old.facing;
                            double a = turn * radians, ox = v.layer() ? double(v.x) - m.x : 0;
                            double oy = v.layer() ? double(v.y) - m.y : 0, facing = v.angle;
                            double dx = double(v.x) - ox - old.x, dy = double(v.y) - oy - old.y;
                            v.x = s.x + dx*std::cos(a) - dy*std::sin(a);
                            v.y = s.y + dx*std::sin(a) + dy*std::cos(a);
                            if (p && p->flags == v.flags &&
                                ((!v.layer() && !(v.flags & 2)) || (p->id == v.id && p->u == v.u))) {
                                v.angle = angle(v.angle,p->angle);
                                v.cx = mix(v.cx,p->cx);
                                v.cy = mix(v.cy,p->cy);
                                alpha = mix(alpha,(p->argb >> 24)/255.f);
                            } else v.angle += turn;
                            if (v.layer()) {
                                double b = (v.angle - facing) * radians;
                                v.x += ox*std::cos(b) - oy*std::sin(b);
                                v.y += ox*std::sin(b) + oy*std::cos(b);
                            }
                        }
                        UV regionUV;
                        if (!(target ? target : this)->region({v.id,v.u,v.v,v.du,v.dv},regionUV))
                            throw std::runtime_error("Missing WPN1 texture");
                        double a = (v.angle - 90.) * radians, dx = v.w*.5 - v.cx, dy = v.h*.5 - v.cy;
                        if ((v.flags & (Weapon::glow | Weapon::charge)) && (v.flags & 64)) {
                            // RC10's render-only JitterRenderer draws two independently offset cores.
                            std::minstd_rand rng(header.tick*997u + v.ship*73u + v.mount*11u + v.flags);
                            std::uniform_real_distribution<float> jitter(-1,1);
                            v.x += jitter(rng);
                            v.y += jitter(rng);
                        }
                        bool clipped = v.flags & Weapon::damage;
                        sprite(v.x + dx*std::cos(a) - dy*std::sin(a), v.y + dx*std::sin(a) + dy*std::cos(a),
                               v.w,v.h,a,rgb(v.argb),alpha,clipped ? 18 + (v.flags&1) : 5,
                               clipped ? float(mask) : (v.flags & 1) ? -1 : 0,regionUV);
                        if (v.flags & 8) mask = texturedSlots();
                    }
                    ++mount;
                    continue;
                }
                // HLV has no mount IDs. Carry the original mounts with the hull.
                if (target) {
                    double turn = double(s.facing) - old.facing, a = turn * radians;
                    double dx = double(m.x) - old.x, dy = double(m.y) - old.y;
                    m.x = s.x + dx*std::cos(a) - dy*std::sin(a);
                    m.y = s.y + dx*std::sin(a) + dy*std::cos(a);
                    m.angle += turn;
                }
                validate({m.angle});
                sprite(m.x,m.y,7,3,m.angle*radians,{.85f,.95f,1},.8f);
            }
            if (pilot && shield < shields.samples.size() && shields.samples[shield].ship == s.id) {
                const auto& atlas = target ? *target : *this;
                const auto& sample = shields.samples[shield];
                auto inner = atlas.mipRegion(sample.inner), line = atlas.mipRegion(sample.line);
                const auto n = 3*(sample.points-1);
                if (texturedSlots()+n > capacity) throw std::runtime_error("Live shield instance limit exceeded");
                if (counted) *counted += n;
                else shields.draw(shield,goal ? &target->shields : nullptr,goal ? goal->firstShield : 0,t,
                    [&](uint32_t id, const Instance& item) {
                        sampled.push_back({item,id == sample.inner ? inner : line});
                    });
                ++shield;
            }
        }
        if (pilot && shield != shields.samples.size()) throw std::runtime_error("Unmatched or unordered SHD1 ship");
        if (pilot && part != weapons.size()) throw std::runtime_error("Unmatched or unordered WPN1 part");
        if (next != shots) throw std::runtime_error("Unmatched or unordered HLV1 mounts");
        std::sort(ids.begin(), ids.end());
        if (std::adjacent_find(ids.begin(), ids.end()) != ids.end())
            throw std::runtime_error("Duplicate HLV1 ship");
        auto render = [&](const Round& r) {
            UV uv;
            if (!(target ? target : this)->region({r.texture,r.u,r.v,r.du,r.dv},uv))
                throw std::runtime_error("Missing SHOT texture");
            // Scroll within this rectangle, never wrapping into the adjacent atlas material.
            float glyph = r.kind == 11 ? 17 : r.kind == 2 || r.kind == 3 ? 10+r.kind : 5;
            if (glyph != 5) glyph += .5f*(r.offset-std::floor(r.offset));
            float style = r.kind == 8 ? -1 : r.kind == 10 ? -2 : r.cycles;
            sprite(r.x,r.y,r.w,r.h,r.angle*radians,rgb(r.argb),(r.argb>>24)/255.f,glyph,style,uv);
        };
        for (size_t i = shots; i < beams; i += sizeof(Shot)) {
            const auto from = at<Shot>(i);
            auto s = from;
            // Negative one-based shot index on the wire. Match across frames by the full transient ID.
            uint32_t key = ~uint32_t((i-shots)/sizeof(Shot));
            if (index) shotsById.add({s,jet,key});
            const ShotPose* goal = nullptr;
            if (target) {
                auto p = shotsById.match(s.id, target->shotsById);
                if (p && p->owner == s.owner && p->missile == s.missile && near(s.x,s.y,p->x,p->y,512)) {
                    goal = p;
                    s.x = mix(s.x,p->x);
                    s.y = mix(s.y,p->y);
                    s.facing = angle(s.facing,p->facing);
                }
            }
            if (s.missile > 1 || s.pad) throw std::runtime_error("Invalid HLV1 shot");
            validate({s.facing});
            if (s.missile) engines(from,s,key,goal ? goal->jetKey : 0,goal ? goal->firstJet : 0);
            if (pilot && round < ordnance.size() && ordnance[round].id == s.id) {
                double a = (s.facing-from.facing)*radians, c = std::cos(a), sn = std::sin(a);
                do {
                    auto r = ordnance[round++];
                    if (r.kind>3 && r.kind!=11) throw std::runtime_error("Bad SHOT projectile");
                    float x=r.x-from.x, y=r.y-from.y;
                    r.x=s.x+x*c-y*sn;
                    r.y=s.y+x*sn+y*c;
                    r.angle+=s.facing-from.facing;
                    if (r.kind == 0) render(r);
                    else lights.push_back(r);
                } while (round < ordnance.size() && ordnance[round].id == s.id);
                continue;
            }
            // HLV also retains expired and zero-length shots. SHOT carries only visible layers.
            if (pilot && hasShots) continue;
            if (flightPixel && !s.missile)
                sprite(s.x,s.y,std::max(19.f,13*flightPixel),std::max(9.f,7*flightPixel),
                       s.facing*radians,team(s.owner),1,9);
            else {
                float length = s.missile ? 20 : 10;
                sprite(s.x,s.y,length,length/4,s.facing*radians,team(s.owner),1,s.missile ? 7 : 0);
            }
        }
        if (pilot && jet != jets.size()) throw std::runtime_error("Unmatched or unordered JET2 nozzle");
        for (size_t i = beams; i < body.size(); i += sizeof(Beam)) {
            auto b = at<Beam>(i);
            if (index) beamsById.add(b);
            if (target) {
                auto p = beamsById.match(b.id, target->beamsById);
                if (p && near(b.x,b.y,p->x,p->y,128) && near(b.toX,b.toY,p->toX,p->toY,512)) {
                    b.x = mix(b.x,p->x);
                    b.y = mix(b.y,p->y);
                    b.toX = mix(b.toX,p->toX);
                    b.toY = mix(b.toY,p->toY);
                }
            }
            validate({b.x,b.y,b.toX,b.toY});
            double dx = double(b.toX) - b.x, dy = double(b.toY) - b.y;
            if (pilot && round < ordnance.size() && ordnance[round].id == b.id) {
                do {
                    auto r = ordnance[round++];
                    if (r.kind == 3 || r.kind == 11) {
                        float pitch = r.w;
                        r.x=(double(b.x)+b.toX)/2; r.y=(double(b.y)+b.toY)/2;
                        r.angle=std::atan2(dy,dx)/radians;
                        r.w=std::hypot(dx,dy);
                        r.cycles=r.w/pitch;
                    } else if (r.kind == 4) {
                        r.x=b.toX; r.y=b.toY;
                    } else throw std::runtime_error("Bad SHOT beam");
                    lights.push_back(r);
                } while (round < ordnance.size() && ordnance[round].id == b.id);
                continue;
            }
            if (pilot && hasShots) continue;
            sprite((double(b.x)+b.toX)/2, (double(b.y)+b.toY)/2, std::hypot(dx,dy),
                   flightPixel && b.width>0 ? std::max(b.width*3,6*flightPixel) : b.width,
                   std::atan2(dy,dx), {.68f,.93f,1}, b.brightness, flightPixel ? 10 : 0);
        }
        // A SINGLE falls between two frames when the interpolation count
        // does not divide the gap evenly. Draw it on the first pose that
        // reaches it. The direct endpoints keep exactly their own events.
        auto visible = [time, from = target ? std::exchange(previousPose, time) : time](const Effect& e) {
            return e.visible(time, from);
        };
        auto first = active.begin();
        if (active.size() + incoming.size() > maxEffects) {
            // Either span can contain expired effects. Count only survivors at this pose.
            size_t room=maxEffects, start=incoming.size();
            while (start && room) if (visible(incoming[--start])) --room;
            incoming=incoming.subspan(start);
            first = active.end();
            while (first != active.begin() && room) {
                if (visible(*--first)) --room;
            }
        }
        // BELOW_INDICATORS_LAYER follows debris and beams in the archive client.
        bool sprites = false, singles = false, fakeBeams = false;
        auto drawEffects = [&](std::span<const Effect> events) {
            for (const auto& e : events) {
                if (e.kind == magic) sprites = true;
                else if (e.kind == single) singles = true;
                else if (e.kind == fakeBeam) fakeBeams = true;
                else draw(e, time);
            }
        };
        std::span<const Effect> current(first, active.end());
        drawEffects(current);
        drawEffects(incoming);
        size_t normal = slots();
        if (sprites) for (auto events : {current, incoming}) for (const auto& e : events)
            if (e.kind == magic) drawSprite(std::bit_cast<GrowingSprite>(e.data), time, target);
        if (singles) for (auto events : {current, incoming}) for (const auto& e : events)
            if (e.kind == single && visible(e)) drawSprite(std::bit_cast<SingleSprite>(e.data), time, target);
        if (fakeBeams) for (auto events : {current, incoming}) for (const auto& e : events)
            if (e.kind == fakeBeam) drawBeam(std::bit_cast<FakeBeam>(e.data), time - e.time);
        for (const auto& r : lights) {
            if (slots() == capacity) { clipped = true; break; }
            render(r);
        }
        if (pilot) for (; round < ordnance.size(); ++round) {
            const auto& r = ordnance[round];
            if (r.kind == 8 || r.kind == 9) break;
            if (r.kind != 5 && r.kind != 10) throw std::runtime_error("Unmatched or unordered SHOT sprite");
            if (slots() == capacity) clipped = true;
            else render(r);
        }
        // G.Object(float) and the shorter fighter pass G.Ø00000(float), on the client only.
        auto fire = [&](bool below) {
            for (const auto& j : plumes) {
                if (bool(j.flags & 1) != below) continue;
                bool fighter = j.flags & 2, omega = j.flags & 4;
                int n = fighter ? 3 : omega ? 1 : 6;
                if (slots() + (omega || fighter ? 5 : 9) > capacity) { clipped = true; break; }
                auto texture = [&](uint32_t id, float u, float v) {
                    UV uv;
                    if (!(target ? target : this)->region({id,u,v,1-2*u,1-2*v},uv))
                        throw std::runtime_error("Missing JET2 texture");
                    return uv;
                };
                auto color = rgb(j.argb);
                float alpha = (j.argb>>24)/255.f;
                UV strip = j.strip ? texture(j.strip,0,.01f) : UV{};
                // One quad per strip. The original middle vertex has a distinct alpha and U.
                // Store the peak in the high bits, power in [0,1] and both alpha bytes in tint.a.
                float shape = std::round(j.peak/j.length*16384)*2 + j.power;
                int bright = int(alpha*(fighter ? 255 : 100));
                for (int pass=0; j.strip && pass<(omega ? 2 : n); ++pass) {
                    int i = omega ? 0 : pass;
                    float f = float(n-i-1)/n;
                    float fan = fighter ? 0 : (n-i-3.f)/n * (i%2 ? 2 : -2)*j.spread;
                    double a = (j.angle + (omega ? j.bend : f*j.bend) + fan)*radians;
                    float len = j.length*(.5f+.5f*(i+1)/n), mid = .5f*(len+f*j.peak);
                    float u = j.phase+float(i)/n;
                    float gradient = int(i*5*alpha)*256 + bright;
                    sprite(j.x+mid*std::cos(a), j.y+mid*std::sin(a), len, j.width*(1.f-i/float(n)), a,
                           color, gradient, 14+.5f*(u-std::floor(u)),shape,strip);
                }
                double a = (j.angle+(fighter ? 0 : j.sway))*radians;
                if (!fighter && j.flame) {
                    double fireAngle = a + (omega ? j.bend*radians : 0);
                    float len = .9f*j.length;
                    sprite(j.x+.5f*len*std::cos(fireAngle), j.y+.5f*len*std::sin(fireAngle),
                           len,j.width,fireAngle,color,int(50*j.power*alpha)/255.f,5,-1,texture(j.flame,.01f,.01f));
                }
                if (j.light>0 && j.glow) {
                    UV glow = texture(j.glow,0,0);
                    float k = fighter ? 1 : .9f;
                    sprite(j.x,j.y,k*j.halo,j.halo,a,rgb(j.tint),j.light*(j.tint>>24)/255.f,5,-1,glow);
                    sprite(j.x,j.y,k*j.core,j.core,a,{1,1,1},j.light,5,-1,glow);
                }
            }
        };
        fire(false);
        // Fill only unused slots. The renderer submits this suffix below the hulls.
        auto ordinary = slots();
        if (pilot) for (; round < ordnance.size(); ++round) {
            const auto& r = ordnance[round];
            if (r.kind != 8 && r.kind != 9) throw std::runtime_error("Unordered SHOT contrail");
            if (slots() == capacity) clipped = true;
            else render(r);
        }
        // Indexing a burst must not consume delayed heads before a pose is selected.
        auto trails = index && interval && !interval->steps.empty()
            ? nullptr : (target ? *target : *this).trailsAt(time);
        if (trails) trails->draw(time, [&](float x, float y, float tx, float ty, float w, float tw,
                                           float r, float g, float b, float alpha, float blend) {
            if (slots() == capacity) { clipped = true; return; }
            validate({x,y,tx,ty,w,tw});
            if (counted) { ++*counted; return; }
            Instance item{{x,y,tx,ty}, {w,tw,6,blend}, {r,g,b,alpha}};
            if (atlasW) sampled.push_back({item,{}});
            else batch.push_back(item);
        });
        fire(true);
        if (counted) return {};
        auto data = atlasW ? std::as_bytes(std::span(sampled)) : std::as_bytes(std::span(batch));
        return {data, uint32_t(ordinary - normal), uint32_t(slots() - ordinary), pilot && mixed};
    }
};
