#pragma once
#include "planets.hpp"
#include "campaign_band.hpp"

// JMP1 describes the two draw positions within TER1 for each visible jump point.
struct CampaignJumps {
    struct Point {
        uint32_t first,bandsAt;
        float x,y,scale,alpha;
        Views::OverlaySprite mask{},destination{};
        Planets icon;
        std::vector<CampaignBand> bands;
    };
    std::vector<Point> points;
    size_t slots{};

    template<class Reader>
    void read(Reader& frame,const Views& views,size_t count,auto sprite) {
        slots=0;
        points.clear();
        if (!frame.startsWith("JMP1")) return;
        frame.template get<uint32_t>();
        auto size=frame.template get<uint32_t>();
        if (size<32 || size>frame.remaining) throw std::runtime_error("Invalid JMP1 size");
        Reader in{frame.data,size};
        frame.data+=size; frame.remaining-=size;
        auto word=[&] { return in.template get<uint32_t>(); };
        uint32_t prior=0;
        while (in.remaining) {
            auto& p=points.emplace_back();
            p.first=word(); p.bandsAt=word();
            auto flags=word();
            p.x=in.number(); p.y=in.number(); p.scale=in.number(); p.alpha=in.number();
            auto n=word();
            if (p.first<prior || p.bandsAt<p.first || p.bandsAt>count || flags>3 || p.scale<=0 ||
                p.alpha<0 || p.alpha>1 || n>in.remaining/40 || points.size()>capacity)
                throw std::runtime_error("Invalid JMP1 point");
            prior=p.bandsAt;
            if (flags&1) {
                p.mask=sprite(in);
                p.destination=sprite(in);
                slots+=3;
            }
            if (flags&2) {
                auto body=Planets::body(in,views);
                if (body.x!=0 || body.y!=0 || (body.flags&Planets::background))
                    throw std::runtime_error("Invalid JMP1 icon");
                p.icon.current.push_back(body);
            }
            for (uint32_t i=0;i<n;++i) {
                auto& b=p.bands.emplace_back();
                b.read(in,views);
                if (b.count>in.remaining/4 || slots+b.count+1>capacity) throw std::runtime_error("Invalid JMP1 strip");
                slots+=b.count+1;
                b.offsets.resize(b.count);
                for (auto& f:b.offsets) f=in.number();
            }
        }
    }

    void materials(auto load) const {
        for (auto& p:points) {
            if (p.mask.id) {
                if (p.mask.full()) load(p.mask.id);
                if (p.destination.full()) load(p.destination.id);
            }
            p.icon.materials(load);
            for (auto& b:p.bands) load(b.id);
        }
    }
};
