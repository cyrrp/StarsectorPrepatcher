#pragma once
#include "panel_program.hpp"

namespace ui {
// OpenGL coordinates have their origin at the lower left. Keep homogeneous
// positions through clipping so perspective-correct UVs survive 3D previews.
struct Geometry {
    Canvas& out;
    ProgramState* program{};
    uint64_t target{};
    Attributes a;
    Matrices matrix;
    std::unordered_map<uint32_t,Binding> names;
    int width{},height{},xShift{},yShift{};
    int primitive=-1;
    uint32_t first{};
    bool eyes{};
    Current savedCurrent;
    Style draw{};
    struct Extra { Vec view,back;bool edge; };
    std::vector<Extra> extra;
    float stipplePhase{};

    explicit Geometry(Canvas& target):out(target) {}
    void pushCurrent() { savedCurrent=a.current; }
    void popCurrent() { a.current=savedCurrent;a.lighting.current(a.current.color); }
    void color(double r,double g,double b,double alpha) {
        a.current.color={float(r),float(g),float(b),float(alpha)};
        a.lighting.current(a.current.color);
    }
    void normal(double x,double y,double z) { a.current.normal={float(x),float(y),float(z)}; }
    void texcoord(int unit,double s,double t,double r,double q) {
        if (unsigned(unit)>=shaderUnits) return;
        auto& dst=unit<units?a.current.coords[unit]:a.current.extraCoords[unit-units];
        dst={float(s),float(t),float(r),float(q)};
    }
    Binding& bound(int i,bool oneD=false) {
        auto id=oneD?a.textures[i].binding1D:a.textures[i].binding;
        auto at=names.find(id);
        if (at==names.end()) throw std::runtime_error("Panel texture not in this frame");
        return at->second;
    }
    int columns() const { return target?out.images.at(target).w:out.width; }
    int rows() const { return target?out.images.at(target).h:out.height; }

    Box scissor() const {
        if (!a.scissor) return {0,0,columns(),rows()};
        auto [x,y,w,h]=a.style.scissor;
        auto edge=[](int64_t n,int limit) {return int(std::clamp<int64_t>(n,0,limit));};
        int l=edge(int64_t(x)+xShift,columns()),b=edge(int64_t(y)+yShift,rows());
        return {l,b,edge(int64_t(x)+xShift+w,columns())-l,edge(int64_t(y)+yShift+h,rows())-b};
    }
    Style style() {
        Style s=a.style;
        s.scissor=scissor();
        auto& p=s.pipeline;
        if (!p.blendOn) p.blend={};
        if (!p.stencilOn) {p.faces={};s.tests={};}
        if (!p.depthOn) {p.writeDepth=false;p.depthFunc=0x201;}
        if (a.culling) p.cull=a.cull;
        if (a.logic) p.logicOp=a.logicMode;
        if (!a.alpha) s.shader.alphaFunc=0;
        if (!a.fog) s.shader.fog.mode=0;
        for (int i=0;i<units;i++) {
            auto& tex=a.textures[i];
            if (!tex.on) continue;
            auto& current=bound(i);
            if (!current.image || current.image==target || !out.images.at(current.image).complete(current)) continue;
            s.textures[i]=current;
            s.shader.env[i]=tex.env;
            s.shader.constant[i]=tex.envColor;
        }
        return s;
    }

    // Retain clip coordinates for polygons. Native clipping must run before
    // both the user viewport and the depth range map onto the framebuffer.
    static Vec project(Vec p) {
        p.z=(p.z+p.w)*.5f;
        return p;
    }
    Vec window(Vec p) const {
        auto [x,y,w,h]=a.viewport;
        return {(p.x/p.w+1)*(.5f*w)+float(x)+xShift,(p.y/p.w+1)*(.5f*h)+float(y)+yShift,
                a.nearValue+(p.z/p.w)*(a.farValue-a.nearValue),1};
    }
    Vec clip(Vec p) const { return {2*p.x/columns()-1,2*p.y/rows()-1,p.z,1}; }

