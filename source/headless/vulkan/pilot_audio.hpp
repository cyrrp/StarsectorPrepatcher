#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <bit>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <span>
#include <stdexcept>
#ifdef _WIN32
#include <windows.h>
#include <mmsystem.h>
#include <thread>
#else
#include <dlfcn.h>
#endif
#include <vector>

// Construct only for the pilot session. All public calls belong to the client thread.
struct PilotAudio {
    enum Cue { Phase, Click };

    PilotAudio() {
#ifdef _WIN32
        ready = CreateEventW(nullptr,FALSE,FALSE,nullptr);
        WAVEFORMATEX format{WAVE_FORMAT_PCM,2,rate,rate*4,4,16,0};
        if (!ready || waveOutOpen(&device,WAVE_MAPPER,&format,reinterpret_cast<DWORD_PTR>(ready),
                                  0,CALLBACK_EVENT)!=MMSYSERR_NOERROR) return;
        synthesize();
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
            while (!stop.stop_requested()) {
                for (auto& h:buffers) {
                    if (h.dwFlags & WHDR_INQUEUE) continue;
                    mix(samples.data(),block);
                    auto dst=reinterpret_cast<int16_t*>(h.lpData);
                    for (float v:samples) *dst++=int16_t(std::clamp(v,-1.f,1.f)*32767);
                    if (waveOutWrite(device,&h,sizeof h)!=MMSYSERR_NOERROR) return;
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
        synthesize();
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

    void cue(Cue type, float pan, float gain) {
        if (!device || muted || paused || !std::isfinite(pan) || !std::isfinite(gain) || gain < .004f) return;
        auto& pending = sounds[type].pending;
        auto value = uint32_t(std::min(1.f, gain)*65535) << 16;
        // Only the client writes requests. The callback takes the loudest per cue in each block.
        if (value >= (pending.load() & 0xffff0000u))
            pending.store(value | uint32_t((std::clamp(pan, -1.f, 1.f) + 1)*32767.5f));
    }

    // Map coordinates relative to the listener. Positive X is right.
    void at(Cue type, float dx, float dy, float gain = 1) {
        float d2 = dx*dx + dy*dy;
        cue(type, dx / std::sqrt(d2 + 450.f*450), gain / (1 + d2 / (1350.f*1350)));
    }
    // A clip is immutable once published. Repeated events only carry the ID.
    void effect(uint32_t id, unsigned hz, std::span<const char> pcm, float pitch, float gain,
                float dx, float dy) {
        if (!id || id>clips.size() || !(pitch>0 && gain>0))
            throw std::runtime_error("Invalid sound event");
        auto& clip=clips[id-1];
        if (hz) {
            if (clip.hz || hz<8000 || hz>96000 || pcm.empty() || pcm.size()%2 ||
                pcm.size()>(1u<<20) || clipBytes+pcm.size()>(32u<<20))
                throw std::runtime_error("Invalid sound sample");
            clip.hz=hz;
            clipBytes+=pcm.size();
            clip.data.resize(pcm.size()/2);
            std::memcpy(clip.data.data(),pcm.data(),pcm.size());
        } else if (!pcm.empty() || !clip.hz) throw std::runtime_error("Missing sound sample");

        float d2=dx*dx+dy*dy;
        if (!device || muted || paused || d2>1800.f*1800) return;
        auto w=written.load(std::memory_order_relaxed);
        if (w-consumed.load(std::memory_order_acquire)>=queue.size()) return;
        // CombatState listens 200 units above the viewport. CombatMain sets linear rolloff.
        float distance=std::sqrt(d2+200.f*200);
        float right=.5f+.5f*dx/distance;
        float volume=std::min(1.f,gain*(2500.f-distance)/(2500.f-200.f));
        queue[w%queue.size()]={clip.data.data(),clip.data.size(),0,
            std::clamp(pitch,.01f,8.f)*clip.hz/rate,volume*std::sqrt(1-right),volume*std::sqrt(right),gate.load()};
        written.store(w+1,std::memory_order_release);
    }

    void engine(float level) { throttle.store(std::isfinite(level) ? std::clamp(level, 0.f, 1.f) : 0.f); }
    void mute(bool value) { set(muted, value); }
    void pause(bool value) { set(paused, value); }

private:
    static constexpr int rate = 48000;
#ifdef _WIN32
    // Three 10 ms blocks. WinMM is part of Windows, no external audio DLL is required.
    static constexpr int block=rate/100;
    HWAVEOUT device{};
    HANDLE ready{};
    std::jthread pump;
    std::array<WAVEHDR,3> buffers{};
    std::array<std::array<int16_t,block*2>,3> pcm{};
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
#endif

    struct Clip { unsigned hz{}; std::vector<int16_t> data; };
    std::array<Clip,256> clips{};
    size_t clipBytes{};

    struct Sound {
        std::vector<int16_t> clip;
        std::atomic<uint32_t> pending{};
        int gap{}, remaining{};
    };
    struct Voice {
        const int16_t* p{};
        size_t length{};
        double position{};
        float step{}, l{}, r{};
        unsigned epoch{};
    };
    std::array<Voice,128> queue{};
    std::atomic<unsigned> written{}, consumed{};
    std::array<Sound, 2> sounds{};
    std::array<Voice, 128> voices{};
    bool paused{}, muted{};
    std::atomic<unsigned> gate{};
    std::atomic<float> throttle{};
    unsigned seen{};
    float drive{}, low{}, mid{};
    uint32_t rng = 0x85e3cd25u;

    // Drop old triggers even if a pause/resume pair occurs between callbacks.
    void set(bool& state, bool value) {
        if (state == value) return;
        state = value;
        for (auto& s : sounds) s.pending.store(0);
        gate.store(((gate.load() + 2u) & ~1u) | unsigned(paused || muted));
    }
    float noise() {
        rng ^= rng << 13;
        rng ^= rng >> 17;
        rng ^= rng << 5;
        return float(rng >> 8) * (1.f / 8388608) - 1;
    }

    // Transients, pressure sweeps and filtered noise. Precompute before audio starts.
    void synthesize() {
        constexpr int lengthMs[]{385, 38};
        constexpr int intervalMs[]{140, 48};
        for (int k = Phase; k <= Click; ++k) {
            auto& s = sounds[k];
            s.gap = rate * intervalMs[k] / 1000;
            s.clip.resize(rate * lengthMs[k] / 1000);
            float slow = 0, fast = 0, phase = 0;
            for (size_t i = 0; i < s.clip.size(); ++i) {
                float t = float(i) / rate, u = float(i) / s.clip.size(), n = noise();
                slow += .019f * (n - slow);
                fast += .28f * (n - fast);
                auto sweep = [&](float hz) { phase += hz * (6.2831853f / rate); return std::sin(phase); };
                float y = 0;
                switch (k) {
                    case Phase: y = std::min(1.f, u*6) * (.8f*(fast-slow) + .22f*sweep(85 + 1600*u*u)); break;
                    case Click: y = .29f*(n-fast) + .12f*sweep(1730 - 1290*u); break;
                }
                s.clip[i] = int16_t(y * std::min(1.f, t*1800) * (1-u)*(1-u) * 32767);
            }
        }
    }

    static void callback(void* self, uint8_t* bytes, int size) {
        static_cast<PilotAudio*>(self)->mix(reinterpret_cast<float*>(bytes), size/8);
    }

    void mix(float* out, int frames) {
        std::fill_n(out, 2*frames, 0.f);
        auto r=consumed.load(std::memory_order_relaxed), w=written.load(std::memory_order_acquire);
        unsigned current = gate.load();
        if (current != seen) {
            seen = current;
            voices.fill({});
            for (auto& s : sounds) s.remaining = 0;
            drive = low = mid = 0;
        }
        while (r!=w) {
            const auto& request=queue[r++%queue.size()];
            if (request.epoch==current) {
                for (auto& v:voices) if (!v.p) { v=request; break; }
            }
        }
        consumed.store(r,std::memory_order_release);
        if (current & 1u) return;
        for (auto& s : sounds) {
            auto request = s.pending.exchange(0);
            s.remaining = std::max(0, s.remaining - frames);
            if (!request || s.remaining) continue;
            float right = (request & 65535) / 65535.f, gain = (request >> 16) / 65535.f;
            for (auto& v : voices) if (!v.p) {
                v = {s.clip.data(), s.clip.size(), 0, 1, gain*std::sqrt(1-right), gain*std::sqrt(right)};
                s.remaining = s.gap;
                break;
            }
        }
        float target = throttle.load();
        if (drive > .0001f || target > .0001f) for (int i = 0; i < frames; ++i) {
            drive += .001f*(target - drive);
            float n = noise();
            low += .015f*(n-low);
            mid += (.045f + .14f*drive)*(n-mid);
            float hum = drive*(.68f*low + .12f*mid);
            out[2*i] = out[2*i+1] = hum;
        }
        for (auto& v : voices) if (v.p) {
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
    }
};
