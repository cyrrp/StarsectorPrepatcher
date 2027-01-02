#version 450
#extension GL_GOOGLE_include_directive : require
#include "ripple.glsl"
layout(binding=0) uniform sampler2D scene;
layout(binding=1) uniform sampler2D field;
layout(location=0) out vec4 color;

vec4 at(ivec2 p, ivec2 size) {
    p=clamp(p,ivec2(0),size-1);
    // Keep the byte-to-float rounding of the old packed field for subpixel displacements.
    return unpackUnorm4x8(packUnorm4x8(texelFetch(field,p,0)));
}

void main() {
    ivec2 size=textureSize(scene,0);
    ivec2 p=ivec2(gl_FragCoord.xy);
    // Field rows start at bottom left. Texture sampling and the viewport in Vulkan start at top left.
    p.y=size.y-1-p.y;
    vec4 d=at(p,size)+at(p+ivec2(1,0),size)+at(p-ivec2(1,0),size)
                     +at(p+ivec2(0,1),size)+at(p-ivec2(0,1),size);
    if (d.a==0 || d.b==0) {
        color=texelFetch(scene,ivec2(gl_FragCoord.xy),0);
        return;
    }
    d*=0.2;
    vec2 shift=(2*d.rg-1)*(d.b*strength);
    shift.x/=float(size.x)/size.y;
    vec2 dst=vec2(gl_FragCoord.x,size.y-gl_FragCoord.y)/size+shift;
    color=vec4(textureLod(scene,vec2(dst.x,1-dst.y),0).rgb,1);
}
