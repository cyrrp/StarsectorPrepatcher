#pragma once
#include "campaign_band.hpp"

// DEC1 interleaves rings, shadow masks and debris indicators with the ordinary TER1 sprites.
struct CampaignDetails {
    struct Item {
        uint32_t after;
        bool planets{};
        Views::OverlaySprite mask;
        CampaignBand ring{};
        float x,y,size;
        uint32_t color,glow;
    };
    std::vector<Item> items;
    uint32_t slots{};

    template<class Reader>
    void read(Reader& frame,const Views& views,size_t count,auto sprite) {
        slots=0;
        items.clear();
        if (!frame.startsWith("DEC1")) return;
        frame.template get<uint32_t>();
        auto size=frame.template get<uint32_t>();
        if (size<8 || size>frame.remaining) throw std::runtime_error("Invalid DEC1 size");
        Reader in{frame.data,size};
        frame.data+=size; frame.remaining-=size;
        auto word=[&] { return in.template get<uint32_t>(); };
        uint32_t prior=0;
        while (in.remaining) {
            auto& d=items.emplace_back();
            d.after=word();
            auto type=word();
            if (d.after<prior || d.after>count) throw std::runtime_error("Invalid DEC1 order");
            prior=d.after;
            if (type==1 && d.after) {
                d.mask=sprite(in);
                slots+=3;
            } else if (type==2) {
                d.x=in.number(); d.y=in.number(); d.size=in.number();
                d.color=word(); d.glow=word();
                if (d.size<=0) throw std::runtime_error("Invalid DEC1 brackets");
                slots+=1+bool(d.glow>>24);
            } else if (type==3) {
                d.x=in.number(); d.y=in.number();
                d.ring.read(in,views);
                slots+=d.ring.count+1;
            } else if (type==4) {
                d.planets=true;
            } else throw std::runtime_error("Invalid DEC1 detail");
            if (slots>capacity) throw std::runtime_error("Too many DEC1 details");
        }
    }
};
