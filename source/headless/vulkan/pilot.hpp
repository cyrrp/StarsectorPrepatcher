#pragma once
#include "clipboard.hpp"
#include "pilot_audio.hpp"
#include "pilot_camera.hpp"
#include "pilot_hud.hpp"
#include "pilot_stream.hpp"
#include <thread>

// zlib ABI. uncompress2 reports both byte counts, so trailing input is rejected.
extern "C" int uncompress2(unsigned char*, unsigned long*, const unsigned char*, unsigned long*);

// POS2 carries a cockpit, WPN1, optional JET2, SHD1 and SHOT, then a complete HLV5. Input stays responsive during partial frames.
struct Pilot {
    PilotInput input;
    int width{}, height{};
    PilotAudio sound;
    PilotHUD hud;
    PilotCamera viewOffset;
    PilotHUD::State state{};
    Scene scene;
    Views views, previous;
    std::vector<Instance> overlay;
    PilotStream stream;
    int32_t sequence{}, acknowledged{}, gap{};
    bool following = true, frozen = true, fullGame{}, nativeHud{};
    float arenaHeight{}, pilotX{}, pilotY{};
    float offsetX{}, offsetY{}, zoom=height;
    float playerBackX{}, playerBackY{};
    Clock::time_point arrival{}, lastSend{}, lastDisplay{};
    uint64_t frames{}, received{};
    struct Controls {
        uint32_t type;
        int32_t sequence;
        uint32_t held, pressed;
        uint32_t count;
        float x, y;
        uint32_t flags;
        uint8_t edges[32];
        float left, bottom, scale;
    } command{};
    static_assert(sizeof(Controls)==76);
    std::vector<char> sending;
    size_t sent{};
    std::vector<std::byte> resume, campaignUI;
    VkExtent2D panelSize{};
    enum class Panel { Direct, Waiting, Sampling, Title, Sector, Encounter, NewOwner };
    Panel panel=Panel::Direct;
    uint32_t generation{};
    bool encounterDialog{};
    struct {
        uint32_t source{};
        float x{}, y{}, dx{}, dy{};
        bool active{};
    } video;
    struct Prefix { uint32_t type, bytes; } prefix{};
    size_t have{};
    std::vector<char> payload;
    std::vector<std::byte> hudData, layerBytes;
    size_t hudBytes{};
    std::vector<PilotHUD::Line> lines;
    std::vector<Views::OverlaySprite> sprites, terrain, nebula;
    float mapInput[4]{};
    bool cockpitShown{}, mapShown{};
    struct LayerFrame {
        uint32_t type=0x31434c46, tick{};
        float elapsed{},x{},y{},span{},mouseX{},mouseY{};
        uint32_t flags{}, count{}, width{}, height{};
        PilotInput::LegacyEvent events[56]{};
    } layerFrame;

    void submitLayer(float time) {
        auto& f=layerFrame;
        f.tick=state.tick;
        f.elapsed=time;
        f.x=state.cameraX;
        f.y=state.cameraY;
        f.span=state.span;
        f.mouseX=state.mouseX;
        f.mouseY=height-1-state.mouseY;
        f.flags=state.paused | state.tactical<<1 | state.help<<2 | state.autopilot<<5;
        auto reset=std::exchange(input.reset,PilotInput::Reset::None);
        bool loss=fullGame && reset==PilotInput::Reset::Inactive;
        if (fullGame && reset!=PilotInput::Reset::None) f.flags|=16;
        if (fullGame && (!input.focused || loss)) f.flags|=128;
        bool flight=panel==Panel::Encounter;
        f.width=width;
        f.height=height;
        // Deliver the inactive edge alone. Preserve any keys queued after FocusIn.
        f.count=loss ? 0 : input.collect(f.events,flight);
        auto used=offsetof(LayerFrame,events)+sizeof(*f.events)*f.count;
        auto events=std::as_bytes(std::span{&f,1}).first(used);
        if (fullGame) {
            f.mouseX=input.mouseX;
            f.mouseY=height-1-input.mouseY;
            f.flags=(f.flags&(16|128))|(flight ? 512 : 256);
            layerBytes.resize(used+campaignUI.size());
            std::memcpy(layerBytes.data(),events.data(),used);
            std::memcpy(layerBytes.data()+used,campaignUI.data(),campaignUI.size());
            scene.layer->frame(layerBytes,!flight || views.tick()<0);
            return;
        }
        if (!input.stock || hudData.empty()) {
            scene.layer->frame(events);
            return;
        }
        auto n=state.tactical ? hudBytes : hudData.size();
        bool pan=state.tactical;
        layerBytes.resize(used+n+(pan ? sizeof mapInput : 0));
        auto dest=layerBytes.data();
        std::memcpy(dest,events.data(),used);
        std::memcpy(dest+used,hudData.data(),n);
        if (pan) std::memcpy(dest+used+n,mapInput,sizeof mapInput);
        bool& shown = state.tactical ? mapShown : cockpitShown;
        scene.layer->frame(layerBytes,!state.help && !std::exchange(shown,true));
    }

    struct Bytes {
        const char* data;
        size_t remaining;
        bool startsWith(const char (&tag)[5]) const {
            return remaining >= 4 && std::memcmp(data,tag,4) == 0;
        }
        int peek() const { return remaining ? *data : -1; }
        bool read(char* target,size_t n) {
            if (remaining<n) throw std::runtime_error("Short pilot packet");
            std::memcpy(target,data,n);
            data+=n;
            remaining-=n;
            return true;
        }
        template<typename T> T get() {
            T v;
            read(reinterpret_cast<char*>(&v),sizeof(T));
            return v;
        }
        float number() {
            auto f=get<float>();
            if (!std::isfinite(f)) throw std::runtime_error("Invalid cockpit value");
            return f;
        }
        std::string label() {
            char s[33]{};
            read(s,32);
            return s;
        }
    };

