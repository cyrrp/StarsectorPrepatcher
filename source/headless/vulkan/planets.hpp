#pragma once
#include "views.hpp"

// PLN1 is a complete pose. Materials are the same immutable texture IDs as for ships.
struct Planets {
    enum : uint32_t { background=1, star=2, additive=4, reverse=8, absolute=16, second=32, overrideColor=64 };
    struct Material { uint32_t id, argb; };
    struct Light {
        float x,y,z;
        uint32_t argb;

        void interpolate(const Light& from,float t) {
            x=std::lerp(from.x,x,t);
            y=std::lerp(from.y,y,t);
            z=std::lerp(from.z,z,t);
            if (argb==from.argb) return;
            uint32_t mixed=0;
            for (int bit=0;bit<32;bit+=8) {
                float a=float((from.argb>>bit)&255), b=float((argb>>bit)&255);
                mixed|=uint32_t(std::round(std::lerp(a,b,t)))<<bit;
            }
            argb=mixed;
        }
    };
    struct Shield { Material image; float thickness; };
    struct Body {
        uint32_t flags,detail;
        float x,y,r,tilt,pitch,angle,cloudAngle;
        Light primary,secondary;
        Material ground,clouds,glow,atmosphere,halo;
        float ring,corona;
        Shield shields[2];

        uint32_t campaignNumber() const { return flags>>8; }
    };
    float mapW{},mapH{},bgW{},bgH{};
    std::vector<Body> current,previous;

    template<class Reader>
    void read(Reader& in,const Views& views,bool retain=true) {
        if (retain) previous.swap(current);
        current.clear();
        if (!in.startsWith("PLN1")) return;
        in.template get<uint32_t>();
        auto size=in.template get<uint32_t>();
        if (size<=16 || (size-16)%140 || size>in.remaining || (size-16)/140>capacity)
            throw std::runtime_error("Invalid PLN1 length");
        mapW=in.number(); mapH=in.number(); bgW=in.number(); bgH=in.number();
        if (mapW<=0 || mapH<=0) throw std::runtime_error("Invalid PLN1 map");
        current.resize((size-16)/140);
        for (auto& p : current) p=body(in,views);
    }

    template<class Reader>
    static Body body(Reader& in,const Views& views) {
        auto light=[&] { return Light{in.number(),in.number(),in.number(),in.template get<uint32_t>()}; };
        auto image=[&] {
            auto id=in.template get<uint32_t>();
            if ((id&mip::flag) || (id && !views.material(id))) throw std::runtime_error("Missing PLN1 texture");
            return Material{id,in.template get<uint32_t>()};
        };
        Body p{in.template get<uint32_t>(),in.template get<uint32_t>(),
           in.number(),in.number(),in.number(),in.number(),in.number(),in.number(),in.number(),
           light(),light(),image(),image(),image(),image(),image(),in.number(),in.number(),
           {{image(),in.number()},{image(),in.number()}}};
        if ((p.flags&128) || !p.ground.id || p.r<=0 || p.detail<3 || p.detail>1024 || p.ring<0 || p.corona<0)
            throw std::runtime_error("Invalid PLN1 body");
        return p;
    }

    template<class Load>
    void materials(Load load) const {
        for (auto& p : current)
            for (auto m : {p.ground,p.clouds,p.glow,p.atmosphere,p.halo,p.shields[0].image,p.shields[1].image})
                if (m.id) load(m.id);
    }

    using Vec=std::array<float,4>;
    struct Push { Vec rect,rotation,region,tint,light,diffuse,secondary,secondColor; };
    static_assert(sizeof(Push)==128);
    struct Pass { Push push; uint32_t vertices; bool add; };
    std::vector<Pass> backdrop,world,above;

    static Vec color(uint32_t argb) {
        return {float(argb>>16&255)/255,float(argb>>8&255)/255,float(argb&255)/255,float(argb>>24)/255};
    }

    // Planet.renderAtmosphere applies the light tint and luminance in two byte-color steps.
    static Vec ringColor(const Body& p, uint32_t argb) {
        auto tint=color(argb);
        if ((p.flags&(star|overrideColor))!=overrideColor) return tint;
        auto light=color(p.primary.argb);
        float mix=.8f*std::min(1.f,(4-light[0]-light[1]-light[2]-light[3])/3);
        if (mix>0) {
            float luma=.299f*light[0]+.587f*light[1]+.114f*light[2];
            for (int i=0;i<3;i++) tint[i]=std::floor(std::floor(255*std::lerp(tint[i],light[i],mix))*luma)/255;
            tint[3]=light[3]>0 ? 1.f : 0.f;
        }
        return tint;
    }

