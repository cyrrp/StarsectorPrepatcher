#version 450
#extension GL_GOOGLE_include_directive : require
#include "ripple.glsl"
layout(location=0) out vec2 uv;
void main() {
    const vec2 quad[] = vec2[](vec2(0,0),vec2(1,0),vec2(1,1), vec2(0,0),vec2(1,1),vec2(0,1));
    uv=quad[gl_VertexIndex];
    // Layer rows and the intermediate field both run from the bottom of the world up.
    gl_Position=vec4(mix(bounds.xy,bounds.zw,uv),0,1);
}
