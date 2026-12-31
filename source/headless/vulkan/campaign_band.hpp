#pragma once
#include "planets.hpp"

struct CampaignBand {
    uint32_t id,argb,additive,count;
    float radius,width,angle,u0,u1,dv;
    std::vector<float> offsets;

    template<class Reader>
    void read(Reader& in,const Views& views) {
        auto word=[&] { return in.template get<uint32_t>(); };
        id=word(); argb=word(); additive=word(); count=word();
        radius=in.number(); width=in.number(); angle=in.number();
        u0=in.number(); u1=in.number(); dv=in.number();
        if (!id || (id&mip::flag) || !views.material(id) || additive>1 || radius<=0 ||
            width<=0 || u1<=u0 || dv<=0 || !count || count>=capacity)
            throw std::runtime_error("Invalid campaign band");
    }

    // A vertex pair per angular sample. The final pair closes the strip at the accumulated V.
    void draw(const Views& views,float x,float y,float scale,auto append) const {
        auto tint=Planets::color(argb), region=views.mipRegion(id);
        float step=std::fmod(2*std::numbers::pi_v<float>+360.f,360.f)/count;
        float rotation=angle*(std::numbers::pi_v<float>/180);
        float c=std::cos(rotation)*scale,s=std::sin(rotation)*scale,v=0;
        for (size_t i=0;i<=count;++i) {
            auto k=i==count ? 0 : i;
            float theta=k*step, u=std::cos(theta), w=std::sin(theta);
            float dx=c*u-s*w,dy=s*u+c*w;
            float offset=offsets.empty() ? 0 : offsets[k];
            float inner=radius+offset,outer=radius+width+offset;
            append(Views::Textured{{{x+dx*inner,y+dy*inner,x+dx*outer,y+dy*outer},
                {u0,u1,24,v},{tint[0],tint[1],tint[2],tint[3]}},region});
            v+=dv;
        }
    }
};
