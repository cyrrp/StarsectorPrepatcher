#pragma once

#ifndef VK_USE_PLATFORM_WIN32_KHR
#include <xcb/xcb.h>
#endif
#include <algorithm>
#include <bit>
#include <cstdint>
#include <cmath>
#include <cstdlib>
#include <deque>
#include <cstring>
#include <vector>

struct PilotInput {
    // Retain X11 evdev codes and event numbers on the pilot/legacy boundary.
    enum Kind { keyDown=2, keyUp, buttonDown, buttonUp, motion };
    struct Pixel { int x,y; };
    struct Event {
        int kind, detail, x, y, state;
        uint16_t character{};
        Pixel pixel{}, campaign{};
        bool resized{};
    };
#ifndef VK_USE_PLATFORM_WIN32_KHR
    static constexpr uint32_t mask = XCB_EVENT_MASK_KEY_PRESS | XCB_EVENT_MASK_KEY_RELEASE |
        XCB_EVENT_MASK_BUTTON_PRESS | XCB_EVENT_MASK_BUTTON_RELEASE | XCB_EVENT_MASK_POINTER_MOTION |
        XCB_EVENT_MASK_FOCUS_CHANGE | XCB_EVENT_MASK_KEYMAP_STATE | XCB_EVENT_MASK_STRUCTURE_NOTIFY;
#endif

    uint32_t held{};
    std::deque<uint8_t> changes;
    bool paused = true, tactical{}, help{}, muted{}, quit{}, center{};
    float mouseX = 512, mouseY = 320, dragX{}, dragY{};
    std::vector<int8_t> scroll;

    struct Fit { int x,y,w,h; };
    static Fit fit(int w, int h) {
        int fittedWidth=std::clamp(h*1024/640,1,w), fittedHeight=std::clamp(w*640/1024,1,h);
        return {(w-fittedWidth)/2,(h-fittedHeight)/2,fittedWidth,fittedHeight};
    }

    // PIN2 sends a complete held state and preserves event order, even a
    // modifier and a number key that both went down and up in one frame.
    void change(uint32_t bit, bool press) {
        if (!bit || bool(held & bit)==press) return;
        changes.push_back(uint8_t(std::countr_zero(bit) | (press ? 0 : 128)));
        held^=bit;
    }

    template<typename Controls> void drain(Controls& c) {
        while (!changes.empty() && c.count<std::size(c.edges)) {
            auto k=changes.front();
            changes.pop_front();
            c.edges[c.count++]=k;
            if (k<32) c.pressed|=1u<<k;
        }
        c.held=held;
        // A particularly busy frame can cross the fixed packet boundary.
        // Undo the unreported transitions for the end state of this batch.
        for (auto k : changes) if (!(k&32)) c.held^=1u<<(k&31);
        reported=c.held;
    }

    // Let old UI plugins consume input before applying it as a flight command. The first
    // 56 bits of the reply belong to this batch, leaving a byte for panel actions.
    // FLC1 keeps the original X11 state in the low word and the RC10 character in the high word.
    struct LegacyEvent { int32_t type, code, x, y, modifiers; };
    bool route{}, stock{}, cancelPanel{}, awaitingScene{}, focused=true;
    std::deque<Event> queue;
    size_t routed{};
    Pixel sectorPointer() const {
        return positioned ? project(lastX,lastY,1280,800) : Pixel{640,400};
    }
    size_t collect(LegacyEvent* dst, bool sector=false, bool encounter=false) {
        routed=std::min<size_t>(56,queue.size());
        for (size_t i=0;i<routed;i++) {
            auto& k=queue[i];
            auto p=sector ? k.campaign : k.pixel;
            dst[i]={k.kind,k.detail,p.x,(sector ? 799 : 639)-p.y,int32_t(k.state | uint32_t(k.character)<<16)};
            // Panels can change on mouse-down. In a campaign battle RC10 can
            // also switch panels on a key press or on button release.
            bool button=(k.kind==buttonDown || k.kind==buttonUp) && k.detail<=3;
            if ((k.kind==buttonDown && k.detail==1) || (encounter && (k.kind==keyDown || button)))
                routed=i+1;
        }
        return routed;
    }

    // The owner handles all game bindings. Only camera gestures and local
    // output controls also belong to the window during campaign flight.
    void ownerEvents(bool flight) {
        for (size_t i=0;i<routed;i++) {
            const auto& e=queue.front();
            if (e.kind==keyDown || e.kind==keyUp) {
                if ((flight || e.kind==keyUp) && (e.detail==58 || e.detail==110)) key(e,e.kind==keyDown);
            } else {
                pointer(e.x,e.y,e.pixel);
                if (flight && e.kind!=motion) {
                    if (e.detail==2) dragging=e.kind==buttonDown && inside && !e.resized;
                    if (inside && e.kind==buttonDown && (e.detail==4 || e.detail==5))
                        scroll.push_back(e.detail==4 ? 1 : -1);
                }
            }
            queue.pop_front();
        }
        routed=0;
    }