    void prepare(const Views& views,float x,float y,float span,float t,VkExtent2D viewport) {
        auto [width,height]=viewport;
        backdrop.clear();
        world.clear();
        above.clear();
        size_t prior=0;
        for (size_t i=0;i<current.size();++i) {
            auto p=current[i];
            // Campaign frames keep registration order, but culling can skip arbitrary bodies.
            auto number=p.campaignNumber();
            if (number) while (prior<previous.size() && previous[prior].campaignNumber()<number) ++prior;
            auto j=number ? prior : i;
            if (t<1 && (number || previous.size()==current.size()) && j<previous.size()
                    && previous[j].campaignNumber()==number && previous[j].ground.id==p.ground.id) {
                auto& a=previous[j];
                p.x=std::lerp(a.x,p.x,t);
                p.y=std::lerp(a.y,p.y,t);
                p.angle=a.angle+std::remainder(p.angle-a.angle,360.f)*t;
                p.cloudAngle=a.cloudAngle+std::remainder(p.cloudAngle-a.cloudAngle,360.f)*t;
                if (number && !((a.flags^p.flags)&(absolute|overrideColor))) p.primary.interpolate(a.primary,t);
                if (number && (a.flags&p.flags&second)) p.secondary.interpolate(a.secondary,t);
            }
            bool bg=p.flags&background, sun=p.flags&star;
            float scale=bg ? 1 : height/span;
            float cx=bg ? p.x-x/mapW*bgW : (p.x-x)*scale;
            float cy=bg ? p.y-y/mapH*bgH : (p.y-y)*scale;
            float reach=scale*std::max({p.r+.6f*p.ring+.5f,p.corona,
                p.r*(1+p.shields[0].thickness),p.r*(1+p.shields[1].thickness)});
            if (std::abs(cx)>width*.5f+reach || std::abs(cy)>height*.5f+reach) continue;
            auto& layers=bg ? backdrop : world;
            auto rect=[&](float radius) -> Vec {
                return {2*(cx+.01f*scale)/width,-2*(cy+.01f*scale)/height,
                        2*radius*scale/width,-2*radius*scale/height};
            };
            // The default light moves with the sphere. Campaign lights are absolute.
            float ox=bg ? cx : p.x, oy=bg ? cy : p.y;
            auto primary=p.primary;
            if (p.flags&absolute) { primary.x-=ox; primary.y-=oy; }
            else { primary.x*=p.r; primary.y*=p.r; primary.z*=p.r; }
            auto sphere=[&](Material m,float radius,float angle,float z,float alpha,bool add,
                            Light source,bool lit,float ambient=.2f) {
                constexpr float rad=std::numbers::pi_v<float>/180;
                Push v{rect(radius),{p.tilt*rad,p.pitch*rad,angle*rad,float(p.detail)},
                       views.mipRegion(m.id),color(m.argb)};
                v.tint[3]*=alpha;
                if (lit) {
                    v.light={source.x/radius,source.y/radius,(source.z-z)/radius,1};
                    v.diffuse=color(source.argb);
                    v.diffuse[3]=ambient;
                    if (p.flags&second) {
                        auto b=p.secondary;
                        v.secondary={(b.x-ox)/radius,(b.y-oy)/radius,(b.z-z)/radius,1};
                        v.secondColor=color(b.argb);
                    }
                }
                layers.push_back({v,6*p.detail*p.detail,add});
            };
            for (int j=0;j<3;j++)
                sphere(p.ground,p.r+.25f*j,p.angle,0,j ? .37f : 1,p.flags&additive,primary,!sun);
            if (p.glow.id && !sun) {
                if (p.flags&reverse) {
                    auto back=primary;
                    back.x=-primary.x-((p.flags&absolute) ? 0 : 2*ox);
                    back.y=-primary.y-((p.flags&absolute) ? 0 : 2*oy);
                    back.z=-primary.z*((p.flags&absolute) ? .75f : 1.f);
                    for (int j=0;j<2;j++) sphere(p.glow,p.r,p.angle,50,1,true,back,true,0);
                } else sphere(p.glow,p.r,p.angle,50,1,true,primary,false);
            }
            if (p.clouds.id) sphere(p.clouds,p.r,p.cloudAngle,100,1,sun,primary,!sun);
            for (auto& s : p.shields) if (s.image.id)
                sphere(s.image,p.r*(1+s.thickness),p.angle,100,1,true,{0,0,p.r*100,primary.argb},!sun);
            if (p.atmosphere.id) {
                float angle=0, amount=0;
                if ((p.flags&absolute) && !sun) {
                    angle=std::atan2(primary.y,primary.x);
                    float d=std::hypot(primary.x,primary.y);
                    amount=d/std::max(1.f,std::hypot(d,primary.z));
                }
                Push v{rect(p.r),{p.ring/p.r,0,0,0},views.mipRegion(p.atmosphere.id),
                       ringColor(p,p.atmosphere.argb),{angle,amount,1.5f,0}};
                layers.push_back({v,64*6,sun});
                if (p.glow.id) {
                    v.tint=ringColor(p,p.glow.argb);
                    v.tint[3]*=.2f;
                    v.light={angle+std::numbers::pi_v<float>,amount,2,0};
                    layers.push_back({v,64*6,sun});
                }
            }
            if (p.halo.id) {
                Push v{rect(p.corona),{0,0,0,-1},views.mipRegion(p.halo.id),color(p.halo.argb)};
                (bg ? backdrop : above).push_back({v,6,true});
            }
        }
    }
};
