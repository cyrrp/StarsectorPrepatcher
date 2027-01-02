#pragma once
#include "panel_arrays.hpp"
#include "panel_pixels.hpp"

namespace ui {
// Each panel and each counter fragment is a complete drawing. State below
// never survives its byte stream, even if an earlier frame was dropped.
struct Player: Geometry {
    struct WorldView { float x{},y{},span{}; } world;
    size_t worldDepth{};
    std::array<double,4> ownerBox{};
    Pixels pixels;
    std::unordered_map<uint32_t,ProgramState> programs;
    struct Saved {
        int mask;
        Attributes values;
        std::array<Sampler,shaderUnits> samplers,samplers1D;
        PixelTransfer transfer;
    };
    std::vector<Saved> saved;

    explicit Player(Canvas& canvas):Geometry(canvas) {}

    void push(int mask) {
        auto& copy=saved.emplace_back();
        copy.mask=mask;
        copy.values=a;
        // GL_TEXTURE_BIT saves sampler state only for bindings present at push.
        if (mask&0x40000)
            for (int i=0;i<shaderUnits;i++) {
                copy.samplers[i]=bound(i).sampler;
                if (a.textures[i].binding1D) copy.samplers1D[i]=bound(i,true).sampler;
            }
        if (mask&0x20) copy.transfer=pixels.transfer;
    }
    void pop() {
        if (saved.empty()) return;
        auto& copy=saved.back();
        a.restore(copy.values,copy.mask);
        if (copy.mask&0x20) pixels.transfer=std::move(copy.transfer);
        if (copy.mask&0x40000)
            for (int i=0;i<shaderUnits;i++) {
                bound(i).sampler=copy.samplers[i];
                if (a.textures[i].binding1D) bound(i,true).sampler=copy.samplers1D[i];
            }
        saved.pop_back();
    }
    void upload(Reader& data,uint32_t id,Binding& binding) {
        int w=data.get<int32_t>(),h=data.get<int32_t>();
        if (w==0 && h==0) return;
        if (w==0 || w < -16384 || w>16384 || (h<=0 && h!=-1 && h!=-4) || h>16384)
            throw std::runtime_error("Invalid panel texture dimensions");
        // Negative height counts the float channels of a 1D data texture.
        unsigned channels=h<0?unsigned(-h):0;
        auto dataSize=w<0?0:imageBytes(w,std::abs(h));
        binding.image=out.upload(id,std::abs(w),channels?1:h,data.take(dataSize),channels);
    }
    void table(Reader data) {
        names.emplace(0,Binding{});
        while (!data.data.empty()) {
            auto id=data.get<uint32_t>();
            int n=data.get<int32_t>();
            auto [entry,fresh]=names.try_emplace(id);
            if (!fresh || id>INT32_MAX || (n<0?~n:n)>1)
                throw std::runtime_error("Invalid panel texture table");
            auto& current=entry->second;
            if (n==1 || n==~1) {
                auto source=out.images.find(id);
                if (source==out.images.end()) throw std::runtime_error("Missing panel image "+std::to_string(id));
                current={id,source->second.sampler};
            }
            if (n<0) {
                for (uint32_t count=data.get<uint32_t>();count;--count) {
                    auto op=data.get<Op>();
                    int key=data.get<int32_t>();
                    int size=op==Op::glTexParameteriv || op==Op::glTexParameterfv ? 4 : 1;
                    if (size==1 && op!=Op::glTexParameteri && op!=Op::glTexParameterf)
                        throw std::runtime_error("Invalid panel sampler parameter");
                    Args args{};
                    for (int j=0;j<size;++j)
                        args.v[j]=(op==Op::glTexParameteri || op==Op::glTexParameteriv)
                            ? double(data.get<int32_t>()) : data.get<float>();
                    current.sampler.parameter(key,args,0);
                }
            }
            if (n==0 || n==~0) upload(data,id,current);
        }
    }

