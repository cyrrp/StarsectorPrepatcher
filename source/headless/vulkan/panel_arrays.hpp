#pragma once
#include "panel_geometry.hpp"

namespace ui {
// PanelArrays packs each pointer tightly, including the optional element array.
// Decode components with memcpy because a command need not start on an aligned byte.
struct Array {
    int type,components{},bytes{};
    Bytes data;
    static int size(int type) {
        switch(type) {
        case 0x1400: case 0x1401: return 1;
        case 0x1402: case 0x1403: return 2;
        case 0x1404: case 0x1405: case 0x1406: return 4;
        case 0x140a: return 8;
        default: throw std::runtime_error("Invalid panel component");
        }
    }
    explicit Array(Reader& in):type(in.get<int32_t>()) {
        if (!type) return;
        bytes=size(type);
        components=in.get<int32_t>();
        data=in.buffer();
        if (components<1 || components>4 || data.size()%(bytes*components))
            throw std::runtime_error("Invalid panel array");
    }
    static double read(Reader& r,int type) {
        switch (type) {
        case 0x1400: return r.get<int8_t>();
        case 0x1401: return r.get<uint8_t>();
        case 0x1402: return r.get<int16_t>();
        case 0x1403: return r.get<uint16_t>();
        case 0x1404: return r.get<int32_t>();
        case 0x1405: return r.get<uint32_t>();
        case 0x1406: return r.get<float>();
        case 0x140a: return r.get<double>();
        default: throw std::runtime_error("Invalid panel value");
        }
    }
    static double normalize(double v,int type,int bytes) {
        if (type>=0x1406) return v;
        double max=double((uint64_t(1)<<(bytes*8))-1);
        return (type&1) ? v/max : (2*v+1)/max;
    }
    Vec get(uint32_t index,bool normalized=false) const {
        auto stride=size_t(bytes*components);
        if (!type || index>=data.size()/stride) throw std::runtime_error("Bad panel element index");
        Reader r{data.subspan(index*stride,stride)};
        Vec v=black;
        for (int i=0;i<components;++i) {
            double x=read(r,type);
            v[i]=float(normalized ? normalize(x,type,bytes) : x);
        }
        return v;
    }
};

inline void arrays(Reader& in, Geometry& geometry) {
    auto mode=in.get<int32_t>(),count=in.get<int32_t>();
    auto first=geometry.program?in.get<uint32_t>():0;
    Array vertices(in),colors(in),tex(in),normals(in),edges(in),indices(in);
    if (!vertices.type || count<0 || (indices.type &&
        (indices.components!=1 || indices.type<0x1401 || indices.type>0x1405 || !(indices.type&1))))
        throw std::runtime_error("Invalid panel draw arrays");
    Reader index{indices.data};
    geometry.begin(mode);
    auto& current=geometry.a.current;
    for (int i=0;i<count;i++) {
        auto j=indices.type ? uint32_t(Array::read(index,indices.type)) : uint32_t(i);
        if (edges.type) current.edge=edges.get(j).x!=0;
        if (normals.type) {
            auto n=normals.get(j,true);
            geometry.normal(n.x,n.y,n.z);
        }
        if (colors.type) {
            auto c=colors.get(j,true);
            geometry.color(c.x,c.y,c.z,c.w);
        }
        if (tex.type) current.coords[0]=tex.get(j);
        auto p=vertices.get(j);
        geometry.vertex(p.x,p.y,p.z,p.w,first+j);
    }
    geometry.end();
}
} // namespace ui
