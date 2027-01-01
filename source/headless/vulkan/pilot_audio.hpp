#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <bit>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <span>
#include <stdexcept>
#include <string>
#include <unordered_map>
#ifdef _WIN32
#include <windows.h>
#include <mmsystem.h>
#include <thread>
#include "pilot_openal.hpp"
#else
#include <dlfcn.h>
#endif
#include <vector>

// Construct only for the pilot session. All public calls belong to the client thread.
struct PilotAudio {
    PilotAudio() = default;
    void open(unsigned count) {
        if (!voices.empty() || !count) return;
        voices.resize(count);
#ifdef _WIN32
        if (!mixer.open(rate,count)) {
            std::cerr<<"Prepatcher OpenAL unavailable, pilot audio disabled\n";
            return;
        }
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
    bool available() const { return device != 0; }
    void listener(float x,float y) { camera.store({x,y}); }

    void frame(unsigned step) { tick.store(step); }
    void reset(bool newOwner) {
        if (newOwner) aliases.clear();
        building={};
        publishLoops();
        gate.fetch_add(2);
    }

    // Only the aliases belong to the sender. PCM and OpenAL buffers live with the window.
    void effect(uint32_t id, const std::string& name, unsigned hz, std::span<const char> pcm,
                float pitch, float gain, float x, float y, unsigned channel=0) {
        if (!id || !(pitch>0 && gain>0)) throw std::runtime_error("Invalid sound event");
        if (!name.empty()) {
            if (hz<8000 || hz>96000 || pcm.empty() || pcm.size()%2 || pcm.size()>(1u<<20))
                throw std::runtime_error("Invalid sound sample");
            auto [it,fresh]=clips.try_emplace(name);
            auto& clip=it->second;
            if (fresh && device) {
#ifdef _WIN32
                clip.buffer=mixer.upload(hz,pcm);
#else
                clip.hz=hz;
                clip.data.resize(pcm.size()/2);
                std::memcpy(clip.data.data(),pcm.data(),pcm.size());
#endif
            }
            if (!aliases.emplace(id,&clip).second) throw std::runtime_error("Duplicate sound ID");
        }
        const auto& clip=*aliases.at(id);
        auto [cx,cy]=camera.load();
        float dx=x-cx, dy=y-cy;
        float d2=dx*dx+dy*dy;
        if (!device || muted || paused || d2>1800.f*1800) return;
#ifdef _WIN32
        if (!clip.buffer) return;
        Voice v{clip.buffer,pitch,gain,x,y,gate.load()};
#else
        // CombatState listens 200 units above the viewport. CombatMain sets linear rolloff.
        float distance=std::sqrt(d2+200.f*200);
        float right=.5f+.5f*dx/distance;
        float volume=std::min(1.f,gain*(2500.f-distance)/(2500.f-200.f));
        Voice v{clip.data.data(),clip.data.size(),0,
            std::clamp(pitch,.01f,8.f)*clip.hz/rate,volume*std::sqrt(1-right),volume*std::sqrt(right),gate.load()};
#endif
        if (channel) {
            building.at(channel-1)=v;
            return;
        }
        auto w=written.load(std::memory_order_relaxed);
        if (w-consumed.load(std::memory_order_acquire)>=queue.size()) return;
        queue[w%queue.size()]=v;
        written.store(w+1,std::memory_order_release);
    }

    // Only the most recent complete set matters. The audio callback never waits for a writer.
    static constexpr unsigned channels=10;
    void publishLoops() {
        std::lock_guard lock(loopLock);
        pending=building;
        updated=true;
        building={};
    }
    void mute(bool value) { set(muted, value); }
    void pause(bool value) { set(paused, value); }

private:
    static constexpr int rate = 48000;
    std::atomic<std::array<float,2>> camera{};
#ifdef _WIN32
    PilotOpenAL mixer;
    using Voice=PilotOpenAL::Voice;
    struct Clip { unsigned buffer{}; };
    // WinMM can return several headers at once, up to 40 ms apart on the test laptop.
    // Keep 60 ms available without coarsening the 10 ms mixer cadence.
    static constexpr int block=rate/100, blocks=6;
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

    struct Clip { unsigned hz{}; std::vector<int16_t> data; };
    struct Voice {
        const int16_t* p{};
        size_t length{};
        double position{};
        float step{}, l{}, r{};
        unsigned epoch{};
    };
#endif
    std::unordered_map<std::string,Clip> clips;
    std::unordered_map<unsigned,const Clip*> aliases;
    struct Slot {
        Voice voice{};
        uint64_t after{};
        bool loop{};
    };
    struct Loop {
        Slot* slot{};
        float fade{};
    };
    std::vector<Slot> voices;
    std::array<Loop,channels> loops{};
    std::atomic<unsigned> tick{};
    uint64_t step{}, lastClaim{};
    size_t cursor{};
    std::array<Voice,128> queue{};
    std::atomic<unsigned> written{}, consumed{};
    bool paused{}, muted{};
    std::atomic<unsigned> gate{};
    unsigned seen{};
    using Targets = std::array<Voice,channels>;
    Targets building{}, pending{}, targets{};
    std::mutex loopLock;
    bool updated{};
    int age{};

    // Drop old triggers even if a pause/resume pair occurs between callbacks.
    void set(bool& state, bool value) {
        if (state == value) return;
        state = value;
        gate.store(((gate.load() + 2u) & ~1u) | unsigned(paused || muted));
    }
    void updateTargets(int frames) {
        {
            std::unique_lock lock(loopLock,std::try_to_lock);
            if (lock && updated) {
                targets=pending;
                updated=false;
                age=0;
            }
        }
        // The input watchdog may freeze the host with no further snapshots.
        age=std::min(age+frames,rate);
    }
    // sound.new scans N-1 entries from a moving cursor and reserves new sources for four advances.
    Slot* acquire(bool loop) {
        for (size_t j=0; j+1<voices.size(); ++j) {
            auto i=(cursor+j)%voices.size();
            auto& s=voices[i];
            if (s.loop || s.after>step) continue;
#ifdef _WIN32
            if (s.voice.id && mixer.busy(i)) continue;
#else
            if (s.voice.p) continue;
#endif
            s.loop=loop;
            s.after=lastClaim=step+4;
            return &s;
        }
        return nullptr;
    }
    void prepare(int frames, unsigned current) {
        auto now=tick.load();
        if (now>step && lastClaim>step) cursor=(cursor+std::min<uint64_t>(now-step,lastClaim-step))%voices.size();
        step=now;
        updateTargets(frames);
        for (size_t i=0; i<channels; ++i) {
            const auto& want=targets[i];
            if (want.epoch!=current || age>=rate) continue;
            auto& loop=loops[i];
#ifdef _WIN32
            if (!want.id || (loop.slot && loop.slot->voice.id==want.id)) continue;
#else
            if (!want.p || (loop.slot && loop.slot->voice.p==want.p)) continue;
#endif
            if (!loop.slot) loop.slot=acquire(true);
            if (!loop.slot) continue;
            loop.slot->voice=want;
            loop.fade=.001f;
#ifdef _WIN32
            mixer.start(loop.slot-voices.data(),want,true);
#endif
        }
    }
#ifndef _WIN32
    static void callback(void* self, uint8_t* bytes, int size) {
        static_cast<PilotAudio*>(self)->mix(reinterpret_cast<float*>(bytes), size/8);
    }
#endif

    void mix(float* out, int frames) {
        std::fill_n(out, 2*frames, 0.f);
        auto r=consumed.load(std::memory_order_relaxed), w=written.load(std::memory_order_acquire);
        unsigned current = gate.load();
        std::array<float,2*(rate/400)> tail;
        int n=0;
        if (current != seen) {
            // End the old waveform at zero, even for mute/unmute between two callbacks.
            // The closed epoch cannot start a pending engine or consume a queued shot.
            if (!(seen & 1u)) {
                n=std::min(frames,rate/400);
                std::fill_n(tail.data(),2*n,0.f);
                render(tail.data(),n,seen|1u);
            }
            seen = current;
#ifdef _WIN32
            mixer.clear();
#endif
            std::fill(voices.begin(),voices.end(),Slot{});
            loops={};
            step=lastClaim=cursor=0;
        }
        if (!(current & 1u)) prepare(frames,current);
        while (r!=w) {
            const auto& request=queue[r++%queue.size()];
            if (request.epoch==current) if (auto* slot=acquire(false)) {
                slot->voice=request;
#ifdef _WIN32
                mixer.start(slot-voices.data(),request,false);
#endif
            }
        }
        consumed.store(r,std::memory_order_release);
        if (!(current & 1u)) render(out,frames,current);
        for (int i=0; i<n; ++i) {
            float gain=float(n-i-1)/n;
            out[2*i]+=tail[2*i]*gain;
            out[2*i+1]+=tail[2*i+1]*gain;
        }
#ifndef _WIN32
        if (!(current & 1u))
            for (int i=0; i<2*n; ++i) out[i]=std::clamp(out[i],-.96f,.96f);
#endif
    }

    void render(float* out, int frames, unsigned current) {
        for (size_t i=0; i<channels; ++i) {
            auto& loop=loops[i];
            if (!loop.slot) continue;
            const auto& want=targets[i];
            auto& v=loop.slot->voice;
            bool active=want.epoch==current && age<rate;
#ifdef _WIN32
            bool on=active && want.id;
            if (on) v=want;
            auto index=loop.slot-voices.data();
            loop.fade=std::clamp(loop.fade+(on ? 2.f : -2.f)*frames/rate,0.f,1.f);
            if (!loop.fade) mixer.stop(index);
            else mixer.update(index,v,loop.fade);
#else
            bool on=active && want.p;
            float dl=on ? (want.l-v.l)/frames : 0, dr=on ? (want.r-v.r)/frames : 0;
            if (on) v.step=want.step;
            for (int j=0; j<frames; ++j) {
                loop.fade=std::clamp(loop.fade+(on ? 2.f : -2.f)/rate,0.f,1.f);
                if (!loop.fade) break;
                auto k=size_t(v.position);
                float y=v.p[k+1==v.length ? 0 : k+1];
                float x=std::lerp(float(v.p[k]),y,float(v.position-k))*loop.fade/32768.f;
                v.l+=dl;
                v.r+=dr;
                out[2*j]+=v.l*x;
                out[2*j+1]+=v.r*x;
                v.position+=v.step;
                if (v.position>=v.length) v.position=std::fmod(v.position,double(v.length));
            }
#endif
            if (!loop.fade) {
                v={};
                loop.slot->loop=false;
                loop={};
            }
        }
#ifdef _WIN32
        auto [x,y]=camera.load();
        mixer.render(out,frames,x,y);
#else
        for (auto& slot : voices) if (!slot.loop && slot.voice.p) {
            auto& v=slot.voice;
            for (int i=0; i<frames; ++i) {
                auto k=size_t(v.position);
                float y=k+1<v.length ? v.p[k+1] : 0;
                float x=std::lerp(float(v.p[k]),y,float(v.position-k))/32768.f;
                out[2*i]+=v.l*x;
                out[2*i+1]+=v.r*x;
                v.position+=v.step;
                if (v.position>=v.length) { v.p=nullptr; break; }
            }
        }
        for (int i = 0; i < 2*frames; ++i) out[i] = std::clamp(out[i], -.96f, .96f);
#endif
    }
};
