// The pilot's distant sky is sampled entirely on the client. The camera, never wall time,
// sets the parallax, so holding still on a paused frame leaves every star in place.
vec3 fieldHash(vec2 p) {
    vec3 q = fract(vec3(p.xyx)*vec3(.1031,.1030,.0973));
    q += dot(q,q.yxz+33.33);
    return fract((q.xxy+q.yzz)*q.zyx);
}

float dust(vec2 p) {
    vec2 i=floor(p), f=fract(p);
    f=f*f*(3.0-2.0*f);
    vec2 n=mix(vec2(fieldHash(i).x,fieldHash(i+vec2(0,1)).x),
               vec2(fieldHash(i+vec2(1,0)).x,fieldHash(i+1.0).x),f.x);
    return mix(n.x,n.y,f.y);
}

float cloud(vec2 p) {
    float a=0.0, weight=0.52;
    for (int i=0;i<5;i++) {
        a += weight*dust(p);
        p = mat2(1.7,-1.2,1.2,1.7)*p+3.4;
        weight *= 0.53;
    }
    return a;
}

vec3 stars(vec2 p, float spacing, float strength) {
    vec2 cell=p/spacing;
    vec3 h=fieldHash(floor(cell));
    vec2 d=(fract(cell)-0.07-0.86*h.xy)*spacing;
    float b=h.z*h.z, s=0.38 + strength*b*0.52;
    float r=dot(d,d)/(s*s);
    vec3 c=mix(vec3(.48,.75,1.),vec3(1.,.86,.68),h.x);
    return c*strength*(.18+.82*b)*(exp2(-r)+0.085*b*exp2(-.085*r));
}

vec3 starfield(vec2 local,vec2 eye,float span) {
    vec2 screen = local*vec2(512.,320.);
    float zoom = log2(max(1.,span)/1380.);
    vec2 p = (screen*(1.0+zoom*.024)+eye*.016)/512.;
    vec2 q = mat2(.925,.38,-.38,.925)*p;
    float ridge = cloud(q*vec2(1.8,3.8)+vec2(28.3,-4.8));
    float vein = cloud(q*vec2(4.,8.)+vec2(-7.,9.)+.36*ridge);
    float band = max(0., 1.-1.4*abs(q.y-.24-(ridge-.5)*.8));
    float haze = band*band*ridge;
    vec3 sky = vec3(.012,.026,.057)+.036*ridge;
    sky += mix(vec3(.02,.18,.27),vec3(.21,.105,.17),smoothstep(-.75,.6,q.x)) *
           haze*(.35+vein+.8*smoothstep(.42,.82,vein));
    sky *= .74+.26*smoothstep(.12,.45,vein);
    sky += stars(screen*(1.+.024*zoom)+eye*.02, 14., .35);
    sky += stars(screen*(1.+.046*zoom)+eye*.05+137., 32., .55);
    sky += stars(screen*(1.+.095*zoom)+eye*.13-391., 72., .94);
    return sky * (1.-.21*dot(local,local));
}
