#pragma once
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <set>

// Compatibility OpenGL drives the oracle. Only native panel commands reach Scene.
// Put these tiles at the lower left of panel.cpp's existing offscreen target.
namespace oracle {
constexpr int W=320,H=192;
using Pixels=std::array<uint8_t,W*H*4>;

struct Program {
    std::string vs,fs;
    GLuint id=glCreateProgram();
    Program(std::string vertex,std::string fragment,bool invalid=false):vs(std::move(vertex)),fs(std::move(fragment)) {
        for(auto stage:{GL_VERTEX_SHADER,GL_FRAGMENT_SHADER}) {
            auto shader=glCreateShader(stage);
            auto text=(stage==GL_VERTEX_SHADER?vs:fs).c_str();
            glShaderSource(shader,1,&text,nullptr);
            glCompileShader(shader);
            GLint compiled;
            glGetShaderiv(shader,GL_COMPILE_STATUS,&compiled);
            if (bool(compiled)==(invalid && stage==GL_FRAGMENT_SHADER)) {
                char log[1024]={};
                glGetShaderInfoLog(shader,sizeof(log),nullptr,log);
                throw std::runtime_error(std::string("Unexpected GL compile result ")+log);
            }
            glAttachShader(id,shader);
            glDeleteShader(shader);
        }
        glLinkProgram(id);
        GLint linked;
        glGetProgramiv(id,GL_LINK_STATUS,&linked);
        if (bool(linked)==invalid) {
            char log[1024]={};
            glGetProgramInfoLog(id,sizeof(log),nullptr,log);
            throw std::runtime_error(std::string("Unexpected GL link result ")+log);
        }
    }
    Program(const Program&)=delete;
    ~Program() {glDeleteProgram(id);}
    static Program files(const std::filesystem::path& base) {
        auto read=[](const std::string& path) {
            std::ifstream in(path,std::ios::binary);
            if(!in) throw std::runtime_error("Missing shader "+path);
            return std::string(std::istreambuf_iterator<char>(in),{});
        };
        return Program(read(base.string()+".vert"),read(base.string()+".frag"));
    }
};

struct Sheet {
    static constexpr int fw=27,fh=17;
    GLuint names[6],fbo,active{};
    Packet frame;
    std::set<GLuint> defined;
    static constexpr auto vertex=R"(#version 110
varying vec2 uv;
varying vec4 ink;
void main(){gl_Position=ftransform(); uv=gl_MultiTexCoord0.xy; ink=gl_Color;})";
    Program tint{vertex,R"(#version 110
varying vec2 uv;
varying vec4 ink;
uniform sampler2D image;
uniform vec4 dye;
uniform float gain;
uniform int mode;
void main(){
    vec4 c=texture2D(image,uv);
    gl_FragColor=vec4((mode==0?c.rgb:c.bgr)*gain,c.a)*dye*ink;
})"};
    Program blend{R"(#version 120
void main(){
    gl_Position=gl_ModelViewProjectionMatrix*gl_Vertex;
    gl_TexCoord[0]=gl_MultiTexCoord0;
    gl_FrontColor=gl_Color;
})",R"(#version 120
uniform sampler2D base;
uniform sampler2D overlay;
uniform vec2 offset;
uniform vec3 amount;
void main(){
    vec2 uv=gl_TexCoord[0].xy;
    vec4 a=texture2D(base,uv+offset),b=texture2D(overlay,uv);
    gl_FragColor=vec4(mix(a.rgb,b.rgb,amount),a.a)*gl_Color;
})"};
    Program matrices{R"(#version 330 compatibility
uniform mat4 place;
out vec2 uv;
out vec4 ink;
void main(){
    gl_Position=gl_ModelViewProjectionMatrix*(place*gl_Vertex);
    ink=gl_Color;
    uv=gl_MultiTexCoord0.xy*gl_MultiTexCoord2.xy+gl_MultiTexCoord7.zw;
})",R"(#version 330 compatibility
in vec2 uv;
in vec4 ink;
uniform mat3 channels;
out vec4 result;
void main(){result=ink*vec4(channels*vec3(uv,gl_FragCoord.y/192.0),1.0);})"};
    Program coords{R"(#version 330 core
layout(location=0) in vec4 vertex;
uniform mat4 projection;
out float id;
void main(){gl_Position=projection*vertex;id=float(gl_VertexID)*0.125;})",R"(#version 330 core
in float id;
out vec4 result;
uniform ivec2 delta;
void main(){result=vec4((gl_FragCoord.xy+vec2(delta))/vec2(320,192),id,1.0);})"};
    Program lights{vertex,R"(#version 110
varying vec2 uv;
uniform sampler2D image;
uniform sampler1D row;
void main(){
    vec3 light=texture1D(row,uv.x).rgb;
    gl_FragColor=vec4(.375+.125*light+.25*texture2D(image,uv).rgb,1.);
})"};
    Program broken{vertex,"#version 110\nvoid main(){gl_FragColor=undeclaredVariable;}",true};
    Program after{vertex,R"(#version 110
varying vec4 ink;
uniform vec4 dye;
void main(){gl_FragColor=dye*ink;})"};

