#version 450
#ifdef FLIGHT
#extension GL_GOOGLE_include_directive : require
#endif
layout(location=0) in vec2 local;
layout(location=1) flat in vec2 style;
layout(location=2) flat in vec4 tint;
layout(location=0) out vec4 pixel;
#ifdef SAMPLED
layout(location=3) in vec2 uv;
layout(location=4) flat in vec4 bounds;
layout(location=5) in vec4 maskUV;
layout(set=0, binding=0) uniform sampler2D atlas;
#endif

#ifdef SAMPLED
#ifdef FLIGHT
#include "flight.glsl"
struct Tile { vec4 rect, axis, color, region; };
layout(std430,set=0,binding=1) readonly buffer Instances { Tile sprites[]; };

// RC10 stencils the union of a turret and all its recoiling barrels before applying heat.
bool weaponPixel() {
    for (int i = max(0,int(round(maskUV.z))); i < int(round(maskUV.w)); ++i) {
        Tile part = sprites[i];
        if (part.axis.z!=5) break;
        vec2 axis = part.axis.xy;
        vec2 m = (maskUV.xy-part.rect.xy) * mat2(axis, vec2(-axis.y,axis.x));
        m = vec2(.5) + m * vec2(1,-1) / part.rect.zw;
        if (any(lessThanEqual(m,vec2(0))) || any(greaterThanEqual(m,vec2(1)))) continue;
        vec2 inset = min(vec2(.5), .5 / (vec2(textureSize(atlas,0))*abs(part.region.zw-part.region.xy)));
        if (textureLod(atlas,mix(part.region.xy,part.region.zw,clamp(m,inset,1-inset)),0.0).a>0) return true;
    }
    return false;
}
#endif
// GL_REPEAT and linear filtering within one level, independent of atlas neighbors.
vec4 atlasLevel(vec2 st, ivec2 origin, ivec2 strip, ivec2 size, int level) {
    ivec2 extent = size >> level;
    if (level > 0) origin = strip + ivec2(0,size.y-2*extent.y);
    vec2 p = st*extent - 0.5;
    ivec2 a = (ivec2(floor(p)) + extent) % extent;
    ivec2 b = (a + 1) % extent;
    a += origin;
    b += origin;
    vec2 f = fract(p);
    vec4 top = mix(texelFetch(atlas,a,0),texelFetch(atlas,ivec2(b.x,a.y),0),f.x);
    vec4 bottom = mix(texelFetch(atlas,ivec2(a.x,b.y),0),texelFetch(atlas,b,0),f.x);
    return mix(top,bottom,f.y);
}
#endif

