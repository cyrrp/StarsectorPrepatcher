#include "glsl.hpp"
#include <glslang/Public/ResourceLimits.h>
#include <glslang/Public/ShaderLang.h>
#include <glslang/SPIRV/GlslangToSpv.h>
#include <algorithm>
#include <charconv>
#include <climits>
#include <stdexcept>

namespace glsl {
namespace {
using std::string;
using std::string_view;
using std::to_string;

struct Compiler {
    Compiler() {
        if (!glslang::InitializeProcess()) throw std::runtime_error("glslang initialization failed");
    }
    ~Compiler() { glslang::FinalizeProcess(); }
};

[[noreturn]] void reject(const string& why) { throw std::runtime_error("GLSL: "+why); }

// glslang expands macros, removes comments and selects branches under the original #version.
string preprocess(EShLanguage type,string_view text) {
    if (text.starts_with("\xef\xbb\xbf")) text.remove_prefix(3);
    if (text.empty() || text.size()>INT_MAX || text.find('\0')!=text.npos) reject("invalid source");
    const char* data=text.data();
    int len=int(text.size());
    glslang::TShader stage(type);
    stage.setStringsWithLengths(&data,&len,1);
    glslang::TShader::ForbidIncluder noFiles;
    string result;
    if (!stage.preprocess(GetDefaultResources(),110,ENoProfile,false,false,EShMsgDefault,&result,noFiles))
        reject(stage.getInfoLog());
    if (result.find("_sv_")!=string::npos) reject("reserved identifier");
    // After evaluating __VERSION__, unversioned shaders may use texture() and
    // implicit int conversions as on NVIDIA compatibility GL. Respect explicit versions.
    data=result.c_str();
    stage.setStrings(&data,1);
    stage.setPreamble("#define active _sv_user_active\n#define cast _sv_user_cast\n");
    bool implicit=result.find("#version")==string::npos;
    if (!stage.parse(GetDefaultResources(),330,ECompatibilityProfile,implicit,false,EShMsgDefault))
        reject(stage.getInfoLog());
    return result;
}

struct Words {
    string_view rest;
    string pop() {
        auto start=rest.find_first_not_of(" \t\r\n");
        if (start==rest.npos) reject("unexpected end");
        rest.remove_prefix(start);
        auto n=rest.find_first_not_of("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz_0123456789");
        if (n==rest.npos) n=rest.size();
        if (!n) n=1;
        string token(rest.substr(0,n));
        rest.remove_prefix(n);
        return token;
    }
    bool take(string_view token) {
        auto next=*this;
        if (next.pop()!=token) return false;
        rest=next.rest;
        return true;
    }
    void expect(string_view token) { if (!take(token)) reject("expected "+string(token)); }
    int number() {
        auto s=pop();
        int n;
        auto end=s.data()+s.size()-(s.back()=='u' || s.back()=='U');
        bool hex=s.starts_with("0x") || s.starts_with("0X");
        auto [p,ec]=std::from_chars(s.data()+(hex?2:0),end,n,hex?16:s.front()=='0'?8:10);
        if (ec!=std::errc{} || p!=end || n<0) reject("expected nonnegative integer");
        return n;
    }
};

string alias(const string& name) {
    if (name=="active" || name=="cast" || name=="texture" || name=="sample" ||
        name=="input" || name=="output" || name=="filter")
        return "_sv_user_"+name;
    return name;
}

struct Field {
    string type,name;
    int count=0,location=-1;
    string interpolation{};
    bool used=false;
    string decl() const {
        return type+" "+alias(name)+(count ? "["+to_string(count)+"]" : "")+";\n";
    }
    string io(string_view qualifier) const {
        return "layout(location="+to_string(location)+") "+interpolation+string(qualifier)+" "+decl();
    }
};
using Fields=std::vector<Field>;
void add(Fields& fields,const Field& v) {
    for (auto& f: fields) if (f.name==v.name) {
        if (f.type!=v.type || f.count!=v.count || f.location!=v.location || f.interpolation!=v.interpolation)
            reject("conflicting declaration of "+f.name);
        return;
    }
    fields.push_back(v);
}

struct Source {
    bool vertex;
    Fields input{},output{},uniform{};
    string body{};

