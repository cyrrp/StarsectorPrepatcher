#include "LegacyLayer.h"
#include "gl_wire.hpp"
#define GL_GLEXT_PROTOTYPES 1
#include <GL/gl.h>
#include <GL/glext.h>
#include <memory>
#include <string>
#include <utility>

// Linux EGL 1.5 ABI. No dependency on an X server, WSI window, or GL code in the simulation.
extern "C" {
using EGLBoolean = unsigned int;
using EGLFun = void(*)();
EGLFun eglGetProcAddress(const char*);
void* eglGetPlatformDisplay(unsigned int, void*, const intptr_t*);
EGLBoolean eglInitialize(void*, int*, int*);
EGLBoolean eglBindAPI(unsigned int);
void* eglCreateContext(void*, void*, void*, const int*);
EGLBoolean eglMakeCurrent(void*, void*, void*, void*);
EGLBoolean eglDestroyContext(void*, void*);
EGLBoolean eglTerminate(void*);
int eglGetError();
}

namespace {
using namespace glbridge;
void glcheck(const char* label) {
    if (auto e = glGetError()) throw std::runtime_error(std::string(label)+" GL error "+std::to_string(e));
}
void eglcheck(bool ok, const char* label) {
    if (!ok) throw std::runtime_error(std::string(label)+" EGL error "+std::to_string(eglGetError()));
}
template<class T> T proc(const char* name) {
    auto p = reinterpret_cast<T>(eglGetProcAddress(name));
    if (!p) throw std::runtime_error(std::string("missing ")+name);
    return p;
}
bool extension(const char* name) {
    int n = 0;
    glGetIntegerv(GL_NUM_EXTENSIONS, &n);
    for (int i=0; i<n; ++i)
        if (!std::strcmp(reinterpret_cast<const char*>(glGetStringi(GL_EXTENSIONS,i)), name)) return true;
    return false;
}

class Host {
    Channel peer;
    Device id{};
    void *display{}, *context{};
    GLuint object{}, texture{}, fbo{}, ready{}, painted{}, depth{};
    PFNGLWAITSEMAPHOREEXTPROC wait{};
    PFNGLSIGNALSEMAPHOREEXTPROC signal{};
    uint64_t sequence{};
    bool painting{};

    void openDisplay(int index) {
        auto query = proc<EGLBoolean(*)(int,void**,int*)>("eglQueryDevicesEXT");
        void* devices[16]{};
        int count = 0;
        eglcheck(query(16,devices,&count), "query devices");
        require(index>=0 && index<count, "no such EGL device");
        constexpr unsigned platformDevice=0x313f, openGL=0x30a2;
        display = eglGetPlatformDisplay(platformDevice,devices[index],nullptr);
        eglcheck(display && eglInitialize(display,nullptr,nullptr),"initialize display");
        eglcheck(eglBindAPI(openGL),"bind OpenGL");
        // Request a surfaceless, configless desktop GL 4.5 compatibility context.
        int attributes[]={0x3098,4,0x30fb,5,0x30fd,2,0x3038};
        context = eglCreateContext(display,nullptr,nullptr,attributes);
        eglcheck(context && eglMakeCurrent(display,nullptr,nullptr,context),"current GL context");
        int profile=0;
        glGetIntegerv(GL_CONTEXT_PROFILE_MASK,&profile);
        require(profile & GL_CONTEXT_COMPATIBILITY_PROFILE_BIT,"GL compatibility context required");
        require(extension("GL_EXT_memory_object") && extension("GL_EXT_memory_object_fd") &&
                extension("GL_EXT_semaphore") && extension("GL_EXT_semaphore_fd"),"GL layer needs external memory and semaphore FD");
        glcheck("GL capabilities");
    }

