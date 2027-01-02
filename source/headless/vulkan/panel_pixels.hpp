#pragma once
#include "panel_arrays.hpp"

namespace ui {
struct PixelTransfer {
    float xZoom=1,yZoom=1;
    Vec scale=white,bias{};
    bool mapColor{};
    int shift{},offset{};
    std::array<std::vector<float>,10> maps;

    void set(int key,float value) {
        switch (key) {
        case 0xd10: mapColor=value!=0;break;
        case 0xd12: shift=std::clamp(int(value),-31,31);break;
        case 0xd13: offset=int(value);break;
        case 0xd14: case 0xd15: (key==0xd14?scale:bias).x=value;break;
        case 0xd18: case 0xd19: (key==0xd18?scale:bias).y=value;break;
        case 0xd1a: case 0xd1b: (key==0xd1a?scale:bias).z=value;break;
        case 0xd1c: case 0xd1d: (key==0xd1c?scale:bias).w=value;break;
        }
    }
    void map(int key,Bytes bytes,Op op) {
        if (key<0xc70 || key>0xc79) return;
        auto& table=maps[key-0xc70];
        table.clear();
        Reader in{bytes};
        while (!in.data.empty()) {
            double v=op==Op::glPixelMapfv?in.get<float>():
                op==Op::glPixelMapuiv?in.get<uint32_t>()/double(UINT32_MAX):in.get<uint16_t>()/65535.;
            table.push_back(std::clamp(float(v),0.f,1.f));
        }
    }
    Vec indexed(uint32_t value) const {
        auto i=(shift>=0 ? value<<shift : value>>-shift)+uint32_t(offset);
        Vec c;
        for (int j=0;j<4;++j) {
            const auto& m=maps[2+j];
            if (!m.empty()) c[j]=m[i%m.size()];
        }
        return c;
    }
    Vec adjust(Vec v) const {
        v=(v*scale+bias).saturated();
        if (mapColor) for (int j=0;j<4;++j) {
            const auto& m=maps[6+j];
            v[j]=m.empty()?0.f:m[size_t(std::round(v[j]*(m.size()-1)))];
        }
        return v;
    }
};

struct Pixels {
    int align=4,rowLength{},skipRows{},skipPixels{};
    bool lsb{},swap{};
    PixelTransfer transfer;

    void store(int key,int v) {
        switch (key) {
        case 0xcf0: swap=v!=0;break;
        case 0xcf1: lsb=v!=0;break;
        case 0xcf2: if (v>=0) rowLength=v;break;
        case 0xcf3: if (v>=0) skipRows=v;break;
        case 0xcf4: if (v>=0) skipPixels=v;break;
        case 0xcf5: if (v==1 || v==2 || v==4 || v==8) align=v;break;
        }
    }

    static int channels(int format) {
        switch (format) {
        case 0x1908: case 0x80e1: case 0x8000: return 4;
        case 0x1907: case 0x80e0: return 3;
        case 0x190a: case 0x8227: return 2;
        default: return 1;
        }
    }
    struct Layout {
        int bytes{};
        std::array<int,4> bits{};
        bool reverse{};
        static Layout get(int type) {
            switch(type) {
            case 0x8032: case 0x8362: return {1,{3,3,2},type==0x8362};
            case 0x8363: case 0x8364: return {2,{5,6,5},type==0x8364};
            case 0x8033: case 0x8365: return {2,{4,4,4,4},type==0x8365};
            case 0x8034: case 0x8366: return {2,{5,5,5,1},type==0x8366};
            case 0x8035: case 0x8367: return {4,{8,8,8,8},type==0x8367};
            case 0x8036: case 0x8368: return {4,{10,10,10,2},type==0x8368};
            case 0x140b: return {2};
            case 0x1a00: return {};
            default: return {Array::size(type)};
            }
        }
        Vec packed(uint32_t x) const {
            Vec v=black;
            int bit=reverse?0:bytes*8;
            for (int c=0;c<4 && bits[c];c++) {
                if (!reverse) bit-=bits[c];
                unsigned mask=(1u<<bits[c])-1;
                v[c]=float((x>>bit)&mask)/mask;
                if (reverse) bit+=bits[c];
            }
            return v;
        }
    };

