#pragma once

#include <algorithm>
#include <array>
#include <bit>
#include <cstdlib>
#include <filesystem>
#include <iostream>
#include <span>
#include <vector>
#include <windows.h>
#define AL_ALEXT_PROTOTYPES
#include <AL/alext.h>

// The pilot owns the only OpenAL context in this process. The device is a stereo
// loopback mixer. WinMM remains responsible for delivery and buffer timing.
class PilotOpenAL {
    HMODULE library{};
    ALCdevice* device{};
    ALCcontext* context{};
    bool complete=true;
    template<class T> T entry(const char* name) {
        auto p=library ? GetProcAddress(library,name) : nullptr;
        if (!p) complete=false;
        return std::bit_cast<T>(p);
    }

    static HMODULE load() {
        auto path=_wgetenv(L"SSP_PILOT_OPENAL");
        if (!path || !std::filesystem::path(path).is_absolute()) return nullptr;
        return LoadLibraryExW(path,nullptr,LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_SYSTEM32);
    }

#define PILOT_AL(name) decltype(&::name) name=entry<decltype(&::name)>(#name)
    PILOT_AL(alcLoopbackOpenDeviceSOFT);
    PILOT_AL(alcCreateContext);
    PILOT_AL(alcMakeContextCurrent);
    PILOT_AL(alcRenderSamplesSOFT);
    PILOT_AL(alcDestroyContext);
    PILOT_AL(alcCloseDevice);
    PILOT_AL(alGetError);
    PILOT_AL(alGetString);
    PILOT_AL(alDistanceModel);
    PILOT_AL(alDopplerFactor);
    PILOT_AL(alListener3f);
    PILOT_AL(alGenSources);
    PILOT_AL(alDeleteSources);
    PILOT_AL(alGenBuffers);
    PILOT_AL(alDeleteBuffers);
    PILOT_AL(alBufferData);
    PILOT_AL(alSourcei);
    PILOT_AL(alSourcef);
    PILOT_AL(alSource3f);
    PILOT_AL(alGetSourcei);
    PILOT_AL(alSourcePlay);
    PILOT_AL(alSourceStop);
    PILOT_AL(alSourceStopv);
#undef PILOT_AL

public:
    struct Voice {
        unsigned id{};
        float pitch{}, gain{}, x{}, y{};
        unsigned epoch{};
    };

    PilotOpenAL() : library(load()) {}
    PilotOpenAL(const PilotOpenAL&)=delete;
    PilotOpenAL& operator=(const PilotOpenAL&)=delete;
    ~PilotOpenAL() {
        if (context) {
            if (!sources.empty() && sources.front()) alDeleteSources(sources.size(),sources.data());
            if (!buffers.empty()) alDeleteBuffers(buffers.size(),buffers.data());
            alcMakeContextCurrent(nullptr);
            alcDestroyContext(context);
        }
        if (device) alcCloseDevice(device);
        if (library) FreeLibrary(library);
    }

    bool open(int rate,int count) {
        if (!complete) return false;
        device=alcLoopbackOpenDeviceSOFT(nullptr);
        if (!device) return false;
        const ALCint attrs[]={ALC_FORMAT_CHANNELS_SOFT,ALC_STEREO_SOFT, ALC_FORMAT_TYPE_SOFT,ALC_FLOAT_SOFT,
            ALC_FREQUENCY,rate, ALC_MONO_SOURCES,count, ALC_STEREO_SOURCES,0, 0};
        context=alcCreateContext(device,attrs);
        if (!context || !alcMakeContextCurrent(context)) return false;
        alDistanceModel(AL_LINEAR_DISTANCE_CLAMPED);
        alDopplerFactor(0);
        sources.resize(count);
        alGenSources(count,sources.data());
        if (alGetError()!=AL_NO_ERROR) return false;
        for (auto s:sources) {
            alSourcef(s,AL_REFERENCE_DISTANCE,200);
            alSourcef(s,AL_MAX_DISTANCE,2500);
        }
        if (alGetError()!=AL_NO_ERROR) return false;
        std::cerr<<"Pilot mixer=StarsectorPrepatcherOpenAL "<<alGetString(AL_VERSION)<<" stereo "<<rate<<" Hz\n";
        return true;
    }

    // The client thread defines each buffer once, before publishing its first use.
    // Only the pump modifies sources and advances the mixer.
    unsigned upload(unsigned hz, std::span<const char> pcm) {
        ALuint buffer{};
        alGenBuffers(1,&buffer);
        if (!buffer) return 0;
        buffers.push_back(buffer);
        alBufferData(buffer,AL_FORMAT_MONO16,pcm.data(),pcm.size(),hz);
        return alGetError()==AL_NO_ERROR ? buffer : 0;
    }
    bool busy(unsigned i) {
        ALint state{};
        alGetSourcei(sources[i],AL_SOURCE_STATE,&state);
        return state==AL_PLAYING || state==AL_PAUSED;
    }
    void start(unsigned i,const Voice& v,bool loop) {
        auto s=sources[i];
        if (loop) alSourceStop(s);
        alSourcei(s,AL_LOOPING,loop);
        alSourcei(s,AL_BUFFER,v.id);
        update(i,v,loop ? .001f : 1.f);
        alSourcePlay(s);
    }
    void update(unsigned i,const Voice& v,float fade) {
        auto s=sources[i];
        alSourcef(s,AL_PITCH,v.pitch);
        alSourcef(s,AL_GAIN,v.gain*fade);
        alSource3f(s,AL_POSITION,v.x,v.y,0);
    }
    void stop(unsigned i) { alSourceStop(sources[i]); }
    void render(float* out,int frames,float x,float y) {
        alListener3f(AL_POSITION,x,y,200);
        alcRenderSamplesSOFT(device,out,frames);
    }
    void clear() {
        alSourceStopv(sources.size(),sources.data());
        // Consume OpenAL's source stop tails before opening the next input epoch.
        std::array<float,480*2> discarded;
        alcRenderSamplesSOFT(device,discarded.data(),discarded.size()/2);
    }

private:
    std::vector<ALuint> sources, buffers;
};
