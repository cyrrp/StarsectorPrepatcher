// Feed the same calls to real compatibility GL and the native byte-stream player.
// Reuse Scene's offscreen target, render pass and readback without adding a product mode.
#define main scene_main
#include "scene.cpp"
#undef main
#define GL_GLEXT_PROTOTYPES
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GL/gl.h>
#include <type_traits>

struct Packet : std::vector<std::byte> {
    void put(auto... args) {
        auto append=[&](auto v) {
            auto bytes=std::as_bytes(std::span(&v,1));
            insert(end(),bytes.begin(),bytes.end());
        };
        (append(args),...);
    }
    void seal() {
        auto n=uint32_t(size());
        std::memcpy(data(),&n,sizeof(n));
    }
    template<class... T>
    void call(ui::Op op,void (*gl)(T...),std::type_identity_t<T>... args) {
        gl(args...);
        put(op,args...); // Use the GL prototype for each scalar's wire width.
    }
};

static EGLDisplay reference() {
    auto display=eglGetPlatformDisplay(EGL_PLATFORM_SURFACELESS_MESA,EGL_DEFAULT_DISPLAY,nullptr);
    EGLConfig cfg;
    EGLint count;
    const EGLint request[]={EGL_SURFACE_TYPE,EGL_PBUFFER_BIT,EGL_RENDERABLE_TYPE,EGL_OPENGL_BIT,
        EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,EGL_DEPTH_SIZE,24,
        EGL_STENCIL_SIZE,8,EGL_NONE};
    if (!eglInitialize(display,nullptr,nullptr) || !eglBindAPI(EGL_OPENGL_API) ||
        !eglChooseConfig(display,request,&cfg,1,&count) || !count)
        throw std::runtime_error("Need surfaceless EGL with desktop OpenGL and depth/stencil");
    const EGLint size[]={EGL_WIDTH,width,EGL_HEIGHT,height,EGL_NONE};
    auto surface=eglCreatePbufferSurface(display,cfg,size);
    auto context=eglCreateContext(display,cfg,EGL_NO_CONTEXT,nullptr);
    if (!surface || !context || !eglMakeCurrent(display,surface,surface,context))
        throw std::runtime_error("Cannot create reference context");
    std::cout<<"GL "<<glGetString(GL_RENDERER)<<'\n';
    glDisable(GL_DITHER);
    GLint target;
    glGetIntegerv(GL_DRAW_BUFFER,&target);
    glReadBuffer(target);
    return display;
}

#define UI(name,...) frame.call(ui::Op::name,name __VA_OPT__(,) __VA_ARGS__)