    static float byteColor(double v) {
        return float(2*int(int8_t(uint8_t(v)))+1)/255.f;
    }
    static float clamped(double v) {return std::clamp(float(v),0.f,1.f);}
    void stencil(Op op,const Args& args) {
        int j=op>=Op::glStencilFuncSeparate;
        int target=j ? int(args[0]) : 0x408;
        for (int i=0;i<2;++i) {
            if (target!=0x408 && target!=0x404+i) continue;
            auto& face=a.style.pipeline.faces[i];
            auto& test=a.style.tests[i];
            if (op==Op::glStencilFunc || op==Op::glStencilFuncSeparate) {
                face.function=int(args[j]);
                test.ref=std::clamp(int(args[j+1]),0,255);
                test.mask=uint32_t(int(args[j+2]));
            } else if (op==Op::glStencilMask || op==Op::glStencilMaskSeparate) {
                test.write=uint32_t(int(args[j]));
            } else {
                face.fail=int(args[j]);face.depthFail=int(args[j+1]);face.pass=int(args[j+2]);
            }
        }
    }
    uint64_t surface(Reader& in) const {
        auto id=in.get<uint32_t>();
        if (id==0) return 0;
        auto found=names.find(id);
        if (found==names.end() || !(found->second.image>>32) || out.images.at(found->second.image).floatChannels)
            throw std::runtime_error("Invalid panel surface");
        return found->second.image;
    }

