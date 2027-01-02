#include "pilot_camera.hpp"
#include "views.hpp"
#include <array>
#include <cstdio>
#include <random>
#include <sstream>

// An HLV1 hull travelling three pixels per tick, with its pivot at the centre.
static std::string pose(int tick,float scale=1.f) {
    auto bits=[](float f){ return std::bit_cast<uint32_t>(f); };
    uint32_t wire[25]={0x31564c48,sizeof(wire),uint32_t(tick),bits(scale*tick/60.f),0,0,1,0,0,0,
                       1,0,bits(3.f*tick),0,bits(90),bits(16),bits(16),bits(8),bits(8)};
    return {reinterpret_cast<char*>(wire),sizeof wire};
}

static void send(Views& v,const std::string& packet) {
    std::istringstream input(packet);
    v.read(input);
    v.instances(true);
}

static void check(int tps,int fps,bool jitter,int initial=0,std::array<int,2> batches={1,1}) {
    using namespace std::chrono;
    std::minstd_rand random(305);
    // Offset arrivals from display boundaries. The same producer jitter is
    // repeated at each refresh rate, without sleeping or changing physics.
    if (!initial) initial=tps;
    auto arrival=[&](int n) {
        double due=n<=2*initial ? double(n)/initial : 2+double(n-2*initial)/tps;
        return due+(jitter ? (int(random()%6001)-3000)*1e-6 : -.001);
    };
    DisplayClock clock;
    Views previous, current;
    int tick=0, n=0, still=0;
    int message=0, due=batches[0];
    double next=arrival(due), last=0, sum=0, lag=0;
    bool switched=false;
    const bool single=batches[0]==1 && batches[1]==1;
    send(current,pose(0));
    for (int i=0;i<fps*16;++i) {
        double seconds=double(i)/fps;
        auto now=DisplayClock::Time(duration_cast<steady_clock::duration>(duration<double>(seconds)));
        if (seconds>=next) {
            do {
                tick=due;
                auto packet=pose(tick);
                if (clock.newPair(previous.tick(),current.tick(),previous.covers(packet),i,now))
                    previous.retain(current);
                send(current,packet);
                due+=batches[++message%2];
                next=arrival(due);
            } while (seconds>=next);
        }
        // A paused window can idle for 80 ms. The unpause INS1 arrives before
        // the next POS3, with no change in either endpoint.
        if (single && initial==60 && tps==60 && fps==60 && !jitter && i>=2*fps) {
            if (i==2*fps) clock.sample(previous.tick(),current.tick(),now,true);
            now+=80ms;
        }
        int from=previous.tick();
        double t=clock.sample(from,current.tick(),now,!previous.continuous(current));
        auto packet=t==1 ? current.instances() : previous.instances(false,&current,t);
        if (packet.data.size()!=sizeof(Instance)) throw std::runtime_error("Expected one hull");
        Instance hull;
        std::memcpy(&hull,packet.data.data(),sizeof hull);
        double x=hull.rect[0];
        if (!(x>=last && x>=3*from && x<=3*tick)) throw std::runtime_error("Unbounded presentation");
        // The last tick of the old rate can itself arrive one frame late.
        if (switched) {
            double error=(x-last)*fps/(3*tps)-1;
            sum+=error*error;
            still+=x==last;
            lag+=(tick-x/3)*1000/tps;
            ++n;
        }
        switched=tick>=2*initial;
        last=x;
    }
    double rms=std::sqrt(sum/n);
    std::printf("%d to %d TPS %d FPS jitter %d batches %d/%d: speed RMS %.2f%% still %d/%d lag %.2f ms\n",
                initial,tps,fps,jitter,batches[0],batches[1],100*rms,still,n,lag/n);
    if (rms>.12 || still>.01*n || (single && !jitter && tps%fps==0 && lag/n>(initial==tps ? .1 : .5)))
        throw std::runtime_error("Irregular hull velocity or avoidable delay");
}

// A burst may cross the eight-tick or game-time limit without a present.
static void burst(float scale,int held) {
    DisplayClock clock;
    Views previous,current;
    send(current,pose(0));
    if (!clock.newPair(-1,0,true,0,{})) throw std::runtime_error("Missing initial pose");
    clock.sample(-1,0,{}); // Last frame before all four packets arrive.
    for (int tick : {3,6,9,10}) {
        auto packet=pose(tick,scale);
        if (clock.newPair(previous.tick(),current.tick(),previous.covers(packet),1,{}))
            previous.retain(current);
        send(current,packet);
        if (!previous.continuous(current)) throw std::runtime_error("Missed usable snapshot");
    }
    if (previous.tick()!=held) throw std::runtime_error("Premature or late snapshot replacement");
    auto now=DisplayClock::Time{}+std::chrono::milliseconds(16);
    if (clock.sample(previous.tick(),current.tick(),now)>=1)
        throw std::runtime_error("Skipped the final continuous part of a burst");
}

// Ticks 0..2 run at double speed. A slower third tick extends the same pair.
// Its naive clock at tick 1.6 would precede the already shown tick 1.5.
static void speedChange() {
    Views previous,current;
    send(current,pose(0));
    previous.retain(current);
    send(current,pose(2,2.f));
    auto sample=[&](double t) {
        auto frame=previous.pose(&current,t);
        previous.instances(frame,0);
        return frame.time;
    };
    auto first=sample(.75);
    send(current,pose(3,1.5f));
    auto extended=sample(1.6/3);
    auto last=sample(1);
    if (std::abs(first-.05f)>1e-6f || extended!=first || std::abs(last-.075f)>1e-6f)
        throw std::runtime_error("Effect clock diverged across a speed change");
}

int main() {
    speedChange();
    burst(1,6);
    burst(2.5f,9);
    for (int tps:{15,20,60}) for (int fps:{60,120}) for (bool jitter:{false,true}) check(tps,fps,jitter);
    for (int fps:{30,40}) for (bool jitter:{false,true}) check(60,fps,jitter);
    for (int tps:{15,20}) for (int fps:{60,120}) {
        check(tps,fps,false,0,{2,2});
        for (bool jitter:{false,true}) check(tps,fps,jitter,0,{2,1});
    }
    for (int tps:{15,20,30}) for (bool jitter:{false,true}) {
        check(tps,60,jitter,60);
        check(60,60,jitter,tps);
    }
}
