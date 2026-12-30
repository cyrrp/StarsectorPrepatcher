#pragma once

#ifndef VK_USE_PLATFORM_WIN32_KHR
#include <xcb/xcb.h>
#endif
#include <algorithm>
#include <cstdint>
#include <cmath>
#include <cstdlib>
#include <deque>
#include <cstring>

struct PilotInput {
    // Retain X11 evdev codes and event numbers on the pilot/legacy boundary.
    enum Kind { keyDown=2, keyUp, buttonDown, buttonUp, motion };
    struct Event {
        int kind, detail, x, y, state;
        uint32_t time;
    };
#ifndef VK_USE_PLATFORM_WIN32_KHR
    static constexpr uint32_t mask = XCB_EVENT_MASK_KEY_PRESS | XCB_EVENT_MASK_KEY_RELEASE |
        XCB_EVENT_MASK_BUTTON_PRESS | XCB_EVENT_MASK_BUTTON_RELEASE | XCB_EVENT_MASK_POINTER_MOTION |
        XCB_EVENT_MASK_FOCUS_CHANGE | XCB_EVENT_MASK_KEYMAP_STATE | XCB_EVENT_MASK_STRUCTURE_NOTIFY;
#endif

    uint32_t held{}, pressed{};
    int group = -1;
    bool paused = true, tactical{}, help{}, muted{}, quit{}, center{};
    float mouseX = 512, mouseY = 320, scroll{}, dragX{}, dragY{};

    struct Fit { int x,y,w,h; };
    static Fit fit(int w, int h) {
        int fittedWidth=std::clamp(h*1024/640,1,w), fittedHeight=std::clamp(w*640/1024,1,h);
        return {(w-fittedWidth)/2,(h-fittedHeight)/2,fittedWidth,fittedHeight};
    }

    void sent() { pressed = 0; group = -1; }

    // Let old UI plugins consume input before applying it as a flight command. The first
    // 56 bits of the reply belong to this batch, leaving a byte for panel actions.
    struct LegacyEvent { int32_t type, code, x, y, modifiers; };
    bool route{};
    std::deque<Event> queue;
    size_t routed{};
    size_t collect(LegacyEvent* dst) {
        routed=std::min<size_t>(56,queue.size());
        for (size_t i=0;i<routed;i++) {
            auto& k=queue[i];
            int x=k.x-viewport.x, y=k.y-viewport.y;
            dst[i]={k.kind,k.detail,int(std::floor(x*1024./viewport.w)),
                    639-int(std::floor(y*640./viewport.h)),k.state};
            // A panel can change the pause or map state on mouse-down. Resolve its
            // action before dispatching later keys, even when both arrived together.
            if (k.kind==buttonDown && k.detail==1) routed=i+1;
        }
        return routed;
    }

