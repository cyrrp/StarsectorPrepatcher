#pragma once
#include "panel_data.hpp"
#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <memory>
#include <utility>
#include <vector>

namespace ui {

// GL evaluators emit the same current attributes and primitives as immediate-mode calls.
class Evaluators {
    using Point=std::array<double,4>;
    static constexpr int color=0, index=1, normal=2, tex1=3, tex4=6, vertex3=7, vertex4=8;
    static constexpr int components[]={4,1,3,1,2,3,4,3,4};
    static constexpr int targets=9;
    static int slot(int cap) {
        if (cap>=0xd90 && cap<=0xd98) return cap-0xd90; // GL_MAP1_*
        if (cap>=0xdb0 && cap<=0xdb8) return targets+cap-0xdb0; // GL_MAP2_*
        return -1;
    }

    struct Grid {
        double steps=1, first=0, last=1;
        double at(double i) const { return std::lerp(first,last,i/steps); }
    };
    Grid curve, uGrid, vGrid;
    uint32_t enabled{};
    bool autoNormal{};

    // de Casteljau's last edge is a tangent, up to a positive degree factor.
    static Point bezier(Point* p,size_t count,double t,Point* tangent=nullptr) {
        if (tangent) *tangent={};
        for (; count>1; --count) {
            if (tangent && count==2)
                for (int c=0;c<4;c++) (*tangent)[c]=p[1][c]-p[0][c];
            for (size_t i=1;i<count;i++)
                for (int c=0;c<4;c++) p[i-1][c]=(1-t)*p[i-1][c]+t*p[i][c];
        }
        return p[0];
    }

    struct Map {
        size_t nu,nv,su,sv;
        double u0,u1,v0,v1;
        std::vector<double> points;

        Point eval(int dim,double u,double v,std::vector<Point>& work,Point* n) const {
            u=(u-u0)/(u1-u0);
            v=(v-v0)/(v1-v0);
            work.resize(nu+nv+(n?nv:0));
            auto row=work.data(), values=row+nu, du=values+nv;
            for (size_t j=0;j<nv;j++) {
                for (size_t i=0;i<nu;i++) {
                    row[i]={0,0,0,1};
                    std::copy_n(points.data()+i*su+j*sv,dim,row[i].begin());
                }
                values[j]=bezier(row,nu,u,n?du+j:nullptr);
            }
            Point b;
            auto p=bezier(values,nv,v,n?&b:nullptr);
            if (n) {
                auto a=bezier(du,nv,v);
                // Differentiate the projected xyz/w surface for GL_MAP2_VERTEX_4.
                for (int k=0;k<3;k++) {
                    a[k]=a[k]*p[3]-a[3]*p[k];
                    b[k]=b[k]*p[3]-b[3]*p[k];
                }
                double x=a[1]*b[2]-a[2]*b[1], y=a[2]*b[0]-a[0]*b[2], z=a[0]*b[1]-a[1]*b[0];
                double length=std::hypot(x,y,z);
                if (length>0) *n={x/length,y/length,z/length,0};
            }
            return p;
        }
    };
    // Definitions are shared across the attribute stack and survive glPopAttrib.
    std::shared_ptr<std::array<Map,2*targets>> maps;

    template<class T>
    void define(bool surface,const Args& a) {
        int id=slot(int(a[0]));
        if (id<0 || (id>=targets)!=surface || id%targets==index) return; // RGBA target
        int dim=components[id%targets];
        if (a[1]==a[2] || a[3]<dim || a[4]<1) return;
        if (surface && (a[5]==a[6] || a[7]<dim || a[8]<1)) return;
        Map m{size_t(a[4]),surface?size_t(a[8]):1,size_t(a[3]),surface?size_t(a[7]):0,
              a[1],a[2],surface?a[5]:0,surface?a[6]:1,{}};
        // Strides and orders are positive signed 32-bit wire values. Keep overlaps and padding.
        uint64_t count=uint64_t(m.nu-1)*m.su+uint64_t(m.nv-1)*m.sv+dim;
        if (count>a.data.size()/sizeof(T)) return;
        m.points.resize(count);
        for (size_t i=0;i<count;i++) {
            T x;
            std::memcpy(&x,a.data.data()+i*sizeof(T),sizeof(T));
            m.points[i]=x;
        }
        if (!maps) maps=std::make_shared<std::array<Map,2*targets>>();
        (*maps)[id]=std::move(m);
    }