    uint32_t vertexCount() const { return uint32_t(program?out.shaderVertices.size():out.vertices.size()); }
    void begin(int mode) {
        if (primitive>=0) throw std::runtime_error("Nested panel primitive");
        primitive=mode;
        first=vertexCount();
        extra.clear();
        eyes=a.lighting.on || a.clipMask || a.fog || a.textures[0].gen.enabled || a.textures[1].gen.enabled;
        matrix.update(eyes || program);
        draw=style();
        if (mode>=4 || program) {
            draw.viewport=a.viewport;
            draw.viewport[0]+=xShift;
            draw.viewport[1]+=yShift;
            draw.nearValue=a.nearValue;
            draw.farValue=a.farValue;
            if (!draw.viewport[2] || !draw.viewport[3]) draw.scissor={};
        }
        if (program) {
            draw.pipeline.vertices=mode==0?1u:mode<4?2u:3u;
            if (!program->block.empty()) program->prepare(*this,draw);
        } else if (mode>=4 && a.polygonStipple && a.stipple) {
            draw.stipple=a.stipple;
            draw.shader.effect=8;
            draw.shader.height=rows();
        }
        stipplePhase=0;
    }
    void vertex(float x,float y,float z=0,float w=1,uint32_t id=UINT32_MAX) {
        if (primitive<0) return;
        Vec point{x,y,z,w};
        if (program) {
            if (!program->block.empty())
                out.shaderVertices.push_back({{point,a.current.color.saturated(),a.current.coords,a.current.normal},
                    a.current.extraCoords,id==UINT32_MAX?vertexCount()-first:id});
            return;
        }
        auto& v=out.vertices.emplace_back();
        v.position=project(matrix.combined*point);
        v.color=a.current.color.saturated();
        Vec view{},n{},back{};
        if (eyes) {
            view=matrix.model*point;
            n=matrix.normal*a.current.normal;
            if (a.normalize) n=n.unit();
            else if (a.rescale) n=n*matrix.normalScale;
            if (a.lighting.on) {
                v.color=a.lighting.shade(a.lighting.front,view,n);
                if (a.lighting.twoSided) back=a.lighting.shade(a.lighting.back,view,n*(-1));
            }
            if (a.fog) v.other.w=std::abs(view.z);
        }
        if (a.clipMask || (a.lighting.on && a.lighting.twoSided) || a.frontMode!=0x1b02 || a.backMode!=0x1b02)
            extra.push_back({view,back,a.current.edge});
        for (int i=0;i<units;i++) if (draw.shader.env[i]) {
            auto tc=a.current.coords[i];
            const auto& g=a.textures[i].gen;
            if (g.enabled) tc=g.coords(tc,point,view,n);
            v.coords[i]=matrix.texture[i]*tc;
        }
    }

    void clear(int mask) {
        auto s=Style{};
        auto& p=s.pipeline;
        p.blendOn=false;
        p.colorMask=(mask&0x4000) ? a.style.pipeline.colorMask : 0;
        p.depthOn=p.writeDepth=(mask&0x100) && a.style.pipeline.writeDepth;
        p.depthFunc=0x207;
        p.stencilOn=(mask&0x400)!=0;
        if (p.stencilOn) for (int i=0;i<2;++i) {
            p.faces[i].pass=0x1e01;
            s.tests[i].write=a.style.tests[0].write;
            s.tests[i].ref=a.clearStencil;
        }
        s.scissor=scissor();
        s.shader.fog.mode=0;
        out.batch(s);
        auto start=uint32_t(out.vertices.size());
        for (int i:{0,1,3,2})
            out.vertices.push_back({{i&1?1.f:-1.f,i&2?1.f:-1.f,a.clearDepth,1},a.clearColor});
        out.quad(start,start+1,start+2,start+3);
    }

    static Vertex mix(const Vertex& a,const Vertex& b,float t) {
        auto at=[t](Vec x,Vec y){return x+(y-x)*t;};
        Vertex v{at(a.position,b.position),at(a.color,b.color)};
        for(int i=0;i<units;i++) v.coords[i]=at(a.coords[i],b.coords[i]);
        v.other=at(a.other,b.other);
        return v;
    }

    // Expand points and lines into triangles. Width, stipple phase and
    // antialias coverage live in window pixels, independent of world zoom.
    void point(uint32_t index) {
        auto v=out.vertices[index];
        auto p=v.position;
        if (!(p.w>0 && std::abs(p.x)<=p.w && std::abs(p.y)<=p.w && p.z>=0 && p.z<=p.w)) return;
        for(int i=0;i<6;i++) if ((a.clipMask>>i&1) && a.planes[i].dot(extra[index-first].view)<0) return;
        p=window(p);
        Style s=draw;
        s.pipeline.cull=0;
        s.viewport={};
        s.shader.effect=0;s.stipple=0;
        float radius=a.pointSize*.5f;
        if (a.pointSmooth) {
            s.shader.effect=2;s.shader.radius=radius;
            radius+=.5f;
        } else {
            auto size=std::max(1,int(std::round(a.pointSize)));
            radius=.5f*size;
            float offset=(size&1)*.5f;
            p.x=std::floor(p.x+.5f-offset)+offset;
            p.y=std::floor(p.y+.5f-offset)+offset;
        }
        out.batch(s);
        auto start=uint32_t(out.vertices.size());
        for (int i:{0,1,3,2}) {
            float x=i&1?radius:-radius,y=i&2?radius:-radius;
            v.position=clip({p.x+x,p.y+y,p.z});
            v.other.x=x;v.other.y=y;
            out.vertices.push_back(v);
        }
        out.quad(start,start+1,start+2,start+3);
    }

