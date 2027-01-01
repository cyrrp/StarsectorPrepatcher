#pragma once
#include "pilot_stream.hpp"
#include <algorithm>
#include <array>
#include <atomic>
#include <bit>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#ifdef _WIN32
#include <mmsystem.h>
#include <thread>
#else
#include <dlfcn.h>
#endif

// The device and mute button belong to the window. All mixing belongs to RC10.
struct PilotAudio {
    PilotAudio() = default;
    void connect(const char* path) {
        auto channel=std::make_unique<PilotStream>();
        channel->connect(path);
        if (!opened) { open(); opened=true; }
        char request=device ? ahead : 0;
        if (!channel->write(&request,1,false)) throw std::runtime_error("Audio handoff");
        std::lock_guard lock(gate);
        stream=std::move(channel);
        received=used=0;
        fade=0;
        primed=false;
        std::cerr<<"RC10 output="<<(device!=0)<<"\n";
    }

    void mute(bool value) { muted.store(value); }

    PilotAudio(const PilotAudio&) = delete;
    PilotAudio& operator=(const PilotAudio&) = delete;
    ~PilotAudio() {
#ifdef _WIN32
        if (pump.joinable()) {
            pump.request_stop();
            SetEvent(ready);
            pump.join();
        }
        release();
        if (ready) CloseHandle(ready);
#else
        if (device) { close(device); quit(audio); }
        if (lib) dlclose(lib);
#endif
    }

private:
    static constexpr int rate=48000, block=rate/100, ahead=5;
    std::mutex gate;
    std::unique_ptr<PilotStream> stream;
    std::atomic<bool> muted{};
    int fade=0;
    bool opened=false, primed=false;
    static constexpr size_t packet=block*2*sizeof(float);
    std::array<char,packet*ahead> pending{};
    size_t received=0, used=0;

    void replenish() {
        char credit=char(used/packet);
        if (credit && stream->write(&credit,1,true)) used%=packet;
    }

    // Each credit requests another 10 ms of stereo, independent of the render
    // loop. Neither a slow owner nor an incomplete read can block the device.
    void mix(float* out,int frames) {
        size_t bytes=frames*2*sizeof(float);
        std::memset(out,0,bytes);
        std::unique_lock lock(gate,std::try_to_lock);
        if (!lock || !stream) return;
        try {
            // Retry even if the device has drained all previously requested blocks.
            if (used>=packet) replenish();
            while (received<pending.size()) {
                int n=stream->read(pending.data()+received,pending.size()-received);
                if (n<=0) break;
                received+=n;
            }
            if (!primed && received>=packet*(ahead-1)) primed=true;
            if (!primed || received<bytes) {
                primed=false;
                fade=0;
                return;
            }
            std::memcpy(out,pending.data(),bytes);
            received-=bytes;
            std::memmove(pending.data(),pending.data()+bytes,received);
            used+=bytes;
            replenish();
        } catch (const std::system_error&) {
            // The next owner brings a new channel.
            stream.reset();
            return;
        }
        constexpr int ramp=rate/400;
        int direction=muted.load() ? -1 : 1;
        for (int i=0;i<frames;++i) {
            fade=std::clamp(fade+direction,0,ramp);
            float gain=float(fade)/ramp;
            *out++*=gain;
            *out++*=gain;
        }
    }

#ifdef _WIN32
    static constexpr int blocks=6;
    HWAVEOUT device{};
    HANDLE ready{};
    std::jthread pump;
    std::array<WAVEHDR,blocks> buffers{};
    std::array<std::array<int16_t,block*2>,blocks> pcm{};
    void release() {
        if (!device) return;
        waveOutReset(device);
        for (auto& b:buffers) if (b.dwFlags&WHDR_PREPARED) waveOutUnprepareHeader(device,&b,sizeof b);
        waveOutClose(device);
        device=nullptr;
    }
#else
    // Stable SDL2 audio ABI. No SDL headers, linker dependency, video or event loop.
    struct Spec {
        int frequency;
        uint16_t format;
        uint8_t channels, silence;
        uint16_t samples, padding;
        uint32_t size;
        void (*fill)(void*, uint8_t*, int);
        void* context;
    };
    static constexpr int audio = 0x10;
    void* lib = dlopen("libSDL2-2.0.so.0", RTLD_LOCAL | RTLD_NOW);
    uint32_t device{};
    void (*close)(uint32_t){};
    void (*quit)(uint32_t){};

    static void callback(void* self, uint8_t* bytes, int size) {
        static_cast<PilotAudio*>(self)->mix(reinterpret_cast<float*>(bytes), size/8);
    }
#endif

    void open() {
#ifdef _WIN32
        ready = CreateEventW(nullptr,FALSE,FALSE,nullptr);
        WAVEFORMATEX format{WAVE_FORMAT_PCM,2,rate,rate*4,4,16,0};
        if (!ready || waveOutOpen(&device,WAVE_MAPPER,&format,reinterpret_cast<DWORD_PTR>(ready),
                                  0,CALLBACK_EVENT)!=MMSYSERR_NOERROR) return;
        for (size_t i=0;i<buffers.size();++i) {
            auto& header=buffers[i];
            header.lpData=reinterpret_cast<char*>(pcm[i].data());
            header.dwBufferLength=sizeof(pcm[i]);
            if (waveOutPrepareHeader(device,&header,sizeof header)!=MMSYSERR_NOERROR) {
                release();
                return;
            }
        }
        pump=std::jthread([this](std::stop_token stop) {
            std::array<float,block*2> samples;
            size_t next=0;
            while (!stop.stop_requested()) {
                // A notification can cover several completed buffers, including a wrap.
                for (size_t n=0; n<buffers.size(); ++n) {
                    auto& h=buffers[next];
                    if (h.dwFlags & WHDR_INQUEUE) break;
                    mix(samples.data(),block);
                    auto dst=reinterpret_cast<int16_t*>(h.lpData);
                    for (float v:samples) *dst++=int16_t(std::clamp(v,-1.f,1.f)*32767);
                    if (waveOutWrite(device,&h,sizeof h)!=MMSYSERR_NOERROR) return;
                    next=(next+1)%buffers.size();
                }
                WaitForSingleObject(ready,100);
            }
        });
#else
        if (!lib) return;
        auto init = reinterpret_cast<int (*)(uint32_t)>(dlsym(lib, "SDL_InitSubSystem"));
        auto open = reinterpret_cast<uint32_t (*)(const char*, int, const Spec*, Spec*, int)>(
                dlsym(lib, "SDL_OpenAudioDevice"));
        auto start = reinterpret_cast<void (*)(uint32_t, int)>(dlsym(lib, "SDL_PauseAudioDevice"));
        close = reinterpret_cast<decltype(close)>(dlsym(lib, "SDL_CloseAudioDevice"));
        quit = reinterpret_cast<decltype(quit)>(dlsym(lib, "SDL_QuitSubSystem"));
        if (!init || !open || !start || !close || !quit) return;
        if (init(audio) != 0) return;
        Spec spec{rate, std::endian::native == std::endian::little ? 0x8120 : 0x9120,
                2, 0, 512, 0, 0, callback, this}; // native interleaved F32 stereo
        device = open(nullptr, 0, &spec, nullptr, 0);
        if (device) start(device, 0);
        else quit(audio);
#endif
    }
};