    struct Replacement {
        uint32_t id, w, h;
        std::vector<uint32_t> data;
    };
    std::vector<Replacement> replacements;

    void image(Bytes& in, bool compressed, bool replacement=false) {
        auto w=in.get<uint32_t>(), h=in.get<uint32_t>(), magic=in.get<uint32_t>(), id=in.get<uint32_t>();
        auto pitch=in.get<uint32_t>(), rows=in.get<uint32_t>();
        if (magic!=txr1 || !id || (id & mip::flag) || !w || !h || w>pitch || h>rows || pitch>16384 || rows>16384 ||
            (replacement ? w!=pitch || h!=rows : !std::has_single_bit(pitch) || !std::has_single_bit(rows)) ||
            (compressed ? 16+uint64_t(pitch)*rows*4 > (64u<<20) : uint64_t(pitch)*rows*4!=in.remaining) ||
            (!replacement && views.material(id))) throw std::runtime_error("Invalid pilot image");
        if (replacement && views.material(id)) {
            size_t pixels=size_t(w)*h;
            for (const auto& pending:replacements) {
                if (id==pending.id) throw std::runtime_error("Duplicate live replacement");
                pixels+=pending.data.size();
            }
            if (pixels>(32u<<20)) throw std::runtime_error("Live replacements exceed atlas budget");
        }
        Views::Rect region{id,0,0,w,h,pitch,rows};
        std::vector<uint32_t> data(compressed ? size_t(w)*h : in.remaining/4);
        if (compressed) {
            unsigned long bytes=data.size()*4, n=in.remaining;
            if (uncompress2(reinterpret_cast<unsigned char*>(data.data()), &bytes,
                            reinterpret_cast<const unsigned char*>(in.data), &n) != 0 ||
                bytes!=data.size()*4 || n!=in.remaining) throw std::runtime_error("Invalid compressed pilot image");
            in.remaining=0;
            pitch=w;
        } else in.read(reinterpret_cast<char*>(data.data()),in.remaining);
        if (replacement && views.material(id)) replacements.push_back({id,w,h,std::move(data)});
        else scene.append(views,region,pitch,data.data());
    }

    // A TRZ1 can arrive in an earlier socket read than the pose that uses it.
    void applyReplacements() {
        for (const auto& [id,w,h,pixels]:replacements) {
            const auto* r=views.material(id);
            if (r->w==w && r->h==h && r->storageW==w && r->storageH==h) {
                scene.patch(*r,pixels.data());
                if (auto* levels=views.material(id|mip::flag)) {
                    auto reduced=mip::pyramid(w,h,pixels.data(),w);
                    scene.patch(*levels,reduced.data());
                }
            } else {
                views.removeMaterial(id);
                scene.append(views,{id,0,0,w,h,w,h},w,pixels.data());
            }
        }
        replacements.clear();
    }

    void mipImage(uint32_t id, bool padded=false) {
        if (views.material(id | mip::flag)) return;
        auto r = views.material(id);
        auto supported = [](uint32_t n) { return n>=2 && n<=1024; };
        if (!r || !supported(r->w) || !supported(r->h)) return;
        if (r->storageW!=std::bit_ceil(r->w) || r->storageH!=std::bit_ceil(r->h)) return;
        if (!padded && mip::padded(r->w,r->h)) return;
        auto stride=mip::stripWidth(r->w,r->h), pitch=scene.atlasSize.width;
        void* data;
        check(vkMapMemory(scene.device,scene.staged,0,VK_WHOLE_SIZE,0,&data));
        auto pixels = mip::pyramid(r->w,r->h,static_cast<const uint32_t*>(data)+r->y*pitch+r->x,pitch);
        vkUnmapMemory(scene.device,scene.staged);
        scene.append(views,{id | mip::flag,0,0,stride,uint32_t(pixels.size()/stride)},stride,pixels.data());
    }

    void instruments(Bytes& src) {
        auto start=src.data;
        src.get<uint32_t>();
        auto size=src.get<uint32_t>();
        if (!size || size>60*1024-8 || size>src.remaining)
            throw std::runtime_error("Invalid HUD1 length");
        hudBytes=size+8;
        src.data+=size;
        src.remaining-=size;
        if (src.startsWith("RPL1")) {
            src.get<uint32_t>();
            auto bytes=src.get<uint32_t>();
            if (!bytes || bytes%64 || bytes>40*64 || bytes>src.remaining)
                throw std::runtime_error("Invalid RPL1 length");
            src.data+=bytes;
            src.remaining-=bytes;
        }
        hudData.resize(src.data-start);
        std::memcpy(hudData.data(),start,hudData.size());
    }

    Views::OverlaySprite sprite(Bytes& src, const char (&tag)[5]) {
        Views::OverlaySprite s{src.get<uint32_t>(),src.get<uint32_t>(),src.get<uint32_t>(),
           src.number(),src.number(),src.number(),src.number(),src.number(),
           src.number(),src.number(),src.number(),src.number()};
        if (!s.id || (s.id & mip::flag) || !views.material(s.id) || s.additive>1 ||
            !(s.argb>>24) || s.width<=0 || s.height<=0 || !s.du || !s.dv)
            throw std::runtime_error(std::string("Invalid sprite in ")+tag);
        return s;
    }

