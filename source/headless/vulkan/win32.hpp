#pragma once
#include <windowsx.h>
#include <dwmapi.h>

// WSI and input run on the same thread. Keep the HWND alive until Vulkan releases the surface.
struct PlatformWindow {
    static constexpr auto extension = VK_KHR_WIN32_SURFACE_EXTENSION_NAME;
    struct Closed {};
    HINSTANCE instance = GetModuleHandleW(nullptr);
    ATOM klass{};
    HWND id{};
    VkSurfaceKHR surface{};
    VkExtent2D extent{};
    bool dirty = true, closed{};
    PilotInput* controls{};
    int wheel{};
    bool captured{};
    enum class Snapshot { Up, Down, Reset } snapshot{};
    std::exception_ptr failure;
    HANDLE timer{};
    HMONITOR monitor{};
    Clock::duration refresh{};
    Clock::time_point nextFrame{};

    ~PlatformWindow() {
        if (timer) CloseHandle(timer);
        if (id) DestroyWindow(id);
        if (klass) UnregisterClassW(L"PrepatcherScene", instance);
    }

    // The global DWM period need not match a second monitor. Match this
    // window's GDI device to its active path and keep the fractional rate.
    static Clock::duration refreshPeriod(HMONITOR screen) {
        MONITORINFOEXW info{};
        info.cbSize=sizeof info;
        UINT32 paths=0, modes=0;
        if (!GetMonitorInfoW(screen,&info) ||
                GetDisplayConfigBufferSizes(QDC_ONLY_ACTIVE_PATHS,&paths,&modes)!=ERROR_SUCCESS) return {};
        std::vector<DISPLAYCONFIG_PATH_INFO> active(paths);
        std::vector<DISPLAYCONFIG_MODE_INFO> config(modes);
        if (QueryDisplayConfig(QDC_ONLY_ACTIVE_PATHS,&paths,active.data(),&modes,config.data(),nullptr)
                !=ERROR_SUCCESS) return {};
        for (UINT32 i=0;i<paths;++i) {
            const auto& src=active[i].sourceInfo;
            const auto& dst=active[i].targetInfo;
            DISPLAYCONFIG_SOURCE_DEVICE_NAME name{};
            name.header={DISPLAYCONFIG_DEVICE_INFO_GET_SOURCE_NAME,sizeof name,src.adapterId,src.id};
            if (DisplayConfigGetDeviceInfo(&name.header)!=ERROR_SUCCESS ||
                    std::wstring_view(name.viewGdiDeviceName)!=info.szDevice) continue;
            auto hz=dst.refreshRate;
            if (dst.modeInfoIdx<modes && config[dst.modeInfoIdx].infoType==DISPLAYCONFIG_MODE_INFO_TYPE_TARGET) {
                auto rate=config[dst.modeInfoIdx].targetMode.targetVideoSignalInfo.vSyncFreq;
                if (rate.Numerator && rate.Denominator) hz=rate;
            }
            if (hz.Denominator && hz.Numerator>hz.Denominator)
                return std::chrono::round<Clock::duration>(std::chrono::duration<double>(
                    double(hz.Denominator)/hz.Numerator));
        }
        return {};
    }

    // A key or button can reach RC10 during the wait. Keep the same presentation
    // deadline: an early FIFO present would leave the next frame queued behind it.
    template<class Dispatch>
    void paceDesktop(Dispatch input) {
        if (!monitor) {
            monitor=MonitorFromWindow(id,MONITOR_DEFAULTTONEAREST);
            refresh=refreshPeriod(monitor);
            nextFrame=Clock::now();
        }
        auto pump=[&] {
            if (dirty || !monitor) {
                nextFrame=Clock::now();
                return false;
            }
            // A gesture can require several replies, each after its corresponding WINDOW.
            while (controls->readyAction()) input();
            return true;
        };
        if (!pump()) return;
        if (!timer || refresh==Clock::duration::zero()) {
            DwmFlush();
            return;
        }
        auto now=Clock::now();
        nextFrame=std::max(nextFrame+refresh,now);
        if (nextFrame==now) return;
        using Units=std::chrono::duration<LONGLONG,std::ratio<1,10000000>>;
        LARGE_INTEGER due{};
        due.QuadPart=-std::chrono::ceil<Units>(nextFrame-now).count();
        if (!SetWaitableTimer(timer,&due,0,nullptr,nullptr,FALSE)) {
            refresh={};
            DwmFlush();
            return;
        }
        do {
            bool fired=wait(int(std::chrono::ceil<std::chrono::milliseconds>(nextFrame-now).count())+1,timer);
            if (!pump() || fired) return;
            now=Clock::now();
        } while (now<nextFrame);
    }

