#pragma once
#include <xcb/xcb.h>
#include <stdexcept>
#include <cstdint>

// Only the installed XKB runtime ABI is needed alongside the XCB headers.
extern "C" {
xcb_void_cookie_t xcb_xkb_select_events(xcb_connection_t*,uint16_t,uint16_t,uint16_t,uint16_t,uint16_t,uint16_t,const void*);
struct xkb_context;
struct xkb_keymap;
struct xkb_state;
xkb_context* xkb_context_new(int);
void xkb_context_unref(xkb_context*);
int xkb_x11_setup_xkb_extension(xcb_connection_t*,uint16_t,uint16_t,int,uint16_t*,uint16_t*,uint8_t*,uint8_t*);
int32_t xkb_x11_get_core_keyboard_device_id(xcb_connection_t*);
xkb_keymap* xkb_x11_keymap_new_from_device(xkb_context*,xcb_connection_t*,int32_t,int);
void xkb_keymap_unref(xkb_keymap*);
xkb_state* xkb_state_new(xkb_keymap*);
void xkb_state_unref(xkb_state*);
int xkb_state_update_mask(xkb_state*,uint32_t,uint32_t,uint32_t,uint32_t,uint32_t,uint32_t);
uint32_t xkb_state_key_get_utf32(xkb_state*,uint32_t);
}
class KeyboardText {
    xkb_state* state{};
public:
    uint8_t eventBase{};
    ~KeyboardText() { xkb_state_unref(state); }
    void open(xcb_connection_t* x) {
        if (!xkb_x11_setup_xkb_extension(x,1,0,0,nullptr,nullptr,&eventBase,nullptr))
            throw std::runtime_error("Cannot initialize XKB");
        // Core keyboard: NewKeyboardNotify and MapNotify, including all key map components.
        constexpr uint16_t core=0x100, changes=3, map=0xff;
        xcb_xkb_select_events(x,core,changes,0,changes,map,map,nullptr);
    }
    void invalidate() {
        xkb_state_unref(state);
        state=nullptr;
    }
private:
    void update(xcb_connection_t* x) {
        auto id=xkb_x11_get_core_keyboard_device_id(x);
        auto context=xkb_context_new(0);
        auto map=context && id>=0 ? xkb_x11_keymap_new_from_device(context,x,id,0) : nullptr;
        xkb_context_unref(context);
        state=map ? xkb_state_new(map) : nullptr;
        xkb_keymap_unref(map);
        if (!state) throw std::runtime_error("Cannot read the XKB core keyboard map");
    }
public:
    uint16_t character(xcb_connection_t* x,const xcb_key_press_event_t& key) {
        if (!state) update(x);
        // Use the effective core modifiers and group on the event, even when several are pending.
        xkb_state_update_mask(state,key.state&255,0,0,0,0,(key.state>>13)&3);
        auto ch=xkb_state_key_get_utf32(state,key.detail);
        return ch<=0xffff ? uint16_t(ch) : 0;
    }
};