    void spriteLayer(Bytes& src, const char (&tag)[5], std::vector<Views::OverlaySprite>& layer) {
        layer.clear();
        if (!src.startsWith(tag)) return;
        src.get<uint32_t>();
        auto size=src.get<uint32_t>();
        if (!size || size%48 || size>src.remaining || size/48>capacity)
            throw std::runtime_error(std::string("Invalid sprite layer length: ")+tag);
        layer.resize(size/48);
        for (auto& s : layer) s=sprite(src,tag);
    }

    // The opening deployment already needs the grid. Flight receives the texture before POS2.
    void cloudPage(Bytes& in) {
        auto id=in.get<uint32_t>(), left=in.get<uint32_t>(), below=in.get<uint32_t>(), rows=in.get<uint32_t>();
        float size=in.number();
        if (views.tick()>=0 || !id || (id & mip::flag) || !rows || size<=0 || !in.remaining || in.remaining%8 ||
            (!nebula.empty() && id!=nebula.front().id))
            throw std::runtime_error("Invalid mission nebula");
        // RC10's default smallClouds draws each 125-unit cell as a centered 312.5-unit quad.
        float side=size*2.5f;
        while (in.remaining) {
            auto packed=in.get<uint32_t>(), index=packed>>4;
            float thickness=in.number();
            if (thickness<=0 || thickness>1) throw std::runtime_error("Invalid cloud thickness");
            auto argb=(uint32_t(255.f*thickness)<<24) | 0xffffffu;
            float x=(float(index/rows)+.5f-left)*size, y=(float(index%rows)+.5f-below)*size;
            nebula.push_back({id,argb,0,x,y,0,side,side,.25f*(packed&3),.25f*((packed>>2)&3),.25f,.25f});
        }
    }

    void console(Bytes& in) {
        acknowledged=in.get<int32_t>();
        auto oldPlayer=state.player;
        state.player=in.get<uint32_t>();
        state.maxHP=in.number();
        state.maxFlux=in.number();
        state.hardFlux=in.number();
        state.speed=in.number();
        state.arena=in.number();
        state.selected=in.get<int32_t>();
        uint32_t count=in.get<uint32_t>();
        state.shipName=in.label();
        if ((!fullGame && !state.player) || !(state.arena>0 && state.arena<1000000) || count>10)
            throw std::runtime_error("Invalid pilot instruments");
        state.groups.clear();
        for (size_t i=0; i<count; ++i) {
            int ammo=in.get<int32_t>();
            float ready=in.number();
            auto flags=in.get<uint32_t>();
            state.groups.push_back({in.label(),ammo,ready,flags});
        }
        auto oldTarget=state.target.id;
        auto& target=state.target;
        target={in.get<uint32_t>()};
        if (target.id) {
            target.maxHP=in.number();
            target.maxFlux=in.number();
            target.radius=in.number();
            target.flags=in.get<uint32_t>();
            target.hull=in.label();
            if (target.id==state.player || target.maxHP<=0 || target.maxFlux<0 || target.radius<0 || target.flags>3)
                throw std::runtime_error("Invalid pilot target");
        }
        if (in.get<uint32_t>()!=0x314d4143) throw std::runtime_error("Missing pilot viewport");
        viewOffset.minScale=in.number();
        viewOffset.maxScale=in.number();
        auto cameraFlags=in.get<uint32_t>();
        if (cameraFlags>7 || ((cameraFlags&2) && !target.id)) throw std::runtime_error("Invalid pilot camera flags");
        viewOffset.large=cameraFlags&1;
        state.autopilot=cameraFlags&4;
        bool focused=cameraFlags&2;
        if (oldPlayer!=state.player) input.cancelDrag();
        if (oldPlayer!=state.player || focused!=viewOffset.focused || (focused && target.id!=oldTarget)) {
            viewOffset.focus(focused);
            following=true;
        }
        if (!(viewOffset.minScale>0 && viewOffset.maxScale>=viewOffset.minScale))
            throw std::runtime_error("Invalid pilot zoom range");
        arenaHeight=state.arena;
        if (in.startsWith("MAP1")) {
            in.get<uint32_t>();
            arenaHeight=in.number();
            pilotX=in.number();
            pilotY=in.number();
            if (!(arenaHeight>0 && arenaHeight<1000000)) throw std::runtime_error("Invalid map height");
        }
    }