    VkExtent2D clientSize() {
        RECT r{};
        if (!GetClientRect(id,&r)) throw Closed{};
        if (IsIconic(id)) return {};
        return {uint32_t(r.right),uint32_t(r.bottom)};
    }

    void open(PilotInput* controller = nullptr) {
        controls = controller;
        if (controls) timer=CreateWaitableTimerExW(nullptr,nullptr,CREATE_WAITABLE_TIMER_HIGH_RESOLUTION,
                                                   SYNCHRONIZE|TIMER_MODIFY_STATE);
        WNDCLASSW wc{};
        wc.lpfnWndProc = dispatch;
        wc.hInstance = instance;
        wc.hCursor = LoadCursorW(nullptr, MAKEINTRESOURCEW(32512));
        wc.lpszClassName = L"PrepatcherScene";
        klass = RegisterClassW(&wc);
        if (!klass) throw std::runtime_error("Cannot initialize Win32 window");
        POINT client{width,height};
        if (controls) {
            RECT work{};
            if (!SystemParametersInfoW(SPI_GETWORKAREA,0,&work,0)) throw std::runtime_error("No desktop work area");
            client.x=std::max<LONG>(PilotInput::minWidth,(work.right-work.left)*3/4);
            client.y=std::max<LONG>(PilotInput::minHeight,(work.bottom-work.top)*3/4);
        }
        id = CreateWindowExW(0, wc.lpszClassName, controls ? L"Starsector | Prepatcher" : L"scene-vk",
            WS_OVERLAPPEDWINDOW, CW_USEDEFAULT, CW_USEDEFAULT, CW_USEDEFAULT, CW_USEDEFAULT,
            nullptr, nullptr, instance, this);
        if (!id) throw std::runtime_error("Cannot create Win32 window");
        // CW_USEDEFAULT may have selected a monitor with a different DPI.
        auto frame=outerSize(id,client);
        if (!SetWindowPos(id,nullptr,0,0,frame.x,frame.y,SWP_NOMOVE|SWP_NOZORDER|SWP_NOACTIVATE))
            throw std::runtime_error("Cannot size Win32 window");
        ShowWindow(id, controls ? SW_SHOWMAXIMIZED : SW_SHOW);
        events();
    }

    void attach(VkInstance api) {
        VkWin32SurfaceCreateInfoKHR info{.sType=VK_STRUCTURE_TYPE_WIN32_SURFACE_CREATE_INFO_KHR,
            .hinstance=instance, .hwnd=id};
        ::check(vkCreateWin32SurfaceKHR(api, &info, nullptr, &surface));
    }

    // WM_SETCURSOR is not sent for a stationary pointer or during a captured drag.
    void syncCursor() {
        if (!id || !controls) return;
        POINT p{};
        RECT rect{};
        if (!GetCursorPos(&p) || (!captured && WindowFromPoint(p)!=id)
                || !ScreenToClient(id,&p) || !GetClientRect(id,&rect)) return;
        bool client=PtInRect(&rect,p);
        if (client || captured)
            SetCursor(client && controls->gameCursor() && GetForegroundWindow()==id ? nullptr
                    : LoadCursorW(nullptr,MAKEINTRESOURCEW(32512)));
    }

    void samplePointer() {
        POINT p{};
        if (GetCursorPos(&p) && ScreenToClient(id,&p)) controls->event(PilotInput::Event{PilotInput::motion,0,p.x,p.y,0});
    }

    void centerCursor() {
        POINT p{LONG(extent.width/2),LONG(extent.height/2)};
        if (GetForegroundWindow()==id && !IsIconic(id) && ClientToScreen(id,&p)) SetCursorPos(p.x,p.y);
    }

    bool activeWindow() const {
        return GetForegroundWindow()==id && GetFocus()==id && !IsIconic(id);
    }

