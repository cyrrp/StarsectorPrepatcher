#include "pilot_camera.hpp"
#include "views.hpp"
#include <cstdio>
#include <sstream>

// An HLV1 hull travelling three pixels per tick, with its pivot at the centre.
static void send(Views& v,int tick) {
    auto bits=[](float f){ return std::bit_cast<uint32_t>(f); };
    uint32_t wire[25]={0x31564c48,sizeof(wire),uint32_t(tick),bits(tick/60.f),0,0,1,0,0,0,
                       1,0,bits(3.f*tick),0,bits(90),bits(16),bits(16),bits(8),bits(8)};
    std::istringstream input(std::string(reinterpret_cast<char*>(wire),sizeof wire));
    v.read(input);
    v.instances(true);
}

static void check(int tps,int fps,bool jitter,int batch=1,int initial=0) {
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
    int tick=0, from=0, n=0, still=0;
    double next=arrival(batch), last=0, sum=0, lag=0;
    bool switched=false;
    send(current,0);
    for (int i=0;i<fps*16;++i) {
        double seconds=double(i)/fps;
        if (seconds>=next) {
            from=tick;
            do {
                tick+=batch;
                next=arrival(tick+batch);
            } while (seconds>=next);
            previous.retain(current);
            send(current,tick);
        }
        auto now=DisplayClock::Time(duration_cast<steady_clock::duration>(duration<double>(seconds)));
        // A paused window can idle for 80 ms. The unpause INS1 arrives before
        // the next POS2, with no change in either endpoint.
        if (initial==60 && tps==60 && fps==60 && !jitter && i>=2*fps) {
            if (i==2*fps) clock.sample(from,tick,now,true);
            now+=80ms;
        }
        double t=clock.sample(from,tick,now,!previous.continuous(current));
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
    std::printf("%d to %d TPS %d FPS jitter %d batch %d: speed RMS %.2f%% still %d/%d lag %.2f ms\n",
                initial,tps,fps,jitter,batch,100*rms,still,n,lag/n);
    if (rms>.12 || still>.01*n || (!jitter && tps%fps==0 && lag/n>(initial==tps ? .1 : .5)))
        throw std::runtime_error("Irregular hull velocity or avoidable delay");
}

int main() {
    for (int tps:{15,20,60}) for (int fps:{60,120}) for (bool jitter:{false,true}) check(tps,fps,jitter);
    for (int fps:{30,40}) check(60,fps,false);
    for (int tps:{15,20}) for (int fps:{60,120}) check(tps,fps,false,2);
    for (int tps:{15,20,30}) for (bool jitter:{false,true}) {
        check(tps,60,jitter,1,60);
        check(60,60,jitter,1,tps);
    }
}
