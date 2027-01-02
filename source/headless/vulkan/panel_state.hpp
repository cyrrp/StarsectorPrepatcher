#pragma once
#include "panel_lighting.hpp"
#include "panel_eval.hpp"

namespace ui {
// Attribute groups mirror GL11. Only enables belong to two groups.
struct Current {
    Vec color=white,normal{0,0,1};
    std::array<Vec,units> coords{{black,black}};
    ExtraCoordinates extraCoords;
    Current() { extraCoords.fill(black); }
    Vec raster=black,rasterColor=white;
    bool valid=true,edge=true;
};
struct Unit {
    TexGen gen;
    uint32_t binding{},binding1D{};
    Vec envColor{};
    int env=0x2100; // MODULATE
    bool on{};
};
struct Attributes {
    Current current;
    Style style;
    Lighting lighting;
    Evaluators evaluators;
    std::array<Unit,shaderUnits> textures;
    Box viewport{};
    int active{},mode=0x1700;
    float nearValue=0,farValue=1;
    bool scissor{},culling{},logic{},alpha{},flat{},fog{},normalize{},rescale{};
    bool lineSmooth{},lineStipple{},pointSmooth{},polygonStipple{};
    float lineWidth=1,pointSize=1;
    int factor=1,pattern=65535,cull=0x405,frontMode=0x1b02,backMode=0x1b02,logicMode=0x1503;
    int clipMask{};
    uint64_t stipple{};
    std::array<Vec,6> planes{};
    Vec clearColor{};
    float clearDepth=1;
    int clearStencil{};
    Attributes() {
        textures[0].on=true;
        style.pipeline.writeDepth=true;
        style.shader.alphaFunc=0x207;
    }
    void enable(int cap,bool on) {
        auto& pipeline=style.pipeline;
        switch(cap) {
        case 0x0be2: pipeline.blendOn=on;break;
        case 0x0b71: pipeline.depthOn=on;break;
        case 0x0b90: pipeline.stencilOn=on;break;
        case 0x0de1: textures[active].on=on;break;
        case 0x0c11: scissor=on;break;
        case 0x0bc0: alpha=on;break;
        case 0x0b44: culling=on;break;
        case 0x0bf2: logic=on;break;
        case 0x0b20: lineSmooth=on;break;
        case 0x0b24: lineStipple=on;break;
        case 0x0b10: pointSmooth=on;break;
        case 0x0b42: polygonStipple=on;break;
        case 0x8037: pipeline.offset=on;break;
        case 0x0b50: lighting.on=on;break;
        case 0x0b57: lighting.track=on;lighting.current(current.color);break;
        case 0x0ba1: normalize=on;break;
        case 0x803a: rescale=on;break;
        case 0x0b60: fog=on;break;
        default: {
            auto toggle=[&](int& field,int bit){ if (on) field|=1<<bit;else field&=~(1<<bit); };
            if (cap>=0x4000 && cap<0x4008) toggle(lighting.enabled,cap-0x4000);
            else if (cap>=0x3000 && cap<0x3006) toggle(clipMask,cap-0x3000);
            else if (cap>=0xc60 && cap<=0xc63) toggle(textures[active].gen.enabled,cap-0xc60);
            else evaluators.enable(cap,on);
        }}
    }
    void restore(const Attributes& b,int mask) {
        auto& p=style.pipeline;
        const auto& q=b.style.pipeline;
        if (mask&1) current=b.current;
        if (mask&2) {pointSize=b.pointSize;pointSmooth=b.pointSmooth;}
        if (mask&4) {
            lineWidth=b.lineWidth;lineSmooth=b.lineSmooth;lineStipple=b.lineStipple;factor=b.factor;pattern=b.pattern;
        }
        if (mask&8) {
            polygonStipple=b.polygonStipple;
            culling=b.culling;cull=b.cull;frontMode=b.frontMode;backMode=b.backMode;
            p.clockwise=q.clockwise;p.offset=q.offset;
            style.depthSlope=b.style.depthSlope;style.depthBias=b.style.depthBias;
        }
        if (mask&0x10) stipple=b.stipple;
        if (mask&0x40) {lighting=b.lighting;flat=b.flat;}
        if (mask&0x80) {fog=b.fog;style.shader.fog=b.style.shader.fog;}
        if (mask&0x100) {
            p.depthOn=q.depthOn;p.depthFunc=q.depthFunc;p.writeDepth=q.writeDepth;clearDepth=b.clearDepth;
        }
        if (mask&0x400) {
            p.faces=q.faces;p.stencilOn=q.stencilOn;style.tests=b.style.tests;clearStencil=b.clearStencil;
        }
        if (mask&0x800) {viewport=b.viewport;nearValue=b.nearValue;farValue=b.farValue;}
        if (mask&0x1000) {mode=b.mode;normalize=b.normalize;rescale=b.rescale;planes=b.planes;clipMask=b.clipMask;}
        if (mask&0x4000) {
            p.blend=q.blend;p.blendOn=q.blendOn;p.colorMask=q.colorMask;style.blendColor=b.style.blendColor;
            logic=b.logic;logicMode=b.logicMode;alpha=b.alpha;clearColor=b.clearColor;
            style.shader.alphaFunc=b.style.shader.alphaFunc;style.shader.alphaRef=b.style.shader.alphaRef;
        }
        if (mask&0x40000) {active=b.active;textures=b.textures;}
        if (mask&0x80000) {scissor=b.scissor;style.scissor=b.style.scissor;}
        if (mask&0x2000) {
            p.blendOn=q.blendOn;p.depthOn=q.depthOn;p.stencilOn=q.stencilOn;p.offset=q.offset;
            alpha=b.alpha;logic=b.logic;scissor=b.scissor;culling=b.culling;pointSmooth=b.pointSmooth;
            lineSmooth=b.lineSmooth;lineStipple=b.lineStipple;polygonStipple=b.polygonStipple;fog=b.fog;
            normalize=b.normalize;rescale=b.rescale;clipMask=b.clipMask;
            lighting.on=b.lighting.on;lighting.track=b.lighting.track;lighting.enabled=b.lighting.enabled;
            for (int i=0;i<shaderUnits;i++) {
                textures[i].on=b.textures[i].on;textures[i].gen.enabled=b.textures[i].gen.enabled;
            }
        }
        // Current color, tracked material and its enable can be restored independently.
        lighting.current(current.color);
        evaluators.restore(b.evaluators,mask);
    }
};
struct Matrices {
    Matrix model,projection;
    std::array<Matrix,shaderUnits> texture;
    std::array<std::vector<Matrix>,2+shaderUnits> stacks;
    bool dirty=true,normalDirty=true;
    Matrix combined,normal;
    float normalScale=1;
    void update(bool normals) {
        if (dirty) {combined=projection*model;dirty=false;}
        if (normals && normalDirty) {
            normal=model.normal();
            // GL_RESCALE_NORMAL uses the third row of the inverse modelview.
            float length2=normal.z.dot3(normal.z);
            normalScale=length2>0 ? 1/std::sqrt(length2) : 1;
            normalDirty=false;
        }
    }
    void change(Op op,const Args& a,const Attributes& state) {
        int i=state.mode==0x1700 ? 0 : state.mode==0x1701 ? 1 : 2+state.active;
        auto& m=i==0 ? model : i==1 ? projection : texture[state.active];
        if (i<2) dirty=true;
        if (i==0) normalDirty=true;
        switch(op) {
        case Op::glLoadIdentity: m={};break;
        case Op::glPushMatrix: stacks[i].push_back(m);break;
        case Op::glPopMatrix:
            if (!stacks[i].empty()) {m=stacks[i].back();stacks[i].pop_back();}
            break;
        case Op::glLoadMatrixfv: case Op::glLoadMatrixdv:
        case Op::glMultMatrixfv: case Op::glMultMatrixdv: {
            Matrix next{vec(a,0),vec(a,4),vec(a,8),vec(a,12)};
            m=op==Op::glMultMatrixfv || op==Op::glMultMatrixdv ? m*next : next;
            break;
        }
        case Op::glTranslatef: case Op::glTranslated:
            m.w=m*Vec{float(a[0]),float(a[1]),float(a[2]),1};break;
        case Op::glRotatef: case Op::glRotated: m=m*Matrix::rotation(a[0],vec(a,1));break;
        case Op::glScalef: case Op::glScaled:
            m.x=m.x*float(a[0]);m.y=m.y*float(a[1]);m.z=m.z*float(a[2]);break;
        case Op::glOrtho: case Op::glFrustum:
            if (a[0]==a[1] || a[2]==a[3] || a[4]==a[5]) break;
            m=m*(op==Op::glOrtho ? Matrix::ortho(a[0],a[1],a[2],a[3],a[4],a[5])
                                 : Matrix::frustum(a[0],a[1],a[2],a[3],a[4],a[5]));
            break;
        default: throw std::runtime_error("Unexpected panel matrix operation");
        }
    }
};
} // namespace ui