    void resume(uint64_t mask) {
        if (!routed) return;
        for (size_t i=0;i<routed;i++) {
            auto kind=queue.front().kind;
            if (!(mask & (1ull<<i)) || kind==keyUp || kind==buttonUp)
                event(queue.front(),true);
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

    void event(const xcb_generic_event_t& e) {
        int kind = e.response_type & 127;
        if (kind >= keyDown && kind <= motion) {
            // Key, button and motion events share this part of the X11 wire layout.
            xcb_key_press_event_t k{};
            std::memcpy(&k, &e, sizeof k);
            if (k.event == id) event(Event{kind, k.detail, k.event_x, k.event_y, k.state, k.time});
            return;
        }
        if (kind == XCB_CONFIGURE_NOTIFY) {
            auto& size = reinterpret_cast<const xcb_configure_notify_event_t&>(e);
            if (size.window == id) resize(size.width, size.height);
        } else if (kind == XCB_FOCUS_IN) {
            syncKeys = reinterpret_cast<const xcb_focus_in_event_t&>(e).event == id;
        } else if (kind == XCB_KEYMAP_NOTIFY && syncKeys) {
            // Held on focus return, including Space, must be released before use.
            syncKeys = false;
            auto& m = reinterpret_cast<const xcb_keymap_notify_event_t&>(e);
            for (int k = 8; k < 256; ++k) down[k] = (m.keys[k/8-1] >> (k%8)) & 1;
        } else if (kind == XCB_FOCUS_OUT) {
            if (reinterpret_cast<const xcb_focus_out_event_t&>(e).event != id) return;
            blur();
        }
    }
#endif

    void blur() {
        routed=0;
        queue.clear();
        paused = true;
        dragging = false;
        held = 0;
        sent();
        for (auto& k : down) k = 0;
        released = 0;
    }

    void event(const Event& e, bool dispatch=false) {
        auto kind=e.kind;
        if (route && !dispatch) {
            if (kind==motion && queue.size()>routed && queue.back().kind==motion) queue.back()=e;
            else queue.push_back(e);
            return;
        }
        if (kind == keyDown || kind == keyUp) {
            key(e, kind == keyDown);
        } else if (kind == motion) {
            pointer(e.x, e.y);
        } else {
            pointer(e.x, e.y);
            bool press = kind == buttonDown;
            if (e.detail == 2) dragging = press && inside;
            if (!press && e.detail == 1) held &= ~(1u << 8);
            if (!press || !inside) return;
            if (!dispatch && e.detail==1 && cockpit()) return;
            if (e.detail == 4) ++scroll;
            if (e.detail == 5) --scroll;
            if (paused || tactical) return;
            if (e.detail == 1) { held |= 1u << 8; pressed |= 1u << 8; }
            if (e.detail == 3) pressed |= 1u << 9;
        }
    }

    void resize(unsigned w, unsigned h) {
        if (!w || !h) return;
        viewport=fit(w,h);
        dragging=false;
        if (positioned) pointer(lastX,lastY);
    }
    void heldOnFocus(int k) { down[k] = 1; }

private:
    Fit viewport{0,0,1024,640};
    int lastX{},lastY{};
    bool dragging{}, inside{}, positioned{};
    uint8_t down[256]{}, released{}, previous{};
    uint32_t when{};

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

    void toggle(bool pause) {
        if (pause) paused = !paused;
        else tactical = !tactical;
        held = 0;
        sent();
        released = 0;
        for (auto& state : down) if (state) state = 1;
    }

    void pointer(int x, int y) {
        lastX=x;
        lastY=y;
        x-=viewport.x;
        y-=viewport.y;
        inside=x>=0 && y>=0 && x<viewport.w && y<viewport.h;
        float nx=std::clamp(x*1024.f/viewport.w,0.f,1024.f), ny=std::clamp(y*640.f/viewport.h,0.f,640.f);
        if (dragging) { dragX += nx-mouseX; dragY += ny-mouseY; }
        mouseX = nx; mouseY = ny; positioned = true;
    }

    // Xorg/Xwayland evdev positions. The same physical keys work in both US and RU.
    void key(const Event& e, bool press) {
        auto k = e.detail;
        if (k < 8 || k > 255) return;
        constexpr uint8_t codes[]{25,39,38,40,24,26,50,53,0,0,41,55,52,27}; // WSAD QE Shift X .. FVZR
        uint32_t action = 0;
        for (unsigned i = 0; i < sizeof codes; ++i)
            if (codes[i] == (k == 62 ? 50 : k)) action = 1u << i;
        if (!press) {
            released = k; when = e.time; previous = down[k];
            down[k] = 0;
            if (action != 64 || (down[50] != 2 && down[62] != 2)) held &= ~action;
            return;
        }
        if (down[k]) return;
#ifndef VK_USE_PLATFORM_WIN32_KHR
        // Core X11 auto-repeat is a release/press pair stamped with the same time.
        if (k == released && when == e.time && previous) {
            down[k] = previous;
            if (previous == 2) held |= action;
            return;
        }
#endif
        down[k] = 1;
        switch (k) {
            case 9: quit = true; return;
            case 67: help = !help; return;
            case 58: muted = !muted; return;
            case 54: center = true; return;
            case 65: case 23: toggle(k==65); return;
        }
        if (paused || tactical) return;
        if (k >= 10 && k <= 19) group = k - 10;
        if (action && action < 256) { down[k] = 2; held |= action; }
        pressed |= action;
    }
};