    static float half(uint16_t x) {
        int exp=(x>>10)&31, fract=x&1023;
        float value=exp==31 ? (fract?0.f:1.f) : std::ldexp(float(fract+(exp?1024:0)),std::max(1,exp)-25);
        return (x&32768)?-value:value;
    }

    static Vec rgba(int format,Vec v) {
        switch (format) {
        case 0x1904: return {0,v.x,0,1};
        case 0x1905: return {0,0,v.x,1};
        case 0x1906: return {0,0,0,v.x};
        case 0x1909: return {v.x,v.x,v.x,1};
        case 0x190a: return {v.x,v.x,v.x,v.y};
        case 0x80e0: case 0x80e1: return {v.z,v.y,v.x,v.w};
        case 0x8000: return {v.w,v.z,v.y,v.x};
        default: return v;
        }
    }

    uint64_t unpack(Canvas& target,int width,int height,int format,int type,Bytes bytes) const {
        auto layout=Layout::get(type);
        int n=channels(format);
        int bits=type==0x1a00?1:layout.bytes*8*(layout.bits[0]?1:n);
        uint64_t stride=((uint64_t(rowLength?rowLength:width)*bits+7)/8+align-1)&-uint64_t(align);
        uint64_t last=(uint64_t(width)+skipPixels)*bits;
        if ((last+7)/8>bytes.size() || (uint64_t(skipRows)+height-1)>(bytes.size()-(last+7)/8)/stride)
            throw std::runtime_error("Truncated panel pixels");
        std::vector<std::byte> data(imageBytes(width,height));
        auto dest=data.data();
        for (int y=0;y<height;y++) {
            auto line=bytes.subspan((uint64_t(y)+skipRows)*stride);
            for (int x=0;x<width;x++) {
                auto bit=(uint64_t(x)+skipPixels)*bits;
                Vec value=black;
                Reader r{line.subspan(bit/8)};
                if (type==0x1a00) {
                    unsigned b=(r.get<uint8_t>()>>(lsb?bit%8:7-bit%8))&1;
                    value=format==0x1900 ? transfer.indexed(b) : Vec{1,1,1,float(b)};
                } else {
                    auto read=[&](int size,int t) {
                        auto arr=r.take(size);
                        std::array<std::byte,8> temp;
                        if (swap && size>1) {
                            std::reverse_copy(arr.begin(),arr.end(),temp.begin());
                            arr=Bytes(temp.data(),size);
                        }
                        Reader input{arr};
                        return t==0x140b ? double(half(input.get<uint16_t>())) : Array::read(input,t);
                    };
                    if (format==0x1900) value=transfer.indexed(uint32_t(int64_t(read(layout.bytes,type))));
                    else {
                        if (layout.bits[0]) {
                            auto t=layout.bytes==4?0x1405:layout.bytes==2?0x1403:0x1401;
                            value=layout.packed(uint32_t(read(layout.bytes,t)));
                        } else for (int j=0;j<n;j++)
                            value[j]=float(Array::normalize(read(layout.bytes,type),type,layout.bytes));
                        value=transfer.adjust(rgba(format,value));
                    }
                }
                for (int j=0;j<4;j++) *dest++=std::byte(uint8_t(std::round(value[j]*255)));
            }
        }
        return target.upload(0,width,height,data);
    }

    static void raster(Geometry& g,Vec p) {
        auto& current=g.a.current;
        current.valid=false;
        auto eye=g.matrix.model*p;
        for (int i=0;i<6;++i) if ((g.a.clipMask>>i&1) && eye.dot(g.a.planes[i])<0) return;
        auto pos=g.matrix.projection*eye;
        if (!(pos.w>0 && std::abs(pos.x)<=pos.w && std::abs(pos.y)<=pos.w && std::abs(pos.z)<=pos.w)) return;
        current.raster=g.window(g.project(pos));
        current.rasterColor=current.color.saturated();
        current.valid=true;
    }

