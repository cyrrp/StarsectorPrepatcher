#pragma once
#include <cstddef>
#include <cstdint>
#include <span>

// Only RC10's paste request during an active gesture can reach this reader.
// Return complete UTF-8 without a terminator. An unavailable selection yields zero bytes.
#ifdef VK_USE_PLATFORM_WIN32_KHR
#include <windows.h>
#include <algorithm>
#include <cwchar>

namespace glbridge {
inline int32_t clipboardText(HWND window,std::span<std::byte> bytes) {
    auto focused=[&] { return GetForegroundWindow()==window && GetFocus()==window; };
    if (!focused() || !OpenClipboard(window)) return 0;
    int n=0;
    if (auto data=GetClipboardData(CF_UNICODETEXT)) {
        if (auto text=static_cast<const wchar_t*>(GlobalLock(data))) {
            // Delayed rendering may have blocked the read. Check focus again before copying.
            auto limit=std::min(GlobalSize(data)/sizeof(wchar_t),bytes.size()+1);
            auto end=std::wmemchr(text,L'\0',limit);
            if (end && end!=text && focused()) {
                int length=int(end-text);
                int size=WideCharToMultiByte(CP_UTF8,WC_ERR_INVALID_CHARS,text,length,nullptr,0,nullptr,nullptr);
                if (size>0 && size_t(size)<=bytes.size())
                    n=WideCharToMultiByte(CP_UTF8,WC_ERR_INVALID_CHARS,text,length,
                                          reinterpret_cast<char*>(bytes.data()),size,nullptr,nullptr);
            }
            GlobalUnlock(data);
        }
    }
    CloseClipboard();
    return n;
}
}
#else
#include "x11_focus.hpp"
#include <poll.h>
#include <memory>
#include <chrono>
#include <cstring>
#include <cstdlib>

namespace glbridge {
// Keep selection replies on a separate connection. Keys queued on the real window,
// including Escape and modifier releases, stay in order during the transfer.
inline int32_t clipboardText(xcb_window_t window,std::span<std::byte> bytes) {
    int screen;
    std::unique_ptr<xcb_connection_t,decltype(&xcb_disconnect)> connection(xcb_connect(nullptr,&screen),xcb_disconnect);
    auto* x=connection.get();
    if (xcb_connection_has_error(x)) return 0;
    auto own=[]<class T>(T* p) { return std::unique_ptr<T,decltype(&std::free)>(p,std::free); };
    auto it=xcb_setup_roots_iterator(xcb_get_setup(x));
    while (screen-- > 0) xcb_screen_next(&it);
    auto root=it.data->root;
    auto focused=[&] { return hasFocus(x,window,hasPointer(x,window,root)); };
    if (!focused()) return 0;
    auto atom=[&](const char* name) {
        auto r=own(xcb_intern_atom_reply(x,xcb_intern_atom(x,0,std::strlen(name),name),nullptr));
        return r ? r->atom : xcb_atom_t{};
    };
    auto clipboard=atom("CLIPBOARD"), utf8=atom("UTF8_STRING");
    if (!clipboard || !utf8) return 0;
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
#endif