    void resume(uint64_t mask) {
        // Mission surfaces return RC10's resulting pause and map state, even for
        // changes initiated by a dialog or a widget with no new physical event.
        bool mission=mask & (1ull<<62);
        if (!routed && !mission) return;
        for (size_t i=0;i<routed;i++) {
            auto kind=queue.front().kind;
            if (!(mask & (1ull<<i)) || kind==keyUp || kind==buttonUp || kind==motion)
                event(queue.front(),true);
            else if (kind==buttonDown) pointer(queue.front().x,queue.front().y,queue.front().pixel);
            queue.pop_front();
        }
        routed=0;
        if (mission) {
            if (mask & (1ull<<58)) help=!help;
            if (tactical != bool(mask & (1ull<<57))) toggle(false);
            paused=!focused || (mask & (1ull<<56));
            return;
        }
        if (mask & (1ull<<56)) help=!help;
        if (mask & (1ull<<57)) toggle(true);
        if (mask & (1ull<<58)) toggle(false);
    }

#ifndef VK_USE_PLATFORM_WIN32_KHR
    xcb_window_t id{};
    bool syncKeys{};
    void init(xcb_connection_t* x, xcb_window_t window) {
        id = window;
        if (auto* size = xcb_get_geometry_reply(x, xcb_get_geometry(x, id), nullptr)) {
            resize(size->width, size->height);
            std::free(size);
        }
    }

    void event(const xcb_generic_event_t& e, uint16_t character=0) {
        int kind = e.response_type & 127;
        if (kind >= keyDown && kind <= motion) {
            // Key, button and motion events share this part of the X11 wire layout.
            xcb_key_press_event_t k{};
            std::memcpy(&k, &e, sizeof k);
            if (k.event == id) event(Event{kind, k.detail, k.event_x, k.event_y, k.state, character});
            return;
        }
        if (kind == XCB_CONFIGURE_NOTIFY) {
            auto& size = reinterpret_cast<const xcb_configure_notify_event_t&>(e);
            if (size.window == id) resize(size.width, size.height);
        } else if (kind == XCB_FOCUS_IN) {
            syncKeys = reinterpret_cast<const xcb_focus_in_event_t&>(e).event == id;
            if (syncKeys) focused=true;
        } else if (kind == XCB_KEYMAP_NOTIFY && syncKeys) {
            // Held on focus return, including Space, must be released before use.
            syncKeys = false;
            auto& m = reinterpret_cast<const xcb_keymap_notify_event_t&>(e);
            for (int k = 8; k < 256; ++k) down[k] = (m.keys[k/8-1] >> (k%8)) & 1;
        } else if (kind == XCB_FOCUS_OUT) {
            if (reinterpret_cast<const xcb_focus_out_event_t&>(e).event != id) return;
            focused=false;
            blur();
        }
    }
#endif

    void stopRouting() {
        route=false;
        blur();
    }

    void cancelDrag() {
        dragging=false;
        dragX=dragY=0;
    }

    void blur() {
        cancelPanel=true;
        routed=0;
        queue.clear();
        paused = true;
        cancelDrag();
        scroll.clear();
        // Discard input still local to the window. Release modifiers the owner has seen.
        changes.clear();
        held=reported;
        releaseControls();
        for (auto& k : down) k = 0;
    }

    void event(Event e, bool dispatch=false) {
        auto kind=e.kind;
        if (!dispatch) {
            e.pixel=project(e.x,e.y);
            if (route) e.campaign=project(e.x,e.y,1280,800);
        }
        if (awaitingScene) {
            if (kind!=keyDown && kind!=keyUp) pointer(e.x,e.y,e.pixel);
            return;
        }
        if (route && !dispatch) {
            if (kind==motion && queue.size()>routed && queue.back().kind==motion && queue.back().state==e.state)
                queue.back()=e;
            else queue.push_back(e);
            return;
        }
        if (kind == keyDown || kind == keyUp) {
            key(e, kind == keyDown);
        } else {
            pointer(e.x,e.y,e.pixel);
            if (kind==motion) return;
            bool press = kind == buttonDown;
            if (e.detail == 2) dragging = press && inside && !e.resized;
            if (!press && (e.detail==1 || e.detail==3)) change(1u<<(e.detail==1 ? 8 : 9),false);
            if (!press || !inside) return;
            if (!dispatch && e.detail==1 && (!stock || help) && cockpit()) return;
            if (e.detail == 4 || e.detail == 5) scroll.push_back(e.detail==4 ? 1 : -1);
            if (tactical) return;
            if (e.detail==1 || e.detail==3) change(1u<<(e.detail==1 ? 8 : 9),true);
        }
    }

