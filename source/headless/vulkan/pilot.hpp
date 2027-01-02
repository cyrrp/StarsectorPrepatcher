#pragma once
#include "clipboard.hpp"
#include "pilot_audio.hpp"
#include "pilot_camera.hpp"
#include "pilot_stream.hpp"
#include <thread>

// zlib ABI. uncompress2 reports both byte counts, so trailing input is rejected.
extern "C" int uncompress2(unsigned char*, unsigned long*, const unsigned char*, unsigned long*);

// POS3 carries the camera, world, owner-drawn panel and a complete HLV5 sample.
struct Pilot {
    PilotInput input;
    int width{}, height{};
    PilotAudio sound;
    PilotCamera viewOffset;
    struct Ship { uint32_t id; int32_t owner; float x,y,hp; };
    struct Line { float x,y,dx1,dy1,dx2,dy2,width; uint32_t rgba; };
    struct State {
        uint32_t tick{}, player{};
        float arena{}, cameraX{},cameraY{},span{};
        bool tactical{}, paused{};
        struct Target { uint32_t id{}; float dx{},dy{}; } target;
        std::vector<Ship> ships;
    } state;
    Scene scene;
    Views views, previous;
    std::vector<Instance> overlay;
    PilotStream stream;
    bool following=true, frozen=true;
    float arenaHeight{}, pilotX{}, pilotY{};
    float offsetX{}, offsetY{}, zoom=height;
    float playerBackX{}, playerBackY{};
    Clock::time_point lastDisplay{};
    DisplayClock display;
    struct SectorView {
        int tick=-1;
        uint32_t steps{};
        float x{}, y{}, span{};
    } priorSector, currentSector;
    uint64_t frames{}, received{};
    std::vector<char> sending;
    size_t sent{};
    std::vector<std::byte> resume, campaignUI;
    VkExtent2D panelSize{};
    enum class Panel { Waiting, Sampling, Title, Sector, Encounter, NewOwner };
    Panel panel=Panel::Waiting;
    uint32_t generation{};
    bool encounterDialog{}, shownHud{}, shownMap{}, loadingFrame{}, showRates{};
    struct {
        uint32_t source{};
        float x{}, y{}, dx{}, dy{};
        bool active{};
    } video, priorVideo;
    struct Prefix { uint32_t type, bytes; } prefix{};
    size_t have{};
    std::vector<char> payload;
    std::vector<std::byte> layerBytes;
    std::vector<Line> lines;
    std::vector<Views::OverlaySprite> sprites, terrain, nebula;
    struct Center { float x, y; } priorTitle{}, currentTitle{};
    struct TerrainPose { float x, y, angle; };
    struct Motion { TerrainPose prior, current; size_t index; };
    std::unordered_map<uint32_t, Motion> terrainMotion, priorTerrain;
    struct Rates {
        Clock::time_point start{};
        uint32_t ticks{}, frames{};
        uint16_t tps{}, fps{};

        void sample(uint32_t tick, uint32_t presented) {
            auto now=Clock::now();
            if (start!=Clock::time_point{}) {
                double elapsed=std::chrono::duration<double>(now-start).count();
                if (elapsed<1) return;
                tps=uint16_t(std::lround((tick-ticks)/elapsed));
                fps=uint16_t(std::lround((presented-frames)/elapsed));
            }
            start=now;
            ticks=tick;
            frames=presented;
        }
    } rates;
    struct LayerFrame {
        uint32_t type=0x31434c46;
        uint16_t tps{}, fps{};
        float elapsed{},x{},y{},span{},mouseX{},mouseY{};
        uint32_t flags{}, count{}, width{}, height{};
        PilotInput::View pointer;
        PilotInput::PanelEvent events[56]{};
    } layerFrame;
    static_assert(offsetof(LayerFrame,events)==glbridge::MappedLayer::frameHeader);

    bool worldFlight() const {
        return panel==Panel::Encounter && views.tick()>=0 && !encounterDialog && (!input.tactical || video.active);
    }