static Packet commands(ui::Panels& panels) {
    // Two logical names for one file, plus level-zero-only transient images.
    std::array<unsigned char,8*8*4> pixels{};
    // The level-two average differs from a bilinear sample at each block center.
    for (unsigned i=0;i<64;i++) {
        pixels[4*i]=(i%4==0 || i/8%4==0) ? 255 : 0;
        pixels[4*i+1]=i*4;
        pixels[4*i+2]=pixels[4*i+3]=255;
    }
    Packet table;
    GLuint ids[4];
    glGenTextures(4,ids);
    for (int i=0;i<4;i++) {
        int n=i==3?1:8;
        glBindTexture(GL_TEXTURE_2D,ids[i]);
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,n,n,0,GL_RGBA,GL_UNSIGNED_BYTE,pixels.data());
        if (i<2) {
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR_MIPMAP_LINEAR);
            glGenerateMipmap(GL_TEXTURE_2D);
            Packet image;
            image.put(ids[i],n,n,n,n,GL_LINEAR_MIPMAP_LINEAR,GL_LINEAR,GL_REPEAT,GL_REPEAT);
            for (auto v:pixels) image.put(v);
            panels.image(image);
            table.put(ids[i],1);
        } else {
            table.put(ids[i],0,n,n);
            for (int j=0;j<4*n*n;j++) table.put(pixels[j]);
        }
    }
    Packet frame;
    frame.put(0,width,height);
    UI(glMatrixMode,GL_PROJECTION); UI(glLoadIdentity);
    UI(glOrtho,0,width,0,height,-1,1);
    UI(glMatrixMode,GL_MODELVIEW); UI(glLoadIdentity);
    UI(glDisable,GL_BLEND);
    UI(glEnable,GL_TEXTURE_2D);
    // A modded codex can outlive thousands of icons. Each view has a different
    // maximum level but requires the same hardware sampling parameters.
    std::array<GLuint,4097> icons;
    glGenTextures(icons.size(),icons.data());
    for (unsigned i=0;i<icons.size();i++) {
        GLuint id=icons[i];
        uint32_t pixel=0xff000000u|(0xffffffu&(0x129ba7u*i));
        UI(glBindTexture,GL_TEXTURE_2D,id);
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,1,1,0,GL_RGBA,GL_UNSIGNED_BYTE,&pixel);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
        UI(glTexParameteri,GL_TEXTURE_2D,GL_TEXTURE_MAX_LEVEL,i);
        Packet image;
        image.put(id,1,1,1,1,GL_LINEAR,GL_LINEAR,GL_REPEAT,GL_REPEAT,pixel);
        panels.image(image);
        table.put(id,1);
        int x=580+i%200,y=10+i/200;
        UI(glRectf,x,y,x+1,y+1);
    }
    auto tile=[&](int i,float x,float repeat=1.f) {
        UI(glBindTexture,GL_TEXTURE_2D,ids[i]);
        UI(glBegin,GL_QUADS);
        for (int k:{0,1,3,2}) {
            UI(glTexCoord2f,(k&1)*repeat,(k>>1)*repeat);
            UI(glVertex2f,x+(k&1)*64,32+(k>>1)*64);
        }
        UI(glEnd);
    };
    // Only the object already bound at push recovers its original linear filter.
    UI(glBindTexture,GL_TEXTURE_2D,ids[1]);
    UI(glPushAttrib,GL_TEXTURE_BIT);
    UI(glTexParameteri,GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
    UI(glBindTexture,GL_TEXTURE_2D,ids[0]);
    UI(glTexParameteri,GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
    UI(glPopAttrib);
    tile(0,16); tile(1,96); tile(0,176,32); // actual mip level 2
    tile(2,256); tile(3,336); // incomplete 8x8, complete 1x1
    UI(glTexParameteri,GL_TEXTURE_2D,GL_TEXTURE_BASE_LEVEL,1);
    tile(3,416);
    UI(glBindTexture,GL_TEXTURE_2D,ids[2]);
    UI(glTexParameteri,GL_TEXTURE_2D,GL_TEXTURE_MAX_LEVEL,0);
    tile(2,496);

    // The alpha test and scissor jointly restrict stencil writes before two blended layers.
    UI(glDisable,GL_TEXTURE_2D);
    UI(glEnable,GL_STENCIL_TEST);
    UI(glEnable,GL_SCISSOR_TEST); UI(glScissor,55,120,125,110);
    UI(glStencilFunc,GL_ALWAYS,1,255); UI(glStencilOp,GL_KEEP,GL_KEEP,GL_REPLACE);
    UI(glColorMask,0,0,0,0);
    UI(glEnable,GL_ALPHA_TEST); UI(glAlphaFunc,GL_NOTEQUAL,0);
    UI(glColor4f,1,1,1,0); UI(glRectf,0,100,250,250);
    UI(glColor4f,1,1,1,1); UI(glRectf,40,130,142,250);
    UI(glDisable,GL_ALPHA_TEST); UI(glColorMask,1,1,1,1);
    UI(glDisable,GL_SCISSOR_TEST);
    UI(glStencilFunc,GL_EQUAL,1,255); UI(glStencilOp,GL_KEEP,GL_KEEP,GL_KEEP);
    UI(glEnable,GL_BLEND); UI(glBlendFunc,GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA);
    UI(glColor4ub,240,30,70,128); UI(glRectf,10,110,220,260);
    UI(glColor4ub,10,150,180,90); UI(glRectf,50,154,220,260);
    UI(glDisable,GL_STENCIL_TEST); UI(glDisable,GL_BLEND);

    // Keep green and blue from the actual world. Destination-dependent blending
    // must read it even when the previous command only changed one channel.
    UI(glColorMask,1,0,0,0);
    UI(glColor4f,0,0,0,1); UI(glRectf,16,273,180,295);
    UI(glColorMask,1,1,1,1);
    UI(glEnable,GL_BLEND); UI(glBlendFunc,GL_ONE_MINUS_DST_COLOR,GL_ZERO);
    UI(glColor4f,1,1,1,1); UI(glRectf,190,273,248,295);
    UI(glBlendFunc,GL_DST_ALPHA,GL_ONE_MINUS_DST_ALPHA);
    UI(glRectf,252,273,408,295); UI(glDisable,GL_BLEND);

    // The second copy reads the result of the first, without a style change.
    UI(glRasterPos2i,435,273); UI(glCopyPixels,190,273,58,22,GL_COLOR);
    UI(glRasterPos2i,502,273); UI(glCopyPixels,435,273,58,22,GL_COLOR);

    // Zoom replicates source pixels. Scale and bias precede the per-channel
    // maps and the alpha test. Use a copy with a nonuniform source.
    UI(glPixelZoom,2,2);
    UI(glPixelTransferf,GL_RED_SCALE,.75f);
    UI(glPixelTransferf,GL_GREEN_BIAS,.25f);
    UI(glRasterPos2i,20,310); UI(glCopyPixels,16,32,64,64,GL_COLOR);
    for (unsigned i=0;i<4;i++) {
        const float stops[2]={1,0};
        unsigned key=GL_PIXEL_MAP_R_TO_R+i;
        glPixelMapfv(key,2,stops);
        frame.put(ui::Op::glPixelMapfv,key,int(sizeof(stops)));
        for (auto v:stops) frame.put(v);
    }
    UI(glPixelTransferi,GL_MAP_COLOR,1);
    UI(glPixelTransferf,GL_ALPHA_SCALE,0);
    UI(glEnable,GL_ALPHA_TEST); UI(glAlphaFunc,GL_GREATER,.5f);
    UI(glRasterPos2i,180,310); UI(glCopyPixels,16,32,64,64,GL_COLOR);
    UI(glDisable,GL_ALPHA_TEST);
    UI(glPixelTransferi,GL_MAP_COLOR,0); UI(glPixelZoom,1,1);
    UI(glPixelTransferf,GL_RED_SCALE,1); UI(glPixelTransferf,GL_ALPHA_SCALE,1);
    UI(glPixelTransferf,GL_GREEN_BIAS,0);

    // Near and far overlap, one primitive extends beyond the frustum, one is behind the near plane.
    UI(glEnable,GL_DEPTH_TEST); UI(glEnable,GL_CULL_FACE);
    UI(glViewport,260,120,240,152);
    UI(glMatrixMode,GL_PROJECTION); UI(glLoadIdentity);
    UI(glFrustum,-1,1,-1,1,1,10);
    UI(glMatrixMode,GL_MODELVIEW); UI(glScalef,1.5f,1.5f,1.5f);
    UI(glEnable,GL_LIGHTING); UI(glEnable,GL_LIGHT0);
    UI(glEnable,GL_COLOR_MATERIAL); UI(glEnable,GL_RESCALE_NORMAL);
    UI(glNormal3f,.8f,0,.6f);
    auto face=[&](float r,float z) {
        UI(glBegin,GL_QUADS);
        for (int k:{0,1,3,2}) UI(glVertex3f,(k&1)?r:-r,(k&2)?r:-r,z);
        UI(glEnd);
    };
    UI(glColor3f,1,0,0); face(1,-2);
    UI(glColor3f,0,1,0); face(6,-4);
    UI(glColor3f,0,0,1); face(1,-.5f);
    UI(glFrontFace,GL_CW); face(1,-1.5f);

    frame.seal();
    frame.insert(frame.end(),table.begin(),table.end());
    return frame;
}

// A cached image and an image redefined every frame cycle through thousands
// of distinct LOD biases. Each frame fits into 4096 samplers, two do not.
static void animated(Scene& scene) {
    constexpr int file=1000000,local=file+1;
    Packet image;
    image.put(file,1,1,1,1,GL_LINEAR,GL_LINEAR,GL_REPEAT,GL_REPEAT,0xffffffffu);
    scene.panels.image(image);
    for (int step=0;step<5;step++) {
        Packet frame;
        frame.put(0,width,height,ui::Op::glEnable,GL_TEXTURE_2D);
        int n=1<<step;
        for (int id:{file,local}) {
            frame.put(ui::Op::glBindTexture,GL_TEXTURE_2D,id,
                      ui::Op::glTexParameteri,GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
            for (int i=0;i<1024;i++) {
                float bias=float((step*2+(id==local))*1024+i)/4096.f-1;
                float x=i*width/1024.f,y=id==file?0.f:height*.5f;
                frame.put(ui::Op::glTexParameterf,GL_TEXTURE_2D,GL_TEXTURE_LOD_BIAS,bias,
                          ui::Op::glRectf,x,y,x+width/1024.f,y+height*.5f);
            }
        }
        frame.seal();
        frame.put(file,1,local,0,n,n);
        for (int i=0;i<n*n;i++) frame.put(0xffffffffu);
        scene.panels.frame(frame,width,height);
        scene.panels.prepared=true;
        scene.draw(0,0,height);
        for (auto v:scene.rgb)
            if (static_cast<unsigned char>(v)!=255) throw std::runtime_error("Missing panel strip");
    }
    scene.panels.reset();
}

#include "oracle_glsl.hpp"

static void compare(const char* shaders,bool bgra) {
    Scene scene;
    if (bgra) scene.outputFormat=VK_FORMAT_B8G8R8A8_UNORM;
    scene.open();
    scene.resources();
    scene.pipelineInfo([&](auto info,auto&...) {scene.panels.open(scene,shaders,info,{});});
    scene.draw(0,0,height);
    auto display=reference();
    auto bg=static_cast<unsigned char*>(scene.rgba);
    glClearColor(bg[bgra?2:0]/255.f,bg[1]/255.f,bg[bgra?0:2]/255.f,0);
    glClear(GL_COLOR_BUFFER_BIT|GL_STENCIL_BUFFER_BIT|GL_DEPTH_BUFFER_BIT);
    auto frame=commands(scene.panels);
    std::vector<unsigned char> expected(width*height*3);
    glReadPixels(0,0,width,height,GL_RGB,GL_UNSIGNED_BYTE,expected.data());
    if (auto error=glGetError()) throw std::runtime_error("GL reference error "+std::to_string(error));
    eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
    eglTerminate(display);

    Packet truncated;
    truncated.put(0,width,height,ui::Op::glVertex2f,1.f);
    truncated.seal();
    bool rejected=false;
    try {scene.panels.frame(truncated,width,height);}
    catch (const std::runtime_error&) {rejected=true;}
    if (!rejected) throw std::runtime_error("Accepted partial glVertex2f");
    scene.panels.frame(frame,width,height);
    scene.panels.prepared=true;
    scene.draw(0,0,height);
    // GL reads from the lower left. Two consecutive UNORM blends can each round by one.
    int peak=0;
    for (unsigned y=0;y<height;y++) for (unsigned x=0;x<width*3;x++) {
        int gl=expected[(height-1-y)*width*3+x];
        unsigned channel=bgra ? (x/3)*3+2-x%3 : x;
        int vk=static_cast<unsigned char>(scene.rgb[y*width*3+channel]);
        peak=std::max(peak,std::abs(gl-vk));
        if (peak>2)
            throw std::runtime_error("Panel mismatch at "+std::to_string(x/3)+","+std::to_string(y)+
                                     " GL "+std::to_string(gl)+" Vulkan "+std::to_string(vk));
    }
    if (!bgra) animated(scene);
    std::cout<<"PASS PanelOp vs GL "<<(bgra?"BGRA":"RGBA")<<", largest channel difference "<<peak<<"/255\n";
    oracle::compare(scene,bgra);
}

int main(int argc,char** argv) try {
    if (argc!=2) throw std::runtime_error("Expected shader directory");
    for (bool bgra:{false,true}) compare(argv[1],bgra);
} catch (const std::exception& e) {
    std::cerr<<e.what()<<'\n';
    return 1;
}
