#pragma once
#include "glsl.hpp"
#include <algorithm>
#include <array>
#include <bit>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <limits>
#include <map>
#include <span>
#include <stdexcept>
#include <string>
#include <unordered_map>
#include <vector>

namespace ui {
using Bytes = std::span<const std::byte>;
struct Reader {
    Bytes data;
    Bytes take(size_t n) {
        if (n>data.size()) throw std::runtime_error("Truncated panel command");
        auto result=data.first(n);
        data=data.subspan(n);
        return result;
    }
    template<typename T> T get() {
        static_assert(std::endian::native==std::endian::little);
        T v;
        std::memcpy(&v,take(sizeof(v)).data(),sizeof(v));
        return v;
    }
    Bytes buffer() {
        auto n=get<int32_t>();
        return n==-1 ? Bytes{} : take(size_t(n));
    }
};
struct Args {
    double v[16];
    Bytes data{};
    double operator[](int i) const { return v[i]; }
};
#include "panel_ops.hpp"

struct Vec {
    float x{},y{},z{},w{};
    bool operator==(const Vec&) const=default;
    Vec operator*(float s) const { return {x*s,y*s,z*s,w*s}; }
    Vec operator*(Vec b) const { return {x*b.x,y*b.y,z*b.z,w*b.w}; }
    Vec operator+(Vec b) const { return {x+b.x,y+b.y,z+b.z,w+b.w}; }
    Vec operator-(Vec b) const { return {x-b.x,y-b.y,z-b.z,w-b.w}; }
    float dot3(Vec b) const { return x*b.x+y*b.y+z*b.z; }
    float dot(Vec b) const { return dot3(b)+w*b.w; }
    Vec cross(Vec b) const { return {y*b.z-z*b.y,z*b.x-x*b.z,x*b.y-y*b.x,0}; }
    Vec unit() const { float d=dot3(*this);return d>0 ? *this*(1/std::sqrt(d)) : Vec{}; }
    Vec saturated() const {
        return {std::clamp(x,0.f,1.f),std::clamp(y,0.f,1.f),std::clamp(z,0.f,1.f),std::clamp(w,0.f,1.f)};
    }
    float& operator[](size_t i) { return i==0?x:i==1?y:i==2?z:w; }
};
constexpr Vec white{1,1,1,1},black{0,0,0,1};

struct Matrix {
    Vec x{1,0,0,0}, y{0,1,0,0}, z{0,0,1,0}, w{0,0,0,1};
    Vec operator*(Vec v) const { return x*v.x+y*v.y+z*v.z+w*v.w; }
    Matrix operator*(const Matrix& b) const { return {*this*b.x,*this*b.y,*this*b.z,*this*b.w}; }
    static Matrix rotation(double angle,Vec axis) {
        auto [a,b,c,q]=axis.unit();
        if (a==0 && b==0 && c==0) return {};
        float radians=float(angle*0.017453292519943295);
        float cs=std::cos(radians), sn=std::sin(radians), d=1-cs;
        return {{cs+a*a*d,b*a*d+c*sn,c*a*d-b*sn,0},
                {a*b*d-c*sn,cs+b*b*d,c*b*d+a*sn,0},
                {a*c*d+b*sn,b*c*d-a*sn,cs+c*c*d,0}};
    }
    static Matrix ortho(double l,double r,double b,double t,double n,double f) {
        return {{float(2/(r-l)),0,0,0},{0,float(2/(t-b)),0,0},{0,0,float(-2/(f-n)),0},
                {float(-(r+l)/(r-l)),float(-(t+b)/(t-b)),float(-(f+n)/(f-n)),1}};
    }
    static Matrix frustum(double l,double r,double b,double t,double n,double f) {
        return {{float(2*n/(r-l)),0,0,0},{0,float(2*n/(t-b)),0,0},
                {float((r+l)/(r-l)),float((t+b)/(t-b)),float(-(f+n)/(f-n)),-1},
                {0,0,float(-2*f*n/(f-n)),0}};
    }
    Matrix normal() const {
        auto a=y.cross(z), b=z.cross(x), c=x.cross(y);
        auto d=x.dot3(a);
        if (!d) return {};
        return {a*(1/d),b*(1/d),c*(1/d)};
    }
    Vec plane(Vec p) const {
        auto n=normal()*Vec{p.x,p.y,p.z};
        n.w=p.w-w.dot3(n);
        return n;
    }
};

// OpenGL parameters are part of the command stream. Keep the CPU decoder
// independent of both native GL headers and the Vulkan pipeline registry.
constexpr int units=2; // Fixed-function texture coordinates.
constexpr int shaderUnits=glsl::textureUnits;
using Box=std::array<int,4>;
struct Sampler {
    int min=0x2702,mag=0x2601,s=0x2901,t=0x2901; // NEAREST_MIPMAP_LINEAR, LINEAR, REPEAT
    int base{}, last=1000;
    float minLod=-1000, maxLod=1000, bias{};
    std::array<int,4> channels{0x1903,0x1904,0x1905,0x1906};
    auto operator<=>(const Sampler&) const=default;
    void parameter(int name,const Args& args,int offset) {
        float value=float(args[offset]);
        if (!std::isfinite(value)) return;
        switch (name) {
        case 0x2801: min=int(value);break;
        case 0x2800: mag=int(value);break;
        case 0x2802: s=int(value);break;
        case 0x2803: t=int(value);break;
        case 0x813c: base=std::max(0,int(value));break;
        case 0x813d: last=std::max(0,int(value));break;
        case 0x813a: minLod=value;break;
        case 0x813b: maxLod=value;break;
        case 0x8501: bias=value;break;
        case 0x8e46: for(int i=0;i<4;i++) channels[i]=int(args[offset+i]);break;
        case 0x8e42: case 0x8e43: case 0x8e44: case 0x8e45: channels[name-0x8e42]=int(value);break;
        }
    }
};
struct Binding {
    uint64_t image{};
    Sampler sampler;
    auto operator<=>(const Binding&) const=default;
};

struct Test {
    int function=0x207, fail=0x1e00, depthFail=0x1e00, pass=0x1e00;
    auto operator<=>(const Test&) const=default;
};
struct StencilValue {
    uint32_t mask=~0u, write=~0u, ref{};
    bool operator==(const StencilValue&) const=default;
};
struct Blend {
    int src=0x302,dst=0x303,srcA=0x302,dstA=0x303,eq=0x8006,eqA=0x8006;
    auto operator<=>(const Blend&) const=default;
};
struct Pipeline {
    unsigned program{},vertices=3;
    bool target{};
    Blend blend;
    std::array<Test,2> faces{};
    int colorMask=15,depthFunc=0x201,cull{},logicOp{};
    bool blendOn=true,depthOn{},writeDepth{},stencilOn{},clockwise{},offset{};
    auto operator<=>(const Pipeline&) const=default;
};
struct Fog {
    Vec color{};
    int mode=0x800;
    float density=1,start=0,end=1;
    bool operator==(const Fog&) const=default;
};
struct Shader {
    std::array<Vec,units> constant{};
    std::array<int,units> env{};
    int alphaFunc{};
    float alphaRef{};
    Fog fog;
    int effect{};
    float radius{},phase{};
    int factor=1,pattern=65535,height{};
    bool operator==(const Shader&) const=default;
};
struct Style {
    Pipeline pipeline;
    unsigned parameters{};
    Box scissor{},viewport{};
    float nearValue{},farValue=1;
    std::array<StencilValue,2> tests{};
    std::array<Binding,units> textures{};
    uint64_t stipple{};
    Vec blendColor{};
    float depthSlope{},depthBias{};
    Shader shader;
    bool operator==(const Style&) const=default;
};

struct Vertex {
    Vec position, color;
    std::array<Vec,units> coords;
    Vec other; // line distance along/across, length, fog distance
};
// Keep the fixed-function HUD stride independent of optional GLSL inputs.
using ExtraCoordinates=std::array<Vec,shaderUnits-units>;
struct ShaderVertex {
    Vertex base;
    ExtraCoordinates extra;
    uint32_t id;
};
struct Draw {
    Style style;
    uint32_t start{},count{},command{};
};

inline size_t imageBytes(uint32_t w,uint32_t h) {
    if (!w || !h || uint64_t(w)*h>SIZE_MAX/4) throw std::runtime_error("Invalid panel image dimensions");
    return size_t(w)*h*4;
}
struct Image {
    int w{},h{};
    Sampler sampler;
    std::vector<std::byte> rgba;
    bool update{};
    unsigned floatChannels{}; // single-row light tables, stored without normalization
    unsigned levels(uint64_t image) const {
        return !(image>>32) && sampler.min>=0x2700 ? std::bit_width(unsigned(std::max(w,h))) : 1u;
    }
    // A missing base level, or a mip filter with an incomplete chain,
    // disables that fixed-function unit. Changing MAX_LOD cannot complete it.
    bool complete(const Binding& b) const {
        auto& s=b.sampler;
        if (s.base==0 && s.min<0x2700) return true;
        int n=int(levels(b.image));
        return s.base<n && (s.min<0x2700 || (s.base<=s.last && (n>1 || s.last==0 || (w==1 && h==1))));
    }
};

// Render pass changes and copies are ordered with respect to the triangles.
struct Surface {
    uint64_t source{},destination{}; // destination zero selects a target, source zero is the world.
    int x{},y{},w{},h{},dx{},dy{};
};
struct Parameters {
    std::vector<std::byte> block;
    std::array<Binding,shaderUnits> images{};
};
struct Canvas {
    std::map<std::pair<std::string,std::string>,unsigned> linked;
    std::vector<glsl::Program> programs;
    std::vector<Parameters> parameters;
    std::vector<Surface> surfaces;
    int width{},height{};
    std::vector<Vertex> vertices;
    std::vector<ShaderVertex> shaderVertices;
    std::vector<uint32_t> indices;
    std::vector<Draw> draws;
    // Positive 32-bit file ids live until the next owner. The upper half
    // distinguishes command-local images, including changes within one frame.
    std::unordered_map<uint64_t,Image> images;
    std::unordered_map<uint32_t,uint32_t> versions;