    template<class Sink,class Emit>
    void mesh(bool surface,const Args& a,Sink& out,Emit emit) const {
        constexpr int points=0x1b00, lines=0x1b01, fill=0x1b02;
        int mode=int(a[0]);
        // Inclusive grid indices may end at INT_MAX.
        int64_t i0=int(a[1]),i1=int(a[2]);
        int64_t j0=surface?int(a[3]):0,j1=surface?int(a[4]):0;
        if (i0>i1 || j0>j1) return;
        auto point=[&](double i,double j){emit(uGrid.at(i),vGrid.at(j));};
        if (!surface && (mode==points || mode==lines)) {
            out.begin(mode==points?0:3);
            for (auto i=i0;i<=i1;i++) emit(curve.at(i),0);
            out.end();
        } else if (surface && mode==points) {
            out.begin(0);
            for (auto j=j0;j<=j1;j++) for (auto i=i0;i<=i1;i++) point(i,j);
            out.end();
        } else if (surface && mode==lines) {
            for (auto j=j0;j<=j1;j++) {
                out.begin(3); // GL_LINE_STRIP
                for (auto i=i0;i<=i1;i++) point(i,j);
                out.end();
            }
            for (auto i=i0;i<=i1;i++) {
                out.begin(3);
                for (auto j=j0;j<=j1;j++) point(i,j);
                out.end();
            }
        } else if (surface && mode==fill && i0<i1) {
            for (auto j=j0;j<j1;j++) {
                out.begin(5); // GL_TRIANGLE_STRIP
                for (auto i=i0;i<=i1;i++) {point(i,j); point(i,j+1);}
                out.end();
            }
        }
    }

    template<class Sink>
    void evaluate(bool surface,Op op,const Args& a,Sink& out) const {
        int base=surface?targets:0;
        auto active=[&](int i){return (enabled&(1u<<(base+i)))!=0;};
        int pos=active(vertex4)?vertex4:vertex3;
        if (!active(pos)) return;
        std::vector<Point> work;
        auto emit=[&](double u,double v) {
            auto value=[&](int i,Point* n=nullptr) -> Point {
                if (maps && !(*maps)[base+i].points.empty())
                    return (*maps)[base+i].eval(components[i],u,v,work,n);
                if (i==color) return {1,1,1,1};
                if (i==normal) return {0,0,1,0};
                return {0,0,0,1};
            };
            if (active(color)) {
                auto c=value(color);
                out.color(c[0],c[1],c[2],c[3]);
            }
            for (int t=tex4;t>=tex1;t--) if (active(t)) {
                auto q=value(t);
                out.texcoord(0,q[0],q[1],q[2],q[3]);
                break;
            }
            Point n{};
            bool generated=surface && autoNormal;
            auto p=value(pos,generated?&n:nullptr);
            if (!generated && active(normal)) n=value(normal);
            if (generated || active(normal)) out.normal(n[0],n[1],n[2]);
            out.vertex(p[0],p[1],p[2],p[3]);
        };
        out.pushCurrent();
        if (op==Op::glEvalPoint1) emit(curve.at(a[0]),0);
        else if (op==Op::glEvalPoint2) emit(uGrid.at(a[0]),vGrid.at(a[1]));
        else if (op==Op::glEvalMesh1 || op==Op::glEvalMesh2) mesh(surface,a,out,emit);
        else emit(a[0],surface?a[1]:0);
        out.popCurrent();
    }

public:
    bool enable(int cap,bool on) {
        if (cap==0xd80) {autoNormal=on; return true;}
        int id=slot(cap);
        if (id<0) return false;
        if (on) enabled|=1u<<id; else enabled&=~(1u<<id);
        return true;
    }

    void restore(const Evaluators& old,int mask) {
        constexpr int evalBit=0x10000, enableBit=0x2000;
        if (mask & evalBit) {curve=old.curve; uGrid=old.uGrid; vGrid=old.vGrid;}
        if (mask & (evalBit|enableBit)) {enabled=old.enabled; autoNormal=old.autoNormal;}
    }

    template<class Sink>
    bool call(Op op,const Args& a,Sink& out) {
        switch(op) {
        case Op::glMap1f: case Op::glMap2f: define<float>(op==Op::glMap2f,a); break;
        case Op::glMap1d: case Op::glMap2d: define<double>(op==Op::glMap2d,a); break;
        case Op::glMapGrid1f: case Op::glMapGrid1d:
            if (a[0]>0) curve={a[0],a[1],a[2]};
            break;
        case Op::glMapGrid2f: case Op::glMapGrid2d:
            if (a[0]>0 && a[3]>0) {uGrid={a[0],a[1],a[2]}; vGrid={a[3],a[4],a[5]};}
            break;
        case Op::glEvalCoord1f: case Op::glEvalCoord1d: case Op::glEvalPoint1: case Op::glEvalMesh1:
            evaluate(false,op,a,out); break;
        case Op::glEvalCoord2f: case Op::glEvalCoord2d: case Op::glEvalPoint2: case Op::glEvalMesh2:
            evaluate(true,op,a,out); break;
        default: return false;
        }
        return true;
    }
};

} // namespace ui
