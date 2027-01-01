#pragma once
#include "campaign_band.hpp"
#include <variant>

// DEC1 preserves the world order, including the final pass above planetary halos.
struct CampaignDetails {
    struct Brackets { float x,y,size; uint32_t color,glow; };
    struct Ring { float x,y; CampaignBand band; };
    struct PlanetLayer {};
    struct IndicatorLayer {};
    struct Stroke {
        struct Segment { float x1,y1,x2,y2; uint32_t argb,endArgb; };
        float width;
        bool additive;
        std::vector<Segment> lines;

        void draw(auto append) const {
            for (auto& s:lines) {
                auto tint=Planets::color(s.argb);
                append(Views::Textured{{{s.x1,s.y1,s.x2,s.y2},{0,0,28,width},
                    {tint[0],tint[1],tint[2],tint[3]}},Planets::color(s.endArgb)});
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
    struct Mesh {
        struct Vertex { float x,y,u,v; uint32_t argb; };
        enum Blend: uint32_t { normal,additive,clear,copy,multiply,dest,replace };
        enum Topology: uint32_t { quads,strip,triangles };
        uint32_t id;
        Blend blend;
        Topology topology;
        std::vector<Vertex> vertices;

        void draw(const Views& views,auto append) const {
            auto region=id ? views.mipRegion(id) : Views::UV{};
            // A mip strip already includes the padded level zero. For a
            // single level keep the GL extent separate from the atlas rect.
            float w=0,h=0;
            if (id && region[2]>0) {
                auto r=views.material(id);
                if (r->storageW!=r->w || r->storageH!=r->h) {
                    w=float(r->storageW);
                    h=float(r->storageH);
                }
            }
            for (auto& p:vertices) {
                auto c=Planets::color(p.argb);
                append(Views::Textured{{{p.x,p.y,p.u,p.v},{w,h,topology==strip?29.f:topology==quads?30.f:31.f,float(id!=0)},
                    {c[0],c[1],c[2],c[3]}},region});
            }
        }
        uint32_t indexCount() const {
            auto n=uint32_t(vertices.size());
            return topology==triangles ? n : (topology==strip ? n/2-1 : n/4)*6;
        }
    };
    struct Item {
        uint32_t after;
        std::variant<Views::OverlaySprite,Brackets,Ring,PlanetLayer,Strip,Mesh,Stroke,IndicatorLayer> draw;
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
            auto after=word(), type=word();
            if (after<prior || after>count) throw std::runtime_error("Invalid DEC1 order");
            auto& d=items.emplace_back();
            prior=d.after=after;
            if (type==8 && after==count) {
                d.draw.emplace<IndicatorLayer>();
            } else if (type==6) {
                auto& stroke=d.draw.emplace<Stroke>();
                stroke.width=in.number();
                auto blend=word(), n=word();
                if (stroke.width<=0 || blend>1 || !n || n>in.remaining/24 || n>capacity-slots)
                    throw std::runtime_error("Invalid DEC1 stroke");
                stroke.additive=blend;
                slots+=n;
                stroke.lines.resize(n);
                for (auto& line:stroke.lines) {
                    line={in.number(),in.number(),in.number(),in.number(),word(),word()};
                    if (line.x1==line.x2 && line.y1==line.y2)
                        throw std::runtime_error("Invalid DEC1 segment");
                }
            } else if (type==1 && d.after) {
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
            } else if (type==7) {
                auto& mesh=d.draw.emplace<Mesh>();
                mesh.id=word();
                auto blend=word(), sequence=word(), n=word();
                bool valid=sequence==Mesh::triangles ? n>=3 && n%3==0 :
                           sequence==Mesh::quads ? n>=4 && n%4==0 : sequence==Mesh::strip && n>=4 && n%2==0;
                if (blend>Mesh::replace || !valid || n>in.remaining/20 ||
                    n>capacity-slots || (mesh.id&mip::flag) || (mesh.id && !views.material(mesh.id)))
                    throw std::runtime_error("Invalid DEC1 mesh");
                slots+=n;
                mesh.blend=Mesh::Blend(blend);
                mesh.topology=Mesh::Topology(sequence);
                mesh.vertices.resize(n);
                for (auto& p:mesh.vertices) p={in.number(),in.number(),in.number(),in.number(),word()};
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
            if (auto* mesh=std::get_if<Mesh>(&item.draw);mesh && mesh->id) load(mesh->id);
        }
    }
};