    void frame(Bytes& in) {
        applyReplacements();
        auto oldTarget=state.target.id;
        uint32_t menuBytes=0;
        if (in.startsWith("TTL1")) {
            in.get<uint32_t>();
            state.cameraX=in.number();
            state.cameraY=in.number();
            auto spanX=in.number();
            state.span=in.number();
            menuBytes=in.get<uint32_t>();
            if (!fullGame || !menuBytes || spanX<=0 || state.span<=0)
                throw std::runtime_error("Invalid title camera");
            scene.sky.moving=true;
            scene.sky.image(in,views);
            for (const auto& star:scene.sky.stars) mipImage(star.id,true);
        } else console(in);
        auto& target=state.target;
        auto before=views.tick();
        if (before>=0) previous.retain(views);
        hudData.clear();
        lines.clear();
        views.readPilot(in,[&](Bytes& src) {
            spriteLayer(src,"TER1",terrain);
            scene.planets.read(src,views);
            spriteLayer(src,"SPR1",sprites);
            if (menuBytes) {
                if (menuBytes>src.remaining) throw std::runtime_error("Short title panel");
                Bytes ui{src.data,menuBytes};
                commands(ui,Panel::Title);
                src.data+=menuBytes;
                src.remaining-=menuBytes;
                return;
            }
            if (src.startsWith("LIN1")) {
                src.get<uint32_t>();
                auto size=src.get<uint32_t>();
                if (!size || size%32 || size>src.remaining || size/32>capacity)
                    throw std::runtime_error("Invalid LIN1 length");
                lines.resize(size/32);
                for (auto& l : lines) {
                    l={src.number(),src.number(),src.number(),src.number(),src.number(),src.number(),
                       src.number(),src.get<uint32_t>()};
                    if (!(l.width>0)) throw std::runtime_error("Invalid LIN1 width");
                }
            }
            if (src.startsWith("HUD1")) instruments(src);
            if (src.startsWith("CUI1")) nestedPanel(src);
        });
        if (!views.bound()) throw std::runtime_error("Missing pilot bindings");
        sound.frame(views.tick());
        if (before<0 && !nebula.empty() && !views.material(nebula.front().id))
            throw std::runtime_error("Missing nebula texture");
        views.shieldImages([this](uint32_t id) { mipImage(id); });
        scene.planets.materials([this](uint32_t id) { mipImage(id); });
        for (auto& s : terrain) if (s.full()) mipImage(s.id);
        for (auto& s : sprites) if (s.full()) mipImage(s.id);
        views.instances(true);
        gap=before<0 ? 0 : views.tick()-before;
        state.tick=views.tick();
        arrival=Clock::now();
        ++received;
        if (menuBytes) return;

        std::vector<PilotHUD::Ship> now;
        now.reserve(state.ships.size());
        playerBackX=playerBackY=0;
        views.contacts([&](auto s) {
            now.push_back({s.id,s.owner,s.x,s.y,s.facing,s.hp,s.flux,s.flags});
            auto prior=std::find_if(state.ships.begin(),state.ships.end(),[&](const auto& p){return p.id==s.id;});
            if (prior==state.ships.end()) return;
            if (s.id==state.player && prior->owner==s.owner && std::hypot(s.x-prior->x,s.y-prior->y)<=128.f) {
                playerBackX=prior->x-s.x;
                playerBackY=prior->y-s.y;
            }
            if (s.id==target.id) { target.dx=prior->x-s.x; target.dy=prior->y-s.y; }
        });
        state.ships.swap(now);
        if (target.id || oldTarget) {
            auto id=target.id ? target.id : oldTarget;
            bool live=std::any_of(state.ships.begin(),state.ships.end(),[&](auto& p){return p.id==id && p.hp>0;});
            if (target.id && !live) throw std::runtime_error("Missing pilot target");
            state.lostUntil=live ? 0 : state.tick+90;
        }
    }

    void logFlight() const {
        std::cerr<<"Flight tick="<<state.tick<<" snapshots="<<received<<" presents="<<frames
                 <<" inputs="<<sequence<<" ack="<<acknowledged<<"\n";
    }

    void resetScene(Panel next) {
        replacements.clear();
        input.scene=PilotInput::Scene::Waiting;
        scene.window->syncCursor();
        if (views.tick()>=0 && panel!=Panel::Title) logFlight();
        sound.reset(next==Panel::NewOwner);
        campaignUI.clear();
        panelSize={};
        panel=next;
        encounterDialog=false;
        video={};
        views=Views{};
        previous=Views{};
        scene.sky={};
        scene.planets={};
        scene.jumps={};
        scene.details={};
        scene.cursorX=scene.cursorY=scene.rowHeight=0;
        sprites.clear();
        terrain.clear();
        nebula.clear();
        state=PilotHUD::State{};
        viewOffset=PilotCamera{};
        frames=received=hudBytes=0;
        following=frozen=true;
        cockpitShown=mapShown=false;
        offsetX=offsetY=playerBackX=playerBackY=0;
        state.span=zoom=height;
        hudData.clear();
        lines.clear();
        input.blur();
        input.stock=input.help=input.tactical=false;
#ifdef VK_USE_PLATFORM_WIN32_KHR
        SetWindowTextW(scene.window->id,L"Prepatcher | Game");
#endif
    }

    void sector(Bytes& in) {
        applyReplacements();
        if (!fullGame || views.tick()>=0) throw std::runtime_error("Campaign outside the local menu");
        state.tick=in.get<int32_t>();
        state.cameraX=in.number();
        state.cameraY=in.number();
        state.span=in.number();
        if (state.span<=0) throw std::runtime_error("Invalid campaign camera");
        scene.sky.campaign(in,views);
        for (const auto& star:scene.sky.stars) mipImage(star.id,true);
        spriteLayer(in,"TER1",terrain);
        scene.jumps.read(in,views,terrain.size(),[&](Bytes& src) { return sprite(src,"JMP1"); });
        scene.jumps.materials([&](uint32_t id) { mipImage(id); });
        scene.details.read(in,views,terrain.size(),[&](Bytes& src) { return sprite(src,"DEC1"); });
        scene.details.materials([&](uint32_t id) { mipImage(id,true); });
        scene.planets.read(in,views);
        scene.planets.materials([this](uint32_t id) { mipImage(id); });
        for (auto& s:terrain) mipImage(s.id,true);
        commands(in,Panel::Sector);
        sound.listener(state.cameraX,state.cameraY);
    }

