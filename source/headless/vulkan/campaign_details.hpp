#pragma once
#include "campaign_band.hpp"
#include <unordered_map>
#include <variant>

// DEC1 preserves the world order, including the final pass above planetary halos.
struct CampaignDetails {
    struct Ring { float x,y; CampaignBand band; };
    struct PlanetLayer {};
    struct IndicatorLayer {};
    struct Point { float x,y; };
    // Promote an endpoint only once per displayed SEC1, not once per socket
    // packet. Dropped samples and extra draws keep the same reference as the camera.
    std::unordered_map<uint32_t,Point> shown, incoming;
    bool pending{};
    float lag{};

    void present(float t) {
        if (pending) shown.swap(incoming);
        pending=false;
        lag=1-t;
    }

    struct Stroke {
        Point delta{};
        struct Segment { float x1,y1,x2,y2; uint32_t argb,endArgb; };
        float width;
        uint32_t blend;
        std::vector<Segment> lines;

        void draw(auto append,float lag) const {
            float x=delta.x*lag, y=delta.y*lag;
            for (auto& s:lines) {
                auto tint=Planets::color(s.argb);
                append(Views::Textured{{{s.x1+x,s.y1+y,s.x2+x,s.y2+y},{0,0,28,width},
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
        Point delta{};
        struct Vertex { float x,y,u,v; uint32_t argb; };
        enum Topology: uint32_t { quads,strip,triangles };
        uint32_t id,blend;
        Topology topology;
        std::vector<Vertex> vertices;

        void draw(const Views& views,auto append,float lag) const {
            float x=delta.x*lag, y=delta.y*lag;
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
                append(Views::Textured{{{p.x+x,p.y+y,p.u,p.v},{w,h,topology==strip?29.f:topology==quads?30.f:31.f,float(id!=0)},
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
        std::variant<Ring,PlanetLayer,Strip,Mesh,Stroke,IndicatorLayer> draw;
    };
    std::vector<Item> items;
    uint32_t slots{};

    template<class Reader>
    void read(Reader& frame,const Views& views,size_t count,float limit) {
        slots=0;
        items.clear();
        incoming.clear();
        pending=true;
        if (!frame.startsWith("DEC1")) return;
        frame.template get<uint32_t>();
        auto size=frame.template get<uint32_t>();
        if (size<8 || size>frame.remaining) throw std::runtime_error("Invalid DEC1 size");
        Reader in{frame.data,size};
        frame.data+=size; frame.remaining-=size;
        auto word=[&] { return in.template get<uint32_t>(); };
        auto delta=[&]() -> Point {
            auto key=word();
            if (!key) throw std::runtime_error("Missing campaign anchor");
            Point p{in.number(),in.number()};
            incoming.try_emplace(key,p);
            auto it=shown.find(key);
            if (it==shown.end()) return {};
            Point d{it->second.x-p.x,it->second.y-p.y};
            return std::hypot(d.x,d.y)>limit ? Point{} : d;
        };
        uint32_t prior=0;
        while (in.remaining) {
            auto after=word(), type=word();
            if (after<prior || after>count) throw std::runtime_error("Invalid DEC1 order");
            auto& d=items.emplace_back();
            prior=d.after=after;
            if (type==8 && after==count) {
                d.draw.emplace<IndicatorLayer>();
            } else if (type==6 || type==9) {
                auto& stroke=d.draw.emplace<Stroke>();
                if (type==9) stroke.delta=delta();
                stroke.width=in.number();
                stroke.blend=word();
                auto n=word();
                if (stroke.width<=0 || !n || n>in.remaining/24 || n>capacity-slots)
                    throw std::runtime_error("Invalid DEC1 stroke");
                slots+=n;
                stroke.lines.resize(n);
                for (auto& line:stroke.lines) {
                    line={in.number(),in.number(),in.number(),in.number(),word(),word()};
                    if (line.x1==line.x2 && line.y1==line.y2)
                        throw std::runtime_error("Invalid DEC1 segment");
                }
            } else if (type==3) {
                auto& r=d.draw.emplace<Ring>();
                r.x=in.number(); r.y=in.number();
                r.band.read(in,views);
                slots+=r.band.count+1;
            } else if (type==4) {
                d.draw.emplace<PlanetLayer>();
            } else if (type==7 || type==10) {
                auto& mesh=d.draw.emplace<Mesh>();
                if (type==10) mesh.delta=delta();
                mesh.id=word();
                mesh.blend=word();
                auto sequence=word(), n=word();
                bool valid=sequence==Mesh::triangles ? n>=3 && n%3==0 :
                           sequence==Mesh::quads ? n>=4 && n%4==0 : sequence==Mesh::strip && n>=4 && n%2==0;
                if (!valid || n>in.remaining/20 ||
                    n>capacity-slots || (mesh.id&mip::flag) || (mesh.id && !views.material(mesh.id)))
                    throw std::runtime_error("Invalid DEC1 mesh");
                slots+=n;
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
            if (auto* ring=std::get_if<Ring>(&item.draw)) load(ring->band.id);
            if (auto* strip=std::get_if<Strip>(&item.draw)) load(strip->id);
            if (auto* mesh=std::get_if<Mesh>(&item.draw);mesh && mesh->id) load(mesh->id);
        }
    }
};
