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
    static constexpr int minWidth=1024, minHeight=768;
    // Retain X11 evdev codes and event numbers on the pilot/legacy boundary.
    enum Kind { keyDown=2, keyUp, buttonDown, buttonUp, motion };
    struct Event {
        int kind, detail, x, y, state;
        uint16_t character{};
        int width{}, height{};
        bool resized{};
    };
#ifndef VK_USE_PLATFORM_WIN32_KHR
    static constexpr uint32_t mask = XCB_EVENT_MASK_KEY_PRESS | XCB_EVENT_MASK_KEY_RELEASE |
        XCB_EVENT_MASK_BUTTON_PRESS | XCB_EVENT_MASK_BUTTON_RELEASE | XCB_EVENT_MASK_POINTER_MOTION |
        XCB_EVENT_MASK_ENTER_WINDOW | XCB_EVENT_MASK_LEAVE_WINDOW |
        XCB_EVENT_MASK_FOCUS_CHANGE | XCB_EVENT_MASK_KEYMAP_STATE | XCB_EVENT_MASK_STRUCTURE_NOTIFY;
#endif

    uint32_t held{};
    std::deque<uint8_t> changes;
    bool paused = true, tactical{}, help{}, muted{}, quit{}, center{};
    int width{}, height{}, eventWidth{}, eventHeight{};
    float mouseX{}, mouseY{}, dragX{}, dragY{};
    std::vector<int8_t> scroll;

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
    enum class Scene { Direct, Waiting, Sampled, Visible };
    Scene scene{};
    enum class Reset { None, Clear, Inactive };
    Reset reset{};
    bool route{}, stock{}, focused=true;
    bool waiting() const { return scene==Scene::Waiting || scene==Scene::Sampled; }
    bool gameCursor() const { return scene==Scene::Visible && focused; }
    std::deque<Event> queue;
    size_t routed{};
    size_t collect(LegacyEvent* dst, bool encounter=false) {
        routed=std::min<size_t>(56,queue.size());
        for (size_t i=0;i<routed;i++) {
            auto& k=queue[i];
            // Handle adjacent keys in one RC10 frame. The next mouse action
            // belongs to the panel selected by that group of keys.
            if (k.width!=queue.front().width || k.height!=queue.front().height ||
                    (encounter && i && queue[i-1].kind<=keyUp && k.kind>keyUp)) {
                routed=i;
                break;
            }
            dst[i]={k.kind,k.detail,k.x,k.height-1-k.y,int32_t(k.state | uint32_t(k.character)<<16)};
            bool button=(k.kind==buttonDown || k.kind==buttonUp) && k.detail<=3;
            if ((k.kind==buttonDown && k.detail==1) || (encounter && button))
                routed=i+1;
        }
        return routed;
    }

    // The owner handles all game bindings. Only camera gestures and local
    // output controls also belong to the window during campaign flight.
    void ownerEvents(bool flight, bool video=false) {
        for (size_t i=0;i<routed;i++) {
            const auto& e=queue.front();
            if (e.kind==keyDown || e.kind==keyUp) {
                if ((flight || e.kind==keyUp) && (e.detail==58 || e.detail==110)) key(e,e.kind==keyDown);
            } else {
                pointer(e.x,e.y);
                if (flight && e.kind!=motion && e.detail==2) dragging=e.kind==buttonDown && inside && !e.resized;
                if ((flight || video) && inside && e.kind==buttonDown && (e.detail==4 || e.detail==5))
                    scroll.push_back(e.detail==4 ? 1 : -1);
            }
            queue.pop_front();
        }
        routed=0;
    }

    void resume(uint64_t mask) {
        if (!routed) return;
        for (size_t i=0;i<routed;i++) {
            auto kind=queue.front().kind;
            if (!(mask & (1ull<<i)) || kind==keyUp || kind==buttonUp || kind==motion)
                event(queue.front(),true);
            else if (kind==buttonDown) pointer(queue.front().x,queue.front().y);
            queue.pop_front();
        }
        routed=0;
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
        if (kind == XCB_FOCUS_IN) {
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
        // A fast focus round trip is still a loss. The next scene starts from
        // its own sample and must not inherit a pause from the previous one.
        if (scene==Scene::Waiting) reset=Reset::Clear;
        else if (!focused) reset=Reset::Inactive;
        else if (reset==Reset::None) reset=Reset::Clear;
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
        if (waiting() || !focused) {
            if (kind!=keyDown && kind!=keyUp) pointer(e.x,e.y);
            return;
        }
        if (!dispatch && (route || !queue.empty() || width!=eventWidth || height!=eventHeight)) {
            // The first event in a new client area follows its WINDOW, even in a single OS poll.
            e.width=eventWidth;
            e.height=eventHeight;
            if (kind==motion && queue.size()>routed && queue.back().kind==motion && queue.back().state==e.state
                    && queue.back().width==e.width && queue.back().height==e.height)
                queue.back()=e;
            else queue.push_back(e);
            return;
        }
        if (kind == keyDown || kind == keyUp) {
            key(e, kind == keyDown);
        } else {
            pointer(e.x,e.y);
            if (kind==motion) return;
            bool press = kind == buttonDown;
            if (e.detail == 2) dragging = press && inside && !e.resized;
            if (!press && (e.detail==1 || e.detail==3)) change(1u<<(e.detail==1 ? 8 : 9),false);
            if (!press || !inside) return;
            if (!route && e.detail==1 && (!stock || help) && cockpit()) return;
            if (e.detail == 4 || e.detail == 5) scroll.push_back(e.detail==4 ? 1 : -1);
            if (tactical) return;
            if (e.detail==1 || e.detail==3) change(1u<<(e.detail==1 ? 8 : 9),true);
        }
    }

    void resize(unsigned w, unsigned h) {
        if (w<minWidth || h<minHeight || (int(w)==eventWidth && int(h)==eventHeight)) return;
        eventWidth=int(w);
        eventHeight=int(h);
        cancelDrag();
        // An older queued middle-button press must not restart a cancelled drag.
        for (auto& e:queue) e.resized=true;
        if (!width || waiting()) project(eventWidth,eventHeight);
    }

    // Window callbacks may have already advanced past the next queued event.
    void project(int w,int h) {
        if (width!=w || height!=h) {
            width=w;
            height=h;
            if (positioned) pointer(lastX,lastY);
            else { mouseX=width/2; mouseY=height/2; }
        }
        while (!route && !queue.empty() && queue.front().width==w && queue.front().height==h) {
            event(queue.front(),true);
            queue.pop_front();
        }
    }
    void heldOnFocus(int k) { down[k] = 1; }

private:
    int lastX{},lastY{};
    bool dragging{}, inside{}, positioned{};
    uint8_t down[256]{};

    // Same visible controls as FlightLayer when there is no legacy panel to own the event.
    bool cockpit() {
        auto hit=[&](int x,int y,int w,int h) {
            return mouseX>=x && mouseX<x+w && mouseY>=y && mouseY<y+h;
        };
        if (help ? hit(width/2+255,height/2-203,103,26) : hit(16,16,218,24)) help=!help;
        else if (help) return true;
        else if (tactical ? hit(16,53,117,24) : hit(width-182,16,166,200)) toggle(false);
        else if (!tactical && paused && hit(width/2-110,height-98,220,82)) toggle(true);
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

    void pointer(int x,int y) {
        lastX=x;
        lastY=y;
        inside=x>=0 && y>=0 && x<width && y<height;
        float nx=std::clamp(x,0,std::max(width-1,0)), ny=std::clamp(y,0,std::max(height-1,0));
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