    void commands(Bytes& in,Panel owner) {
        if (in.remaining<4 || in.remaining>(4u<<20)-sizeof(LayerFrame)) throw std::runtime_error("Invalid campaign panel");
        auto header=in;
        if (owner==Panel::Encounter) header.get<uint32_t>(); // size before the optional distortion field
        header.get<uint32_t>();
        panelSize={header.get<uint32_t>(),header.get<uint32_t>()};
        if (panelSize.width<PilotInput::minWidth || panelSize.height<PilotInput::minHeight)
            throw std::runtime_error("Invalid owner viewport");
        campaignUI.resize(in.remaining);
        in.read(reinterpret_cast<char*>(campaignUI.data()),in.remaining);
        panel=owner;
    }

    void encounter(Bytes& in) {
        auto flags=in.get<uint32_t>();
        constexpr uint32_t feed=64, retained=128, lesson=256, hover=512;
        auto camera=flags & (feed|retained), pan=flags & (lesson|hover);
        if (!fullGame || (flags & ~(camera|pan))>15 || camera==(feed|retained) || pan==(lesson|hover))
            throw std::runtime_error("Invalid encounter controls");
        viewOffset.tutorial=pan!=0;
        viewOffset.hold=pan==hover;
        frozen=flags&1;
        input.paused=frozen || !input.focused;
        input.tactical=flags&2;
        encounterDialog=flags&4;
        if (camera) {
            auto source=in.get<uint32_t>();
            float x=in.number(), y=in.number();
            if (!source || !input.tactical) throw std::runtime_error("Invalid video source");
            if (source!=video.source) {
                // showVideoFeed zeroes the current pan, even with the map paused.
                if (camera==feed) viewOffset.x=viewOffset.y=0;
                following=true;
                video={source,x,y};
            } else video={source,x,y,video.x-x,video.y-y};
            video.active=camera==feed;
        } else video={};
        if (pan) {
            viewOffset.lessonX=in.number();
            viewOffset.lessonY=in.number();
        }
        if (input.tactical || encounterDialog) input.cancelDrag();
        if ((input.tactical && !video.active) || encounterDialog) input.scroll.clear();
        commands(in,Panel::Encounter);
    }

    void nestedPanel(Bytes& in) {
        in.get<uint32_t>();
        auto n=in.get<uint32_t>();
        if (n>in.remaining) throw std::runtime_error("Short encounter panel");
        Bytes part{in.data,n};
        encounter(part);
        in.data+=n;
        in.remaining-=n;
    }

    void message() {
        Bytes in{payload.data(),payload.size()};
        switch (prefix.type) {
        case 0x31584554: image(in,false); break; // TEX1
        case 0x315a4554: image(in,true); break;  // TEZ1
        case 0x315a5254: image(in,true,true); break;  // TRZ1
        case 0x31474b42: scene.sky.read(in,views); break; // BKG1
        case 0x31434553: sector(in); break; // SEC1
        case 0x31495543: encounter(in); break; // CUI1 before deployment
        case 0x31545352: // RST1. Old location may have reused texture names.
            if (!fullGame || in.get<uint32_t>()!=generation+1) throw std::runtime_error("Invalid scene change");
            ++generation;
            discardInput();
            resetScene(Panel::Waiting);
            break;
        case 0x32534f50: frame(in); break;  // POS2
        case 0x31534e49: { // INS1. Same physics tick, new controls and camera.
            if (views.tick()<0) throw std::runtime_error("Missing pilot pose");
            auto flags=in.get<uint32_t>();
            if (flags>3) throw std::runtime_error("Invalid pilot shield state");
            console(in);
            for (auto& ship : state.ships) if (ship.id==state.player)
                ship.flags=(ship.flags&~3u)|flags;
            if (in.startsWith("HUD1")) instruments(in);
            if (in.startsWith("CUI1")) nestedPanel(in);
            break;
        }
        case 0x3149554d: { // MUI1, ordered requests issued by the owner.
            if (!fullGame || in.remaining<4 || in.remaining>64000)
                throw std::runtime_error("Invalid owner request");
            auto source=in;
            switch (in.get<uint32_t>()) {
            case 5: scene.window->centerCursor(); break;
            case 7: cloudPage(in); break;
            case 8: // Return from a private sector.
            case 9: { // Load refused before installing the sector.
                resetScene(Panel::NewOwner);
                constexpr uint32_t tag=14; // RESUME
                resume.resize(source.remaining+4);
                std::memcpy(resume.data(),&tag,4);
                in=source;
                in.read(reinterpret_cast<char*>(resume.data()+4),in.remaining);
                break;
            }
            case 13: { // PASTE, only in response to a gesture handled by RC10.
                constexpr uint32_t tag=13;
                std::array<std::byte,65536> answer;
                std::memcpy(answer.data(),&tag,4);
                auto n=glbridge::clipboardText(scene.window->id,std::span(answer).subspan(4));
                forward(std::span(answer).first(4+n));
                flush();
                break;
            }
            case 15: // PANEL_INFO, after RC10 prepares a new menu or battle.
                if (panel!=Panel::Waiting) throw std::runtime_error("Unexpected panel request");
                panel=Panel::Sampling;
                break;
            default: throw std::runtime_error("Unknown owner request");
            }
            break;
        }
        case 0x31584641:                  // AFX1
            sound.open(in.get<uint32_t>());
            std::cerr<<"Flight audio="<<sound.available()<<"\n";
            break;
        case 0x32584653:                  // SFX2
        case 0x32504f4c: {                // LOP2
            bool loops=prefix.type==0x32504f4c;
            auto n=loops ? in.get<uint32_t>() : 1u;
            if (n>PilotAudio::channels) throw std::runtime_error("Too many engine loops");
            unsigned used=0;
            for (unsigned i=0;i<n;++i) {
                auto channel=loops ? in.get<uint32_t>() : 0u;
                if (channel>PilotAudio::channels || (loops && !channel) || (used&(1u<<channel)))
                    throw std::runtime_error("Invalid engine channel");
                used|=1u<<channel;
                auto id=in.get<uint32_t>();
                float pitch=in.number(), gain=in.number(), x=in.number(), y=in.number();
                auto bytes=loops ? in.get<uint32_t>() : in.remaining;
                if (bytes<4 || bytes>in.remaining) throw std::runtime_error("Invalid sound size");
                auto n=in.get<uint32_t>();
                bytes-=4;
                if (n>bytes || (n && bytes-n<4) || (!n && bytes)) throw std::runtime_error("Invalid sound name");
                std::string name(in.data,n);
                in.data+=n;
                in.remaining-=n;
                auto hz=n ? in.get<uint32_t>() : 0u;
                bytes-=n ? n+4 : 0;
                sound.effect(id,name,hz,{in.data,bytes},pitch,gain,x,y,channel);
                in.data+=bytes;
                in.remaining-=bytes;
            }
            if (loops) sound.publishLoops();
            break;
        }
        case 0x314b4341:                   // ACK1
            acknowledged=in.get<int32_t>();
            in.get<int32_t>(); // Last committed tick, even when the paused scene is unchanged.
            frozen=in.get<uint32_t>()!=0;
            break;
        default: throw std::runtime_error("Unknown pilot packet");
        }
        if (in.remaining) throw std::runtime_error("Trailing pilot data");
    }

