#pragma once
#include "panel_player.hpp"

namespace ui {
struct PanelFrames {
    struct Token {
        float advance{};
        std::vector<std::byte> data;
    };
    Canvas canvas;
    std::array<Token,12> rates;

    void image(Bytes packet) {
        Reader in{packet};
        auto id=in.get<uint32_t>();
        int w=in.get<int32_t>(),h=in.get<int32_t>(),pitch=in.get<int32_t>(),rows=in.get<int32_t>();
        if (id==0 || id>INT32_MAX || w<1 || w>pitch || h<1 || h>rows || pitch>16384 || rows>16384)
            throw std::runtime_error("Invalid panel file image");
        auto& dst=canvas.images[id];
        dst.w=pitch;dst.h=rows;
        dst.sampler={in.get<int32_t>(),in.get<int32_t>(),in.get<int32_t>(),in.get<int32_t>()};
        if (imageBytes(pitch,rows)!=in.data.size()) throw std::runtime_error("Invalid panel file pixels");
        dst.rgba.assign(in.data.begin(),in.data.end());
        dst.update=true;
    }

    void counter(Bytes packet) {
        Reader in{packet};
        for (auto& token:rates) {
            token.advance=in.get<float>();
            auto bytes=in.buffer();
            if (!(token.advance>0 && token.advance<256) || bytes.size()<12)
                throw std::runtime_error("Invalid panel counter");
            token.data.assign(bytes.begin(),bytes.end());
        }
        if (!in.data.empty()) throw std::runtime_error("Unexpected panel counter data");
    }

    void labels(uint32_t value,uint32_t flags) {
        if (rates.front().data.empty()) throw std::runtime_error("Panel counter without labels");
        auto steps=std::to_string(value&65535),fps=std::to_string(value>>16);
        float width=rates[0].advance+rates[1].advance;
        for (auto c:steps) width+=rates[2+c-'0'].advance;
        for (auto c:fps) width+=rates[2+c-'0'].advance;
        bool battle=flags&512,sector=flags&256;
        float x=battle?(canvas.width-width)*.5f:sector?canvas.width-width-2:5;
        int y=battle?-12:sector?canvas.height-44:canvas.height-32;
        auto emit=[&](const Token& token) {
            Player(canvas).record(token.data,int(x),y);
            x+=token.advance;
        };
        emit(rates[0]);
        for (auto c:steps) emit(rates[2+c-'0']);
        emit(rates[1]);
        for (auto c:fps) emit(rates[2+c-'0']);
    }

    void frame(Bytes bytes,int w,int h,uint32_t flags=0,uint32_t value=0,Player::WorldView world={}) {
        canvas.start(w,h);
        if (!bytes.empty() || (flags&1024)) {
            // Keep the world's RGB. RC10 uses destination alpha as a private UI mask.
            Geometry mask(canvas);
            mask.a.style.pipeline.colorMask=8;
            mask.clear(0x4000);
        }
        if (!bytes.empty()) {
            Player main(canvas);
            main.world=world;
            main.record(bytes);
            if (main.width!=w || main.height!=h) throw std::runtime_error("Incorrect RC10 panel resolution");
        }
        if (flags&1024) labels(value,flags);
        canvas.discardUnused();
    }
};
} // namespace ui
