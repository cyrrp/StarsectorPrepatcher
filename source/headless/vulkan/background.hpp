#pragma once
#include "views.hpp"

// BKG1 references immutable TEZ1 materials. Resolve their rectangles at presentation
// time because later texture uploads can grow or repack the shared atlas.
struct FlightBackground {
    struct Star {
        uint32_t id, argb;
        float x, y, size, parallax;
    };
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
        if (!views.material(id) || screenW<=0 || screenH<=0 || w<=0 || h<=0 ||
            w>65536 || h>65536 || offsetX<0 || offsetY<0 ||
            offsetX>w || offsetY>h || count>capacity || count>in.remaining/24)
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

    uint32_t draw(std::byte* dst, uint32_t available, const Views& views, float atlasW, float atlasH,
                  float x, float y, float span, VkExtent2D viewport) const {
        struct Quad { Instance item; float uv[4]; };
        static_assert(sizeof(Quad)==64);
        uint32_t count=0;
        auto [width,height]=viewport;
        float screen=height, across=width;
        float pixel=span/screen;
        auto emit=[&](const auto& item) {
            static_assert(sizeof(item)==sizeof(Quad));
            if (count==available) throw std::runtime_error("Background batch too large");
            std::memcpy(dst+count*sizeof(item),&item,sizeof(item));
            ++count;
        };
        auto put=[&](uint32_t color, float cx, float cy, float sx, float sy,
                     float u, float v, float du, float dv, float radius=0) {
            Quad q{{{x+cx*pixel,y+cy*pixel,sx*pixel,sy*pixel},{1,0,8,radius},
                    {((color>>16)&255)/255.f,((color>>8)&255)/255.f,(color&255)/255.f,(color>>24)/255.f}},
                   {u/atlasW,v/atlasH,(u+du)/atlasW,(v+dv)/atlasH}};
            emit(q);
        };
        // renderBG draws at llBG - offset, cancelling the projection's llBG.
        // RC10 chooses the crop on texture replacement. Keep it through a resize
        // and fit the same image uniformly when the window outgrows the sprite.
        auto& r=*views.material(id);
        float ix=.001f*std::bit_ceil(r.w), iy=.001f*std::bit_ceil(r.h);
        float fit=std::max({1.f,across/w,screen/h});
        float wide=std::max(across,w*fit), high=std::max(screen,h*fit);
        float left=std::clamp(offsetX+(screenW-across)*.5f,0.f,wide-across);
        float bottom=std::clamp(offsetY+(screenH-screen)*.5f,0.f,high-screen);
        if (warp.empty()) {
            float dx=(r.w-2*ix)/wide, dy=(r.h-2*iy)/high;
            put(argb,0,0,across,screen,r.x+ix+left*dx,r.y+r.h-iy-(bottom+screen)*dy,across*dx,screen*dy);
        } else {
            // WarpingSpriteRenderer uses fifteen quad strips with a fixed outer edge.
            auto point=[&](uint32_t i,uint32_t j) {
                Shift d=i && i<15 && j && j<15 ? warp[(i-1)*14+j-1] : Shift{};
                return Shift{x+(wide/15*i+d.x-left-across*.5f)*pixel,
                             y+(high/15*j+d.y-bottom-screen*.5f)*pixel};
            };
            for (uint32_t i=0;i<15;i++) for (uint32_t j=0;j<15;j++) {
                auto a=point(i,j), b=point(i+1,j), c=point(i+1,j+1), d=point(i,j+1);
                Quad q{{{a.x,a.y,b.x,b.y},{c.x,c.y,8.5f,0},
                        {d.x,d.y,float(argb & 0xffffff),float(15*i+j)}},
                       {r.x/atlasW,(r.y+iy)/atlasH,(r.x+r.w-ix)/atlasW,(r.y+r.h)/atlasH}};
                emit(q);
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
                    emit(star);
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
            float xmax=(across+sx)*.5f, ymax=(screen+sy)*.5f;
            float x0=cx-std::floor((cx+xmax)/screenW)*screenW;
            float y0=cy-std::floor((cy+ymax)/screenH)*screenH;
            for (float a=x0;a<xmax;a+=screenW)
                for (float b=y0;b<ymax;b+=screenH)
                    put(s.argb,a,b,sx*u/t.w,sy*v/t.h,t.x+edge,t.y+edge,u,v,radius);
        }
        return count;
    }
};