    void resize(unsigned w, unsigned h) {
        if (!w || !h) return;
        viewport=fit(w,h);
        cancelDrag();
        // An older queued middle-button press must not restart a cancelled drag.
        for (auto& e:queue) e.resized=true;
        if (positioned) pointer(lastX,lastY,project(lastX,lastY));
    }
    void heldOnFocus(int k) { down[k] = 1; }

private:
    Fit viewport{0,0,1024,640};
    int lastX{},lastY{};
    bool dragging{}, inside{}, positioned{};
    uint8_t down[256]{};

    // Same visible controls as FlightLayer when there is no legacy panel to own the event.
    bool cockpit() {
        auto hit=[&](int x,int y,int w,int h) {
            return mouseX>=x && mouseX<x+w && mouseY>=y && mouseY<y+h;
        };
        if (help ? hit(767,117,103,26) : hit(16,16,218,24)) help=!help;
        else if (help) return true;
        else if (tactical ? hit(16,53,117,24) : hit(842,16,166,200)) toggle(false);
        else if (!tactical && paused && hit(402,542,220,82)) toggle(true);
        else return false;
        return true;
    }

    // Keep accepted key transitions before Tab, including a modifier down
    // in the same batch. The tactical map takes over physical holds.
    uint32_t reported{};
    void releaseControls() {
        for (int bit : {6, 14, 15}) change(1u << bit,false);
        held = 0;
    }

    void toggle(bool pause) {
        if (pause) {
            // Space freezes physics. RC10 still consumes ship input on pause.
            paused = !paused;
            return;
        }
        tactical = !tactical;
        if (stock) {
            cancelDrag();
            scroll.clear();
        }
        releaseControls();
        for (auto& state : down) if (state) state = 1;
    }

    // Match gl_layer.frag at physical pixel centers. Keep out-of-bounds events
    // outside the panel, including negative coordinates in the letterbox bars.
    Pixel project(int x,int y,int w=1024,int h=640) const {
        return {int(std::floor((x-viewport.x+.5)*w/viewport.w)),
                int(std::floor((y-viewport.y+.5)*h/viewport.h))};
    }

    void pointer(int x,int y,Pixel p) {
        lastX=x;
        lastY=y;
        inside=p.x>=0 && p.y>=0 && p.x<1024 && p.y<640;
        float nx=std::clamp(p.x,0,1023), ny=std::clamp(p.y,0,639);
        if (dragging) { dragX += nx-mouseX; dragY += ny-mouseY; }
        mouseX = nx; mouseY = ny; positioned = true;
    }

    // Xorg/Xwayland evdev positions. The same physical keys work in both US and RU.
    void key(const Event& e, bool press) {
        auto k = e.detail;
        if (k < 8 || k > 255) return;
        // Physical keys only. CombatState resolves their actions and modifiers.
        constexpr uint8_t codes[]{25,39,38,40,24,26,50,53,0,0,41,55,52,27,37,64,54,28,42,43,
                                   10,11,12,13,14,15,16,17,18,19,36,29};
        auto alias=k==62 ? 50 : k==105 ? 37 : k==108 ? 64 : k;
        // U and Backslash have no bit in the held mask.
        int edge = k==30 ? 32 : k==51 ? 33 : 0;
        uint32_t action = 0;
        for (unsigned i = 0; i < sizeof codes; ++i)
            if (codes[i] == alias) action = 1u << i;
        if (!press) {
            auto previous = down[k];
            down[k] = 0;
            int other=alias==50 ? 62 : alias==37 ? 105 : alias==64 ? 108 : alias;
            if (edge && previous==2) changes.push_back(uint8_t(edge | 128));
            if (previous==2 && down[alias]!=2 && down[other]!=2) change(action,false);
            return;
        }
        if (down[k]) return;
        down[k] = 1;
        switch (k) {
            case 9: quit = true; return;
            case 67: help = !help; return;
            case 58: muted = !muted; return;
            case 110: center = true; return;
            case 65: case 23: toggle(k==65); return;
        }
        if (tactical) return;
        if (edge) { down[k]=2; changes.push_back(uint8_t(edge)); }
        if (action) { down[k]=2; change(action,true); }
    }
};
