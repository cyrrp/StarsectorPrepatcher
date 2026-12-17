// Standalone silent hardware test. Does not change the default Windows endpoint.
#include "FollowDefaultAudioDevice.cpp"
#ifdef NDEBUG
#error AudioDeviceSmoke requires active assertions
#endif
#include <cassert>
#include <cstdio>
#include <cstring>

int main() {
    HMODULE dll = LoadLibraryW(L".\\StarsectorPrepatcherOpenAL.dll");
    assert(dll && HOOK(prepare)(nullptr, nullptr));
#define LOAD(name) decltype(&name) fn_##name; assert(bind(dll, #name, fn_##name))
    LOAD(alcOpenDevice); LOAD(alcCreateContext); LOAD(alcMakeContextCurrent);
    LOAD(alcDestroyContext); LOAD(alcCloseDevice); LOAD(alGenSources);
    LOAD(alGenBuffers); LOAD(alBufferData); LOAD(alSourcei); LOAD(alSourcePlay);
    LOAD(alGetSourcei); LOAD(alDeleteSources); LOAD(alDeleteBuffers); LOAD(alGetError);
    auto device = fn_alcOpenDevice(nullptr);
    assert(device);
    auto context = fn_alcCreateContext(device, nullptr);
    assert(context && fn_alcMakeContextCurrent(context) && HOOK(attach)(nullptr, nullptr));
    ALuint buffer{}, source{};
    ALshort silence[4410]{};
    fn_alGenBuffers(1, &buffer);
    fn_alBufferData(buffer, AL_FORMAT_MONO16, silence, sizeof silence, 44100);
    fn_alGenSources(1, &source);
    fn_alSourcei(source, AL_BUFFER, buffer);
    fn_alSourcei(source, AL_LOOPING, AL_TRUE);
    fn_alSourcePlay(source);
    assert(fn_alGetError() == AL_NO_ERROR);
    auto check = [&]() {
        ALint state{}, attached{};
        fn_alGetSourcei(source, AL_SOURCE_STATE, &state);
        fn_alGetSourcei(source, AL_BUFFER, &attached);
        assert(current() == context && deviceFor(context) == device);
        assert(state == AL_PLAYING && attached == (ALint)buffer && fn_alGetError() == AL_NO_ERROR);
    };
    notify(changed, ALC_CAPTURE_DEVICE_SOFT, nullptr, 0, nullptr, nullptr);
    assert(HOOK(update)(nullptr, nullptr) == 0);
    char original[1024];
    auto name = getString(device, ALC_ALL_DEVICES_SPECIFIER);
    assert(name && strcpy_s(original, name) == 0);
    int switches = 0;
    for (auto list = getString(nullptr, ALC_ALL_DEVICES_SPECIFIER); *list; list += strlen(list)+1) {
        if (strcmp(original, list) && reopen(device, list, nullptr)) {
            assert(strcmp(original, getString(device, ALC_ALL_DEVICES_SPECIFIER)) != 0);
            check();
            ++switches;
            break;
        }
    }
    // Simulate a backend that opens successfully but cannot start its stream.
    auto realReopen = reopen;
    auto realGetInteger = getInteger;
    reopen = [](ALCdevice*, const ALCchar*, const ALCint*) noexcept -> ALCboolean { return ALC_TRUE; };
    getInteger = [](ALCdevice*, ALCenum key, ALCsizei count, ALCint* value) noexcept {
        assert(key == ALC_CONNECTED && count == 1);
        *value = ALC_FALSE;
    };
    notify(changed, ALC_PLAYBACK_DEVICE_SOFT, nullptr, 0, nullptr, nullptr);
    assert(HOOK(update)(nullptr, nullptr) == -1);
    // A second failed attempt and eventual recovery need no further event.
    getInteger = realGetInteger;
    reopen = [](ALCdevice*, const ALCchar*, const ALCint*) noexcept -> ALCboolean { return ALC_FALSE; };
    assert(HOOK(update)(nullptr, nullptr) == -1);
    reopen = realReopen;
    assert(HOOK(update)(nullptr, nullptr) == 1);
    check();
    assert(!strcmp(original, getString(device, ALC_ALL_DEVICES_SPECIFIER)));
    assert(HOOK(update)(nullptr, nullptr) == 0);
    HOOK(detach)(nullptr, nullptr);
    fn_alDeleteSources(1, &source);
    fn_alDeleteBuffers(1, &buffer);
    fn_alcMakeContextCurrent(nullptr);
    fn_alcDestroyContext(context);
    assert(fn_alcCloseDevice(device));
    printf("OK alternate endpoint switches=%d, default restored, context, source and buffer preserved\n", switches);
    if (!switches) {
        fprintf(stderr, "INCOMPLETE: no second playback endpoint was exercised\n");
        return 2;
    }
}
