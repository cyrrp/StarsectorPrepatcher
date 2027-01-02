#pragma once

#ifndef VK_USE_PLATFORM_WIN32_KHR
#include <xcb/xcb.h>
#endif
#include <algorithm>
#include <bitset>
#include <cstdint>
#include <cmath>
#include <cstdlib>
#include <deque>
#include <cstring>
#include <vector>

struct PilotInput {
    static constexpr int minWidth=1024, minHeight=768;
    // Use X11 evdev codes and event numbers on both platforms.
    enum Kind { keyDown=2, keyUp, buttonDown, buttonUp, motion, captureLoss, focusLoss };
    struct View {
        float x{}, y{}, span{};
        bool operator==(const View&) const = default;
    } presented;
    struct Event {
        int kind{}, detail{}, x{}, y{}, state{};
        uint16_t character{};
        uint32_t time{}, area{};
        int width{}, height{};
        bool pressed{};
        View view{};
    };
#ifndef VK_USE_PLATFORM_WIN32_KHR
    static constexpr uint32_t mask = XCB_EVENT_MASK_KEY_PRESS | XCB_EVENT_MASK_KEY_RELEASE |
        XCB_EVENT_MASK_BUTTON_PRESS | XCB_EVENT_MASK_BUTTON_RELEASE | XCB_EVENT_MASK_POINTER_MOTION |
        XCB_EVENT_MASK_ENTER_WINDOW | XCB_EVENT_MASK_LEAVE_WINDOW |
        XCB_EVENT_MASK_FOCUS_CHANGE | XCB_EVENT_MASK_KEYMAP_STATE | XCB_EVENT_MASK_STRUCTURE_NOTIFY;
#endif

    bool paused=true, tactical{}, muted{}, center{};
    int width{}, height{}, eventWidth{}, eventHeight{};
    uint32_t area{};
    float mouseX{}, mouseY{}, dragX{}, dragY{};
    std::vector<int8_t> scroll;

