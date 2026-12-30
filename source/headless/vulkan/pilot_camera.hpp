#pragma once
#include <algorithm>
#include <cmath>

// STANDARD view from the presentation clock, independent of both ship facing
// and combat ticks. Checked against the game's O0OO and zoomTracker.
struct PilotCamera {
    float x{}, y{}, destX{}, destY{};
    float scale=1, target=1, largeShip{};
    float minScale=.5f, maxScale=2;
    bool moving=true, large{};

    float factor() const { return scale+.25f*largeShip; }

    bool active() const {
        return moving || target!=scale || largeShip!=(large ? 1.f : 0.f);
    }

    void track(float mx,float my,float z,float dt) {
        auto length=[](float a,float b) { return std::sqrt(a*a+b*b); };
        float old=length(destX-x,destY-y);
        float dx=2*mx*z, dy=2*my*z;
        if (std::abs(dx-destX)>=14*z || std::abs(dy-destY)>=14*z) {
            destX=dx;
            destY=dy;
            moving=true;
        }
        if (!moving) return;
        // The stopping decision uses the previous destination. Even on that
        // final frame the offset advances towards the new mouse position.
        float speed=25+std::min(old/750,1.f)*(old>300 ? 675 : 325);
        if (old>500) speed*=1.25f;
        if (old<=speed*dt) moving=false;
        float u=destX-x, v=destY-y, d=length(u,v);
        if (d>0) {
            float step=std::min(d,(25+d)*dt);
            x+=u*(1/d)*step;
            y+=v*(1/d)*step;
        }
    }

    void advance(float mx,float my,float wheel,float dt) {
        dt=std::min(dt,1.f/30);
        track(mx,my,factor(),dt);
        target=std::clamp(target-.25f*wheel,minScale,maxScale);
        float delta=target-scale;
        float step=dt*(.5f+3*std::abs(delta));
        scale=std::abs(delta)<=step ? target : scale+std::copysign(step,delta);
        largeShip=std::clamp(largeShip+(large ? 2 : -2)*dt,0.f,1.f);
    }

    static float limit(float p,float visible,float arena) {
        float edge=(arena-visible)*.5f+100;
        return std::min(edge,std::max(-edge,p));
    }
};