    bool receive() {
        // Bound each pass even when a session catches up from a long stall.
        Clock::duration waitLeft=std::chrono::milliseconds(2);
        for (unsigned packets=0; packets<16;) {
            bool header=have<sizeof(prefix);
            char* p=header ? reinterpret_cast<char*>(&prefix)+have : payload.data()+(have-sizeof(prefix));
            auto n=(header ? sizeof(prefix) : sizeof(prefix)+payload.size())-have;
            auto got=stream.read(p,n);
            if (got<0) {
                if (!have || waitLeft<=Clock::duration::zero()) break;
                // The producer can fill the local socket several times within a single frame.
                // Give a partial message a chance to finish before redrawing the old panel.
                auto begin=Clock::now();
                stream.wait(*scene.window,false,1);
                waitLeft-=Clock::now()-begin;
                continue;
            }
            if (!got) {
                if (have) throw std::runtime_error("Interrupted pilot stream");
                return false;
            }
            have+=got;
            if (have==sizeof(prefix)) {
                if (!prefix.bytes || prefix.bytes>64*1024*1024+24) throw std::runtime_error("Invalid pilot packet");
                payload.resize(prefix.bytes);
            } else if (have==sizeof(prefix)+payload.size()) {
                bool clear = sprites.empty();
                message();
                have=0;
                packets++;
                // Loading a material can put several poses in the pipe. Present the
                // first sprite once before collapsing the remaining poses as usual.
                if (panel==Panel::NewOwner || (clear && !sprites.empty())) break;
            }
        }
        return true;
    }

    // A queued intermediate extent needs its own view even when no image is presented.
    void project() {
        zoom=height*viewOffset.factor();
        state.cameraX=offsetX=PilotCamera::limit(offsetX,width*viewOffset.factor(),state.arena);
        state.cameraY=offsetY=PilotCamera::limit(offsetY,zoom,arenaHeight);
        state.span=zoom;
    }

    void camera(float back) {
        if (input.center) {
            following=true;
            input.center=false;
            offsetX=offsetY=0;
        }
        state.tactical=input.tactical && !video.active;
        if (input.stock && state.tactical && !input.help) {
            mapInput[0]=state.arena;
            mapInput[1]=std::exchange(input.dragX,0.f);
            mapInput[2]=std::exchange(input.dragY,0.f);
            mapInput[3]=0;
            for (auto step : input.scroll) mapInput[3]+=step;
        } else if (input.dragX || input.dragY) {
            offsetX=state.cameraX-input.dragX*viewOffset.factor();
            offsetY=state.cameraY+input.dragY*viewOffset.factor();
            input.dragX=input.dragY=0;
            following=false;
        }
        float sx=0,sy=0;
        if (following) {
            // The RC10 command shuttle can be outside the world's registered entities.
            if (fullGame) { offsetX=pilotX; offsetY=pilotY; }
            for (auto& s : state.ships) if (s.id==state.player) {
                // Follow the displayed RC10 pivot, including its fractional tick.
                // Turning in place must leave both the pivot and the aim point fixed.
                offsetX=s.x+playerBackX*back;
                offsetY=s.y+playerBackY*back;
            }
            // CombatState restores an existing XPAN target before computing the view.
            if (video.source && !viewOffset.focused) {
                offsetX=video.x+video.dx*back;
                offsetY=video.y+video.dy*back;
            }
            if (viewOffset.focused) for (auto& s : state.ships) if (s.id==state.target.id) {
                sx=offsetX;
                sy=offsetY;
                offsetX=s.x+state.target.dx*back;
                offsetY=s.y+state.target.dy*back;
                sx-=offsetX;
                sy-=offsetY;
            }
            offsetX+=viewOffset.x;
            offsetY+=viewOffset.y;
        }
        project();
        sound.listener(state.cameraX,state.cameraY);
        state.help=input.help;
        state.paused=input.paused || frozen;
        state.mouseX=input.mouseX;
        state.mouseY=input.mouseY;
        auto now=Clock::now();
        auto dt=frames ? std::chrono::duration<float>(now-lastDisplay).count() : 1.f/60;
        lastDisplay=now;
        // The current mouse target uses this frame's view. Movement towards
        // the cursor and zoom changes appear on the next displayed frame.
        if (!state.tactical && !input.help && !encounterDialog) {
            for (auto step : input.scroll) viewOffset.wheel(step);
            auto mx=viewOffset.tutorial ? viewOffset.lessonX : input.mouseX;
            auto my=viewOffset.tutorial ? viewOffset.lessonY : height-1-input.mouseY;
            viewOffset.advance(mx-width*.5f,my-height*.5f,dt,sx,sy,height);
        }
        input.scroll.clear();
    }