    static constexpr std::array<float,4> levels={-.5f,1.25f,2.25f,-1.5f};
    Packet table;
    Sheet() {
        glGenTextures(6,names);
        for(int i=0;i<6;i++) {
            GLenum target=i<4?GL_TEXTURE_2D:GL_TEXTURE_1D;
            glBindTexture(target,names[i]);
            table.put(names[i],~0,4);
            for (int key:{GL_TEXTURE_MIN_FILTER,GL_TEXTURE_MAG_FILTER,GL_TEXTURE_WRAP_S,GL_TEXTURE_WRAP_T}) {
                int value=key==GL_TEXTURE_WRAP_S||key==GL_TEXTURE_WRAP_T?GL_CLAMP_TO_EDGE:i<4?GL_LINEAR:GL_NEAREST;
                glTexParameteri(target,key,value);
                table.put(ui::Op::glTexParameteri,key,value);
            }
            if (i==4) {table.put(4,-1,levels);continue;} // R32F
            if (i==5) {table.put(-1,-4);continue;}       // empty RGBA32F
            int w=i<2?8:i==2?W:fw,h=i<2?8:i==2?H:fh;
            table.put(w,h);
            std::vector<uint8_t> pixels(w*h*4);
            if (i<2) for(int x=0;x<w;x++) for(int y=0;y<h;y++) {
                auto p=pixels.data()+4*(y*w+x);
                p[0]=i?255-(x*9+y*17):x*29+6; p[1]=i?(x*53+y*17)%230:y*24+3;
                p[2]=i?y*34:12+x*9+y*13; p[3]=i?((x^y)%3==0?29:212):(x==0&&y<4?0:255);
            }
            glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,w,h,0,GL_RGBA,GL_UNSIGNED_BYTE,pixels.data());
            auto bytes=std::as_bytes(std::span(pixels));
            table.insert(table.end(),bytes.begin(),bytes.end());
        }
        glGenFramebuffers(1,&fbo);
        glBindFramebuffer(GL_FRAMEBUFFER,fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,names[3],0);
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)
            throw std::runtime_error("Incomplete reference framebuffer");
        glBindFramebuffer(GL_FRAMEBUFFER,0);
    }
    ~Sheet() {glDeleteFramebuffers(1,&fbo);glDeleteTextures(6,names);}

    void text(std::string_view s) {
        frame.put(int32_t(s.size()));
        auto bytes=std::as_bytes(std::span(s.data(),s.size()));
        frame.insert(frame.end(),bytes.begin(),bytes.end());
    }
    void use(const Program& p) {
        glUseProgram(p.id);
        frame.put(ui::Op::program,p.id);
        if (defined.insert(p.id).second) {text(p.vs);text(p.fs);}
        active=p.id;
    }
    void stop() {glUseProgram(0);frame.put(ui::Op::program,0);active=0;}
    GLint uniform(const char* name,GLenum kind,int bytes) {
        GLint loc=glGetUniformLocation(active,name);
        if (loc<0) throw std::runtime_error(std::string("Inactive GL uniform ")+name);
        frame.put(ui::Op::uniform);text(name);frame.put(kind,bytes);
        return loc;
    }
    template<class... T>
    void set(const char* name,GLenum kind,void (*gl)(GLint,T...),std::type_identity_t<T>... values) {
        gl(uniform(name,kind,(sizeof(T)+...)),values...);
        frame.put(values...);
    }
    template<size_t N> void matrix(const char* name,const float (&values)[N],bool transpose=false) {
        auto gl=N==9?glUniformMatrix3fv:glUniformMatrix4fv;
        gl(uniform(name,N==9?GL_FLOAT_MAT3:GL_FLOAT_MAT4,sizeof(values)),1,transpose,values);
        constexpr int size=N==9?3:4;
        for(int i=0;i<size*size;++i) frame.put(values[transpose?(i%size)*size+i/size:i]);
    }
    void target(bool offscreen) {
        glBindFramebuffer(GL_FRAMEBUFFER,offscreen?fbo:0);
        frame.put(ui::Op::target,offscreen?names[3]:0u);
        int w=offscreen?fw:W,h=offscreen?fh:H;
        UI(glViewport,0,0,w,h);
        UI(glMatrixMode,GL_PROJECTION); UI(glLoadIdentity); UI(glOrtho,0,w,0,h,-1,1);
        UI(glMatrixMode,GL_MODELVIEW); UI(glLoadIdentity);
    }
    void bind(int index,int unit=0) {
        if(unit) UI(glActiveTexture,GL_TEXTURE0+unit);
        UI(glBindTexture,GL_TEXTURE_2D,names[index]);
        if(unit) UI(glActiveTexture,GL_TEXTURE0);
    }
    void copy(GLuint source,int x,int y,int w,int h,int dx,int dy) {
        bind(2);
        glCopyTexSubImage2D(GL_TEXTURE_2D,0,dx,dy,x,y,w,h);
        frame.put(ui::Op::copyTexture,source,names[2],x,y,w,h,dx,dy);
    }
    void quad(int x,int y,int w,int h) {
        UI(glBegin,GL_QUADS);
        for(int k:{0,1,3,2}) {
            UI(glTexCoord2f,k&1,k>>1);
            UI(glVertex2f,x+(k&1)*w,y+(k>>1)*h);
        }
        UI(glEnd);
    }
    void tile(int i) {quad(64*(i%5)+4,64*(i/5)+4,56,56);}

    void lighting(int step) {
        // Each unit has both targets. Sample the FBO with a light table, change one
        // texel, then swap sampler units and replace the second row in two formats.
        bind(3);bind(1,1);
        UI(glBindTexture,GL_TEXTURE_1D,names[5]);
        UI(glActiveTexture,GL_TEXTURE1);
        UI(glBindTexture,GL_TEXTURE_1D,names[4]);
        auto data=levels;
        glTexImage1D(GL_TEXTURE_1D,0,GL_R32F,4,0,GL_RED,GL_FLOAT,data.data());
        use(lights);set("image",GL_INT,glUniform1i,0);set("row",GL_INT,glUniform1i,1);
        quad(264,72,48,12);
        data[1]=step?-2.f:3.f;
        glTexSubImage1D(GL_TEXTURE_1D,0,1,1,GL_RED,GL_FLOAT,&data[1]);
        frame.put(ui::Op::upload1D,4,-1,data);
        quad(264,84,48,12);
        UI(glActiveTexture,GL_TEXTURE0);
        set("image",GL_INT,glUniform1i,1);set("row",GL_INT,glUniform1i,0);
        glTexImage1D(GL_TEXTURE_1D,0,GL_RGBA32F,1,0,GL_RGBA,GL_FLOAT,data.data());
        frame.put(ui::Op::upload1D,1,-4,data);
        quad(264,96,48,12);
        std::array<uint8_t,4> color={27,243,79,255};
        glTexImage1D(GL_TEXTURE_1D,0,GL_RGBA8,1,0,GL_RGBA,GL_UNSIGNED_BYTE,color.data());
        frame.put(ui::Op::upload1D,1,1,color);
        quad(264,108,48,12);
        stop();
    }

    // Optional real programs on the same small textures, with no asset copies.
    struct Mods {
        Program edge,warp,shield,vent,omega;
        Mods(const std::filesystem::path& hsi,const std::filesystem::path& swp)
          :edge(Program::files(hsi/"HSIEdgeEffect")),warp(Program::files(hsi/"HSITimeWarp")),
           shield(Program::files(hsi/"HSIShield")),vent(Program::files(hsi/"HSIGalaxyVent")),
           omega(Program::files(swp/"omega"/"omega")) {}
    };
    void installed(Mods& m,int step) {
        bind(0);bind(1,1);
        UI(glColor4f,1,1,1,1);
        UI(glEnable,GL_BLEND);UI(glBlendFunc,GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA);
        for(auto program:{&m.edge,&m.warp}) {
            use(*program);
            set("shipTex",GL_INT,glUniform1i,0);
            set("effectlevel",GL_FLOAT,glUniform1f,step?.375f:.875f);
            tile(program==&m.edge?10:11);
        }
        use(m.shield);
        set("shieldTex",GL_INT,glUniform1i,0);
        set("fxTex",GL_INT,glUniform1i,1);
        set("type",GL_FLOAT,glUniform1f,step?1.5f:0);
        if(step) set("state",GL_FLOAT_VEC4,glUniform4f,.25f,140,.48f,.65f);
        else set("state",GL_FLOAT_VEC4,glUniform4f,0,.5f,330,1);
        tile(12);
        use(m.vent);
        set("text0",GL_INT,glUniform1i,0);
        set("text1",GL_INT,glUniform1i,1);
        set("level",GL_FLOAT,glUniform1f,.85f);
        set("t",GL_FLOAT,glUniform1f,step?.875f:.25f);
        tile(13);
        use(m.omega);
        set("tex",GL_INT,glUniform1i,0);
        set("degree",GL_FLOAT,glUniform1f,step?.875f:0);
        set("time",GL_FLOAT,glUniform1f,step?.5f:.125f);
        quad(256,128,64,64);
        stop();
        UI(glDisable,GL_BLEND);
    }
    void render(int step,std::optional<Mods>& mods) {
        frame.clear();defined.clear();
        frame.put(0,width,height);
        target(false);
        UI(glDisable,GL_BLEND);UI(glDisable,GL_TEXTURE_2D);
        UI(glBegin,GL_QUADS);
        for(int k:{0,1,3,2}) {
            UI(glColor4ub,16+(k&1)*76,19+(k>>1)*59,55+step*28,255);
            UI(glVertex2f,(k&1)*W,(k>>1)*H);
        }
        UI(glEnd);
        UI(glColor4ub,245,165,94,255); UI(glRectf,19,71,258,86);
        UI(glColor4ub,124,206,125,255); UI(glRectf,21,32,89,115);
        copy(0,0,0,W,H,0,0);

        // A second draw must not change the first draw's uniform snapshot.
        bind(0);use(tint);
        set("image",GL_INT,glUniform1i,0);
        set("mode",GL_INT,glUniform1i,0);
        set("gain",GL_FLOAT,glUniform1f,step?.625f:1.f);
        set("dye",GL_FLOAT_VEC4,glUniform4f,1,.8f,.6f,1);
        UI(glColor4f,1,.75f,1,1);tile(0);
        set("gain",GL_FLOAT,glUniform1f,step?.875f:.5f);
        set("mode",GL_INT,glUniform1i,1);
        set("dye",GL_FLOAT_VEC4,glUniform4f,.45f,1,1,1);
        UI(glColor4f,.875f,1,1,1);tile(1);

        bind(2);bind(1,1);use(blend);
        set("base",GL_INT,glUniform1i,0);
        set("overlay",GL_INT,glUniform1i,1);
        set("offset",GL_FLOAT_VEC2,glUniform2f,step?.125f:0,-.0625f);
        set("amount",GL_FLOAT_VEC3,glUniform3f,.125f,.25f,.375f);
        UI(glColor4f,1,1,1,1);tile(2);

        use(matrices);
        const float place[16]={1,0,0,0, 0,1,0,0, 0,0,1,0, float(step?3:-2),1,0,1};
        const float channels[9]={0,1,0, 0,0,1, 1,0,0};
        matrix("place",place);matrix("channels",channels,step!=0);
        UI(glMultiTexCoord2f,GL_TEXTURE2,step?.5f:.25f,.75f);
        UI(glMultiTexCoord4f,GL_TEXTURE7,0,0,.25f,.125f);
        tile(3);
        use(coords);
        const float screen[16]={2.f/W,0,0,0, 0,2.f/H,0,0, 0,0,1,0, -1,-1,0,1};
        matrix("projection",screen);
        set("delta",GL_INT_VEC2,glUniform2i,step?-32:0,step?48:0);
        // GL indexes the original array, including vertices preceding the draw.
        const float corners[]={0,0, 0,0, 260,4, 316,4, 260,60, 316,60};
        glVertexPointer(2,GL_FLOAT,0,corners);
        glEnableClientState(GL_VERTEX_ARRAY);
        glDrawArrays(GL_TRIANGLE_STRIP,2,4);
        glDisableClientState(GL_VERTEX_ARRAY);
        frame.put(ui::Op::drawArrays,GL_TRIANGLE_STRIP,4,2,GL_FLOAT,2,32);
        for (int i=4;i<12;i++) frame.put(corners[i]);
        frame.put(0,0,0,0,0);

        // Rebind the first two programs, retaining gain, dye and the second sampler.
        // Overwrite the FBO between samples. The screen copy stays frozen except
        // for the small rectangle copied from that FBO in the second frame.
        for(int pass=0;pass<2;pass++) {
            bind(0);target(true);
            UI(glClearColor,pass?.75f:.125f,.2f,.25f,.625f);
            UI(glClear,GL_COLOR_BUFFER_BIT);
            use(tint);set("mode",GL_INT,glUniform1i,pass);
            UI(glColor4f,1,1,1,1);quad(pass?2:5,1,19,11);
            stop();
            UI(glColor4ub,37,248,11,220);UI(glRectf,0,13,pass?16:9,17);
            UI(glColor4ub,245,47,63,255);UI(glRectf,22,10,26,17);
            if(step && pass) copy(names[3],2,3,22,12,10,142);
            target(false);bind(3);use(blend);
            set("offset",GL_FLOAT_VEC2,glUniform2f,0,0);
            set("amount",GL_FLOAT_VEC3,glUniform3f,0,.125f,0);
            UI(glColor4f,1,1,1,1);
            UI(glEnable,GL_BLEND);UI(glBlendFunc,GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA);
            tile(5+pass);
            UI(glDisable,GL_BLEND);
        }
        use(tint);bind(2);
        set("mode",GL_INT,glUniform1i,0);
        set("gain",GL_FLOAT,glUniform1f,step?.75f:1.f);
        set("dye",GL_FLOAT_VEC4,glUniform4f,1,1,1,1);
        tile(7);

        if(glGetError()) throw std::runtime_error("GL draw failed before recovery test");
        use(broken);
        if(glGetError()!=GL_INVALID_OPERATION) throw std::runtime_error("Expected invalid GL program");
        // Force a draw even on players that only compile on first use. The next valid
        // draw covers both GL's retained program and a skipped unsupported draw.
        UI(glRectf,198,70,250,122);
        use(after);
        set("dye",GL_FLOAT_VEC4,glUniform4f,step?.25f:1,step?1:.25f,.75f,1);
        UI(glColor4ub,255,203,81,255);UI(glRectf,196,68,252,124);
        stop();
        UI(glColor4ub,44,239,183,255);UI(glRectf,260,68,316,124);
        lighting(step);
        if(mods) installed(*mods,step);
        frame.seal();
        frame.insert(frame.end(),table.begin(),table.end());
    }
};

