#pragma once
#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <numbers>
#include <span>
#include <stdexcept>

namespace ui {
// A complete RPL1 snapshot. Evaluate only at presentation time, including on paused frames.
struct RippleField {
    static constexpr unsigned frames=60, side=256;
    struct Ring {
        float left,bottom,right,top;
        float start,end,feather,flip;
        float frame,scale,weight,strength;
    };
    static_assert(sizeof(Ring)==48);
    // BattlePackets.Ripples retains up to 40 waves, including the interpolation tail.
    std::array<Ring,40> rings;
    unsigned count{};
    float strength=.01f;

    RippleField(std::span<const std::byte> packet,float elapsed,float cx,float cy,float span,
                uint32_t width,uint32_t height) {
        struct Wave {
            float time,x,y,vx,vy,size,growth,limit,power,slope,frame,rate,start,end,feather;
            uint32_t flip;
        };
        static_assert(sizeof(Wave)==64);
        uint32_t bytes;
        if (packet.size()<8 || std::memcmp(packet.data(),"RPL1",4))
            throw std::runtime_error("Missing RPL1 header");
        std::memcpy(&bytes,packet.data()+4,4);
        packet=packet.subspan(8);
        if (bytes!=packet.size() || bytes%sizeof(Wave) || bytes>rings.size()*sizeof(Wave)
                || !std::isfinite(elapsed) || !std::isfinite(cx) || !std::isfinite(cy)
                || !std::isfinite(span) || span<=0 || !width || !height)
            throw std::runtime_error("Invalid RPL1 snapshot");

        float half=span*.5f*width/height;
        // Match the rounded viewport edges used to set up the original orthographic projection.
        float left=cx-half,right=cx+half,bottom=cy-span*.5f,top=cy+span*.5f;
        float sx=2/(right-left),sy=2/(top-bottom);
        float dx=-(right+left)/(right-left),dy=-(top+bottom)/(top-bottom);
        if (!std::isfinite(sx) || !std::isfinite(sy) || !std::isfinite(dx) || !std::isfinite(dy))
            throw std::runtime_error("Invalid RPL1 camera");
        auto rad=[](float degrees) { return float(degrees*(std::numbers::pi/180.)); };
        while (!packet.empty()) {
            Wave w;
            std::memcpy(&w,packet.data(),sizeof w);
            packet=packet.subspan(sizeof w);
            for (float v : {w.time,w.x,w.y,w.vx,w.vy,w.size,w.growth,w.limit,w.power,w.slope,
                            w.frame,w.rate,w.start,w.end,w.feather})
                if (!std::isfinite(v)) throw std::runtime_error("Nonfinite RPL1 wave");
            if (w.flip>1) throw std::runtime_error("Invalid RPL1 flip");
            float age=elapsed-w.time, frame=w.frame+w.rate*age, power=w.power+w.slope*age;
            float radius=std::min(w.size+w.growth*age,w.limit);
            float x=w.x+w.vx*age, y=w.y+w.vy*age;
            if (age<0 || frame<0 || frame>=frames || power<=0 || radius<=0 ||
                    std::abs(x-cx)>half+radius || std::abs(y-cy)>span*.5f+radius) continue;

            // Draw weakest first. For equal weights the earliest arrival wins.
            float scale=power/span, weight=radius*power;
            if (!std::isfinite(scale) || !std::isfinite(frame) || !std::isfinite(x) || !std::isfinite(y))
                throw std::runtime_error("Invalid RPL1 projection");
            strength=std::max(strength,scale);
            unsigned at=count++;
            while (at && rings[at-1].weight>=weight) {
                rings[at]=rings[at-1];
                --at;
            }
            rings[at]={(x-radius)*sx+dx,(y-radius)*sy+dy,(x+radius)*sx+dx,(y+radius)*sy+dy,
                       rad(w.start),rad(w.end),rad(w.feather),w.flip ? -1.f : 1.f,std::floor(frame),scale,weight,0};
        }
    }
};
}