    void line(uint32_t i,uint32_t j) {
        auto l=out.vertices[i],r=out.vertices[j];
        float from=0,to=1;
        auto trim=[&](float a,float b) {
            if (a<0 && b<0) return false;
            if (a<0) from=std::max(from,a/(a-b));
            if (b<0) to=std::min(to,a/(a-b));
            return to>from;
        };
        auto p=l.position,q=r.position;
        if (!trim(p.z,q.z) || !trim(p.w-p.z,q.w-q.z) ||
            !trim(p.x+p.w,q.x+q.w) || !trim(p.w-p.x,q.w-q.x) ||
            !trim(p.y+p.w,q.y+q.w) || !trim(p.w-p.y,q.w-q.y)) return;
        for (int k=0;k<6;k++) if ((a.clipMask>>k&1) &&
            !trim(a.planes[k].dot(extra[i-first].view),a.planes[k].dot(extra[j-first].view))) return;
        if (a.flat) l.color=r.color;
        if (from>0 || to<1) {
            auto head=mix(l,r,from);
            r=mix(l,r,to); l=head;
        }
        if (l.position.w<=0 || r.position.w<=0) return;
        p=window(l.position);q=window(r.position);
        float dx=q.x-p.x,dy=q.y-p.y;
        float length=std::sqrt(dx*dx+dy*dy);
        if (!(length>0)) return;
        float ux=dx/length,uy=dy/length;
        auto s=draw;
        s.pipeline.cull=0;
        s.viewport={};
        s.shader.effect=0;s.stipple=0;
        float pad=a.lineSmooth?.5f:0;
        float radius=.5f*(a.lineSmooth?a.lineWidth:std::max(1.f,std::round(a.lineWidth)));
        if (a.lineSmooth || a.lineStipple) {
            s.shader.effect=a.lineSmooth?1:3;
            s.shader.radius=radius;
            if (a.lineStipple) {
                s.shader.factor=a.factor;
                s.shader.pattern=a.pattern;
                s.shader.phase=stipplePhase;
            }
        }
        out.batch(s);
        auto start=uint32_t(out.vertices.size());
        for (int c:{0,1,3,2}) {
            auto v=c&1?r:l;
            auto origin=c&1?q:p;
            float across=c&2?radius+pad:-(radius+pad);
            float along=c&1?pad:-pad;
            float x=ux*along-uy*across,y=uy*along+ux*across;
            if (!a.lineSmooth) {
                if (std::abs(dx)>=std::abs(dy)) {x=0;y=std::copysign(1.f,dx)*across;}
                else {y=0;x=-std::copysign(1.f,dy)*across;}
            }
            v.position=clip({origin.x+x,origin.y+y,origin.z})*v.position.w;
            v.other={along+(c&1?length:0),across,length,v.other.w};
            out.vertices.push_back(v);
        }
        if (a.lineStipple && primitive!=1) stipplePhase+=length;
        out.quad(start,start+1,start+2,start+3);
    }

    struct Corner {Vertex v; Vec view;};
    std::vector<Corner> poly,scratch;