    void start(int w,int h) {
        width=w;height=h;
        vertices.clear();shaderVertices.clear();indices.clear();draws.clear();versions.clear();
        parameters.clear();surfaces.clear();
    }
    void discardUnused() {
        std::erase_if(images,[&](auto& pair) {
            uint32_t version=pair.first>>32;
            auto at=versions.find(uint32_t(pair.first));
            return version && (at==versions.end() || version>at->second);
        });
    }
    uint64_t upload(uint32_t id,int w,int h,Bytes data,unsigned floatChannels=0) {
        auto key=(uint64_t(++versions[id])<<32)|id;
        auto& dst=images[key];
        if (w!=dst.w || h!=dst.h || floatChannels!=dst.floatChannels || dst.rgba.size()!=data.size() ||
            (!data.empty() && std::memcmp(data.data(),dst.rgba.data(),data.size())!=0)) {
            dst.w=w;dst.h=h;dst.floatChannels=floatChannels;
            dst.rgba.assign(data.begin(),data.end());
            dst.update=true;
        }
        return key;
    }
    void surface(Surface op) {
        surfaces.push_back(op);
        draws.push_back({{},0,0,uint32_t(surfaces.size())});
    }
    void batch(const Style& style) {
        // Each glCopyPixels reads the results of every preceding copy.
        if (draws.empty() || draws.back().command || draws.back().style!=style || style.shader.effect==5)
            draws.push_back({style,uint32_t(indices.size())});
    }
    void tri(uint32_t a,uint32_t b,uint32_t c) {
        indices.push_back(a);indices.push_back(b);indices.push_back(c);
        draws.back().count+=3;
    }
    void quad(uint32_t a,uint32_t b,uint32_t c,uint32_t d) {
        tri(a,b,c);tri(c,d,a);
    }
};
} // namespace ui