    void events() {
        // Foreground activation may complete between polls after WM_SETFOCUS.
        // Recover before TranslateMessage, but let queued input precede any loss.
        if (controls && !controls->focused && activeWindow()) {
            focus(id,true);
            syncCursor();
        }
        MSG msg;
        while (PeekMessageW(&msg, nullptr, 0, 0, PM_REMOVE)) {
            if (msg.message == WM_QUIT) closed = true;
            if (closed) break;
            if (controls && controls->gameCursor() && (msg.message==WM_KEYDOWN || msg.message==WM_SYSKEYDOWN)
                    && !(msg.lParam & (1L<<30))) TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
        if (failure) std::rethrow_exception(failure);
        if (closed) throw Closed{};
        if (controls) {
            bool active=activeWindow();
            if (controls->focused!=active) {
                focus(id,active);
                syncCursor();
            }
            // Print Screen may have no make message. Do not admit a release
            // if the key was already held before this scene or focus.
            if (active && snapshot!=Snapshot::Down && (controls->waiting() || snapshot==Snapshot::Reset))
                snapshot=GetAsyncKeyState(VK_SNAPSHOT)<0 ? Snapshot::Down : Snapshot::Up;
        }
        // A maximized work area minus the caption can be smaller than ptMinTrackSize.
        if (controls && dirty && IsZoomed(id)) {
            auto size=clientSize();
            if (size.width && size.height && (size.width<PilotInput::minWidth || size.height<PilotInput::minHeight))
                ShowWindow(id,SW_RESTORE);
        }
    }

    bool wait(int ms,HANDLE ready=nullptr) {
        auto rc=MsgWaitForMultipleObjectsEx(ready ? 1 : 0, &ready, ms, QS_ALLINPUT, MWMO_INPUTAVAILABLE);
        if (rc==WAIT_FAILED) throw std::runtime_error("Cannot wait for Win32 events");
        events();
        return ready && rc==WAIT_OBJECT_0;
    }

private:
    // The minimum is in physical client pixels. Only the frame scales with the monitor.
    static POINT outerSize(HWND hwnd, POINT client, UINT dpi=0) {
        // The direct client also runs on systems without the Windows 10 1607 DPI APIs.
        using WindowDpi=UINT (WINAPI*)(HWND);
        using Adjust=BOOL (WINAPI*)(LPRECT,DWORD,BOOL,DWORD,UINT);
        static const auto user=GetModuleHandleW(L"user32.dll");
        static const auto windowDpi=std::bit_cast<WindowDpi>(GetProcAddress(user,"GetDpiForWindow"));
        static const auto adjust=std::bit_cast<Adjust>(GetProcAddress(user,"AdjustWindowRectExForDpi"));
        RECT r{0,0,client.x,client.y};
        BOOL ok=adjust && windowDpi ? adjust(&r,WS_OVERLAPPEDWINDOW,FALSE,0,dpi ? dpi : windowDpi(hwnd))
                                     : AdjustWindowRect(&r,WS_OVERLAPPEDWINDOW,FALSE);
        if (!ok) throw std::runtime_error("Cannot measure Win32 frame");
        return {r.right-r.left,r.bottom-r.top};
    }

    static LRESULT CALLBACK dispatch(HWND hwnd, UINT msg, WPARAM w, LPARAM l) {
        if (msg == WM_NCCREATE)
            SetWindowLongPtrW(hwnd, GWLP_USERDATA, LONG_PTR(reinterpret_cast<CREATESTRUCTW*>(l)->lpCreateParams));
        auto* self = reinterpret_cast<PlatformWindow*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
        if (self) try {
            constexpr POINT minimum{PilotInput::minWidth,PilotInput::minHeight};
            if (msg == WM_DPICHANGED) {
                const auto& r=*reinterpret_cast<const RECT*>(l);
                auto limit=self->controls ? outerSize(hwnd,minimum,LOWORD(w)) : POINT{};
                if (!SetWindowPos(hwnd,nullptr,r.left,r.top,std::max(r.right-r.left,limit.x),
                        std::max(r.bottom-r.top,limit.y),SWP_NOZORDER|SWP_NOACTIVATE))
                    throw std::runtime_error("Cannot move window to new DPI");
                return 0;
            }
            if (self->controls && msg == WM_GETMINMAXINFO) {
                auto& bounds=*reinterpret_cast<MINMAXINFO*>(l);
                bounds.ptMinTrackSize=outerSize(hwnd,minimum);
                bounds.ptMaxSize.x=std::max(bounds.ptMaxSize.x,bounds.ptMinTrackSize.x);
                bounds.ptMaxSize.y=std::max(bounds.ptMaxSize.y,bounds.ptMinTrackSize.y);
                return 0;
            }
            if (msg == WM_CLOSE || msg == WM_DESTROY) {
                self->closed = true;
                return 0;
            }
            if (msg==WM_DISPLAYCHANGE) self->dirty=true;
            if (msg==WM_DISPLAYCHANGE ||
                    ((msg==WM_MOVE || msg==WM_SIZE) && self->monitor!=MonitorFromWindow(hwnd,MONITOR_DEFAULTTONEAREST)))
                self->monitor=nullptr;
            if (msg == WM_SIZE) {
                self->dirty = true;
                if (self->controls) self->controls->resize(LOWORD(l), HIWORD(l));
            }
            if (self->controls && msg==WM_SETCURSOR && LOWORD(l)==HTCLIENT &&
                    self->controls->gameCursor() && GetForegroundWindow()==hwnd) {
                SetCursor(nullptr);
                return TRUE;
            }
            if (self->controls) {
                self->input(hwnd, msg, w, l);
                if (msg==WM_SETFOCUS || msg==WM_KILLFOCUS || (msg==WM_MOUSEMOVE && self->captured))
                    self->syncCursor();
            }
        } catch (...) {
            self->failure = std::current_exception(); // Never unwind through user32.
        }
        return DefWindowProcW(hwnd, msg, w, l);
    }

    // Set 1 make codes for ordinary physical keys coincide with evdev. Extended keys
    // need separate codes, or e.g. right Alt can masquerade as a normal key.
    static constexpr int key(unsigned scan, WPARAM vk) {
        // Pause can share the Num Lock make code. Alt+Print Screen uses SysRq.
        switch (vk) {
            case VK_PAUSE: return 127;
            case VK_SNAPSHOT: return 107;
            case VK_CONVERT: return 100;
            case VK_KANA: return 101;
            case VK_NONCONVERT: return 102;
            case VK_KANJI: return 131;
            case VK_SEPARATOR: return 129;
        }
        if (scan > 0 && scan <= 88) return int(scan)+8;
        if (scan>=0x64 && scan<=0x6a) return 191+int(scan-0x64); // F13..F19
        switch (scan) {
            case 0x059: return 125; // numpad equals
            case 0x07d: return 132; case 0x07e: return 129;
            case 0x11c: return 104; case 0x11d: return 105; case 0x135: return 106;
            case 0x137: return 107; case 0x138: return 108;
            case 0x145: return 77; case 0x146: return 127; // Num Lock, Break
            case 0x147: return 110; case 0x148: return 111; case 0x149: return 112;
            case 0x14b: return 113; case 0x14d: return 114;
            case 0x14f: return 115; case 0x150: return 116; case 0x151: return 117;
            case 0x152: return 118; case 0x153: return 119;
            case 0x15b: return 133; case 0x15c: return 134; case 0x15d: return 135;
            case 0x15e: return 124; case 0x15f: return 150;
            default: return 0;
        }
    }

    void releaseButtons(HWND hwnd) {
        if (snapshot==Snapshot::Down || GetKeyState(VK_SNAPSHOT)<0) snapshot=Snapshot::Reset;
        captured=false;
        controls->blur();
        wheel=0;
        if (GetCapture()==hwnd) ReleaseCapture();
    }

    void focus(HWND hwnd, bool active) {
        controls->focused=active;
        if (!active) {
            releaseButtons(hwnd);
            return;
        }
        // An isolated release can follow WM_SETFOCUS in this same dispatch
        // loop. Sample the queue's state before handling the next message.
        if (GetKeyState(VK_SNAPSHOT)<0) snapshot=Snapshot::Down;
        for (unsigned scan=1; scan<=88; ++scan) {
            UINT vk=MapVirtualKeyW(scan,MAPVK_VSC_TO_VK_EX);
            if (vk && GetKeyState(vk)<0) controls->heldOnFocus(key(scan,vk));
        }
    }

    void input(HWND hwnd, UINT msg, WPARAM w, LPARAM l) {
        using P = PilotInput;
        constexpr WPARAM buttons = MK_LBUTTON | MK_MBUTTON | MK_RBUTTON;
        // A lost release can leave us with capture even though no button is down.
        bool lostRelease = msg == WM_MOUSEMOVE && captured && !(w & buttons);
        if (msg == WM_SETFOCUS || msg == WM_KILLFOCUS) {
            focus(hwnd, msg == WM_SETFOCUS);
        } else if ((msg == WM_CAPTURECHANGED && (captured || l)) || lostRelease) {
            releaseButtons(hwnd);
        } else if (msg == WM_KEYDOWN || msg == WM_SYSKEYDOWN || msg == WM_KEYUP || msg == WM_SYSKEYUP) {
            bool press = msg == WM_KEYDOWN || msg == WM_SYSKEYDOWN;
            int k = key(HIWORD(l)&511,w);
            if (!k || (press && (l & (1L<<30)))) return; // Windows marks repeats explicitly.
            POINT p{};
            GetCursorPos(&p);
            ScreenToClient(hwnd,&p);
            uint16_t ch{};
            if (press && controls->gameCursor()) {
                // TranslateMessage queues the corresponding character, if any, for this key.
                UINT first=msg==WM_KEYDOWN ? WM_CHAR : WM_SYSCHAR;
                MSG text{};
                if (PeekMessageW(&text,hwnd,first,first+1,PM_REMOVE) && text.message==first)
                    ch=uint16_t(text.wParam);
            }
            int state=modifiers();
            if (w==VK_SNAPSHOT) {
                // LWJGL 2 pairs an isolated Print Screen release with a press.
                if (!press && snapshot==Snapshot::Up && controls->gameCursor())
                    controls->event({P::keyDown,k,p.x,p.y,state});
                snapshot=press ? Snapshot::Down : Snapshot::Up;
            }
            controls->event({press ? P::keyDown : P::keyUp, k, p.x, p.y, state, ch});
        } else if (msg >= WM_MOUSEMOVE && msg <= WM_MOUSEWHEEL) {
            POINT p{GET_X_LPARAM(l), GET_Y_LPARAM(l)};
            // Use the state attached to this message, including during drags and wheel events.
            int state = bool(w & MK_SHIFT) | (bool(w & MK_CONTROL)<<2) | ((GetKeyState(VK_MENU)<0)<<3)
                | (bool(w & MK_LBUTTON)<<8) | (bool(w & MK_MBUTTON)<<9) | (bool(w & MK_RBUTTON)<<10);
            auto time = uint32_t(GetMessageTime());
            auto send = [&](int type, int code) { controls->event({type,code,p.x,p.y,state,0,time}); };
            if (msg == WM_MOUSEMOVE) send(P::motion, 0);
            else if (msg == WM_MOUSEWHEEL) {
                ScreenToClient(hwnd, &p);
                if (!controls->gameCursor()) {
                    wheel=0;
                    send(P::motion, 0);
                    return;
                }
                wheel += GET_WHEEL_DELTA_WPARAM(w);
                while (std::abs(wheel) >= WHEEL_DELTA) {
                    int button = wheel > 0 ? 4 : 5;
                    send(P::buttonDown, button);
                    send(P::buttonUp, button);
                    wheel += wheel > 0 ? -WHEEL_DELTA : WHEEL_DELTA;
                }
            } else {
                int button = msg <= WM_LBUTTONDBLCLK ? 1 : msg <= WM_RBUTTONDBLCLK ? 3 : 2;
                bool press = msg == WM_LBUTTONDOWN || msg == WM_MBUTTONDOWN || msg == WM_RBUTTONDOWN;
                if (press) {
                    SetCapture(hwnd);
                    captured = GetCapture() == hwnd;
                }
                send(press ? P::buttonDown : P::buttonUp, button);
                if (!press && !(w & buttons) && GetCapture() == hwnd) {
                    captured = false; // Our own WM_CAPTURECHANGED must preserve the queued release.
                    ReleaseCapture();
                }
            }
        }
    }

    static int modifiers() {
        return (GetKeyState(VK_SHIFT)<0) | ((GetKeyState(VK_CONTROL)<0)<<2) | ((GetKeyState(VK_MENU)<0)<<3)
            | ((GetKeyState(VK_LBUTTON)<0)<<8) | ((GetKeyState(VK_MBUTTON)<0)<<9) | ((GetKeyState(VK_RBUTTON)<0)<<10);
    }
};