    void flush(bool closing=false) {
        if (sending.empty()) return;
        sent+=stream.write(sending.data()+sent,sending.size()-sent,closing);
        if (sent==sending.size()) {
            sending.clear();
            sent=0;
        }
    }

    // One writer for panel actions and flight controls. A short local write cannot split
    // an action across two PIN3 packets or leave pointers into the next panel frame.
    void forward(std::span<const std::byte> body) {
        if (body.empty()) return;
        if (body.size()<4 || body.size()>65536) throw std::runtime_error("Invalid mission command");
        std::array<uint32_t,8> header{0x314e534d,uint32_t(body.size()),generation};
        auto p=reinterpret_cast<const char*>(header.data());
        sending.insert(sending.end(),p,p+sizeof header);
        p=reinterpret_cast<const char*>(body.data());
        sending.insert(sending.end(),p,p+body.size());
    }

    void forward() { forward(scene.layer->response()); }

    void windowSize(int w,int h) {
        hud.width=width=w;
        hud.height=height=h;
        std::array<int32_t,3> size{12,width,height}; // MSN1 WINDOW
        forward(std::as_bytes(std::span{size}));
        flush();
        if (views.tick()<0) zoom=height;
        else if (!fullGame || panel==Panel::Encounter) project();
    }

    void panelInfo() {
        // The same window survives owner changes. Focus, pointer and extent may
        // all have changed while the new JVM was loading.
        scene.window->samplePointer();
        // Record subsequent focus loss, but still ignore gestures on the retained image.
        input.scene=PilotInput::Scene::Sampled;
        if (input.width!=width || input.height!=height) windowSize(input.width,input.height);
        std::array<int32_t,5> info{15,scene.panels.textureUnits(),int(input.focused),
            int(input.mouseX),height-1-int(input.mouseY)};
        forward(std::as_bytes(std::span{info}));
        flush();
        panel=Panel::Waiting;
    }

    void queueControls(bool quit) {
        auto now=Clock::now();
        float scale=zoom/height;
        float left=state.cameraX-width*.5f*scale, bottom=state.cameraY-height*.5f*scale;
        float x=left+input.mouseX*scale, y=bottom+(height-1-input.mouseY)*scale;
        bool moved=!input.paused && (command.x!=x || command.y!=y ||
            command.left!=left || command.bottom!=bottom || command.scale!=scale);
        if (!quit && input.changes.empty() && input.held==command.held &&
            input.paused==bool(command.flags&1) && now-lastSend<std::chrono::milliseconds(moved?8:100))
            return;
        command={0x334e4950,++sequence,0,0,0,x,y,(input.paused?1u:0u)|(quit?2u:0u),{},left,bottom,scale};
        input.drain(command);
        auto p=reinterpret_cast<const char*>(&command);
        sending.insert(sending.end(),p,p+sizeof command);
        lastSend=now;
    }

    void transmit(bool quit) {
        if (sending.empty() || quit) queueControls(quit);
        flush(quit);
    }

    void finish() {
        transmit(true);
        stream.finish();
        if (!fullGame || (received && panel!=Panel::Title)) logFlight();
    }

    void checkMissionDisplay() {
        // running() can detach between frames, and draw() can lose its reply.
        // Mission controls require the panel. Send QUIT so the host closes the journal.
        if (fullGame && !scene.layer->active()) {
            finish();
            throw std::runtime_error("Mission display unavailable");
        }
    }

    void routeInput() {
        if (fullGame) {
            bool flight=panel==Panel::Encounter && views.tick()>=0 && !encounterDialog;
            input.ownerEvents(flight && !input.tactical,flight && video.active);
            forward();
            flush();
        } else if (input.route) {
            if (scene.layer->active()) input.resume(scene.layer->reply());
            else input.stopRouting();
            transmit(false);
        }
    }

    bool acquire() {
        auto matched=scene.acquireTarget(panelSize);
        auto extent=scene.window->inputSize();
        if (extent.width && (width!=int(extent.width) || height!=int(extent.height))) {
            // Complete any old direct flight edges before advancing the owner's projection.
            if (!fullGame && views.tick()>=0)
                while (!input.changes.empty()) queueControls(false);
            windowSize(int(extent.width),int(extent.height));
        }
        input.project(width,height);
        if (matched) return true;
        // An older click can arrive in the same OS poll as a resize. Let the old
        // panel consume that batch, without presenting it into a different surface.
        if (input.route && !input.queue.empty() && scene.window->chain &&
                (!fullGame || (panelSize.width==extent.width && panelSize.height==extent.height))) {
            submitLayer(state.tick/60.f);
            if (scene.layer==&scene.panels) scene.panels.receive();
            // The EGL callback consumes input only while drawing over the game's pixels.
            else scene.draw(state.cameraX,state.cameraY,state.span,false);
            checkMissionDisplay();
            routeInput();
        } else {
            flush();
            stream.wait(*scene.window,!sending.empty(),2);
        }
        return false;
    }

