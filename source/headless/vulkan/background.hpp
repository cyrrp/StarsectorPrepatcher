#pragma once
#include "views.hpp"

// BKG1 references immutable TEZ1 materials. Resolve their rectangles at presentation
// time because later texture uploads can grow or repack the shared atlas.
struct FlightBackground {
    struct Star {
        uint32_t id, argb;
        float x, y, size, parallax;
    };
    static constexpr uint32_t limit=256, slots=1+4*limit;
    uint32_t id{}, argb{};
    float screenW{}, screenH{}, w{}, h{}, offsetX{}, offsetY{};
    std::vector<Star> stars;
    struct Shift { float x, y; };
    std::vector<Shift> warp;
    bool moving{};

    uint32_t tiles() const { return warp.empty() ? 1 : 15*15; }

    template<class Reader>
    void read(Reader& in, const Views& views) {
        if (id || views.tick()>=0) throw std::runtime_error("Late or duplicate BKG1");
        image(in,views);
    }

    // The campaign replaces the visible field on each recorded camera update.
    template<class Reader>
    void campaign(Reader& in, const Views& views) {
        moving=true;
        image(in,views);
        auto count=in.template get<uint32_t>();
        if (count && count!=14*14) throw std::runtime_error("Invalid campaign background mesh");
        warp.resize(count);
        for (auto& delta:warp) delta={in.number(),in.number()};
    }

    template<class Reader>
    void image(Reader& in, const Views& views) {
        id=in.template get<uint32_t>();
        if (moving && !id) {
            stars.clear();
            return;
        }
        argb=in.template get<uint32_t>();
        screenW=in.number(); screenH=in.number();
        w=in.number(); h=in.number();
        offsetX=in.number(); offsetY=in.number();
        auto count=in.template get<uint32_t>();
        if (!views.material(id) || screenW<width || screenH<height || w<screenW || h<screenH ||
            w>65536 || h>65536 || offsetX<0 || offsetY<0 ||
            offsetX>w-screenW || offsetY>h-screenH || count>limit)
            throw std::runtime_error("Invalid BKG1 projection");
        stars.clear();
        stars.reserve(count);
        for (uint32_t i=0; i<count; ++i) {
            Star s{in.template get<uint32_t>(),in.template get<uint32_t>(),
                   in.number(),in.number(),in.number(),in.number()};
            if (!views.material(s.id) || s.size<=0 || s.size>64 ||
                (!moving && (std::abs(s.x)>screenW || std::abs(s.y)>screenH)) ||
                (s.parallax!=1 && s.parallax!=.5f && s.parallax!=.25f))
                throw std::runtime_error("Invalid BKG1 star");
            stars.push_back(s);
        }
    }

    uint32_t draw(std::byte* dst, const Views& views, float atlasW, float atlasH,
                  float x, float y, float span) const {
        struct Quad { Instance item; float uv[4]; };
        static_assert(sizeof(Quad)==64);
        uint32_t count=0;
        float screen=moving ? std::min(screenH,screenW*height/width) : height;
        float across=screen*width/height;
        float pixel=span/screen;
        auto put=[&](uint32_t color, float cx, float cy, float sx, float sy,
                     float u, float v, float du, float dv, float radius=0) {
            Quad q{{{x+cx*pixel,y+cy*pixel,sx*pixel,sy*pixel},{1,0,8,radius},
                    {((color>>16)&255)/255.f,((color>>8)&255)/255.f,(color&255)/255.f,(color>>24)/255.f}},
                   {u/atlasW,v/atlasH,(u+du)/atlasW,(v+dv)/atlasH}};
            std::memcpy(dst+count*sizeof(q),&q,sizeof(q));
            ++count;
        };
        // renderBG draws at llBG - offset, cancelling the projection's llBG.
        // Match Sprite.renderNoBlendOrRotate's .001 inset and center-crop at 1:1.
        auto& r=*views.material(id);
        float ix=.001f*std::bit_ceil(r.w), iy=.001f*std::bit_ceil(r.h);
        if (warp.empty()) {
            float dx=(r.w-2*ix)/w, dy=(r.h-2*iy)/h;
            float left=offsetX+(screenW-across)*.5f, bottom=offsetY+(screenH-screen)*.5f;
            put(argb,0,0,across,screen,r.x+ix+left*dx,r.y+r.h-iy-(bottom+screen)*dy,across*dx,screen*dy);
        } else {
            // WarpingSpriteRenderer uses fifteen quad strips with a fixed outer edge.
            auto point=[&](uint32_t i,uint32_t j) {
                Shift d=i && i<15 && j && j<15 ? warp[(i-1)*14+j-1] : Shift{};
                return Shift{x+(w/15*i+d.x-offsetX-screenW*.5f)*pixel,
                             y+(h/15*j+d.y-offsetY-screenH*.5f)*pixel};
            };
            for (uint32_t i=0;i<15;i++) for (uint32_t j=0;j<15;j++) {
                auto a=point(i,j), b=point(i+1,j), c=point(i+1,j+1), d=point(i,j+1);
                Quad q{{{a.x,a.y,b.x,b.y},{c.x,c.y,8.5f,0},
                        {d.x,d.y,float(argb & 0xffffff),float(15*i+j)}},
                       {r.x/atlasW,(r.y+iy)/atlasH,(r.x+r.w-ix)/atlasW,(r.y+r.h)/atlasH}};
                std::memcpy(dst+count*sizeof(q),&q,sizeof(q));
                ++count;
            }
        }

        // Only the center moves the star projection. Span changes world units per
        // pixel, never apparent star size. Missions wrap their initial field.
        // The campaign already generated the newly visible strips in RC10.
        for (auto s:stars) {
            if (moving) {
                float cx=s.x-(x-screenW*.5f)*s.parallax-screenW*.5f;
                float cy=s.y-(y-screenH*.5f)*s.parallax-screenH*.5f;
                if (std::abs(cx)*2<across+s.size && std::abs(cy)*2<screen+s.size) {
                    auto star=views.overlay({s.id,s.argb,1,x+cx*pixel,y+cy*pixel,0,s.size*pixel,s.size*pixel,0,0,1,1});
                    std::memcpy(dst+count*sizeof(star),&star,sizeof(star));
                    ++count;
                }
                continue;
            }
            auto& t=*views.material(s.id);
            float sx=s.size*t.w/std::bit_ceil(t.w), sy=s.size*t.h/std::bit_ceil(t.h);
            // SmoothParticle samples the full padded texture from (0,0) at bottom left.
            float cx=std::remainder(s.x-(x-screenW*.5f)*s.parallax-screenW*.5f+(sx-s.size)*.5f,screenW);
            float cy=std::remainder(s.y-(y-screenH*.5f)*s.parallax-screenH*.5f+(sy-s.size)*.5f,screenH);
            // Shrink geometry and UVs together so no linear tap can read an atlas neighbour.
            float radius=.25f*std::bit_ceil(t.w)/s.size;
            float edge=radius+.5f;
            float u=t.w-2*edge, v=t.h-2*edge;
            if (u<=0 || v<=0) continue;
            auto star=[&](float a,float b) {
                if (std::abs(a)*2<across+sx && std::abs(b)*2<screen+sy)
                    put(s.argb,a,b,sx*u/t.w,sy*v/t.h,t.x+edge,t.y+edge,u,v,radius);
            };
            star(cx,cy);
            float wrapX=cx-std::copysign(screenW,cx), wrapY=cy-std::copysign(screenH,cy);
            star(wrapX,cy);
            star(cx,wrapY);
            star(wrapX,wrapY);
        }
        return count;
    }
};