    GLuint importSemaphore(int& handle) {
        GLuint sem=0;
        proc<PFNGLGENSEMAPHORESEXTPROC>("glGenSemaphoresEXT")(1,&sem);
        glcheck("create GL semaphore");
        proc<PFNGLIMPORTSEMAPHOREFDEXTPROC>("glImportSemaphoreFdEXT")(sem,GL_HANDLE_TYPE_OPAQUE_FD_EXT,std::exchange(handle,-1));
        glcheck("import GL semaphore");
        return sem;
    }

public:
    jint size[2]{};
    void open(int fd, int index) {
        peer.attach(fd);
        openDisplay(index);
        int n=0;
        glGetIntegerv(GL_NUM_DEVICE_UUIDS_EXT,&n);
        require(n==1,"ambiguous GL device UUID");
        proc<PFNGLGETUNSIGNEDBYTEI_VEXTPROC>("glGetUnsignedBytei_vEXT")(GL_DEVICE_UUID_EXT,0,id.gpu.data());
        proc<PFNGLGETUNSIGNEDBYTEVEXTPROC>("glGetUnsignedBytevEXT")(GL_DRIVER_UUID_EXT,id.driver.data());
        glcheck("GL UUID");
        require(peer.send(id),"send GL device");
        Offer offer{};
        Handles files;
        uint64_t marker{};
        auto data=std::as_writable_bytes(std::span{&offer,1});
        require(peer.receive(marker,15000,data,&files)==int(data.size()) && !marker,"Vulkan offer unavailable");
        wait=proc<PFNGLWAITSEMAPHOREEXTPROC>("glWaitSemaphoreEXT");
        signal=proc<PFNGLSIGNALSEMAPHOREEXTPROC>("glSignalSemaphoreEXT");
        install(offer,files);
    }

    void install(const Offer& offer, Handles& files) {
        require(offer.id==id && offer.width && offer.height && offer.bytes && files.fd[0]>=0,"incompatible layer");
        if (fbo) {
            // Previous GL work completed before the frame reply. Keep the context and widget resources.
            glDeleteFramebuffers(1,&fbo);
            glDeleteRenderbuffers(1,&depth);
            glDeleteTextures(1,&texture);
            proc<PFNGLDELETEMEMORYOBJECTSEXTPROC>("glDeleteMemoryObjectsEXT")(1,&object);
            GLuint semaphores[]{ready,painted};
            proc<PFNGLDELETESEMAPHORESEXTPROC>("glDeleteSemaphoresEXT")(2,semaphores);
            glcheck("GL surface release");
        }
        size[0]=offer.width;
        size[1]=offer.height;
        ready=importSemaphore(files.fd[1]);
        painted=importSemaphore(files.fd[2]);
        proc<PFNGLCREATEMEMORYOBJECTSEXTPROC>("glCreateMemoryObjectsEXT")(1,&object);
        GLint yes=GL_TRUE;
        proc<PFNGLMEMORYOBJECTPARAMETERIVEXTPROC>("glMemoryObjectParameterivEXT")(object,GL_DEDICATED_MEMORY_OBJECT_EXT,&yes);
        glcheck("GL dedicated");
        proc<PFNGLIMPORTMEMORYFDEXTPROC>("glImportMemoryFdEXT")(object,offer.bytes,GL_HANDLE_TYPE_OPAQUE_FD_EXT,
                                                               std::exchange(files.fd[0],-1));
        glcheck("GL memory import");
        glCreateTextures(GL_TEXTURE_2D,1,&texture);
        glTextureParameteri(texture,GL_TEXTURE_TILING_EXT,GL_OPTIMAL_TILING_EXT);
        proc<PFNGLTEXTURESTORAGEMEM2DEXTPROC>("glTextureStorageMem2DEXT")(texture,1,GL_RGBA8,size[0],size[1],object,0);
        glcheck("GL texture import");
        glCreateFramebuffers(1,&fbo);
        glNamedFramebufferTexture(fbo,GL_COLOR_ATTACHMENT0,texture,0);
        glCreateRenderbuffers(1,&depth);
        glNamedRenderbufferStorage(depth,GL_DEPTH24_STENCIL8,size[0],size[1]);
        glNamedFramebufferRenderbuffer(fbo,GL_DEPTH_STENCIL_ATTACHMENT,GL_RENDERBUFFER,depth);
        glcheck("GL attachments");
        require(glCheckNamedFramebufferStatus(fbo,GL_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE,"incomplete FBO");
        require(peer.send(Reply{}),"Vulkan disconnected at import");
    }

    int begin(std::span<std::byte> bytes) {
        require(!painting,"unpaired layer begin");
        if (!sequence && !peer.send(Reply{0,1})) return -1;
        uint64_t number{};
        int n;
        for (;;) {
            Handles files;
            n=peer.receive(number,-1,bytes,&files);
            if (n<0) return -1;
            if (number) {
                require(files.fd[0]<0,"unexpected layer descriptors");
                break;
            }
            Offer offer{};
            require(n==int(sizeof offer),"malformed replacement surface");
            std::memcpy(&offer,bytes.data(),sizeof offer);
            install(offer,files);
        }
        require(number==++sequence,"unexpected layer sequence");
        const GLenum dest=GL_LAYOUT_COLOR_ATTACHMENT_EXT;
        wait(ready,0,nullptr,1,&texture,&dest);
        glBindFramebuffer(GL_FRAMEBUFFER,fbo);
        glViewport(0,0,size[0],size[1]);
        glPushAttrib(GL_SCISSOR_BIT|GL_DEPTH_BUFFER_BIT|GL_STENCIL_BUFFER_BIT);
        glDisable(GL_SCISSOR_TEST);
        glDepthMask(GL_TRUE);
        glStencilMask(~0u);
        glClearDepth(1);
        glClearStencil(0);
        glClear(GL_DEPTH_BUFFER_BIT|GL_STENCIL_BUFFER_BIT);
        glPopAttrib();
        glcheck("GL begin");
        painting=true;
        return n;
    }

    bool end(uint64_t mask) {
        require(painting,"unpaired layer end");
        glcheck("legacy callback");
        glBindFramebuffer(GL_FRAMEBUFFER,0);
        const GLenum src=GL_LAYOUT_SHADER_READ_ONLY_EXT;
        signal(painted,0,nullptr,1,&texture,&src);
        glcheck("GL release");
        // Only acknowledge completed GPU work. A dying GL process cannot strand a Vulkan wait.
        GLsync done=glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE,0);
        require(done,"GL fence");
        GLenum rc=glClientWaitSync(done,GL_SYNC_FLUSH_COMMANDS_BIT,2'000'000'000ULL);
        glDeleteSync(done);
        glcheck("GL fence wait");
        require(rc==GL_ALREADY_SIGNALED || rc==GL_CONDITION_SATISFIED,"GL release timeout");
        painting=false;
        return peer.send(Reply{sequence,mask});
    }

    ~Host() {
        peer.close();
        // This is a private, unshared context. Destroying it releases all imported objects,
        // including partially initialized resources and interrupted callback state.
        if (context) {
            eglMakeCurrent(display,nullptr,nullptr,nullptr);
            eglDestroyContext(display,context);
        }
        if (display) eglTerminate(display);
    }
};
thread_local Host* current=nullptr;
void fail(JNIEnv* env, const std::exception& e) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"),e.what());
}
}

