#pragma once
#include "campaign_band.hpp"
#include <variant>

// DEC1 interleaves campaign effects with TER1 sprites and strokes with SPR1 markers.
struct CampaignDetails {
    struct Brackets { float x,y,size; uint32_t color,glow; };
    struct Ring { float x,y; CampaignBand band; };
    struct PlanetLayer {};
    struct Stroke {
        struct Segment { float x1,y1,x2,y2; uint32_t argb,endAlpha; };
        uint32_t markers;
        float width;
        bool additive;
        std::vector<Segment> lines;

        void draw(auto append) const {
            for (auto& s:lines) {
                auto tint=Planets::color(s.argb);
                append(Views::Textured{{{s.x1,s.y1,s.x2,s.y2},{s.endAlpha/255.f,0,28,width},
                    {tint[0],tint[1],tint[2],tint[3]}},{}});
            }
        }
    };
    struct Strip {
        struct Section { float x1,y1,x2,y2; uint32_t argb; };
        uint32_t id;
        float u0,u1,v,dv;
        std::vector<Section> sections;

        void draw(const Views& views,auto append) const {
            auto region=views.mipRegion(id);
            float progress=v;
            for (auto& s:sections) {
                auto tint=Planets::color(s.argb);
                append(Views::Textured{{{s.x1,s.y1,s.x2,s.y2},{u0,u1,27,progress},
                    {tint[0],tint[1],tint[2],tint[3]}},region});
                progress+=dv;
            }
        }
    };
    struct Item {
        uint32_t after;
        std::variant<Views::OverlaySprite,Brackets,Ring,PlanetLayer,Strip> draw;
    };
    std::vector<Item> items;
    std::vector<Stroke> strokes;
    uint32_t slots{};

    template<class Reader>
    void read(Reader& frame,const Views& views,size_t count,auto sprite) {
        slots=0;
        items.clear();
        strokes.clear();
        if (!frame.startsWith("DEC1")) return;
        frame.template get<uint32_t>();
        auto size=frame.template get<uint32_t>();
        if (size<8 || size>frame.remaining) throw std::runtime_error("Invalid DEC1 size");
        Reader in{frame.data,size};
        frame.data+=size; frame.remaining-=size;
        auto word=[&] { return in.template get<uint32_t>(); };
        uint32_t prior=0;
        while (in.remaining) {
            auto after=word(), type=word();
            if (type==6) {
                auto markers=word();
                if (after!=count || (!strokes.empty() && markers<strokes.back().markers))
                    throw std::runtime_error("Invalid DEC1 marker order");
                auto& stroke=strokes.emplace_back();
                stroke.markers=markers;
                stroke.width=in.number();
                auto blend=word(), n=word();
                if (stroke.width<=0 || blend>1 || !n || n>in.remaining/24 || n>capacity-slots)
                    throw std::runtime_error("Invalid DEC1 stroke");
                stroke.additive=blend;
                slots+=n;
                stroke.lines.resize(n);
                for (auto& line:stroke.lines) {
                    line={in.number(),in.number(),in.number(),in.number(),word(),word()};
                    if (line.endAlpha>255 || (line.x1==line.x2 && line.y1==line.y2))
                        throw std::runtime_error("Invalid DEC1 segment");
                }
                continue;
            }
            if (!strokes.empty() || after<prior || after>count) throw std::runtime_error("Invalid DEC1 order");
            auto& d=items.emplace_back();
            d.after=after;
            prior=d.after;
            if (type==1 && d.after) {
                d.draw=sprite(in);
                slots+=3;
            } else if (type==2) {
                auto& b=d.draw.emplace<Brackets>();
                b.x=in.number(); b.y=in.number(); b.size=in.number();
                b.color=word(); b.glow=word();
                if (b.size<=0) throw std::runtime_error("Invalid DEC1 brackets");
                slots+=1+bool(b.glow>>24);
            } else if (type==3) {
                auto& r=d.draw.emplace<Ring>();
                r.x=in.number(); r.y=in.number();
                r.band.read(in,views);
                slots+=r.band.count+1;
            } else if (type==4) {
                d.draw.emplace<PlanetLayer>();
            } else if (type==5) {
                auto& s=d.draw.emplace<Strip>();
                s.id=word();
                auto n=word();
                s.u0=in.number(); s.u1=in.number(); s.v=in.number(); s.dv=in.number();
                if (!s.id || (s.id&mip::flag) || !views.material(s.id) || s.u1<=s.u0 || s.dv<=0 ||
                    n<2 || n>in.remaining/20 || n>capacity-slots) throw std::runtime_error("Invalid DEC1 strip");
                slots+=n;
                s.sections.resize(n);
                for (auto& p:s.sections) p={in.number(),in.number(),in.number(),in.number(),word()};
            } else throw std::runtime_error("Invalid DEC1 detail");
            if (slots>capacity) throw std::runtime_error("Too many DEC1 details");
        }
    }

    void materials(auto load) const {
        for (auto& item:items) {
            if (auto* mask=std::get_if<Views::OverlaySprite>(&item.draw);mask && mask->full()) load(mask->id);
            if (auto* ring=std::get_if<Ring>(&item.draw)) load(ring->band.id);
            if (auto* strip=std::get_if<Strip>(&item.draw)) load(strip->id);
        }
    }
};