    void submitLayer(float time,bool present=true) {
        auto& f=layerFrame;
        if (present) rates.sample(panel==Panel::Sector ? currentSector.steps : state.tick,scene.window->presented);
        f.tps=rates.tps;
        f.fps=rates.fps;
        f.elapsed=time;
        f.x=state.cameraX;
        f.y=state.cameraY;
        f.span=state.span;
        f.mouseX=input.mouseX;
        f.mouseY=height-1-input.mouseY;
        auto reset=input.takeReset();
        bool loss=reset==PilotInput::Reset::Inactive;
        bool flight=panel==Panel::Encounter;
        f.width=width;
        f.height=height;
        // Deliver the inactive edge alone. Preserve any keys queued after FocusIn.
        f.count=loss ? 0 : input.collect(f.events,flight);
        // Distortion uses the new image. Aiming uses the image under the event,
        // or the last presentation while the pointer is stationary.
        auto view=f.count ? input.queue.front().view : input.presented;
        f.pointer=panel==Panel::Sector || (worldFlight() && view.span>0)
            ? view : PilotInput::View{f.x,f.y,f.span};
        // Actions are only queued while active. Focus may since have moved on.
        bool inactive=loss || (!input.focused && input.queue.empty());
        f.flags=(reset!=PilotInput::Reset::None ? 16 : 0) | (inactive ? 128 : 0)
            | (flight ? 512 : panel==Panel::Sector ? 256 : 0) | (showRates ? 1024 : 0);
        bool& shown=input.tactical && !video.active ? shownMap : shownHud;
        bool playing=flight && views.tick()>=0;
        bool initial=present && playing && !shown;
        if (initial) shown=true;
        auto used=offsetof(LayerFrame,events)+sizeof(*f.events)*f.count;
        layerBytes.resize(used+(present ? campaignUI.size() : 0));
        std::memcpy(layerBytes.data(),&f,used);
        if (present) std::memcpy(layerBytes.data()+used,campaignUI.data(),campaignUI.size());
        scene.panels.frame(layerBytes,!playing || initial,present);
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
    };

    struct Replacement {
        uint32_t id, w, h;
        std::vector<uint32_t> data;
    };
    std::vector<Replacement> replacements;

