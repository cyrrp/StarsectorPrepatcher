#ifdef _WIN32
#include <windows.h>
#endif
#include <GL/gl.h>
#include <jni.h>
#include <bit>
#include <cstdint>
#include <cstring>

static_assert(std::endian::native == std::endian::little && sizeof(jlong)==8);

// Arguments follow a one-byte opcode and may start at any byte offset.
template<class T> static T readArg(const unsigned char* ptr) {
    T value;
    std::memcpy(&value,ptr,sizeof value);
    return value;
}

// Stop before the next buffered, stack-managed or extended command so that
// the LWJGL player can continue on the same thread and GL context.
extern "C" JNIEXPORT jint JNICALL Java_PanelRenderer_play(
        JNIEnv* env,jclass,jobject buffer,jint start,jint end,jobject textures) {
    auto bytes=static_cast<const unsigned char*>(env->GetDirectBufferAddress(buffer));
    auto ids=static_cast<const jint*>(env->GetDirectBufferAddress(textures));
    auto count=env->GetDirectBufferCapacity(textures);
    if (!bytes || !ids || start<0 || end<start || end>env->GetDirectBufferCapacity(buffer)) return -1;
    int i=start;
    while (i<end) {
        auto p=bytes+i;
        switch (*p) {
            #include "panel-cases.inc"
            default: return i;
        }
    }
    return i;
}