    static void quad(Geometry& g,Style style,Vec pos,float w,float h,Vec color,Vec uv) {
        style.pipeline.cull=0;
        auto& out=g.out;
        out.batch(style);
        uint32_t first=uint32_t(out.vertices.size());
        for (int i:{0,1,3,2}) {
            Vec p=g.clip({pos.x+(i&1?w:0),pos.y+(i&2?h:0),pos.z});
            Vec tc{i&1?uv.z:uv.x,i&2?uv.w:uv.y,0,1};
            out.vertices.push_back({p,color,{tc,tc}});
        }
        out.quad(first,first+1,first+2,first+3);
    }

    void command(Op op,const Args& arg,Geometry& g) {
        auto& c=g.a.current;
        switch (op) {
        case Op::glRasterPos2i: case Op::glRasterPos2f: case Op::glRasterPos2d:
        case Op::glRasterPos3i: case Op::glRasterPos3f: case Op::glRasterPos3d:
        case Op::glRasterPos4i: case Op::glRasterPos4f: case Op::glRasterPos4d: {
            auto pos=vec(arg,0);
            if (op<Op::glRasterPos4i) pos.w=1;
            raster(g,pos);return;
        }
        case Op::glPixelTransferi: case Op::glPixelTransferf: transfer.set(int(arg[0]),float(arg[1]));return;
        case Op::glPixelMapfv: case Op::glPixelMapuiv: case Op::glPixelMapusv:
            transfer.map(int(arg[0]),arg.data,op);return;
        case Op::glPixelZoom: transfer.xZoom=float(arg[0]);transfer.yZoom=float(arg[1]);return;
        case Op::glPixelStorei: case Op::glPixelStoref: store(int(arg[0]),int(std::round(arg[1])));return;
        case Op::glPolygonStipple:
            g.a.stipple=unpack(g.out,32,32,0x1906,0x1a00,arg.data);return;
        default: break;
        }
        if (!c.valid) return;
        auto s=g.style();
        s.shader.env={};
        s.textures={};
        auto pos=c.raster;
        if (op==Op::glCopyPixels) {
            if (arg[4]!=0x1800 || arg[2]<=0 || arg[3]<=0) return;
            s.shader.effect=5;
            auto& src=s.textures[0];
            src.image=UINT64_MAX;
            src.sampler.min=src.sampler.mag=0x2600;
            src.sampler.s=src.sampler.t=0x812f;
            // Each color channel is an independent eight-bit lookup. Use the
            // same transfer as glDrawPixels without reading the framebuffer back.
            if (transfer.scale!=white || transfer.bias!=Vec{} || transfer.mapColor) {
                std::array<std::byte,256*4> table;
                for (int i=0;i<256;i++) {
                    Vec c=transfer.adjust(white*(i/255.f));
                    for (int j=0;j<4;j++) table[4*i+j]=std::byte(uint8_t(std::round(c[j]*255)));
                }
                s.textures[1]={g.out.upload(0,256,1,table),src.sampler};
                s.shader.env[1]=0x1e01;
            }
            float w=float(g.out.width),h=float(g.out.height);
            quad(g,s,pos,float(arg[2])*transfer.xZoom,float(arg[3])*transfer.yZoom,white,
                 {float(arg[0])/w,1-float(arg[1])/h,float(arg[0]+arg[2])/w,1-float(arg[1]+arg[3])/h});
            return;
        }
        bool mask=op==Op::glBitmap;
        if (mask) {
            c.raster.x+=float(arg[4]);c.raster.y+=float(arg[5]);
            pos.x=std::floor(pos.x-float(arg[2])+.5f);pos.y=std::floor(pos.y-float(arg[3])+.5f);
            s.shader.effect=4;
        }
        int width=int(arg[0]),height=int(arg[1]);
        if (width<1 || height<1 || arg.data.empty()) return;
        auto& tex=s.textures[0];
        tex.image=unpack(g.out,width,height,mask?0x1906:int(arg[2]),mask?0x1a00:int(arg[3]),arg.data);
        tex.sampler.min=tex.sampler.mag=0x2600;
        tex.sampler.s=tex.sampler.t=0x812f;
        s.shader.env[0]=0x2100;
        quad(g,s,pos,width*(mask?1:transfer.xZoom),height*(mask?1:transfer.yZoom),
             mask?c.rasterColor:white,{0,0,1,1});
    }
};
} // namespace ui