    void image(Bytes& in, bool replacement=false) {
        auto w=in.get<uint32_t>(), h=in.get<uint32_t>(), magic=in.get<uint32_t>(), id=in.get<uint32_t>();
        auto pitch=in.get<uint32_t>(), rows=in.get<uint32_t>();
        if (magic!=txr1 || !id || (id & mip::flag) || !w || !h || w>pitch || h>rows || pitch>16384 || rows>16384 ||
            (replacement ? w!=pitch || h!=rows : !std::has_single_bit(pitch) || !std::has_single_bit(rows)) ||
            16+uint64_t(pitch)*rows*4 > (64u<<20) ||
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
        std::vector<uint32_t> data(size_t(w)*h);
        unsigned long bytes=data.size()*4, n=in.remaining;
        if (uncompress2(reinterpret_cast<unsigned char*>(data.data()), &bytes,
                        reinterpret_cast<const unsigned char*>(in.data), &n) != 0 ||
            bytes!=data.size()*4 || n!=in.remaining) throw std::runtime_error("Invalid compressed pilot image");
        in.remaining=0;
        if (replacement && views.material(id)) replacements.push_back({id,w,h,std::move(data)});
        else scene.append(views,region,w,data.data());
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

    Views::OverlaySprite sprite(Bytes& src, const char (&tag)[5]) {
        Views::OverlaySprite s{src.get<uint32_t>(),src.get<uint32_t>(),src.get<uint32_t>(),
           src.number(),src.number(),src.number(),src.number(),src.number(),
           src.number(),src.number(),src.number(),src.number()};
        if (!s.id || (s.id & mip::flag) || !views.material(s.id) ||
            (s.additive>1 && std::string_view(tag)!="TER2") ||
            !(s.argb>>24) || s.width<=0 || s.height<=0 || !s.du || !s.dv)
            throw std::runtime_error(std::string("Invalid sprite in ")+tag);
        return s;
    }

    void spriteLayer(Bytes& src, const char (&tag)[5], std::vector<Views::OverlaySprite>& layer) {
        layer.clear();
        if (!src.startsWith(tag)) return;
        src.get<uint32_t>();
        readSprites(src,tag,layer,src.get<uint32_t>());
    }

    void readSprites(Bytes& src, const char (&tag)[5], std::vector<Views::OverlaySprite>& layer, size_t size) {
        if (!size || size%48 || size>src.remaining || size/48>capacity)
            throw std::runtime_error(std::string("Invalid sprite layer length: ")+tag);
        layer.resize(size/48);
        for (auto& s : layer) s=sprite(src,tag);
    }

    // The opening deployment already needs the grid. Flight receives the texture before POS3.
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

    void cameraInput(Bytes& in) {
        if (in.get<uint32_t>()!=0x324d4143) throw std::runtime_error("Missing CAM2");
        auto oldPlayer=state.player, oldTarget=state.target.id;
        state.player=in.get<uint32_t>();
        state.target={in.get<uint32_t>()};
        viewOffset.minScale=in.number();
        viewOffset.maxScale=in.number();
        auto cameraFlags=in.get<uint32_t>();
        if (cameraFlags>3 || ((cameraFlags&2) && !state.target.id)) throw std::runtime_error("Invalid pilot camera flags");
        viewOffset.large=cameraFlags&1;
        bool focused=cameraFlags&2;
        if (oldPlayer!=state.player) input.cancelDrag();
        if (oldPlayer!=state.player || focused!=viewOffset.focused || (focused && state.target.id!=oldTarget)) {
            viewOffset.focus(focused);
            following=true;
        }
        if (!(viewOffset.minScale>0 && viewOffset.maxScale>=viewOffset.minScale))
            throw std::runtime_error("Invalid pilot zoom range");
        state.arena=in.number();
        arenaHeight=in.number();
        pilotX=in.number();
        pilotY=in.number();
        if (!(state.arena>0 && state.arena<1000000 && arenaHeight>0 && arenaHeight<1000000))
            throw std::runtime_error("Invalid map dimensions");
    }

    // TER2 packs the per-battle asteroid key above the blend bit. Objectives have no key.
    void sampleTerrain() {
        terrainMotion.clear();
        terrainMotion.reserve(terrain.size());
        for (size_t i=0;i<terrain.size();++i) {
            auto& s=terrain[i];
            auto key=s.additive>>1;
            if (!key) continue;
            s.additive&=1;
            TerrainPose pose{s.x,s.y,s.angle};
            auto old=priorTerrain.find(key);
            auto first=old==priorTerrain.end() ? pose : old->second.current;
            if (std::hypot(pose.x-first.x,pose.y-first.y)>128.f) first=pose;
            if (!terrainMotion.emplace(key,Motion{first,pose,i}).second)
                throw std::runtime_error("Duplicate asteroid key");
        }
    }

    // Sample immutable endpoints; a pair of poses can be presented many times.
    void presentPose(double t) {
        if (panel==Panel::Title) {
            state.cameraX=std::lerp(priorTitle.x,currentTitle.x,t);
            state.cameraY=std::lerp(priorTitle.y,currentTitle.y,t);
        }
        for (const auto& [key,motion]:terrainMotion) {
            const auto& [a,b,index]=motion;
            auto& s=terrain[index];
            s.x=std::lerp(a.x,b.x,t);
            s.y=std::lerp(a.y,b.y,t);
            s.angle=t==1 ? b.angle : a.angle+std::remainder(double(b.angle)-a.angle,360.)*t;
        }
    }

    void frame(Bytes& in) {
        applyReplacements();
        auto before=views.tick();
        bool retain=display.newPair(previous.tick(),before,previous.covers({in.data,in.remaining}),
                                    scene.window->presented,Clock::now());
        if (retain) {
            if (before>=0) previous.retain(views);
            priorTitle=currentTitle;
            priorVideo=video;
            priorTerrain.swap(terrainMotion);
        }
        views.read(in);
        uint32_t menuBytes=0;
        if (in.startsWith("TTL1")) {
            in.get<uint32_t>();
            state.cameraX=in.number();
            state.cameraY=in.number();
            currentTitle={state.cameraX,state.cameraY};
            if (before<0) priorTitle=currentTitle;
            auto spanX=in.number();
            state.span=in.number();
            menuBytes=in.get<uint32_t>();
            if (!menuBytes || spanX<=0 || state.span<=0)
                throw std::runtime_error("Invalid title camera");
            scene.sky.moving=true;
            scene.sky.image(in,views);
            for (const auto& star:scene.sky.stars) mipImage(star.id,true);
        } else cameraInput(in);
        lines.clear();
        views.readParts(in);
        spriteLayer(in,"TER2",terrain);
        sampleTerrain();
        scene.planets.read(in,views,retain);
        spriteLayer(in,"SPR1",sprites);
        if (menuBytes) {
            if (menuBytes>in.remaining) throw std::runtime_error("Short title panel");
            Bytes ui{in.data,menuBytes};
            commands(ui,Panel::Title);
            in.data+=menuBytes;
            in.remaining-=menuBytes;
        } else {
            if (in.startsWith("LIN1")) {
                in.get<uint32_t>();
                auto size=in.get<uint32_t>();
                if (!size || size%32 || size>in.remaining || size/32>capacity)
                    throw std::runtime_error("Invalid LIN1 length");
                lines.resize(size/32);
                for (auto& l : lines) {
                    l={in.number(),in.number(),in.number(),in.number(),in.number(),in.number(),
                       in.number(),in.get<uint32_t>()};
                    if (!(l.width>0)) throw std::runtime_error("Invalid LIN1 width");
                }
            }
            nestedPanel(in);
        }
        if (!views.bound()) throw std::runtime_error("Missing pilot bindings");
        if (before<0 && !nebula.empty() && !views.material(nebula.front().id))
            throw std::runtime_error("Missing nebula texture");
        views.shieldImages([this](uint32_t id) { mipImage(id); });
        scene.planets.materials([this](uint32_t id) { mipImage(id); });
        for (auto& s : terrain) if (s.full()) mipImage(s.id);
        for (auto& s : sprites) if (s.full()) mipImage(s.id);
        views.instances(true);
        state.tick=views.tick();
        ++received;
        if (menuBytes) return;

        state.ships.clear();
        views.contacts([&](auto s) { state.ships.push_back({s.id,s.owner,s.x,s.y,s.hp}); });
        if (state.target.id && std::none_of(state.ships.begin(),state.ships.end(),
                [&](auto& p){return p.id==state.target.id && p.hp>0;}))
            throw std::runtime_error("Missing pilot target");
        trackCamera();
    }

    // INS1 can select another pivot without advancing the physics tick.
    void trackCamera() {
        auto& target=state.target;
        playerBackX=playerBackY=target.dx=target.dy=0;
        previous.contacts([&](auto old) {
            if (old.id!=state.player && old.id!=target.id) return;
            for (const auto& s:state.ships) if (s.id==old.id && s.owner==old.owner) {
                if (s.id==state.player) { playerBackX=old.x-s.x; playerBackY=old.y-s.y; }
                if (s.id==target.id) { target.dx=old.x-s.x; target.dy=old.y-s.y; }
            }
        });
    }

    bool cameraJump() const {
        if (!following && !input.center) return false;
        if (video.source && !viewOffset.focused) return std::hypot(video.dx,video.dy)>128.f;
        return std::hypot(playerBackX,playerBackY)>128.f ||
            (viewOffset.focused && std::hypot(state.target.dx,state.target.dy)>128.f);
    }

    void logFlight() const {
        std::cerr<<"Flight tick="<<state.tick<<" snapshots="<<received<<" presents="<<frames<<"\n";
    }

    void resetScene(Panel next) {
        replacements.clear();
        input.scene=PilotInput::Scene::Waiting;
        scene.window->syncCursor();
        if (views.tick()>=0 && panel!=Panel::Title) logFlight();
        campaignUI.clear();
        panelSize={};
        panel=next;
        encounterDialog=shownHud=shownMap=loadingFrame=false;
        priorVideo=video={};
        views=Views{};
        previous=Views{};
        display={};
        input.presented={};
        priorSector=currentSector={};
        scene.sky={};
        scene.planets={};
        scene.jumps={};
        scene.details={};
        scene.cursorX=scene.cursorY=scene.rowHeight=0;
        sprites.clear();
        terrain.clear();
        terrainMotion.clear();
        priorTerrain.clear();
        nebula.clear();
        state={};
        viewOffset=PilotCamera{};
        frames=received=0;
        rates={};
        following=frozen=true;
        offsetX=offsetY=playerBackX=playerBackY=0;
        state.span=zoom=height;
        lines.clear();
        input.blur();
        input.tactical=false;
#ifdef VK_USE_PLATFORM_WIN32_KHR
        scene.window->wheel=0;
#endif
    }

    void sector(Bytes& in) {
        applyReplacements();
        if (views.tick()>=0) throw std::runtime_error("Campaign outside the local menu");
        state.tick=in.get<int32_t>();
        uint32_t progress=in.get<uint32_t>();
        state.paused=progress>>31;
        state.cameraX=in.number();
        state.cameraY=in.number();
        state.span=in.number();
        if (state.span<=0) throw std::runtime_error("Invalid campaign camera");
        scene.sky.campaign(in,views);
        for (const auto& star:scene.sky.stars) mipImage(star.id,true);
        spriteLayer(in,"TER1",terrain);
        scene.jumps.read(in,views,terrain.size(),[&](Bytes& src) { return sprite(src,"JMP1"); });
        scene.jumps.materials([&](uint32_t id) { mipImage(id); });
        bool retain=display.newPair(priorSector.tick,currentSector.tick,int64_t(state.tick)-priorSector.tick<=8,
                                    scene.window->presented,Clock::now());
        if (retain) priorSector=currentSector;
        currentSector={int(state.tick),progress&0x7fffffffu,state.cameraX,state.cameraY,state.span};
        scene.details.read(in,views,terrain.size(),128*state.span/height,retain);
        scene.details.materials([&](uint32_t id) { mipImage(id,true); });
        scene.planets.read(in,views,retain);
        scene.planets.materials([this](uint32_t id) { mipImage(id); });
        for (auto& s:terrain) mipImage(s.id,true);
        commands(in,Panel::Sector);
    }

    void commands(Bytes& in,Panel owner) {
        if (in.remaining<4) throw std::runtime_error("Invalid campaign panel");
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
        if ((flags & ~(camera|pan))>15 || camera==(feed|retained) || pan==(lesson|hover))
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
            }
            video={source,x,y};
            if (source==priorVideo.source) {
                video.dx=priorVideo.x-x;
                video.dy=priorVideo.y-y;
            }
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
        if (in.get<uint32_t>()!=0x31495543) throw std::runtime_error("Missing CUI1");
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
        case 0x315a4554: image(in); break;  // TEZ1
        case 0x315a5254: image(in,true); break;  // TRZ1
        case 0x31525053: // Standalone SPR1 from the owner's resource loader.
            if (panel!=Panel::Waiting || views.tick()>=0) throw std::runtime_error("Late loading screen");
            applyReplacements();
            readSprites(in,"SPR1",sprites,in.remaining);
            loadingFrame=true;
            break;
        case 0x31474b42: scene.sky.read(in,views); break; // BKG1
        case 0x31434553: sector(in); break; // SEC1
        case 0x31495543: encounter(in); break; // CUI1 before deployment
        case 0x31545352: // RST1. Old location may have reused texture names.
            if (in.get<uint32_t>()!=generation+1) throw std::runtime_error("Invalid scene change");
            ++generation;
            discardInput();
            resetScene(Panel::Waiting);
            break;
        case 0x33534f50: frame(in); break;  // POS3
        case 0x31534e49: { // INS1. Same physics tick, new controls and camera.
            if (views.tick()<0) throw std::runtime_error("Missing pilot pose");
            cameraInput(in);
            nestedPanel(in);
            trackCamera();
            break;
        }
        case 0x3149554d: { // MUI1, ordered requests issued by the owner.
            if (in.remaining<4 || in.remaining>64000)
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
                // Each new title supplies the owner's effective RC10 setting, retained across its scenes.
                if (in.remaining) showRates=in.get<uint32_t>()!=0;
                panel=Panel::Sampling;
                break;
            default: throw std::runtime_error("Unknown owner request");
            }
            break;
        }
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
                // The texture budget applies to one TXR1. An owner frame can
                // include multiple panel images and a full world snapshot.
                bool frame=prefix.type==0x33534f50 || prefix.type==0x31434553 ||  // POS3, SEC1
                    prefix.type==0x31495543 || prefix.type==0x31534e49;           // CUI1, INS1
                if (!prefix.bytes || prefix.bytes>(frame ? uint32_t(INT32_MAX) : 64u*1024*1024+24))
                    throw std::runtime_error("Invalid pilot packet");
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
        state.tactical=input.tactical && !video.active;
        bool drag=input.dragX || input.dragY;
        bool center=std::exchange(input.center,false);
        float sx=0,sy=0;
        if (center || (following && !drag)) {
            following=true;
            // The RC10 command shuttle can be outside the world's registered entities.
            offsetX=pilotX; offsetY=pilotY;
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
        if (drag) {
            // A later drag starts at the clamped Home view even in the same frame.
            if (center) project();
            offsetX=state.cameraX-input.dragX*viewOffset.factor();
            offsetY=state.cameraY+input.dragY*viewOffset.factor();
            input.dragX=input.dragY=0;
            following=false;
        }
        project();
        state.paused=input.paused || frozen;
        auto now=Clock::now();
        auto dt=frames ? std::chrono::duration<float>(now-lastDisplay).count() : 1.f/60;
        lastDisplay=now;
        // The current mouse target uses this frame's view. Movement towards
        // the cursor and zoom changes appear on the next displayed frame.
        if (!state.tactical && !encounterDialog) {
            for (auto step : input.scroll) viewOffset.wheel(step);
            auto mx=viewOffset.tutorial ? viewOffset.lessonX : input.mouseX;
            auto my=viewOffset.tutorial ? viewOffset.lessonY : height-1-input.mouseY;
            viewOffset.advance(mx-width*.5f,my-height*.5f,dt,sx,sy,height);
        }
        input.scroll.clear();
    }

    void flush() {
        if (sending.empty()) return;
        sent+=stream.write(sending.data()+sent,sending.size()-sent,false);
        if (sent==sending.size()) {
            sending.clear();
            sent=0;
        }
    }

    // Queue complete MSN1 messages in order, even while a partial write is pending.
    void forward(std::span<const std::byte> body) {
        if (body.empty()) return;
        if (body.size()<4 || body.size()>65536) throw std::runtime_error("Invalid mission command");
        std::array<uint32_t,3> header{0x314e534d,uint32_t(body.size()),generation};
        auto p=reinterpret_cast<const char*>(header.data());
        sending.insert(sending.end(),p,p+sizeof header);
        p=reinterpret_cast<const char*>(body.data());
        sending.insert(sending.end(),p,p+body.size());
    }

    void forward() { forward(scene.panels.response()); }

    void windowSize(int w,int h) {
        display={};
        input.presented={};
        width=w;
        height=h;
        std::array<int32_t,3> size{12,width,height}; // MSN1 WINDOW
        forward(std::as_bytes(std::span{size}));
        flush();
        if (views.tick()<0) zoom=height;
        else if (panel==Panel::Encounter) project();
    }

    void panelInfo() {
        // The same window survives owner changes. Focus, pointer and extent may
        // all have changed while the new JVM was loading.
        scene.window->samplePointer();
        scene.window->events();
        // Record subsequent focus loss, but still ignore gestures on the retained image.
        input.scene=PilotInput::Scene::Sampled;
        if (input.width!=width || input.height!=height) windowSize(input.width,input.height);
        std::array<int32_t,6> info{15,scene.panels.textureUnits(),int(input.focused),
            int(input.mouseX),height-1-int(input.mouseY),scene.panels.attributeLimit()};
        forward(std::as_bytes(std::span{info}));
        flush();
        panel=Panel::Waiting;
    }

    void finish() {
        constexpr uint32_t quit=16;
        forward(std::as_bytes(std::span{&quit,1}));
        stream.finish(std::span(sending).subspan(sent));
        if (received && panel!=Panel::Title) logFlight();
    }

    void checkMissionDisplay() {
        // running() can detach between frames, and draw() can lose its reply.
        // Mission controls require the panel. Send QUIT so the host closes the journal.
        if (!scene.panels.active()) {
            finish();
            throw std::runtime_error("Mission display unavailable");
        }
    }

    void routeInput() {
        bool flight=panel==Panel::Encounter && views.tick()>=0 && !encounterDialog;
        input.ownerEvents(flight && !input.tactical,flight && video.active);
        forward();
        flush();
    }

    VkExtent2D inputSize() {
        auto extent=scene.window->inputSize();
        if (extent.width && (width!=int(extent.width) || height!=int(extent.height)))
            windowSize(int(extent.width),int(extent.height));
        input.project(width,height);
        return extent;
    }

    void inputOnly() {
        submitLayer(state.tick/60.f,false);
        scene.panels.receive(scene,false);
        checkMissionDisplay();
        routeInput();
    }

    bool acquire() {
        auto matched=scene.acquireTarget(panelSize);
        auto extent=inputSize();
        if (matched) return true;
        // An older click can arrive in the same OS poll as a resize. Let the old
        // panel consume that batch, without presenting it into a different surface.
        if (!input.queue.empty() && panelSize.width==extent.width && panelSize.height==extent.height) {
            inputOnly();
        } else {
            flush();
            stream.wait(*scene.window,!sending.empty(),2);
        }
        return false;
    }

    bool present() {
        bool dispatched=false;
        auto count=scene.window->presented;
        // Deliver the reply even if the window closes during the GPU wait.
        scene.draw(state.cameraX,state.cameraY,state.span,false,[this] {
            checkMissionDisplay();
            routeInput();
        });
        if (count!=scene.window->presented) {
            input.presented=panel==Panel::Sector || worldFlight()
                ? PilotInput::View{state.cameraX,state.cameraY,state.span} : PilotInput::View{};
            scene.window->pace([&] {
                inputOnly();
                dispatched=true;
            });
        }
        return dispatched;
    }

    float sectorPose() {
        auto& a=priorSector;
        auto& b=currentSector;
        bool cut=panel!=Panel::Sector || state.paused || a.steps==b.steps || a.span!=b.span ||
                 std::hypot(a.x-b.x,a.y-b.y)>128*b.span/height;
        float t=display.sample(a.tick,b.tick,Clock::now(),cut);
        state.cameraX=std::lerp(a.x,b.x,t);
        state.cameraY=std::lerp(a.y,b.y,t);
        return t;
    }

    void campaign() {
        float t=sectorPose();
        submitLayer(state.tick/60.f);
        scene.details.lag=1-t;
        scene.snapshot({});
        scene.overlay({},state.cameraX,state.cameraY,state.span,&views,{},terrain);
        scene.planets.prepare(views,state.cameraX,state.cameraY,state.span,t,scene.projection);
        present();
    }

    void drawLines() {
        for (auto& l : lines) {
            float x=width*.5f+(l.x-state.cameraX)*(height/state.span);
            float y=height*.5f-(l.y-state.cameraY)*(height/state.span);
            float dx=l.dx2-l.dx1,dy=l.dy1-l.dy2,len=std::hypot(dx,dy);
            if (!(len>0)) continue;
            uint32_t c=l.rgba;
            overlay.push_back({{x+(l.dx1+l.dx2)*.5f,y-(l.dy1+l.dy2)*.5f,len,l.width},
                {dx/len,dy/len,0,0},{(c>>24)/255.f,((c>>16)&255)/255.f,((c>>8)&255)/255.f,(c&255)/255.f}});
        }
    }

    int run(const char* path,const std::filesystem::path& shaders) {
        stream.connect(path);
        sound.connect(path);
        scene.readback=false;
        scene.window.emplace().open(&input);
        scene.open();
        windowSize(int(scene.projection.width),int(scene.projection.height));
        scene.dynamicAtlas=true;
        scene.flightAtlas(views);
        scene.resources(capacity);
        scene.graphics(shaders);
        try {
            for (;;) {
                auto start=Clock::now();
                bool ready=scene.panels.running();
                checkMissionDisplay();
                // Events collected by wait() or still pending belong to the last displayed panel.
                scene.window->events();
                sound.mute(input.muted);
                if (!receive()) break;
                if (panel==Panel::NewOwner) {
                    generation=0;
                    stream.finish(std::span(sending).subspan(sent));
                    sending.clear();
                    sent=0;
                    if (!stream.reconnect(path,*scene.window)) return 0;
                    sound.connect(path);
                    forward(resume);
                    resume.clear();
                    windowSize(input.width,input.height);
                    discardInput();
                    panel=Panel::Waiting;
                }
                if (panel==Panel::Sampling && ready) panelInfo();
                if (panel==Panel::Waiting || !ready) {
                    // The initial loading screen is already available before the GL panel.
                    // Later scene transitions keep their last full frame.
                    if (views.tick()<0 && !sprites.empty() && (loadingFrame || scene.window->dirty)) {
                        if (scene.acquireTarget() && scene.window->chain) {
                            auto span=float(scene.projection.height);
                            scene.snapshot({});
                            scene.overlay({},0,0,span,&views,sprites);
                            scene.draw(0,0,span,true);
                            loadingFrame=false;
                        }
                    } else scene.redrawLastFrame();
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
                if (!frames && !title) {
                    input.cancelDrag();
                    input.scroll.clear();
                }
                bool cut=(!title && (input.paused || frozen || cameraJump())) || !previous.continuous(views);
                double t=display.sample(previous.tick(),views.tick(),Clock::now(),cut);
                bool interpolate=t<1;
                if (!title) camera(1-t);
                presentPose(t);
                float pixel = state.span/height;
                auto& source=interpolate ? previous : views;
                auto pose=source.pose(interpolate ? &views : nullptr, t);
                submitLayer(float(pose.time));
                auto packet=source.instances(pose,pixel);
                scene.snapshot(packet);
                overlay.clear();
                if (!state.tactical) drawLines();
                auto foreground=state.tactical ? std::span<Views::OverlaySprite>{} : std::span(sprites);
                scene.overlay(overlay,state.cameraX,state.cameraY,state.span,&views,foreground,terrain,nebula);
                scene.planets.prepare(views,state.cameraX,state.cameraY,state.span,t,scene.projection);
                bool dispatched=present();
                ++frames;
                // Wake early for controls or an arriving state. Paused windows only need
                // to repaint on demand and keep the host informed that the pilot is here.
                bool scrolling=input.tactical && input.focused;
                int idle=!title && state.paused && !scrolling && (!viewOffset.active() || input.tactical) ? 80 : 8;
                int spent=std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now()-start).count();
                if (spent<idle && !dispatched && input.queue.empty()) {
                    stream.wait(*scene.window,!sending.empty(),idle-spent);
                }
            }
        } catch (const Window::Closed&) {
            // The same poll can deliver keys, a resize and Close. The display
            // still owns the input state, but no surface needs to be acquired.
            while (!input.waiting() && !input.queue.empty() && scene.panels.running()) {
                inputSize();
                inputOnly();
            }
        }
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