JNIEXPORT void JNICALL Java_LegacyLayer_open0(JNIEnv* env,jclass,jint fd,jint index) try {
    glbridge::require(!current,"invalid display registration");
    auto host=std::make_unique<Host>();
    host->open(fd,index);
    current=host.release();
} catch (const std::exception& e) { fail(env,e); }

JNIEXPORT jint JNICALL Java_LegacyLayer_begin0(JNIEnv* env,jclass,jobject buffer,jintArray size) try {
    glbridge::require(size && env->GetArrayLength(size)==2,"invalid layer dimensions");
    glbridge::require(current && buffer && env->GetDirectBufferCapacity(buffer)==glbridge::maxBytes,"invalid packet buffer");
    auto p=static_cast<std::byte*>(env->GetDirectBufferAddress(buffer));
    glbridge::require(p,"missing packet buffer");
    int n=current->begin({p,glbridge::maxBytes});
    if (n>=0) env->SetIntArrayRegion(size,0,2,current->size);
    return n;
} catch (const std::exception& e) { fail(env,e); return -1; }

JNIEXPORT jboolean JNICALL Java_LegacyLayer_end0(JNIEnv* env,jclass,jlong mask) try {
    glbridge::require(current,"no current display");
    return current->end(mask);
} catch (const std::exception& e) { fail(env,e); return false; }

JNIEXPORT void JNICALL Java_LegacyLayer_close0(JNIEnv*,jclass) { delete std::exchange(current,nullptr); }