    // Only top-level declarations move. 'in' and 'out' on function parameters stay intact.
    void declaration(Words& words,string token) {
        int location=-1;
        if (token=="layout") {
            words.expect("("); words.expect("location"); words.expect("=");
            location=words.number(); words.expect(")");
            token=words.pop();
        }
        string interp;
        while (token=="flat" || token=="smooth" || token=="noperspective" || token=="centroid") {
            interp+=token+" ";
            token=words.pop();
        }
        if (token=="attribute" && vertex) token="in";
        if (token=="varying") token=vertex?"out":"in";
        if (token!="uniform" && token!="in" && token!="out") reject("unsupported declaration "+token);
        auto& fields=token=="uniform"?uniform:token=="in"?input:output;
        auto type=words.pop();
        if (type=="lowp" || type=="mediump" || type=="highp") type=words.pop();
        do {
            Field f{type,words.pop(),0,location,interp};
            if (words.take("[")) {
                f.count=words.number();
                if (f.count<1 || f.count>1024) reject("array outside std140 block");
                words.expect("]");
            }
            if (location>=0 && location>15) reject("location out of range");
            add(fields,f);
            if (location>=0) location+=std::max(1,f.count);
        } while (words.take(","));
        words.expect(";");
    }

    string legacy(string word,Words& words) {
        auto attribute=[&](int i) {
            string name="_sv_attr"+to_string(i);
            add(input,{"vec4",name,0,i});
            return name;
        };
        // Scene doesn't enable shaderClipDistance or geometryShader.
        if (word=="gl_ClipDistance" || word=="gl_PrimitiveID") reject("unsupported built-in "+word);
        if (word=="main") return "_sv_main";
        if (word=="dot" && Words(words).take("(")) return "_sv_dot";
        if (word=="texture1D") return "_sv_lookup1D";
        if (word=="sampler1D") return "sampler2D";
        if (word=="texture2D") return "texture";
        if (word=="texture2DProj") return "textureProj";
        if (word=="texture2DLod") return "textureLod";
        if (word=="texture") {
            auto args=words;
            if (args.take("(")) {
                auto name=args.pop();
                for (auto& f:uniform) if (f.name==name && f.type=="sampler1D") return "_sv_lookup1D";
                return word;
            }
        }
        if (word=="gl_ModelViewMatrix") return "_sv_mv";
        if (word=="gl_ProjectionMatrix") return "_sv_proj";
        if (word=="gl_ModelViewProjectionMatrix") return "(_sv_proj*_sv_mv)";
        if (word=="gl_NormalMatrix") return "mat3(_sv_invT)";
        if (word=="gl_TextureMatrix") return "_sv_tex";
        if (word=="gl_TexCoord") {
            words.expect("[");
            string name="_sv_uv"+to_string(words.number());
            words.expect("]");
            add(vertex?output:input,{"vec4",name});
            return name;
        }
        if ((vertex && word=="gl_FrontColor") || (!vertex && word=="gl_Color")) {
            add(vertex?output:input,{"vec4","_sv_color"});
            return "_sv_color";
        }
        if (vertex) {
            if (word=="ftransform") {
                words.expect("("); words.expect(")");
                return "(_sv_proj*_sv_mv*"+attribute(0)+")";
            }
            if (word=="gl_Vertex") return attribute(0);
            if (word=="gl_Color") return attribute(1);
            if (word.starts_with("gl_MultiTexCoord") && word.size()==17) {
                int unit=word.back()-'0';
                if (unit>=0 && unit<textureUnits) return attribute(unit+(unit<2?2:3));
            }
            if (word=="gl_Normal") return attribute(4)+".xyz";
            // Vulkan indices refer to the whole panel buffer. GL indices belong to one draw.
            if (word=="gl_VertexID") {
                add(input,{"int","_sv_id",0,vertexId});
                return "_sv_id";
            }
            if (word=="gl_InstanceID" || word=="gl_VertexIndex" || word=="gl_InstanceIndex")
                reject("unsupported built-in "+word);
        } else {
            if (word=="gl_FragCoord") return "_sv_coord()";
            if (word=="gl_FragColor" || word=="gl_FragData") {
                if (word=="gl_FragData") { words.expect("["); words.expect("0"); words.expect("]"); }
                add(output,{"vec4","_sv_result",0,0});
                return "_sv_result";
            }
        }
        return alias(word);
    }

