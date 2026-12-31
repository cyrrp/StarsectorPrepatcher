#pragma once
#include <xcb/xcb.h>
#include <poll.h>
#include <memory>
#include <chrono>
#include <cstring>
#include <cstdlib>
#include <span>

namespace glbridge {
// Keep selection replies on a separate connection. Keys queued on the real window,
// including Escape and modifier releases, stay in order during the transfer.
inline int32_t clipboardText(xcb_window_t window,std::span<std::byte> bytes) {
    std::unique_ptr<xcb_connection_t,decltype(&xcb_disconnect)> connection(xcb_connect(nullptr,nullptr),xcb_disconnect);
    auto* x=connection.get();
    if (xcb_connection_has_error(x)) return 0;
    auto own=[]<class T>(T* p) { return std::unique_ptr<T,decltype(&std::free)>(p,std::free); };
    auto focused=[&] {
        auto focus=own(xcb_get_input_focus_reply(x,xcb_get_input_focus(x),nullptr));
        return focus && focus->focus==window;
    };
    if (!focused()) return 0;
    auto atom=[&](const char* name) {
        auto r=own(xcb_intern_atom_reply(x,xcb_intern_atom(x,0,std::strlen(name),name),nullptr));
        return r ? r->atom : xcb_atom_t{};
    };
    auto clipboard=atom("CLIPBOARD"), utf8=atom("UTF8_STRING");
    if (!clipboard || !utf8) return 0;
    auto root=xcb_setup_roots_iterator(xcb_get_setup(x)).data->root;
    auto target=xcb_generate_id(x);
    xcb_create_window(x,0,target,root,0,0,1,1,0,XCB_WINDOW_CLASS_INPUT_ONLY,XCB_COPY_FROM_PARENT,0,nullptr);
    xcb_convert_selection(x,target,clipboard,utf8,XCB_ATOM_STRING,XCB_CURRENT_TIME);
    xcb_flush(x);
    using namespace std::chrono;
    auto until=steady_clock::now()+milliseconds(300);
    pollfd fd{xcb_get_file_descriptor(x),POLLIN,0};
    for (;;) {
        auto ms=duration_cast<milliseconds>(until-steady_clock::now()).count();
        if (ms<=0) return 0;
        auto event=own(xcb_poll_for_event(x));
        if (!event) {
            if (poll(&fd,1,int(ms))<=0 || !(fd.revents&POLLIN)) return 0;
            continue;
        }
        if ((event->response_type&127)!=XCB_SELECTION_NOTIFY) return 0;
        auto& notify=*reinterpret_cast<xcb_selection_notify_event_t*>(event.get());
        if (notify.property!=XCB_ATOM_STRING) return 0;
        auto data=own(xcb_get_property_reply(x,xcb_get_property(x,true,target,notify.property,utf8,
                                                                 0,bytes.size()/4),nullptr));
        if (!data || data->type!=utf8 || data->format!=8 || data->bytes_after || !focused()) return 0;
        int n=xcb_get_property_value_length(data.get());
        std::memcpy(bytes.data(),xcb_get_property_value(data.get()),n);
        return n;
    }
}
}
