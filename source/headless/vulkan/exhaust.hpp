#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <deque>
#include <map>
#include <stdexcept>
#include <utility>
#include <vector>

// Client-only history. One batch contains the last positive head per (emitter, segment).
class Exhaust {
    static constexpr unsigned history = 256, sources = 4096, strips = 16384;
    struct XY {
        double x, y;
        XY mix(XY b, double f) const { return {std::lerp(x,b.x,f), std::lerp(y,b.y,f)}; }
        double dist2(XY b) const { return (x-b.x)*(x-b.x) + (y-b.y)*(y-b.y); }
    };
    struct Head { XY pos; double born; };
    struct Point {
        XY from, to, speed;
        double born;
        float alpha;

        void advance(double start, double end, double ttl) {
            from = to;
            start = std::max(start, born);
            // Recover drag between sparse heads using at most eight nominal combat steps.
            int steps = int(std::clamp((end - start)*60 + .5, 1., 8.));
            double dt = (end - start) / steps;
            for (int i = 1; i <= steps && dt > 0; ++i) {
                double drag = std::max(0., 1 - (start + dt*i - born)/ttl);
                speed.x *= drag;
                speed.y *= drag;
                to.x += speed.x * dt;
                to.y += speed.y * dt;
            }
        }
    };
    struct Style {
        uint32_t segment, argb;
        float width, ttl, minimum, mult;
        int mode, blend;
        bool operator==(const Style&) const = default;
    };
    struct Trail {
        Style style;
        Head last, head;
        bool open;
        std::deque<Point> points;
        unsigned offset = 0;
    };
    std::map<uint32_t, std::vector<Trail>> tails;
    unsigned count = 0;
    double previous = 0, now = 0;

    static double phase(double time, double start, double end) {
        return time >= end ? 1 : time <= start ? 0 : (time - start) / (end - start);
    }
    XY position(const Point& p, double time) const {
        return p.from.mix(p.to, phase(time, std::max(previous,p.born), now));
    }

public:
    void begin(double time, bool gap) {
        if (!std::isfinite(time) || time < now) throw std::runtime_error("Invalid exhaust clock");
        previous = now;
        now = time;
        for (auto& [id, chains] : tails) {
            count -= std::erase_if(chains, [&](Trail& t) {
                if (gap) t.open = false;
                return previous - t.points.back().born >= t.style.ttl ||
                       (!t.open && t.points.size() == 1);
            });
            for (auto& t : chains) {
                auto& q = t.points;
                // Keep one dark predecessor at the earlier pose of this interval.
                while (q.size() > history || (q.size() > 1 && previous - q[1].born >= t.style.ttl)) {
                    q.pop_front();
                    ++t.offset;
                }
                for (auto& p : q) p.advance(previous, now, t.style.ttl);
            }
        }
        std::erase_if(tails, [](auto& entry) { return entry.second.empty(); });
    }

    void point(uint32_t emitter, uint32_t segment, uint32_t argb,
               float width, float ttl, float minimum, float mult, int mode, int blend,
               float x, float y, float vx, float vy, float alpha, double when, bool close) {
        if (!(when >= previous && when <= now)) throw std::runtime_error("Invalid exhaust birth");
        if (width <= 0 || ttl <= 0 || alpha <= 0) return;
        Style style{segment, argb, width, ttl, minimum, mult, mode, blend};
        Head h{{x,y}, when};
        auto it = tails.find(emitter);
        Trail* t = it == tails.end() ? nullptr : &it->second.back();
        if (t && when < t->head.born) throw std::runtime_error("Unordered exhaust heads");
        bool fresh = !t || !t->open;
        if (!fresh) {
            XY tail = position(t->points.back(), when);
            if (t->style != style || when - t->points.back().born >= ttl ||
                t->head.pos.dist2(h.pos) >= 512*512 || tail.dist2(h.pos) >= 512*512) {
                fresh = true;
                t->open = false;
            } else {
                t->last = t->head;
                t->head = h;
                t->open = !close;
                if (minimum > 0 && t->points.size() >= 2 && tail.dist2(h.pos) < double(minimum)*minimum)
                    return;
            }
        }
        if (fresh) {
            if (count == sources) return;
            t = &tails[emitter].emplace_back(Trail{style,h,h,!close,{}});
            ++count;
            alpha = 0;
        }
        if (t->points.size() > history) {
            t->points.pop_front();
            ++t->offset;
        }
        t->points.push_back({h.pos,h.pos,{vx,vy},when,alpha});
        t->points.back().advance(previous, now, ttl);
    }

    template<class Emit> void draw(double time, Emit emit) const {
        // A trailing head and two endpoints fit even when every source is active.
        // Anchor skipped points to the sequence so the pattern survives a rolling history.
        auto visible = [time](const Trail& t) {
            unsigned n = unsigned(t.points.size());
            while (n && t.points[n-1].born > time) --n;
            unsigned first = n > history ? n-history : 0;
            while (first+1 < n && time - t.points[first+1].born >= t.style.ttl) ++first;
            return std::pair{first,n};
        };
        unsigned total = 0, chains = 0;
        for (const auto& group : tails) for (const auto& t : group.second) {
            auto [first,n] = visible(t);
            if (n > first+1) {
                total += n-first;
                ++chains;
            }
        }
        // At most 2 + ceil((n-2)/stride) strips per chain, including the tip.
        unsigned room = strips - 3*chains;
        unsigned stride = total <= strips ? 1 : (total - 2*chains + room - 1) / room;
        for (const auto& group : tails) for (const auto& t : group.second) {
            const auto& s = t.style;
            auto [first,n] = visible(t);
            if (n < first + 2) continue;
            XY a{};
            float w = 0;
            int left = 0;
            auto strip = [&](XY b, float tw, int right) {
                double d = a.dist2(b);
                if ((left || right) && d > 0 && d < 512*512) {
                    emit(float(a.x),float(a.y),float(b.x),float(b.y),w,tw,
                         ((s.argb >> 16)&255)/255.f, ((s.argb >> 8)&255)/255.f, (s.argb&255)/255.f,
                         float(left + 256*right), s.blend ? -1.f : 0.f);
                }
                a = b;
                w = tw;
                left = right;
            };
            double threshold = std::min(.5, .05/s.ttl);
            for (unsigned i = first; i < n; ++i) {
                if (stride > 1 && i != first && i+1 != n && (t.offset+i)%stride) continue;
                auto& p = t.points[i];
                double life = std::clamp((time-p.born)/s.ttl, 0., 1.);
                double width = s.mode == 1 ? 1 + s.mult*life : s.mode == 2 ? 1 - .75*life : 1;
                double opacity = life < threshold ? 10*life : (1-life)/(1-threshold);
                int right = i == first ? 0 : int(std::clamp(double(s.argb >> 24)*p.alpha*opacity, 0., 255.));
                strip(position(p,time), float(std::max(0.,s.width*width)), right);
            }
            // Even a rejected short segment moves the transparent tip.
            double f = phase(time, std::max(previous,t.last.born), t.head.born);
            strip(t.last.pos.mix(t.head.pos,f), w*.5f, 0);
        }
    }
};