    void campaign() {
        scene.snapshot({});
        scene.overlay({},state.cameraX,state.cameraY,state.span,&views,{},terrain);
        scene.planets.prepare(views,state.cameraX,state.cameraY,state.span,1,scene.projection);
        submitLayer(state.tick/60.f);
        scene.draw(state.cameraX,state.cameraY,state.span);
        checkMissionDisplay();
        routeInput();
    }

    void prepare() {
        overlay.clear();
        auto now=std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now().time_since_epoch());
        hud.loading(overlay,int(now.count()/80%24));
        scene.snapshot({});
        scene.overlay(overlay,0,0,zoom);
        scene.draw(0,0,zoom);
        flush();
        stream.wait(*scene.window,!sending.empty(),40);
    }

    int run(const char* path,const std::filesystem::path& shaders) {
        if (fullGame) {
            panel=Panel::Waiting;
            input.scene=PilotInput::Scene::Waiting;
        }
        stream.connect(path);
        scene.readback=false;
        scene.window.emplace().open(&input);
        scene.open();
        windowSize(int(scene.projection.width),int(scene.projection.height));
        scene.dynamicAtlas=true;
        scene.flightAtlas(views);
        scene.resources(capacity);
        scene.graphics(shaders);
        const auto* legacy=std::getenv("SSP_LEGACY_HUD");
        bool panels=fullGame || !nativeHud || (legacy && std::strcmp(legacy,"1")==0);
        try {
            while (!input.quit) {
                auto start=Clock::now();
                bool ready=scene.layer->running();
                checkMissionDisplay();
                if (fullGame && ready && !input.route) {
                    input.route=true;
                    input.blur();
#ifdef VK_USE_PLATFORM_WIN32_KHR
                    SetWindowTextW(scene.window->id,L"Prepatcher | Game");
#endif
                }
                // Events collected by wait() or still pending belong to the last displayed panel.
                scene.window->events();
                if (input.route && !ready) input.stopRouting();
                sound.mute(input.muted);
                sound.pause(input.paused);
                if (!receive()) break;
                if (panel==Panel::NewOwner) {
                    generation=0;
                    sending.clear();
                    sent=sequence=acknowledged=0;
                    command={};
                    if (!stream.reconnect(path,*scene.window)) return 0;
                    forward(resume);
                    resume.clear();
                    windowSize(input.width,input.height);
                    discardInput();
                    panel=Panel::Waiting;
                }
                if (panel==Panel::Sampling && ready) panelInfo();
                if (panel==Panel::Waiting || (fullGame && !ready)) {
                    // Hold the last presentation through a load or change of owner.
                    scene.redrawLastFrame();
                    flush();
                    stream.wait(*scene.window,!sending.empty(),2);
                    continue;
                }
                if (!acquire()) continue;
                bool encounter=panel==Panel::Encounter;
                bool title=panel==Panel::Title;
                if (panel==Panel::Sector || (encounter && views.tick()<0)) {
                    campaign();
                    stream.wait(*scene.window,!sending.empty(),2);
                    continue;
                }
                if (views.tick()<0) {
                    prepare();
                    continue;
                }
                if (!frames && !title) {
                    if (!fullGame) input.blur();
                    input.help=false;
                    input.cancelDrag();
                    input.scroll.clear();
#ifdef VK_USE_PLATFORM_WIN32_KHR
                    SetWindowTextW(scene.window->id,L"Prepatcher | Flight");
#endif
                }
                input.route=ready && panels;
                input.stock=ready && (encounter || (nativeHud && !hudData.empty()));
                auto t=gap>0 ? Milliseconds(Clock::now()-arrival).count()*.06/gap : 1.;
                bool interpolate=(title || !(input.paused || frozen)) && t<1 && previous.continuous(views);
                if (!title) camera(interpolate ? 1-t : 0);
                if (!input.route) transmit(false);
                float pixel = state.span/height;
                auto packet=interpolate ? previous.instances(false,&views,t,pixel) :
                                          views.instances(false,nullptr,0,pixel);
                scene.snapshot(packet);
                overlay.clear();
                bool stock=input.stock && !state.help;
                if (!state.tactical && !state.help) hud.lines(state,overlay,lines);
                if (!title && !stock) hud.draw(state,overlay,interpolate ? 1-t : 0);
                auto foreground=std::span(sprites);
                if (state.tactical || state.help) foreground={};
                scene.overlay(overlay,state.cameraX,state.cameraY,state.span,&views,foreground,terrain,nebula);
                scene.planets.prepare(views,state.cameraX,state.cameraY,state.span,interpolate ? t : 1,scene.projection);
                if (stock || input.route)
                    submitLayer(interpolate ? std::lerp(previous.elapsed(),views.elapsed(),float(t)) : views.elapsed());
                scene.draw(state.cameraX,state.cameraY,state.span);
                checkMissionDisplay();
                routeInput();
                ++frames;
                // Wake early for controls or an arriving state. Paused windows only need
                // to repaint on demand and keep the host informed that the pilot is here.
                bool scrolling=fullGame && input.tactical && !input.help && input.focused;
                int idle=!title && state.paused && !scrolling && (!viewOffset.active() || input.tactical || input.help) ? 80 : 8;
                int spent=std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now()-start).count();
                if (spent<idle) {
                    stream.wait(*scene.window,!sending.empty(),idle-spent);
                }
            }
        } catch (const Window::Closed&) {}
        finish();
        return 0;
    }

    // Clicks on a retained frame must never activate the next panel. Keep the
    // physical pointer and focus, including changes while a new owner starts.
    void discardInput() {
        input.routed=input.queue.size();
        input.ownerEvents(false);
    }
};
