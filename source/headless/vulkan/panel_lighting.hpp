#pragma once
#include "panel_data.hpp"

namespace ui {
inline Vec vec(const Args& a,int i) {
    return {float(a[i]),float(a[i+1]),float(a[i+2]),float(a[i+3])};
}
inline float signedColor(double x,double limit) {
    return std::max(-1.f,float(x/limit));
}

struct Light {
    Vec ambient=black,diffuse=black,specular=black;
    Vec position{0,0,1,0},direction{0,0,-1};
    float constant=1,linear{},quadratic{},exponent{},cutoff=-1;

    void set(int p,Vec v,const Matrix& model) {
        switch (p) {
        case 0x1200: ambient=v;break;
        case 0x1201: diffuse=v;break;
        case 0x1202: specular=v;break;
        case 0x1203: position=model*v;break;
        case 0x1204: direction=(model.normal()*Vec{v.x,v.y,v.z}).unit();break;
        case 0x1205: exponent=v.x;break;
        case 0x1206: cutoff=v.x==180?-1:std::cos(v.x*0.01745329252f);break;
        case 0x1207: constant=v.x;break;
        case 0x1208: linear=v.x;break;
        case 0x1209: quadratic=v.x;break;
        }
    }
};
struct Material {
    Vec ambient{.2f,.2f,.2f,1},diffuse{.8f,.8f,.8f,1},specular=black,emission=black;
    float shine{};
    void set(int param,Vec v) {
        switch (param) {
        case 0x1200: ambient=v;break;
        case 0x1201: diffuse=v;break;
        case 0x1202: specular=v;break;
        case 0x1600: emission=v;break;
        case 0x1601: shine=std::clamp(v.x,0.f,128.f);break;
        case 0x1602: ambient=diffuse=v;break;
        }
    }
};
struct Lighting {
    std::array<Light,8> lights{};
    Vec ambient{.2f,.2f,.2f,1};
    Material front{},back{};
    bool on{},track{},local{},twoSided{};
    int colorFace=0x408,colorProperty=0x1602,enabled{};
    Lighting() { lights[0].diffuse=lights[0].specular=white; }
    void apply(int face,int p,Vec v) {
        if (face!=0x405) front.set(p,v);
        if (face!=0x404) back.set(p,v);
    }
    void current(Vec color) { if (track) apply(colorFace,colorProperty,color); }
    bool command(Op op,const Args& a,const Matrix& model) {
        int p=int(a[1]);
        switch (op) {
        case Op::glColorMaterial: colorFace=int(a[0]);colorProperty=p;break;
        case Op::glLightModelf: case Op::glLightModeli: case Op::glLightModelfv: case Op::glLightModeliv:
            switch (int(a[0])) {
            case 0xb51: local=a[1]!=0;break;
            case 0xb52: twoSided=a[1]!=0;break;
            case 0xb53: ambient=vec(a,1)*(op==Op::glLightModeliv ? 1.f/INT32_MAX : 1.f);break;
            }
            break;
        case Op::glLightf: case Op::glLighti: case Op::glLightfv: case Op::glLightiv:
            if (auto i=uint32_t(a[0])-0x4000;i<lights.size()) {
                auto value=vec(a,2);
                if (op==Op::glLightiv && p<=0x1202) value=value*(1.f/INT32_MAX);
                lights[i].set(p,value,model);
            }
            break;
        case Op::glMateriali: case Op::glMaterialf: case Op::glMaterialiv: case Op::glMaterialfv:
            apply(int(a[0]),p,vec(a,2)*(op==Op::glMaterialiv && p!=0x1601 ? 1.f/INT32_MAX : 1.f));
            break;
        default: return false;
        }
        return true;
    }

    Vec shade(const Material& m,Vec eye,Vec n) const {
        Vec result=m.emission+ambient*m.ambient;
        auto view=local ? (eye*(-1)).unit() : Vec{0,0,1};
        for (auto mask=unsigned(enabled);mask;mask&=mask-1) {
            const auto& l=lights[std::countr_zero(mask)];
            Vec delta=l.position;
            float fade=1;
            if (delta.w!=0) {
                delta=delta*(1/delta.w)-eye;
                float r=std::sqrt(delta.dot3(delta));
                fade=1/(l.constant+r*(l.linear+r*l.quadratic));
            }
            Vec ray=delta.unit();
            if (l.cutoff>-1) {
                float c=-ray.dot3(l.direction);
                if (c<l.cutoff) continue;
                fade*=std::pow(std::max(c,0.f),l.exponent);
            }
            Vec term=l.ambient*m.ambient;
            if (float d=ray.dot3(n);d>0) {
                term=term+l.diffuse*m.diffuse*d;
                float h=std::max(n.dot3((ray+view).unit()),0.f);
                term=term+l.specular*m.specular*std::pow(h,m.shine);
            }
            result=result+term*fade;
        }
        result.w=m.diffuse.w;
        return result.saturated();
    }
};

struct TexGen {
    int enabled{};
    std::array<int,4> mode{0x2400,0x2400,0x2400,0x2400};
    std::array<Vec,4> object{{{1},{0,1}}},eye=object;
    void set(int coord,int param,Vec value,const Matrix& model) {
        unsigned i=unsigned(coord)-0x2000;
        if (i>=4) return;
        if (param==0x2500) mode[i]=int(value.x);
        if (param==0x2501) object[i]=value;
        if (param==0x2502) eye[i]=model.plane(value);
    }
    Vec coords(Vec tc,Vec point,Vec view,Vec normal) const {
        auto ray=view.unit();
        auto r=ray-normal*(2*normal.dot3(ray));
        float k=2*std::sqrt(std::max(0.f,r.dot3(r)+2*r.z+1));
        for (int i=0;i<4;i++) if (enabled&(1<<i)) {
            switch (mode[i]) {
            case 0x2400: tc[i]=view.dot(eye[i]);break;
            case 0x2401: tc[i]=point.dot(object[i]);break;
            case 0x2402: tc[i]=k>0 ? .5f+r[i]/k : .5f;break;
            case 0x8511: tc[i]=normal[i];break;
            case 0x8512: tc[i]=r[i];break;
            }
        }
        return tc;
    }
};
} // namespace ui