    void translate(const string& source) {
        Words words{source};
        int depth=0;
        while (!words.rest.empty()) {
            auto n=words.rest.find_first_not_of(" \t\r\n");
            if (n==words.rest.npos) break;
            body+=words.rest.substr(0,n);
            words.rest.remove_prefix(n);
            auto t=words.pop();
            if (t=="#") {
                auto op=words.pop();
                if (op=="version") {
                    int version=words.number();
                    if (version!=110 && version!=120 && version!=330) reject("unsupported #version "+to_string(version));
                } else if (op!="line") reject("unsupported #"+op);
                words.rest.remove_prefix(std::min(words.rest.size(),words.rest.find('\n')));
            } else if (!depth && (t=="uniform" || t=="attribute" || t=="varying" || t=="in" || t=="out" ||
                                  t=="layout" || t=="flat" || t=="smooth" || t=="noperspective" || t=="centroid")) {
                declaration(words,t);
            } else {
                if (t=="{" || t=="(") ++depth;
                if (t=="}" || t==")") --depth;
                for (auto& f:input) if (f.name==t) f.used=true;
                body+=legacy(t,words);
            }
        }
        // Unused inputs are not part of the GL link interface. GL may omit their
        // vertex data, so do not add them to the SPIR-V entry point either.
        std::erase_if(input,[](auto& f){return !f.used && !f.name.starts_with("_sv_");});
    }
};

string block(const Source& vertex,const Source& fragment,unsigned& oneD) {
    string header=R"(#version 420
layout(std140,column_major,set=0,binding=0) uniform _sv_State {
    mat4 _sv_mv, _sv_proj, _sv_tex[)"+to_string(textureUnits)+R"(], _sv_invT;
    vec4 _sv_window;
)";
    Fields fields=vertex.uniform;
    for (auto& f:fragment.uniform) add(fields,f);
    string textures;
    unsigned binding=0;
    for (auto& f:fields) {
        if (f.type=="sampler2D" || f.type=="sampler1D") {
            if (f.count || ++binding>textureUnits) reject("sampler layout");
            if (f.type=="sampler1D") oneD|=1u<<binding;
            textures+="layout(set=0,binding="+to_string(binding)+") uniform sampler2D "+alias(f.name)+";\n";
        } else {
            if (f.type.starts_with("sampler") || f.type.find("image")!=string::npos) reject("unsupported uniform "+f.type);
            header+="    "+f.decl();
        }
    }
    if (oneD) textures+="vec4 _sv_lookup1D(sampler2D s,float x){return texture(s,vec2(x,.5));}\n";
    // Desktop compatibility GL accumulates x first for vec2. SPIR-V OpDot
    // permits the opposite contraction, enough to change a noise field after fract.
    if (vertex.body.find("_sv_dot")!=string::npos || fragment.body.find("_sv_dot")!=string::npos)
        textures+=R"(
float _sv_dot(float a,float b){return a*b;}
float _sv_dot(vec2 a,vec2 b){return fma(a.y,b.y,a.x*b.x);}
float _sv_dot(vec3 a,vec3 b){return dot(a,b);}
float _sv_dot(vec4 a,vec4 b){return dot(a,b);}
)";
    return header+"};\n"+textures;
}

void locate(Fields& fields,int limit) {
    unsigned used=0;
    for (bool explicitSlot: {true,false}) for (auto& f:fields) {
        if ((f.location>=0)!=explicitSlot) continue;
        if (f.count || f.type.starts_with("mat")) reject("matrix or array input "+f.name);
        if (!explicitSlot) {
            f.location=0;
            while (f.location<limit && (used&(1u<<f.location))) ++f.location;
        }
        if (f.location>=limit || (used&(1u<<f.location))) reject("unsupported input location "+f.name);
        used|=1u<<f.location;
    }
}

constexpr string_view vertexEnd=R"(
void main(){
    gl_PointSize=1.;
    _sv_main();
    vec4 p=gl_Position;
    gl_Position=vec4(p.x,-p.y,(p.z+p.w)*0.5,p.w);
}
)";
constexpr string_view fragmentStart=R"(
vec4 _sv_coord(){
    vec4 p=gl_FragCoord;
    if (_sv_window.x>0.) p.y=_sv_window.x-p.y;
    return p;
}
bool _sv_pass(float value){
    int f=int(_sv_window.y);
    if (f==0 || f==0x207) return true;
    float a=round(clamp(value,0.,1.)*255.);
    float b=round(_sv_window.z*255.);
    return (f==0x201 && a<b) || (f==0x202 && a==b) || (f==0x203 && a<=b) ||
           (f==0x204 && a>b) || (f==0x205 && a!=b) || (f==0x206 && a>=b);
}
)";

