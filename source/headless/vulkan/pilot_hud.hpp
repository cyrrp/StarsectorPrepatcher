#pragma once
#include "views.hpp"
#include <string>
#include <string_view>

// Draw after the scene in Y-down window pixels. All colors use normal alpha.
struct PilotHUD {
    int width{}, height{};
    struct Line { float x,y,dx1,dy1,dx2,dy2,width; uint32_t rgba; };
    struct Ship { uint32_t id; int32_t owner; float x,y,facing,hp,flux; uint32_t flags; };
    struct Group { std::string name; int ammo; float ready; uint32_t flags; };
    struct State {
        struct Target {
            uint32_t id;
            float maxHP,maxFlux,radius;
            uint32_t flags;
            std::string hull;
            float dx,dy;
        } target;
        uint32_t tick,player,lostUntil;
        float maxHP,maxFlux,hardFlux,speed,arena;
        int selected;
        bool paused,tactical,help,autopilot;
        float mouseX,mouseY,cameraX,cameraY,span;
        std::string shipName;
        std::vector<Group> groups;
        std::vector<Ship> ships;
    };

private:
    using Color = uint32_t;
    static constexpr Color ink=0x04121e, plate=0x102c3b, grid=0x295363, muted=0x91b4c1, white=0xe3f6fa,
                           mint=0x58f6c2, blue=0x51c4ff, gold=0xffce68, red=0xff7062;
    static constexpr float rad = std::numbers::pi_v<float>/180;
    struct Paint {
        std::vector<Instance>& out;
        int width, height;
        void quad(float x, float y, float w, float h, Color c, float alpha=1, float u=1, float v=0) {
            if (out.size() < capacity && w>0 && h>0)
                out.push_back({{x,y,w,h},{u,v,0,0},{(c>>16)/255.f, ((c>>8)&255)/255.f, (c&255)/255.f,alpha}});
        }
        void box(float x,float y,float w,float h,Color c,float a=1) {
            quad(x+w/2,y+h/2,w,h,c,a);
        }
        void line(float x,float y,float a,float b,Color c,float width=1,float alpha=1) {
            float dx=a-x, dy=b-y, length=std::sqrt(dx*dx+dy*dy);
            if (length>0) quad((x+a)/2,(y+b)/2,length,width,c,alpha,dx/length,dy/length);
        }
        void border(float x,float y,float w,float h,Color c) {
            box(x,y,w,1,c); box(x,y+h-1,w,1,c);
            box(x,y,1,h,c); box(x+w-1,y,1,h,c);
        }
        void panel(int x,int y,int w,int h,Color accent) {
            // The untextured quad fades to 40% opacity on two sides.
            // Cross two layers so projectile flashes cannot wash out the readouts.
            quad(x+w*.5f,y+h*.5f,h,w,ink,.98f,0,1);
            box(x,y,w,h,ink,.98f);
            border(x,y,w,h,grid);
            box(x,y,30,2,accent);
            for (int i=0;i<3;i++) line(x+w-8-i*5,y+5,x+w-12-i*5,y+10,accent,2);
        }