// Small procedural test sprites. Local +X is the ship's bow, local +Y the splinter's tip.
void main() {
    float x = local.x, y = abs(local.y);
    int kind = int(style.x);
    pixel = tint;
#ifdef FLIGHT
    if (kind == 0 && style.y == 1.0) return; // Flat HUD quad, straight RGBA.
    if (kind == 18 || kind == 19) {
        if (!weaponPixel()) discard;
        pixel *= livePixel(uv);
        return;
    }
    if (kind == 15 || kind == 16) {
        if (any(lessThanEqual(maskUV.zw,vec2(0))) || any(greaterThanEqual(maskUV.zw,vec2(1))) ||
            textureLod(atlas,maskUV.xy,0.0).a<=0) discard;
        pixel *= livePixel(uv);
        return;
    }
    if (kind == 8) {
        pixel = backgroundPixel(uv, tint, style.y);
        return;
    }
    if (kind == 12 || kind == 13 || kind == 17) {
        float t = 0.5 + 0.5*x;
        float u = fract(2.0*fract(style.x) + t*style.y);
        pixel *= livePixel(vec2(mix(bounds.x, bounds.z, u), uv.y));
        if (kind == 12) pixel.a *= 1.0 - t;
        return;
    }
    if (kind == 14) {
        // Scroll the installed engine strip through its peak, then to the power-dependent tail.
        float t = .5 + .5*x;
        float peak = max(1.0, floor(style.y*.5))/16384.0;
        float power = 2.0*fract(style.y*.5);
        float start = floor(tint.a/256.0), high = mod(tint.a,256.0);
        float s = (t-peak)/(1.0-peak);
        float u = fract(2.0*fract(style.x) + (t<peak ? t : mix(peak,power,s)));
        pixel.a = (t<peak ? mix(start,high,t/peak) : high*(1.0-s))/255.0;
        pixel *= livePixel(vec2(mix(bounds.x, bounds.z, u), uv.y));
        return;
    }
    if (kind == 9 || kind == 10) {
        float u = kind == 9 ? max(-x * 0.55, x * 1.35) : 0.0;
        float r = length(vec2(u, y));
        float beam = exp2(-40.0*r*r);
        float tip = kind == 9 ? smoothstep(-1.0, 0.0, x) : 1.0;
        pixel.rgb += vec3(0.9*beam*tip);
        pixel.a *= min(1.0, beam + 0.5*exp2(-4.0*r*r)) * tip;
        return;
    }
#endif
#ifdef SAMPLED
    if (kind == 21 || kind == 22 || kind == 23) {
        // Full SPR1 sprites use the same local mip layout as the shield sheets.
        bool sprite = kind == 23;
        vec4 sheet = sprite ? bounds : tint;
        ivec2 origin = ivec2(sheet.xy);
        vec2 st = sprite ? vec2(0.5) + local * vec2(0.5,-0.5) : vec2(uv.x,1.0-uv.y);
        // mipRegion packs the last level and X of the mip strip into -sheet.z.
        int packed = int(max(0.0,-sheet.z));
        int last = packed >> 14;
        ivec2 strip = ivec2(packed & 16383,int(sheet.w));
        vec2 size = last > 0 ? vec2(1 << last) : sheet.zw;
        vec2 dx = dFdx(st*size), dy = dFdy(st*size);
        float lod = last > 0 ? clamp(0.5*log2(max(dot(dx,dx),dot(dy,dy))),0.0,float(last)) : 0.0;
        vec4 texel = atlasLevel(st,origin,strip,ivec2(size),int(floor(lod)));
        if (fract(lod) > 0.0)
            texel = mix(texel,atlasLevel(st,origin,strip,ivec2(size),int(ceil(lod))),fract(lod));
        vec3 rgb = unpackUnorm4x8(uint(style.y)).bgr;
        pixel = texel*(sprite ? tint : vec4(rgb,local.x));
        return;
    }
    if (kind == 5) {
#ifdef FLIGHT
        pixel *= livePixel(uv);
#else
        pixel *= textureLod(atlas, uv, 0.0);
#endif
        return;
    }
#endif
    if (kind == 1) {
        float edge = min(0.94 - 0.46 * (x + 0.7), 1.7 * (1.0 - x));
        if (y > edge || x < -0.68 - 0.32 * y) discard;
        if (y > edge - 0.09 || (x > 0.1 && x < 0.45 && y < 0.18)) pixel.rgb = vec3(0.9,0.98,1);
        else if (x < -0.54 && abs(y - 0.52) < 0.16) pixel.rgb = vec3(1,0.76,0.35);
        else pixel.rgb *= 0.75 + 0.25 * x;
    } else if (kind == 2) {
#ifdef FLIGHT
        float r = length(local);
        float edge = max(fwidth(r),0.002);
        float mask = 1.0 - smoothstep(style.y*0.5,style.y*0.5+edge,abs(atan(local.y,x)));
        float ring = 1.0 - smoothstep(edge*0.5,edge*2.0,abs(r-0.965));
        float glow = smoothstep(0.5,1.0,r) * (1.0 - smoothstep(0.93,1.0,r));
        pixel.rgb += ring * vec3(0.33,0.42,0.52);
        pixel.a = mask * (0.25*glow+0.65*ring);
#else
        if (abs(length(local)-0.965) > 0.026 || abs(atan(local.y,x)) > style.y * 0.5) discard;
#endif
    } else if (kind == 3) {
        if (abs(x) > min(1.0, 1.6 * (1.0 - local.y))) discard;
        if (abs(x) < 0.22) pixel.rgb = vec3(1);
    } else if (kind == 4) {
        if (abs(x) + y > 1.0) discard;
    } else if (kind == 7) {
        // The nose points along the reported facing, even during sideways travel.
        float side = 0.53 + 0.44 * smoothstep(0.35, 0.85, -x);
        float edge = min(min(side - y, 0.8 * (1.0 - x) - y), x + 0.67 + 0.32 * y);
        float aa = max(0.5 * fwidth(edge), 0.0001);
        pixel.a *= smoothstep(-aa, aa, edge);
        pixel.rgb = mix(tint.rgb, vec3(1), smoothstep(0.15, 0.42, x));
    } else if (kind == 6) {
        float left = mod(tint.a, 256.0), right = floor(tint.a / 256.0);
        float u = 0.5 * (x + 1.0);
        y /= max(mix(1.0 - style.y, style.y, u), 0.000001);
        pixel.a = mix(left, right, u) * (1.0 - smoothstep(0.1, 1.0, y)) / 255.0;
    } else {
        pixel.a *= 1.0 - 0.6 * y;
    }
}