inline void compare(Scene& scene,bool bgra) {
    scene.panels.reset();
    auto display=reference();
    int peak=0;
    {
        Sheet sheet;
        std::optional<Sheet::Mods> mods;
        auto hsi=std::getenv("HSI_SHADERS"),swp=std::getenv("SWP_SHADERS");
        if(bool(hsi)!=bool(swp)) throw std::runtime_error("Set both HSI_SHADERS and SWP_SHADERS to data/shaders");
        if(hsi) mods.emplace(hsi,swp);
        Pixels first,expected,firstVk;
        for(int n=0;n<3;++n) {
            sheet.render(n%2,mods);
            glReadPixels(0,0,W,H,GL_RGBA,GL_UNSIGNED_BYTE,expected.data());
            if(glGetError()) throw std::runtime_error("GL shader reference failed");
            if(n==0) first=expected;
            if(n==2 && expected!=first) throw std::runtime_error("GL reference changed on replay");
            scene.panels.frame(sheet.frame,width,height);
            scene.panels.prepared=true;
            scene.draw(0,0,height);
            auto actual=static_cast<const uint8_t*>(scene.rgba);
            for(int y=0;y<H;++y) for(int x=0;x<W;++x) for(int c=0;c<4;++c) {
                int index=(y*W+x)*4+c;
                int gl=expected[index];
                int vk=actual[((height-1-y)*width+x)*4+(bgra&&c<3 ? 2-c:c)];
                if(n==0) firstVk[index]=vk;
                if(n==2 && vk!=firstVk[index]) throw std::runtime_error("Vulkan shader frame changed on replay");
                peak=std::max(peak,std::abs(gl-vk));
                if(peak>2) throw std::runtime_error("GLSL frame "+std::to_string(n)+" at "+std::to_string(x)+","+
                    std::to_string(y)+" channel "+std::to_string(c)+" GL "+std::to_string(gl)+" VK "+std::to_string(vk));
            }
        }
        std::cout<<"PASS GLSL vs GL "<<(bgra?"BGRA":"RGBA")<<(mods?" + HSI/SWP":"")<<", peak "<<peak<<"/255\n";
    }
    eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
    eglTerminate(display);
}
} // namespace oracle