void reflect(glslang::TProgram& program,Program& out,unsigned oneD) {
    if (!program.buildReflection(EShReflectionAllBlockVariables) || program.getNumUniformBlocks()!=1)
        reject("layout reflection failed");
    auto size=program.getUniformBlock(0).size;
    if (size<builtinBytes || size>16384) reject("uniform block size "+to_string(size));
    out.bytes=(unsigned(size)+15u)&~15u;
    for (int i=0;i<program.getNumUniformVariables();++i) {
        auto& u=program.getUniform(i);
        if (!u.stages || (u.offset>=0 && u.offset<builtinBytes)) continue;
        auto name=u.name.starts_with("_sv_user_")?u.name.substr(9):u.name;
        if (u.offset<0) {
            if (u.glDefineType!=0x8b5e || u.getBinding()<1 || u.getBinding()>textureUnits) reject("unsupported sampler "+name);
            out.samplers.push_back({name,unsigned(u.getBinding()),(oneD&(1u<<u.getBinding()))!=0});
        } else {
            out.uniforms.push_back({name,unsigned(u.offset),unsigned(u.size),unsigned(u.arrayStride),unsigned(u.glDefineType)});
        }
    }
    for (int i=0;i<program.getNumPipeInputs();++i) {
        auto& in=program.getPipeInput(i);
        if (in.name.starts_with("gl_")) continue;
        auto n=in.layoutLocation();
        bool vector=in.glDefineType==0x1406 || (in.glDefineType>=0x8b50 && in.glDefineType<=0x8b52);
        if (n==vertexId ? in.name!="_sv_id" || in.glDefineType!=0x1404 :
            n>=vertexId || !vector || (n>=5 && !in.name.starts_with("_sv_attr")))
            reject("unsupported vertex input "+in.name);
        out.attributes|=1u<<n;
    }
}
} // namespace

Program compile(string_view vertex,string_view fragment) {
    static const Compiler compiler;
    Source vs{true},fs{false};
    vs.translate(preprocess(EShLangVertex,vertex));
    fs.translate(preprocess(EShLangFragment,fragment));
    locate(vs.input,vertexId+1);
    locate(vs.output,16);
    locate(fs.output,1);
    if (fs.output.size()!=1 || fs.output.front().type!="vec4") reject("expected one vec4 fragment result");
    unsigned oneD=0;
    string v=block(vs,fs,oneD),f=v;
    for (auto& a:vs.input) v+=a.io("in");
    for (auto& a:vs.output) v+=a.io("out");
    for (auto& a:fs.input) {
        auto it=std::find_if(vs.output.begin(),vs.output.end(),[&](auto& b){
            return a.location>=0 ? a.location==b.location : a.name==b.name;
        });
        if (it==vs.output.end() || it->type!=a.type || a.count) reject("unmatched varying "+a.name);
        a.location=it->location;
        f+=a.io("in");
    }
    auto& result=fs.output.front();
    v+=vs.body;
    v+=vertexEnd;
    f+=result.io("out");
    f+=fragmentStart;
    f+=fs.body+"\nvoid main(){_sv_main(); if (!_sv_pass("+alias(result.name)+".a)) discard;}\n";

    constexpr auto rules=EShMessages(EShMsgSpvRules | EShMsgVulkanRules);
    glslang::TShader vert(EShLangVertex),frag(EShLangFragment);
    glslang::TProgram program;
    auto parse=[&](glslang::TShader& stage,const string& source){
        const char* text=source.c_str();
        stage.setStrings(&text,1);
        stage.setEnvInput(glslang::EShSourceGlsl,stage.getStage(),glslang::EShClientVulkan,100);
        stage.setEnvClient(glslang::EShClientVulkan,glslang::EShTargetVulkan_1_0);
        stage.setEnvTarget(glslang::EShTargetSpv,glslang::EShTargetSpv_1_0);
        if (!stage.parse(GetDefaultResources(),420,false,rules))
            reject(string(stage.getStage()==EShLangVertex?"vertex: ":"fragment: ")+stage.getInfoLog());
        program.addShader(&stage);
    };
    parse(vert,v);
    parse(frag,f);
    if (!program.link(rules) || !program.mapIO()) reject(string("link: ")+program.getInfoLog());
    Program out;
    reflect(program,out,oneD);
    glslang::GlslangToSpv(*program.getIntermediate(EShLangVertex),out.vert);
    glslang::GlslangToSpv(*program.getIntermediate(EShLangFragment),out.frag);
    return out;
}
} // namespace glsl
