#pragma once
#include "panel_state.hpp"
#include <charconv>
#include <iostream>

namespace ui {
// A link lives for the owner session. OpenGL handles and uniform state belong
// to one packet, including the first packet after a dropped frame.
struct ProgramState {
    unsigned code{};
    std::vector<std::byte> block;
    std::array<int,shaderUnits> samplers{};

    static std::string text(Reader& in) {
        Bytes src=in.buffer();
        return src.empty()?std::string{}:std::string(reinterpret_cast<const char*>(src.data()),src.size());
    }

    void link(Canvas& out,Reader& in) {
        auto vertex=text(in),fragment=text(in);
        auto [key,fresh]=out.linked.try_emplace(std::make_pair(std::move(vertex),std::move(fragment)),
                                               unsigned(out.programs.size()+1));
        code=key->second;
        if (fresh) {
            auto& shader=out.programs.emplace_back();
            try {
                shader=glsl::compile(key->first.first,key->first.second);
            } catch (const std::runtime_error& error) {
                std::cerr<<"[Vulkan] Skipping GLSL program "<<code<<": "<<error.what()<<"\n";
            }
        }
        block.resize(out.programs.at(code-1).bytes);
    }

    static std::pair<unsigned,unsigned> shape(unsigned type) {
        if (type==0x1404 || type==0x1405 || type==0x1406 || type==0x8b56) return {1,1};
        for (auto v:{0x8b50u,0x8b53u,0x8b57u,0x8dc6u})
            if (type-v<3) return {1,type-v+2};
        if (type-0x8b5a<3) return {type-0x8b5a+2,type-0x8b5a+2};
        if (type-0x8b65<6) {
            unsigned c=(type-0x8b65)/2+2,r=(type-0x8b65)%2+2;
            return {c,r>=c?r+1:r};
        }
        return {};
    }

    void uniform(const Canvas& out,Reader& in) {
        auto name=text(in);
        unsigned type=in.get<uint32_t>();
        auto bytes=in.buffer();
        if (block.empty()) return;
        auto& shader=out.programs.at(code-1);
        for (auto& s:shader.samplers) if (s.name==name) {
            if (type==0x1404 && bytes.size()==4)
                samplers.at(s.binding-1)=Reader{bytes}.get<int32_t>();
            return;
        }
        unsigned index=0;
        if (auto pos=name.rfind('[');pos!=std::string::npos && name.back()==']') {
            auto end=name.data()+name.size()-1;
            auto [p,err]=std::from_chars(name.data()+pos+1,end,index);
            if (err!=std::errc{} || p!=end) return;
            name.resize(pos);
        }
        for (auto& u:shader.uniforms) if (name==u.name) {
            // std140 arrays have a reflected stride. Matrix columns occupy
            // whole vec4 slots, even for mat2, mat3 and rectangular matrices.
            auto [cols,rows]=shape(type);
            bool boolean=u.type>=0x8b56 && u.type<=0x8b59;
            if ((!boolean && u.type!=type) || !cols || shape(u.type)!=shape(type)) return;
            size_t column=rows*4,packed=column*cols;
            if (bytes.size()%packed) return;
            for (size_t j=0;j<bytes.size()/packed && index+j<u.count;++j) {
                size_t base=u.offset+(index+j)*u.stride;
                for (unsigned c=0;c<cols;++c) {
                    if (base+16*c+column>block.size()) throw std::runtime_error("Invalid GLSL uniform offset");
                    auto* dest=block.data()+base+16*c;
                    auto src=bytes.subspan(packed*j+column*c,column);
                    if (boolean && (type==0x1406 || type-0x8b50<3)) {
                        // GL treats both floating-point zeros as false.
                        Reader values{src};
                        for (unsigned r=0;r<rows;++r) {
                            uint32_t value=values.get<float>()!=0.f;
                            std::memcpy(dest+4*r,&value,4);
                        }
                    } else std::memcpy(dest,src.data(),column);
                }
            }
            return;
        }
    }

    template<class Geometry>
    void prepare(Geometry& g,Style& style) const {
        auto& out=g.out;
        auto& shader=out.programs.at(code-1);
        auto& p=out.parameters.emplace_back();
        style.pipeline.program=code;
        style.parameters=uint32_t(out.parameters.size()-1);
        p.block=block;
        auto& m=g.matrix;
        struct Builtins { Matrix model,projection;std::array<Matrix,shaderUnits> texture;Matrix normal;Vec window; };
        static_assert(sizeof(Builtins)==glsl::builtinBytes);
        Builtins b{m.model,m.projection,m.texture,m.normal,
            {float(g.target?-g.rows():g.rows()),float(style.shader.alphaFunc),style.shader.alphaRef,float(g.columns())}};
        std::memcpy(p.block.data(),&b,sizeof b);
        for (auto& s:shader.samplers) {
            int unit=samplers.at(s.binding-1);
            if (unsigned(unit)>=shaderUnits) continue;
            auto& image=g.bound(unit,s.oneD);
            if (image.image && image.image!=g.target && out.images.at(image.image).complete(image))
                p.images.at(s.binding-1)=image;
        }
    }
};
} // namespace ui
