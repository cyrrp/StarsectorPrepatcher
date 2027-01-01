#pragma once
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <utility>

// Estimate the pace of completed ticks, independently of screen refresh and
// packet batching. Only the two retained poses can contribute to a frame.
struct DisplayClock {
    using Time = std::chrono::steady_clock::time_point;
    Time drawn{}, changed{};
    int last=-1;
    uint32_t retainedAt{};
    double phase{}, rate{}, history{}, error{};

    // Keep an unfinished pose across a short delivery. As the retained pair
    // grows, prefer a fresh start near the endpoint.
    bool newPair(int from,int tick,bool fits,uint32_t presented,Time now) {
        auto shown=std::exchange(retainedAt,presented);
        if (from<0 || tick<0 || !fits) return true;
        if (shown==presented) return false;
        double step=std::chrono::duration<double>(now-drawn).count()*rate;
        double slack=std::max(.1*step,.125*(tick-from-3));
        return tick!=last || step<=0 || phase+step+slack>=tick;
    }

    double sample(int from,int tick,Time now,bool cut=false) {
        double dt=std::chrono::duration<double>(now-drawn).count();
        double interval=std::chrono::duration<double>(now-changed).count();
        double advance=double(tick)-last;
        if (cut || last<0 || from>=tick || double(tick)-from>8 || advance<0 ||
            dt<0 || dt>.15 || (advance && interval-dt>.15)) {
            drawn=changed=now;
            last=cut ? -1 : tick;
            phase=tick;
            error=rate=history=0;
            return 1;
        }
        constexpr double pace=60; // CampaignPlay.pace, including title and combat
        int prior=last;
        drawn=now;
        // A burst can span older poses that no longer belong to the pair.
        // Relearn the pace without skipping the continuous tail.
        if (advance>8) history=error=0;
        if (advance && interval>0) {
            // Let early and late deliveries cancel over wall time. Relearn the
            // rate on sustained drift, without snapping phase to the last tick.
            if (history*rate>=6) {
                double drift=rate*interval-advance;
                error=(error+drift)*(.3/(.3+interval));
                if (std::abs(error)>std::max(.75,1.1*dt*rate)) error=history=0;
            }
            rate=(history*rate+advance)/(history+interval);
            if (!history) rate=std::min(rate,pace);
            history=std::min(3.,history+interval);
            last=tick;
            changed=now;
        }
        double step=dt*std::min(rate,pace), next=phase+step;
        // Correct phase by at most half a step. Once up to speed, use only
        // fresh pairs so a short batch following a long one cannot pull ahead.
        if (advance && history && (from==prior || history<.15)) {
            double target=std::min(double(tick),prior+step);
            next+=std::min(.5*step,(target-next)*(interval/history));
        }
        double before=phase;
        phase=std::clamp(next,std::max(phase,double(from)),double(tick));
        // Ease the last fast step on a missed delivery. Keep this adjustment
        // out of the clock so it never accumulates into extra latency.
        double shown=phase;
        if (!advance && tick-phase<step)
            shown-=.08*(phase-before)*std::clamp(2*step-1.,0.,1.);
        return (shown-from)/(tick-from);
    }
};

// STANDARD view from the presentation clock, independent of both ship facing
// and combat ticks. Checked against the game's O0OO and zoomTracker.
struct PilotCamera {
    float x{}, y{}, destX{}, destY{};
    float scale=1, target=1, largeShip{};
    float minScale=.5f, maxScale=2;
    bool moving=true, large{}, focused{}, tutorial{}, hold{};
    float lessonX{}, lessonY{};

    float factor() const { return scale+.25f*largeShip; }

    bool active() const {
        return moving || target!=scale || largeShip!=(large ? 1.f : 0.f);
    }

    void focus(bool on) {
        focused=on;
        x=y=0; // O0OO.setDest updates a pending value. Keep the prior destination until advance().
    }

    void track(float dx,float dy,float z,float dt) {
        auto length=[](float a,float b) { return std::sqrt(a*a+b*b); };
        float old=length(destX-x,destY-y);
        if (std::abs(dx-destX)>=14*z || std::abs(dy-destY)>=14*z) {
            destX=dx;
            destY=dy;
            moving=true;
        }
        if (!moving) return;
        // The stopping decision uses the previous destination. Even on that
        // final frame the offset advances towards the new mouse position.
        float speed=25+std::min(old/750,1.f)*(old>300 || focused ? 675 : 325);
        if (old>500) speed*=1.25f;
        if (old<=speed*dt) moving=false;
        float u=destX-x, v=destY-y, d=length(u,v);
        if (d>0) {
            float step=std::min(d,(25+d)*dt);
            x+=u*(1/d)*step;
            y+=v*(1/d)*step;
        }
    }

    // RC10 clamps each notch even when directions change in the same frame.
    void wheel(int direction) {
        target=std::clamp(target-.25f*direction,minScale,maxScale);
    }

    // XPAN anchors the view to the target. Project the cursor onto the
    // direction back to the player before applying RC10's nonlinear pan.
    void advance(float mx,float my,float dt,float sx,float sy,float height) {
        dt=std::min(dt,1.f/30);
        float z=factor(), pan=tutorial ? z : 2*z;
        if (focused) {
            float distance=std::hypot(sx,sy), mouse=std::hypot(mx,my);
            float limit=std::min(height/2,height/4+std::max(0.f,distance-2000)/10);
            float toward=distance>0 ? (mx*sx+my*sy)/distance : 0;
            pan=mouse>0 ? distance*std::pow(std::clamp(toward/limit,0.f,1.f),1.5f)/mouse : 0;
        }
        track(hold ? x : mx*pan,hold ? y : my*pan,z,dt);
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
