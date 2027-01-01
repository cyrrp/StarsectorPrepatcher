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

static void check(int tps,int fps,bool jitter,bool drop=false) {
    using namespace std::chrono;
    std::minstd_rand random(305);
    // Offset arrivals from display boundaries. The same producer jitter is
    // repeated at each refresh rate, without sleeping or changing physics.
    auto arrival=[&](int n) {
        double due=drop ? (n<=120 ? double(n)/60 : 2+double(n-120)/tps) : double(n)/tps;
        return due+(jitter ? (int(random()%6001)-3000)*1e-6 : -.001);
    };
    DisplayClock clock;
    Views previous, current;
    int tick=0, from=0, n=0, still=0;
    double next=arrival(1), last=0, sum=0, lag=0;
    send(current,0);
    for (int i=0;i<fps*16;++i) {
        double seconds=double(i)/fps;
        if (seconds>=next) {
            from=tick;
            do next=arrival(++tick+1); while (seconds>=next);
            previous.retain(current);
            send(current,tick);
        }
        auto now=DisplayClock::Time(duration_cast<steady_clock::duration>(duration<double>(seconds)));
        double t=clock.sample(from,tick,now,!previous.continuous(current));
        auto packet=t==1 ? current.instances() : previous.instances(false,&current,t);
        if (packet.data.size()!=sizeof(Instance)) throw std::runtime_error("Expected one hull");
        Instance hull;
        std::memcpy(&hull,packet.data.data(),sizeof hull);
        double x=hull.rect[0];
        if (!(x>=last && x>=3*from && x<=3*tick)) throw std::runtime_error("Unbounded presentation");
        if (i>2*fps) {
            double error=(x-last)*fps/(3*tps)-1;
            sum+=error*error;
            still+=x==last;
            lag+=(tick-x/3)*1000/tps;
            ++n;
        }
        last=x;
    }
    double rms=std::sqrt(sum/n);
    std::printf("%s%d TPS %d FPS jitter %d: speed RMS %.2f%% still %d/%d lag %.2f ms\n",
                drop?"60 to ":"",tps,fps,jitter,100*rms,still,n,lag/n);
    if (rms>.12 || still>.01*n || (!jitter && tps%fps==0 && lag/n>.1))
        throw std::runtime_error("Irregular hull velocity or avoidable delay");
}

int main() {
    for (int tps:{15,20,60}) for (int fps:{60,120}) for (bool jitter:{false,true}) check(tps,fps,jitter);
    for (int fps:{30,40}) check(60,fps,false);
    for (int tps:{15,20}) check(tps,60,false,true);
}
