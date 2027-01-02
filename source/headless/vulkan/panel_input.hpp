#pragma once
#include "pilot_input.hpp"
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <vector>

// MSN1 input bodies for MissionProtocol. The pointer view belongs to the
// image under the event, which may precede the image now being drawn.
class PanelInput {
    struct Header {
        uint32_t action, flags;
        int32_t x, y;
        float cx{}, cy{}, span{};
        bool operator==(const Header&) const = default;
    } previous{};
    // RC10 InputEventType ordinals, followed by modifiers and one UTF-16 unit.
    enum : uint8_t { mouseUp=0, mouseDown=1, move=2, keyUp=3, keyDown=4, scroll=6 };
    struct Event {
        uint8_t type, mods;
        uint16_t character;
        int32_t x, y, value, dx, dy;
    };
    static_assert(sizeof(Header)==28 && offsetof(Header,cx)==16 && sizeof(Event)==24);
    uint32_t width{}, height{}, area{};
    int32_t x{}, y{};
    bool positioned{};

    // OS timestamps are unsigned milliseconds. Subtraction also spans a wrap.
    // Left and right keep independent timers through intervening buttons.
    struct Press { int32_t x, y; uint32_t time; bool valid; };
    std::array<Press,2> presses{};

    static int32_t key(int code) {
        // X11 evdev codes to LWJGL 2. Most Set 1 scan codes differ by eight.
        if (code>=191 && code<=196) return 100+(code-191); // F13..F18
        switch (code) {
        case 92: return 184; // ISO Level 3 (AltGr)
        case 100: return 121; // Convert
        case 101: case 130: return 112; // Kana / Hangul
        case 102: return 123; // No Convert
        case 103: case 129: return 179; // numpad comma
        case 104: return 156; // numpad Enter
        case 105: return 157; // right Ctrl
        case 106: return 181; // numpad divide
        case 107: return 183; // Print Screen / SysRq
        case 108: return 184; // right Alt
        case 110: return 199; // Home
        case 111: return 200; // Up
        case 112: return 201; // Page Up
        case 113: return 203; // Left
        case 114: return 205; // Right
        case 115: return 207; // End
        case 116: return 208; // Down
        case 117: return 209; // Page Down
        case 118: return 210; // Insert
        case 119: return 211; // Delete
        case 124: return 222; // Power
        case 125: return 141; // numpad equals
        case 127: return 197; // Pause
        case 131: return 148; // Kanji
        case 132: return 125; // Yen
        case 133: return 219; // left Meta
        case 134: return 220; // right Meta
        case 135: case 147: return 221; // application menu
        case 150: return 223; // Sleep
        case 197: return 113; // F19
        default: return code>=9 && code<=96 ? code-8 : 0;
        }
    }

public:
    template<class Frame> std::vector<std::byte> read(const Frame& f) {
        constexpr unsigned reset=16, inactive=128, sector=256, flight=512;
        bool restart=(f.flags&reset) || width!=f.width || height!=f.height || area!=f.area;
        if (restart) positioned=false;
        if (restart || (f.flags&inactive)) presses={};
        width=f.width;
        height=f.height;
        area=f.area;

        bool active=!(f.flags&inactive);
        bool battle=f.flags&flight;
        unsigned map=active && f.pointer.span>0 ? f.flags&sector : 0;
        size_t header=battle || map ? sizeof(Header) : offsetof(Header,cx);
        size_t used=header;
        std::vector<std::byte> bytes;
        if (active && f.count) bytes.resize(header+sizeof(Event)*f.count);
        for (size_t i=0;active && i<f.count;i++) {
            const auto& src=f.events[i];
            uint32_t mods=src.modifiers;
            Event e{};
            e.mods=(mods&1) | ((mods&12)>>1);
            // RC10's constructor converts through its float viewport even at
            // 1:1. Keep the original bottom-left coordinates for drag deltas.
            e.x=int32_t(float(src.x)*width/width);
            e.y=int32_t(float(src.y)*height/height);
            if (src.type==PilotInput::keyDown || src.type==PilotInput::keyUp) {
                e.type=src.type==PilotInput::keyDown ? keyDown : keyUp;
                e.value=key(src.code);
                if (e.type==keyDown) e.character=uint16_t(mods>>16);
            } else {
                bool down=src.type==PilotInput::buttonDown;
                if (src.type==PilotInput::motion) {
                    e.type=move;
                    e.value=-1;
                    if (positioned) { e.dx=src.x-x; e.dy=src.y-y; }
                } else if (down && (src.code==4 || src.code==5)) {
                    e.type=scroll;
                    e.value=src.code==4 ? 120 : -120;
                } else if ((down || src.type==PilotInput::buttonUp) && src.code>=1 && src.code<=3) {
                    e.type=down ? mouseDown : mouseUp;
                    e.value=src.code==1 ? 0 : src.code==2 ? 2 : 1;
                    if (down && e.value<2) {
                        auto& p=presses[e.value];
                        float dx=float(e.x)-p.x, dy=float(e.y)-p.y;
                        if (p.valid && src.time-p.time<=500 && dx*dx+dy*dy<25) e.mods|=8;
                        p={e.x,e.y,src.time,true};
                    }
                } else continue;
                x=src.x;
                y=src.y;
                positioned=true;
            }
            std::memcpy(bytes.data()+used,&e,sizeof e);
            used+=sizeof e;
        }
        if (!positioned) {
            x=int32_t(std::floor(f.mouseX+0.5));
            y=int32_t(std::floor(f.mouseY+0.5));
        }
        Header next{battle ? 10u : 9u,(f.flags&inactive)|map,x,y};
        if (battle || map) {
            next.cx=f.pointer.x;
            next.cy=f.pointer.y;
            next.span=f.pointer.span;
        }
        if (used==header && !(f.flags&reset) && previous==next) return {};
        previous=next;
        next.flags|=f.flags&reset;
        bytes.resize(used);
        std::memcpy(bytes.data(),&next,header);
        return bytes;
    }
};
