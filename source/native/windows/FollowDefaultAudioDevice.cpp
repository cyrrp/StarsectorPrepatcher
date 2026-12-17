// Build for Windows x64 with the JDK and OpenAL Soft development headers.
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <jni.h>
#include <AL/alext.h>
#include <atomic>

#define HOOK(name) Java_com_fs_starfarer_api_StarsectorPrepatcherAudio_##name

namespace {
constexpr ALCenum changed = ALC_EVENT_TYPE_DEFAULT_DEVICE_CHANGED_SOFT;
constexpr ALenum stopOnDisconnect = 0x19AB; // AL_SOFTX_hold_on_disconnect
std::atomic_bool pending{false};
LPALCGETCURRENTCONTEXT current;
LPALCGETCONTEXTSDEVICE deviceFor;
LPALCGETINTEGERV getInteger;
LPALCGETSTRING getString;
LPALISEXTENSIONPRESENT hasExtension;
LPALDISABLE disable;
LPALCREOPENDEVICESOFT reopen;
LPALCEVENTCALLBACKSOFT setCallback;
LPALCEVENTCONTROLSOFT eventControl;

// OpenAL dispatches on its own thread. Never enter Java or reopen a device from here.
void ALC_APIENTRY notify(ALCenum event, ALCenum type, ALCdevice*, ALCsizei, const ALCchar*, void*) noexcept {
    if (event == changed && type == ALC_PLAYBACK_DEVICE_SOFT)
        pending.store(true);
}

template<class T> bool bind(HMODULE dll, const char* name, T& proc) {
    proc = reinterpret_cast<T>(GetProcAddress(dll, name));
    return proc != nullptr;
}
}

// Both modules are loaded by the system loader for the lifetime of the JVM.
// Calls into this bridge are serialized with AL.destroy by the Java hooks.
extern "C" JNIEXPORT jboolean JNICALL HOOK(prepare)(JNIEnv*, jclass) {
    auto dll = GetModuleHandleW(L"StarsectorPrepatcherOpenAL.dll");
    LPALCGETPROCADDRESS lookup;
    if (!dll || !bind(dll, "alcGetProcAddress", lookup)
        || !bind(dll, "alcGetCurrentContext", current)
        || !bind(dll, "alcGetContextsDevice", deviceFor)
        || !bind(dll, "alcGetIntegerv", getInteger)
        || !bind(dll, "alcGetString", getString)
        || !bind(dll, "alIsExtensionPresent", hasExtension)
        || !bind(dll, "alDisable", disable)) return JNI_FALSE;

    // Initialize the backend before querying event support.
    getString(nullptr, ALC_ALL_DEVICES_SPECIFIER);
    auto supported = reinterpret_cast<LPALCEVENTISSUPPORTEDSOFT>(lookup(nullptr, "alcEventIsSupportedSOFT"));
    reopen = reinterpret_cast<LPALCREOPENDEVICESOFT>(lookup(nullptr, "alcReopenDeviceSOFT"));
    setCallback = reinterpret_cast<LPALCEVENTCALLBACKSOFT>(lookup(nullptr, "alcEventCallbackSOFT"));
    eventControl = reinterpret_cast<LPALCEVENTCONTROLSOFT>(lookup(nullptr, "alcEventControlSOFT"));
    if (!supported || !reopen || !setCallback || !eventControl
        || supported(changed, ALC_PLAYBACK_DEVICE_SOFT) != ALC_EVENT_SUPPORTED_SOFT) return JNI_FALSE;
    pending.store(false);
    setCallback(notify, nullptr);
    if (eventControl(1, &changed, ALC_TRUE)) return JNI_TRUE;
    setCallback(nullptr, nullptr);
    return JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL HOOK(attach)(JNIEnv*, jclass) {
    if (!current()) return JNI_FALSE;
    if (hasExtension("AL_SOFTX_hold_on_disconnect")) disable(stopOnDisconnect);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jint JNICALL HOOK(update)(JNIEnv*, jclass) {
    auto context = current();
    if (!context) return 0;
    auto device = deviceFor(context);
    if (!device) return 0;
    ALCint connected = ALC_TRUE;
    getInteger(device, ALC_CONNECTED, 1, &connected);
    if (!pending.exchange(false) && connected) return 0;
    getString(nullptr, ALC_ALL_DEVICES_SPECIFIER);
    if (reopen(device, nullptr, nullptr)) {
        // A backend change can succeed even when starting its playback stream failed.
        connected = ALC_FALSE;
        getInteger(device, ALC_CONNECTED, 1, &connected);
        if (connected) return 1;
    }
    pending.store(true);
    return -1;
}

extern "C" JNIEXPORT void JNICALL HOOK(detach)(JNIEnv*, jclass) {
    eventControl(1, &changed, ALC_FALSE);
    setCallback(nullptr, nullptr);
}