    // The usual panel is a strip of textured quads. Only take this path
    // for user clip planes, flat shading or two-sided fixed-function state.
    void polygon(std::span<const uint32_t> face,uint32_t provoking) {
        const auto& vertices=out.vertices;
        auto p=window(vertices[face[0]].position);
        bool front=true;
        for (size_t i=2;i<face.size();i++) {
            auto b=window(vertices[face[i-1]].position)-p;
            auto c=window(vertices[face[i]].position)-p;
            auto area=b.x*c.y-b.y*c.x;
            if (area!=0) {front=(area>0)!=draw.pipeline.clockwise;break;}
        }
        auto mode=front?a.frontMode:a.backMode;
        if (mode!=0x1b02) {
            if (a.culling && (a.cull==0x408 || a.cull==(front?0x404:0x405))) return;
            for (size_t i=0;i<face.size();++i) if (extra[face[i]-first].edge) {
                if (mode==0x1b00) point(face[i]); else line(face[i],face[(i+1)%face.size()]);
            }
            return;
        }
        poly.clear();
        bool back=!front && a.lighting.on && a.lighting.twoSided;
        for (auto index:face) {
            auto v=vertices[index];
            auto source=a.flat?provoking:index;
            v.color=back ? extra[source-first].back : vertices[source].color;
            poly.push_back({v,a.clipMask ? extra[index-first].view : Vec{}});
        }
        for (int k=0;k<6;k++) if ((a.clipMask>>k)&1) {
            auto plane=a.planes[k];
            scratch.clear();
            auto prev=poly.back();
            auto d=plane.dot(prev.view);
            for (auto next:poly) {
                auto e=plane.dot(next.view);
                if ((d<0)!=(e<0)) {
                    auto t=d/(d-e);
                    scratch.push_back({mix(prev.v,next.v,t),prev.view+(next.view-prev.view)*t});
                }
                if (e>=0) scratch.push_back(next);
                prev=next; d=e;
            }
            if (scratch.size()<3) return;
            poly.swap(scratch);
        }
        auto start=uint32_t(out.vertices.size());
        for (const auto& c:poly) out.vertices.push_back(c.v);
        out.batch(draw);
        for (uint32_t j=2;j<poly.size();++j) out.tri(start,start+j-1,start+j);
    }

    void end() {
        int mode=primitive;
        primitive=-1;
        const auto limit=vertexCount();
        if (limit==first) return;
        if (program && mode<4) {
            out.batch(draw);
            auto add=[&](uint32_t i) { out.indices.push_back(i); ++out.draws.back().count; };
            if (mode==0) for (uint32_t i=first;i<limit;++i) add(i);
            else {
                for (uint32_t i=first+1;i<limit;i+=mode==1?2:1) { add(i-1);add(i); }
                if (mode==2 && limit>first+1) {add(limit-1);add(first);}
            }
        } else if (mode==0) {
            for (uint32_t i=first;i<limit;++i) point(i);
        } else if (mode==1 || mode==2 || mode==3) {
            for (uint32_t i=first+1;i<limit;i+=mode==1?2:1) line(i-1,i);
            if (mode==2 && limit>first+1) line(limit-1,first);
        } else {
            const bool special=!program && (a.flat || !extra.empty());
            if (!special) out.batch(draw);
            auto tri=[&](uint32_t i,uint32_t j,uint32_t k) {
                if (!special) out.tri(i,j,k);
                else polygon(std::array{i,j,k},k);
            };
            // RC10's immediate quads have four independent corner colors.
            // Match the reference GL split at the clip boundary. The other
            // diagonal changes the opacity of entire gradients (combat HUD).
            auto clipped=[&](uint32_t index) {
                auto p=out.vertices[index].position;
                return std::abs(p.x)>p.w || std::abs(p.y)>p.w || p.z<0 || p.z>p.w;
            };
            auto quad=[&](uint32_t i,uint32_t j,uint32_t k,uint32_t l) {
                if (special) polygon(std::array{i,j,k,l},mode==8?k:l);
                else if (!program && mode==7 && (clipped(i)||clipped(j)||clipped(k)||clipped(l))) out.quad(j,k,l,i);
                else out.quad(i,j,k,l);
            };
            switch (mode) {
            case 4:
                for (uint32_t i=first+2;i<limit;i+=3) tri(i-2,i-1,i);
                break;
            case 5:
                for (uint32_t i=first+2;i<limit;++i) {
                    if ((i-first)&1) tri(i-1,i-2,i); else tri(i-2,i-1,i);
                }
                break;
            case 6: case 9:
                if (mode==9 && special && limit>=first+3) {
                    std::vector<uint32_t> vertices(limit-first);
                    for (auto i=first;i<limit;++i) vertices[i-first]=i;
                    polygon(vertices,first);
                } else for (uint32_t i=first+2;i<limit;++i) tri(first,i-1,i);
                break;
            case 7:
                for (uint32_t i=first+3;i<limit;i+=4) quad(i-3,i-2,i-1,i);
                break;
            case 8:
                for (uint32_t i=first+3;i<limit;i+=2) quad(i-3,i-2,i,i-1);
                break;
            }
        }
    }
};
} // namespace ui