    void command(Op op,const Args& arg,Reader& in) {
        auto& p=a.style.pipeline;
        auto& blend=p.blend;
        auto& shader=a.style.shader;
        auto& tex=a.textures[a.active];
        switch (op) {
        case Op::glOrtho:
            // Remember the exact XY bounds of RC10's projection. Effects can restore those
            // inside a private FBO with different depth planes. Leave other projections alone.
            if (!worldDepth && a.mode==0x1701) std::copy_n(arg.v,4,ownerBox.begin());
            if (!worldDepth || a.mode!=0x1701 || !std::equal(ownerBox.begin(),ownerBox.end(),arg.v)) {
                matrix.change(op,arg,a);
                break;
            }
            [[fallthrough]];
        case Op::worldView:
            if (world.span>0) {
                double y=.5*world.span,x=y*width/height;
                if (op==Op::worldView) {
                    worldDepth=matrix.stacks[1].size();
                    auto& m=matrix.projection;
                    m.x.x=float(1/x);m.y.y=float(1/y);
                    m.w.x=float(-world.x/x);m.w.y=float(-world.y/y);
                    matrix.dirty=true;
                } else matrix.change(op,{{world.x-x,world.x+x,world.y-y,world.y+y,arg[4],arg[5]}},a);
            }
            break;
        case Op::glPopMatrix:
            matrix.change(op,arg,a);
            if (matrix.stacks[1].size()<worldDepth) worldDepth=0;
            break;
        case Op::program: {
            auto id=in.get<uint32_t>();
            if (!id) program=nullptr;
            else {
                auto [it,define]=programs.try_emplace(id);
                program=&it->second;
                if (define) program->link(out,in);
            }
            break;
        }
        case Op::uniform:
            if (!program) throw std::runtime_error("Missing panel program");
            program->uniform(out,in);
            break;
        case Op::target:
            target=surface(in);
            out.surface({target});
            break;
        case Op::copyTexture: {
            auto src=surface(in),dst=surface(in);
            auto [x,y,w,h,dx,dy]=in.get<std::array<int,6>>();
            if (!dst || src==dst || w<=0 || h<=0 || dx<0 || dy<0
                || dx>out.images.at(dst).w-w || dy>out.images.at(dst).h-h)
                throw std::runtime_error("Invalid panel texture copy");
            out.surface({src,dst,x,y,w,h,dx,dy});
            break;
        }
        case Op::glBegin: begin(int(arg[0]));break;
        case Op::glEnd: end();break;
        case Op::glVertex2i: case Op::glVertex2d:
            vertex(arg[0],arg[1]);break;
        case Op::glVertex3i: case Op::glVertex3f: case Op::glVertex3d:
            vertex(arg[0],arg[1],arg[2]);break;
        case Op::glVertex4i: case Op::glVertex4f: case Op::glVertex4d:
            vertex(arg[0],arg[1],arg[2],arg[3]);break;
        case Op::glRecti: case Op::glRectf: case Op::glRectd:
            begin(7);
            vertex(arg[0],arg[1]);vertex(arg[2],arg[1]);
            vertex(arg[2],arg[3]);vertex(arg[0],arg[3]);
            end();break;
        case Op::glColor3f: case Op::glColor3d: case Op::glColor4f: case Op::glColor4d:
            color(arg[0],arg[1],arg[2],op==Op::glColor3f || op==Op::glColor3d?1:arg[3]);break;
        case Op::glColor3ub: case Op::glColor4ub:
            color(arg[0]/255.,arg[1]/255.,arg[2]/255.,op==Op::glColor3ub?1:arg[3]/255.);break;
        case Op::glColor3b: case Op::glColor4b:
            color(byteColor(arg[0]),byteColor(arg[1]),byteColor(arg[2]),op==Op::glColor3b?1:byteColor(arg[3]));break;
        case Op::glNormal3b: normal(byteColor(arg[0]),byteColor(arg[1]),byteColor(arg[2]));break;
        case Op::glNormal3i: normal((2*arg[0]+1)/UINT32_MAX,(2*arg[1]+1)/UINT32_MAX,(2*arg[2]+1)/UINT32_MAX);break;
        case Op::glNormal3f: case Op::glNormal3d: normal(arg[0],arg[1],arg[2]);break;
        case Op::glTexCoord1f: case Op::glTexCoord1d: texcoord(0,arg[0],0,0,1);break;
        case Op::glTexCoord2d: texcoord(0,arg[0],arg[1],0,1);break;
        case Op::glTexCoord3f: case Op::glTexCoord3d: texcoord(0,arg[0],arg[1],arg[2],1);break;
        case Op::glTexCoord4f: case Op::glTexCoord4d: texcoord(0,arg[0],arg[1],arg[2],arg[3]);break;
        case Op::glMultiTexCoord1f: case Op::glMultiTexCoord1d:
        case Op::glMultiTexCoord2f: case Op::glMultiTexCoord2d:
        case Op::glMultiTexCoord3f: case Op::glMultiTexCoord3d:
        case Op::glMultiTexCoord4f: case Op::glMultiTexCoord4d:
            texcoord(int(arg[0])-0x84c0,arg[1],arg[2],arg[3],op>=Op::glMultiTexCoord4f?arg[4]:1);break;
        case Op::glActiveTexture:
            if (arg[0]>=0x84c0 && arg[0]<0x84c0+shaderUnits) a.active=int(arg[0])-0x84c0;
            break;
        case Op::glBindTexture:
            if (int(arg[0])==0x0de0 || int(arg[0])==0x0de1) {
                bool oneD=int(arg[0])==0x0de0;
                (oneD?tex.binding1D:tex.binding)=uint32_t(int(arg[1]));
                bound(a.active,oneD);
            }
            break;
        case Op::glTexParameterf: case Op::glTexParameterfv:
        case Op::glTexParameteri: case Op::glTexParameteriv:
            if (int(arg[0])==0x0de0 || int(arg[0])==0x0de1)
                bound(a.active,int(arg[0])==0x0de0).sampler.parameter(int(arg[1]),arg,2);
            break;
        case Op::glTexEnvi: case Op::glTexEnvf: case Op::glTexEnviv: case Op::glTexEnvfv:
            if (int(arg[1])==0x2200) tex.env=int(arg[2]);
            if (int(arg[1])==0x2201) tex.envColor=(vec(arg,2)*(op==Op::glTexEnviv?1.f/INT32_MAX:1.f)).saturated();
            break;
        case Op::glTexGenf: case Op::glTexGeni: case Op::glTexGend:
        case Op::glTexGenfv: case Op::glTexGeniv: case Op::glTexGendv:
            tex.gen.set(int(arg[0]),int(arg[1]),vec(arg,2),matrix.model);
            break;
        case Op::glEnable: case Op::glDisable: a.enable(int(arg[0]),op==Op::glEnable);break;
        case Op::glPushAttrib: push(int(arg[0]));break;
        case Op::glPopAttrib: pop();break;
        case Op::glMatrixMode:
            if (arg[0]>=0x1700 && arg[0]<=0x1702) a.mode=int(arg[0]);
            break;
        case Op::drawArrays: arrays(in,*this);break;
        case Op::upload1D:
            upload(in,tex.binding1D,bound(a.active,true));
            break;
        case Op::upload: {
            auto& current=bound(a.active);
            bool attached=target && current.image==target;
            upload(in,tex.binding,current);
            if (attached) out.surface({target=current.image});
            break;
        }
        case Op::glBlendFunc: case Op::glBlendFuncSeparate:
            blend.src=int(arg[0]);blend.dst=int(arg[1]);
            blend.srcA=op==Op::glBlendFunc?blend.src:int(arg[2]);
            blend.dstA=op==Op::glBlendFunc?blend.dst:int(arg[3]);
            break;
        case Op::glBlendColor: a.style.blendColor=vec(arg,0).saturated();break;
        case Op::glBlendEquation: case Op::glBlendEquationSeparate:
            blend.eq=int(arg[0]);blend.eqA=op==Op::glBlendEquation?blend.eq:int(arg[1]);break;
        case Op::glColorMask:
            p.colorMask=int(arg[0])|(int(arg[1])<<1)|(int(arg[2])<<2)|(int(arg[3])<<3);break;
        case Op::glAlphaFunc: shader.alphaFunc=int(arg[0]);shader.alphaRef=clamped(arg[1]);break;
        case Op::glLogicOp: a.logicMode=int(arg[0]);break;
        case Op::glShadeModel: a.flat=int(arg[0])==0x1d00;break;
        case Op::glDepthMask: p.writeDepth=arg[0]!=0;break;
        case Op::glDepthFunc: p.depthFunc=int(arg[0]);break;
        case Op::glDepthRange: a.nearValue=clamped(arg[0]);a.farValue=clamped(arg[1]);break;
        case Op::glStencilFunc: case Op::glStencilMask: case Op::glStencilOp:
        case Op::glStencilFuncSeparate: case Op::glStencilMaskSeparate: case Op::glStencilOpSeparate:
            stencil(op,arg);break;
        case Op::glClear: clear(int(arg[0]));break;
        case Op::glClearColor: a.clearColor=vec(arg,0).saturated();break;
        case Op::glClearDepth: a.clearDepth=clamped(arg[0]);break;
        case Op::glClearStencil: a.clearStencil=int(arg[0]);break;
        case Op::glCullFace: a.cull=int(arg[0]);break;
        case Op::glFrontFace: p.clockwise=int(arg[0])==0x900;break;
        case Op::glPolygonMode:
            if (arg[0]!=0x405) a.frontMode=int(arg[1]);
            if (arg[0]!=0x404) a.backMode=int(arg[1]);
            break;
        case Op::glPolygonOffset: a.style.depthSlope=float(arg[0]);a.style.depthBias=float(arg[1]);break;
        case Op::glLineWidth: if (arg[0]>0) a.lineWidth=float(arg[0]);break;
        case Op::glPointSize: if (arg[0]>0) a.pointSize=float(arg[0]);break;
        case Op::glLineStipple: a.factor=std::clamp(int(arg[0]),1,256);a.pattern=int(arg[1])&65535;break;
        case Op::glEdgeFlag: a.current.edge=arg[0]!=0;break;
        case Op::glClipPlanedv:
            if (arg[0]>=0x3000 && arg[0]<0x3006) a.planes[int(arg[0])-0x3000]=matrix.model.plane(vec(arg,1));
            break;
        case Op::glScissor: case Op::glViewport:
            if (arg[2]>=0 && arg[3]>=0)
                (op==Op::glScissor?a.style.scissor:a.viewport)=Box{int(arg[0]),int(arg[1]),int(arg[2]),int(arg[3])};
            break;
        case Op::glFogf: case Op::glFogi: case Op::glFogfv: case Op::glFogiv:
            switch (int(arg[0])) {
            case 0xb62: shader.fog.density=float(arg[1]);break;
            case 0xb63: shader.fog.start=float(arg[1]);break;
            case 0xb64: shader.fog.end=float(arg[1]);break;
            case 0xb65: shader.fog.mode=int(arg[1]);break;
            case 0xb66: shader.fog.color=vec(arg,1)*(op==Op::glFogiv?1.f/INT32_MAX:1.f);break;
            }
            break;
        case Op::glHint: break;
        default:
            if (op>=Op::glLoadIdentity && op<=Op::glFrustum) matrix.change(op,arg,a);
            else if (op>=Op::glPixelStorei && op<=Op::glPixelMapusv) pixels.command(op,arg,*this);
            else if (a.lighting.command(op,arg,matrix.model)) a.lighting.current(a.current.color);
            else if (!a.evaluators.call(op,arg,*this))
                throw std::runtime_error("Unhandled panel operation "+std::to_string(int(op)));
        }
    }

    void record(Bytes stream,int x=0,int y=0) {
        Reader data{stream};
        auto n=data.get<uint32_t>();
        width=data.get<int32_t>();height=data.get<int32_t>();
        if (n<12 || n>stream.size() || width<=0 || height<=0)
            throw std::runtime_error("Invalid panel header");
        xShift=x;yShift=y;
        a.viewport=a.style.scissor={0,0,width,height};
        matrix.projection=Matrix::ortho(0,width,0,height,-4000,4000);
        matrix.model.w={.01f,.01f,0,1};
        Reader body{data.take(n-12)};
        table(data);
        while (!body.data.empty()) {
            auto op=body.get<Op>();
            // Decode the two dominant UI operations directly from their pair of floats.
            if (op==Op::glVertex2f || op==Op::glTexCoord2f) {
                auto [x,y]=body.get<std::array<float,2>>();
                if (op==Op::glVertex2f) vertex(x,y);
                else texcoord(0,x,y,0,1);
            } else command(op,arguments(op,body),body);
        }
        if (primitive>=0) throw std::runtime_error("Unclosed panel primitive");
        if (target) out.surface({});
    }
};
} // namespace ui