    // Panel input keeps the original X11 state in the low word and the RC10 character in the high word.
    struct PanelEvent { int32_t type, code, x, y, modifiers; uint32_t time; };
    enum class Scene { Waiting, Sampled, Visible };
    Scene scene{};
    enum class Reset { None, Clear, Inactive };
    Reset reset{};
    bool focused=true;
    bool waiting() const { return scene==Scene::Waiting || scene==Scene::Sampled; }
    bool gameCursor() const { return scene==Scene::Visible && focused; }
    std::deque<Event> queue;
    size_t routed{};
    bool currentSize(const Event& e) const { return e.width==width && e.height==height; }
    bool readyAction() const {
        return !queue.empty() && currentSize(queue.front()) &&
            std::any_of(queue.begin(),queue.end(),[](const Event& e) { return e.kind!=motion; });
    }
    size_t collect(PanelEvent* dst, bool encounter=false) {
        routed=std::min<size_t>(56,queue.size());
        // A synthesized key tap (Print Screen on Win32) must not span two
        // simulation ticks just because its press fills the wire packet.
        if (routed<queue.size()) {
            auto& press=queue[routed-1];
            auto& release=queue[routed];
            if (press.kind==keyDown && release.kind==keyUp && press.detail==release.detail &&
                    press.time==release.time && press.area==release.area && press.view==release.view)
                --routed;
        }
        for (size_t i=0;i<routed;i++) {
            auto& k=queue[i];
            // Handle adjacent keys in one RC10 frame. The next mouse action
            // belongs to the panel selected by that group of keys.
            // takeReset() can leave an event for the next window size at the front.
            if (k.kind>=captureLoss || !currentSize(k) ||
                    k.area!=queue.front().area || k.view!=queue.front().view ||
                    (encounter && i && queue[i-1].kind<=keyUp && k.kind>keyUp)) {
                routed=i;
                break;
            }
            dst[i]={k.kind,k.detail,k.x,k.height-1-k.y,int32_t(k.state | uint32_t(k.character)<<16),k.time};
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
            if (e.kind>=captureLoss) {
                cancelDrag();
                scroll.clear();
            } else if (e.kind==keyDown || e.kind==keyUp) {
                if (flight && e.pressed) {
                    if (e.detail==58) muted=!muted;
                    if (e.detail==110) {
                        center=true;
                        dragX=dragY=0;
                    }
                }
            } else {
                pointer(e.x,e.y);
                if (flight && e.kind!=motion && e.detail==2) dragging=e.kind==buttonDown && inside && e.area==area;
                if ((flight || video) && inside && e.kind==buttonDown && (e.detail==4 || e.detail==5))
                    scroll.push_back(e.detail==4 ? 1 : -1);
            }
            queue.pop_front();
        }
        routed=0;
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
            if (k.event == id) event(Event{kind, k.detail, k.event_x, k.event_y, k.state, character, k.time});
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

    void cancelDrag() {
        dragging=false;
        dragX=dragY=0;
    }

    Reset takeReset() {
        auto edge=reset;
        reset=Reset::None;
        if (!queue.empty() && currentSize(queue.front()) && queue.front().kind>=captureLoss) {
            edge=queue.front().kind==focusLoss ? Reset::Inactive : Reset::Clear;
            queue.pop_front();
            cancelDrag();
            scroll.clear();
        }
        return edge;
    }

    void blur() {
        // A fast focus round trip is still a loss. The next scene starts from
        // its own sample and must not inherit a pause from the previous one.
        if (scene==Scene::Waiting) {
            reset=Reset::Clear;
            routed=0;
            queue.clear();
        } else if (queue.empty() || queue.back().kind<captureLoss ||
                   queue.back().width!=eventWidth || queue.back().height!=eventHeight) {
            // A reset has its own client area even when no earlier action is queued.
            queue.push_back({.kind=focused ? captureLoss : focusLoss, .width=eventWidth, .height=eventHeight});
        } else if (!focused) {
            queue.back().kind=focusLoss;
        }
        if (!focused) paused=true;
        cancelDrag();
        scroll.clear();
        for (auto& k : down) k = 0;
        acceptedKeys.reset();
        acceptedButtons.reset();
    }

    void event(Event e) {
        auto kind=e.kind;
        if (kind<=buttonUp && (e.detail<0 || e.detail>255)) return;
        if (kind<=keyUp) {
            // Keep physical edges in OS order. Dispatching an older key after blur()
            // must not mark it held again after the keymap has been resampled.
            e.pressed=kind==keyDown && !down[e.detail];
            down[e.detail]=kind==keyDown && focused;
        }
        if (waiting() || !focused) {
            if (kind!=keyDown && kind!=keyUp) pointer(e.x,e.y);
            return;
        }
        // Pair releases with presses admitted after the last scene or focus
        // reset. A key held on activation can be physically down without a press.
        if (kind<=buttonUp) {
            auto& accepted=kind<=keyUp ? acceptedKeys : acceptedButtons;
            bool press=kind==keyDown || kind==buttonDown;
            if (!press && !accepted[e.detail]) return;
            accepted[e.detail]=press;
        }
        // A queued button keeps its displayed view. A new area follows WINDOW
        // and cannot use the old projection, even within a single OS poll.
        if (eventWidth==width && eventHeight==height) e.view=presented;
        e.area=area;
        e.width=eventWidth;
        e.height=eventHeight;
        // Keep the latest pointer sample together with its own view. Do not replace routed input.
        if (kind==motion && queue.size()>routed && queue.back().kind==motion && queue.back().state==e.state
                && queue.back().area==area)
            queue.back()=e;
        else queue.push_back(e);
    }

    void resize(unsigned w, unsigned h) {
        if (w<minWidth || h<minHeight || (int(w)==eventWidth && int(h)==eventHeight)) return;
        eventWidth=int(w);
        eventHeight=int(h);
        cancelDrag();
        // A -> B -> A can coalesce to no WINDOW, but it still separates gestures.
        ++area;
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
    }
    void heldOnFocus(int k) { down[k] = 1; }

private:
    int lastX{},lastY{};
    bool dragging{}, inside{}, positioned{};
    uint8_t down[256]{};
    std::bitset<256> acceptedKeys, acceptedButtons;

    void pointer(int x,int y) {
        lastX=x;
        lastY=y;
        inside=x>=0 && y>=0 && x<width && y<height;
        float nx=std::clamp(x,0,std::max(width-1,0)), ny=std::clamp(y,0,std::max(height-1,0));
        if (dragging) { dragX += nx-mouseX; dragY += ny-mouseY; }
        mouseX = nx; mouseY = ny; positioned = true;
    }

};
