#pragma once
#include <xcb/xcb.h>
#include <cstdlib>

// In PointerRoot mode the topmost window under the pointer receives keyboard events.
// Follow the server's child chain through any window-manager decorations. A test of
// the client rectangle alone would accept a window covered by another application.
inline bool hasPointer(xcb_connection_t* x,xcb_window_t window,xcb_window_t root) {
    for (auto child=root;child;) {
        if (child==window) return true;
        auto* p=xcb_query_pointer_reply(x,xcb_query_pointer(x,child),nullptr);
        if (!p) return false;
        child=p->same_screen ? p->child : XCB_NONE;
        std::free(p);
    }
    return false;
}

inline bool hasFocus(xcb_connection_t* x,xcb_window_t window,bool inside) {
    auto* focus=xcb_get_input_focus_reply(x,xcb_get_input_focus(x),nullptr);
    bool active=focus && (focus->focus==window || (inside && focus->focus==XCB_INPUT_FOCUS_POINTER_ROOT));
    std::free(focus);
    return active;
}