        // Five columns, bit 0 at the top. One-pixel-wide runs keep the plain
        // fragment shader's soft edges out of the counters, even at small sizes.
        static uint64_t letter(char ch) {
            constexpr uint64_t glyph[] = {
                0x7e1111117e,0x7f49494936,0x3e41414122,0x7f4141221c,0x7f49494941,
                0x7f09090901,0x3e41415172,0x7f0808087f,0x41417f4141,0x204040403f,
                0x7f08142241,0x7f40404040,0x7f020c027f,0x7f0204087f,0x3e4141413e,
                0x7f09090906,0x3e4151215e,0x7f09192946,0x4649494931,0x01017f0101,
                0x3f4040403f,0x1f2040201f,0x7f2018207f,0x6314081463,0x0304780403,
                0x6151494543,0x3e5149453e,0x00427f4000,0x6251494946,0x2241494936,
                0x1814127f10,0x2745454539,0x3e49494932,0x0101710907,0x3649494936,
                0x264949493e,0x0000363600,0x0000606000,0x6010080403,0x0808080808,
                0x08083e0808,0x2313086462,0x00005f0000,0x0000030000,0x1414141414,0x0201510906
            };
            constexpr std::string_view chars="ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789:./-+%!'=?";
            if (ch>='a' && ch<='z') ch-=32;
            if (ch==' ' || ch=='_') return 0;
            auto at=chars.find(ch);
            return glyph[at==chars.npos ? std::size(glyph)-1 : at];
        }
        void text(int x,int y,std::string_view s,Color c,int scale=2) {
            for (char ch:s) {
                auto bits=letter(ch);
                for (int col=4;col>=0;--col,bits>>=8) {
                    int mask=bits&127;
                    while (mask) {
                        int start=std::countr_zero(unsigned(mask));
                        int n=std::countr_one(unsigned(mask>>start));
                        for (int j=0;j<scale;j++)
                            quad(x+col*scale+j+.5f,y+(start+.5f*n)*scale,n*scale,1,c,1,0,1);
                        mask&=~(((1<<n)-1)<<start);
                    }
                }
                x+=6*scale;
            }
        }
        void right(int end,int y,std::string_view s,Color c,int scale=2) {
            text(end-(int(s.size())*6-1)*scale,y,s,c,scale);
        }
        void center(int x,int y,std::string_view s,Color c,int scale=2) {
            text(x-3*int(s.size())*scale+scale/2,y,s,c,scale);
        }
        static std::string number(float v) {
            return std::to_string(int(std::clamp(v,0.f,99999.f)+.5f));
        }
        static std::string name(std::string_view s,size_t count) {
            std::string a;
            for (unsigned char ch:s) {
                if ((ch&192)==128) continue;
                if (a.size()>=count) break;
                a+=ch<128 ? char(ch) : '?';
            }
            return a;
        }
        void key(int x,int y,int w,std::string_view value,Color c) {
            box(x,y,w,24,plate); border(x,y,w,24,grid);
            center(x+w/2,y+5,value,c);
        }
        void bar(int y,float amount,float limit,Color color,float hard=0) {
            auto size=[&](float a) { return int(280*std::clamp(a/std::max(1.f,limit),0.f,1.f)); };
            box(32,y,280,10,grid);
            box(32,y,size(amount),10,color);
            box(32,y,size(std::min(hard,amount)),10,gold);
            for (int i=1;i<10;i++) box(31+i*28,y,2,10,ink);
        }
        void vessel(const State& s,const Ship& p) {
            bool danger=p.hp<s.maxHP*.25f, hot=p.flux>=s.maxFlux*.9f && s.maxFlux>0;
            panel(16,height-176,312,160,danger?red:mint);
            // Twin fins mark the controlled ship on all displays.
            for (int j:{0,6}) line(33+j,height-149,40+j,height-163,mint,4);
            text(58,height-162,name(s.shipName,20),white);
            box(32,height-138,280,1,grid);
            text(32,height-127,"HULL",danger?red:mint);
            right(312,height-127,number(p.hp)+" / "+number(s.maxHP),white);
            bar(height-107,p.hp,s.maxHP,danger?red:mint);
            text(32,height-86,"FLUX",hot?red:blue);
            right(312,height-86,number(p.flux)+" / "+number(s.maxFlux),hot?red:white);
            bar(height-66,p.flux,s.maxFlux,blue,s.hardFlux);
            text(32,height-44,"HARD "+number(s.hardFlux),gold);
            right(312,height-44,number(s.speed)+" SU/S",white);
            bool on=p.flags&2;
            auto status=p.flags&1?"PHASED":on?"SHIELD ON":"SHIELD OFF";
            box(16,height-210,158,28,ink);
            box(16,height-210,3,28,p.flags&3?blue:grid);
            text(30,height-203,status,p.flags&3?blue:muted);
        }
        void target(const State& s,const Ship& player,float back) {
            const auto& t=s.target;
            key(16,54,40,"R",gold);
            if (!t.id) {
                bool lost=s.tick<s.lostUntil;
                text(68,59,lost?"TARGET LOST":"LOCK TARGET",lost?red:muted);
                return;
            }
            const auto& p=*std::find_if(s.ships.begin(),s.ships.end(),[&](auto& a){return a.id==t.id;});
            bool friendly=p.owner==player.owner;
            text(68,59,friendly ? "FRIENDLY" : "TARGET LOCK",friendly ? mint : gold);
            right(312,59,number(std::hypot(p.x-player.x,p.y-player.y))+" SU",white);
            panel(16,84,312,124,gold);
            text(32,97,name(t.hull,13),white);
            auto status=t.flags&1?"OVERLOAD":t.flags&2?"VENTING":p.flags&1?"PHASED":p.flags&2?"SHIELD":"OPEN";
            right(312,97,status,t.flags?gold:p.flags&3?blue:red);
            text(32,126,"HULL",red);
            right(312,126,number(p.hp)+" / "+number(t.maxHP),white);
            bar(146,p.hp,t.maxHP,red);
            text(32,166,"FLUX",blue);
            right(312,166,number(p.flux)+" / "+number(t.maxFlux),white);
            bar(186,p.flux,t.maxFlux,blue);
            // Follow the displayed hull, independently of turret aim and the mouse.
            float scale=height/s.span;
            float dx=(p.x+back*t.dx-s.cameraX)*scale,dy=(s.cameraY-p.y-back*t.dy)*scale;
            float edge=std::max(std::abs(dx)/(width*.5f-22),std::abs(dy)/(height*.5f-22));
            if (edge>1) {
                float x=width*.5f+dx/edge,y=height*.5f+dy/edge;
                float norm=std::hypot(dx,dy);
                dx/=norm; dy/=norm;
                for (int j:{-1,1}) {
                    float a=x-15*dx+j*10*dy,b=y-15*dy-j*10*dx;
                    line(x,y,a,b,ink,8);
                    line(x,y,a,b,gold,4);
                }
                return;
            }
            float x=width*.5f+dx,y=height*.5f+dy,r=std::max(16.f,t.radius*scale+6);
            for (int i:{-1,1}) for (int j:{-1,1}) {
                float a=x+i*r,b=y+j*r;
                line(a,b,a-i*11,b,gold,2);
                line(a,b,a,b-j*11,gold,2);
            }
        }
        void groups(const State& s) {
            int n=std::min<int>(10,s.groups.size());
            if (!n) return;
            int y=height-16-44-35*n;
            panel(width-318,y,302,height-16-y,gold);
            text(width-304,y+13,"WEAPONS",white);
            right(width-64,y+13,"AMMO",muted);
            y+=37;
            for (int i=0;i<n;++i,y+=35) {
                const auto& g=s.groups[i];
                bool chosen=i==s.selected, disabled=g.flags&2;
                Color tone=disabled?red:chosen?gold:muted;
                if (chosen) {
                    box(width-317,y,300,32,0x624925,.86f);
                    box(width-318,y,4,32,gold);
                }
                box(width-305,y+4,23,23,chosen?gold:grid);
                text(width-298,y+8,std::to_string((i+1)%10),chosen?ink:white);
                text(width-271,y+4,name(g.name,12),chosen && !disabled?white:tone);
                auto ammo=disabled?"OFF":g.ammo<0?"INF":g.ammo>99999?"9999+":std::to_string(g.ammo);
                right(width-64,y+4,ammo,disabled||!g.ammo?red:tone);
                if (g.flags&1) {
                    box(width-51,y+3,22,22,plate);
                    text(width-45,y+7,"A",mint);
                }
                box(width-271,y+23,207,3,grid);
                if (!disabled) box(width-271,y+23,std::round(207*std::clamp(g.ready,0.f,1.f)),3,tone);
            }
        }
        void ring(float x,float y,float r,Color color,int steps=40) {
            float u=x+r, v=y;
            for (int j=1;j<=steps;++j) {
                float a=j*(2*std::numbers::pi_v<float>/steps);
                float dx=x+std::cos(a)*r, dy=y+std::sin(a)*r;
                line(u,v,dx,dy,color);
                u=dx; v=dy;
            }
        }
        void contact(float x,float y,float degrees,Color color,float size,bool mine) {
            float a=degrees*rad, dx=size*std::cos(a), dy=-size*std::sin(a);
            float left=x-dx*.65f, top=y-dy*.65f;
            for (int j:{-1,1})
                line(left+j*dy*.72f,top-j*dx*.72f,x+dx,y+dy,color,mine?3:2);
            if (mine) line(left,top,x+dx,y+dy,color,2);
        }
        void radar(const State& s,const Ship* player,bool large) {
            const int r=large?240:69, cx=large?width/2:width-99, cy=large?height/2:99;
            float size=std::max(1.f,s.arena);
            // The tactical map covers the arena. Radar follows the pilot at local range.
            bool local=!large && player && player->hp>0;
            float ox=local?player->x:0, oy=local?player->y:0;
            if (local) size=std::min(size,std::max(2000.f,s.span*2.5f));
            float scale=2*r/size;
            if (large) {
                box(0,0,width,height,ink,.96f);
                panel(cx-266,cy-302,532,604,mint);
                text(cx-240,cy-279,"TACTICAL",white,3);
                right(cx+240,cy-273,number(size)+" SU",muted);
            } else panel(width-182,16,166,200,mint);
            int x=cx-r, y=cy-r;
            for (int i=0;i<=8;i++) {
                int d=std::round(i*r*.25f);
                Color c=i==4?grid:plate;
                box(x+d,y,1,2*r,c); box(x,y+d,2*r,1,c);
            }
            for (int i=0;i<32;++i) {
                float a=i*11.25f*rad, dx=std::cos(a),dy=std::sin(a);
                float t=r*.94f;
                line(cx+t*dx,cy+t*dy,cx+(t-(i%4?3:7))*dx,cy+(t-(i%4?3:7))*dy,i%4?grid:muted);
            }
            ring(cx,cy,r*.48f,grid);
            ring(cx,cy,r*.94f,grid,large?104:48);
            border(x,y,r*2+1,r*2+1,grid);
            auto rel=[&](float v) { return std::clamp(scale*v,-float(r),float(r)); };
            float half=s.span*.5f*width/height;
            float a=rel(s.cameraX-ox-half),b=rel(s.cameraX-ox+half);
            float c=rel(-s.cameraY+oy-s.span*.5f),d=rel(-s.cameraY+oy+s.span*.5f);
            if (b>a && d>c) border(cx+a,cy+c,std::max(2.f,b-a),std::max(2.f,d-c),0x497e8b);
            int friends=0, enemies=0;
            auto drawShip = [&](const Ship& p,bool mine) {
                float dx=p.x-ox, dy=oy-p.y;
                float norm=std::max(std::abs(dx),std::abs(dy))*scale;
                bool ally=p.owner==(player?player->owner:0);
                Color color=mine?mint:ally?blue:red;
                if (norm>r) {
                    contact(cx+dx*scale*r/norm,cy+dy*scale*r/norm,std::atan2(-dy,dx)/rad,color,4,false);
                } else if (large) {
                    float px=cx+dx*scale, py=cy+dy*scale;
                    if (mine) ring(px,py,14,mint,24);
                    else if (p.flags&2) ring(px,py,10,grid,20);
                    if (p.flags&1) color=muted;
                    contact(px,py,p.facing,color,mine?9:7,mine);
                } else if (mine) contact(cx,cy,p.facing,mint,6,true);
                else quad(cx+dx*scale,cy+dy*scale,7,7,color,1,ally?1:.7071f,ally?0:.7071f);
                if (p.id==s.target.id) {
                    float k=scale*r/std::max(float(r),norm);
                    ring(cx+dx*k,cy+dy*k,large?14:9,gold,20);
                }
                if (!mine) (ally?friends:enemies)++;
            };
            for (const auto& p:s.ships)
                if (p.hp>0 && p.id!=s.player && p.owner>=0 && p.owner<2) drawShip(p,false);
            if (player && player->hp>0) drawShip(*player,true);
            if (large) {
                text(cx-240,cy+260,"YOU",mint);
                text(cx-138,cy+260,"ALLY "+std::to_string(friends),blue);
                right(cx+240,cy+260,"HOSTILE "+std::to_string(enemies),red);
            } else {
                key(width-169,179,50,"TAB",mint);
                right(width-30,184,"MAP",muted);
            }
        }
        void guide() {
            box(0,0,width,height,ink,.94f);
            int x0=width/2-379, y0=height/2-230;
            panel(x0,y0,758,460,mint);
            text(x0+30,y0+29,"FLIGHT CONTROLS",white,3);
            key(x0+634,y0+27,43,"F1",mint);
            text(x0+690,y0+32,"BACK",muted);
            box(x0+30,y0+68,699,1,grid);
            constexpr std::string_view commands[][2]={
                {"W / S","Thrust / reverse"},{"A / D","Turn"},{"Q / E","Strafe"},{"SHIFT","Face cursor"},
                {"C","Brake"},{"F","Ship system"},{"V","Vent flux"},{"TAB","Tactical map"},
                {"LMB","Fire"},{"RMB","Shield"},{"1 - 7","Weapon group"},{"CTRL","Plus group for auto"},
                {"WHEEL","Zoom"},{"MMB","Pan camera"},{"HOME","Center on ship"},{"SPACE","Pause / resume"},
                {"T","View target"},{"U","Autopilot"}
            };
            for (int i=0;i<18;++i) {
                int x=x0+30+i/9*365, y=y0+86+i%9*34;
                key(x,y,82,commands[i][0],mint);
                text(x+98,y+5,commands[i][1],white);
            }
            box(x0+30,y0+394,699,1,grid);
            key(x0+30,y0+414,62,"ESC",gold);
            text(x0+108,y0+419,"Exit battle",muted);
            key(x0+332,y0+414,40,"R",gold);
            text(x0+388,y0+419,"Lock / clear",white);
            right(x0+728,y0+419,"A = AUTOFIRE",mint);
        }
        void cursor(float x,float y,bool pointer) {
            if (pointer) {
                line(x,y,x+1,y+17,ink,5);
                line(x,y,x+13,y+11,ink,5);
                line(x,y,x+1,y+17,white,3);
                line(x,y,x+13,y+11,white,3);
                line(x+3,y+4,x+11,y+20,mint,3);
                return;
            }
            x=std::round(x)+.5f; y=std::round(y)+.5f;
            for (int i:{-1,1}) {
                quad(x+12*i,y,12,4,ink);
                quad(x,y+12*i,4,12,ink);
                quad(x+12*i,y,9,1,white);
                quad(x,y+12*i,9,1,white,1,0,1);
                for (int j:{-1,1}) {
                    quad(x+6*i,y+6*j,4,1,mint);
                    quad(x+7*i,y+5*j,3,1,mint,1,0,1);
                }
            }
            quad(x,y,3,3,gold);
        }
        void draw(const State& s,float back) {
            auto pos=std::find_if(s.ships.begin(),s.ships.end(),[&](const auto& p){return p.id==s.player;});
            const Ship* p=pos==s.ships.end()?nullptr:&*pos;
            bool lost=!p || p->hp<=0;
            if (!s.help) {
                if (!s.tactical && !lost) { vessel(s,*p); groups(s); }
                radar(s,p,s.tactical);
                box(16,16,218,24,ink);
                key(16,16,40,"F1",mint);
                text(68,21,"CONTROLS",muted);
                auto sec=s.tick/60;
                auto time=std::to_string(sec/60)+(sec%60<10?":0":":")+std::to_string(sec%60);
                text(178,21,time,white);
                if (s.tactical) {
                    key(16,53,53,"TAB",mint);
                    text(81,58,"BACK",muted);
                }
                if (!s.tactical && !lost) target(s,*p,back);
                if (s.autopilot && !lost && !s.tactical) {
                    panel(width/2-82,16,164,28,mint);
                    center(width/2,23,"AUTOPILOT - U",mint);
                }
                if (lost || s.paused) {
                    Color accent=lost?red:gold;
                    int x=s.tactical?width/2+388:width/2, y=s.tactical?height/2-27:lost?height/2-60:height-98;
                    panel(x-110,y,220,82,accent);
                    center(x,y+16,lost?"SHIP LOST":"PAUSED",accent,3);
                    center(x,y+52,lost?"ESC EXIT":"SPACE RESUME",white);
                }
            } else guide();
            cursor(s.mouseX,s.mouseY,s.tactical||s.help||lost);
        }
    };
public:
    void lines(const State& s,std::vector<Instance>& out,std::span<const Line> records) {
        Paint p{out,width,height};
        for (auto& l : records) {
            float x=width*.5f+(l.x-s.cameraX)*(height/s.span), y=height*.5f-(l.y-s.cameraY)*(height/s.span);
            p.line(x+l.dx1,y-l.dy1,x+l.dx2,y-l.dy2,l.rgba>>8,l.width,(l.rgba&255)/255.f);
        }
    }
    void loading(std::vector<Instance>& out,bool missions,int phase) {
        Paint p{out,width,height};
        p.panel(width/2-211,height/2-65,422,130,mint);
        p.center(width/2,height/2-42,"LOADING",white,3);
        p.center(width/2,height/2+2,missions?"MISSIONS":"PREPARING BATTLE",muted);
        for (int i=0;i<24;i++) p.box(width/2-142+i*12,height/2+37,9,3,(phase+24-i)%24<5 ? mint : grid);
    }
    void draw(const State& s,std::vector<Instance>& out,float back=0) { Paint{out,width,height}.draw(s,back); }
};
