#version 450
#extension GL_GOOGLE_include_directive : require
#include "ripple.glsl"
layout(binding=2) uniform sampler2DArray frames;
layout(location=0) in vec2 uv;
layout(location=0) out vec4 field;

void main() {
    vec4 wave=textureLod(frames,vec3(uv,frame),0);
    if (wave.b<0.005) discard;

    vec2 tangent=(2.0*wave.rg-1.0)*flip;
    const float turn=6.28318530718;
    float angle=atan(tangent.y,tangent.x);
    if (angle<0) angle+=turn;
    // A wrapped arc excludes the open interval between its endpoints.
    bool outside=arc.x<arc.y ? angle<arc.x || angle>arc.y : angle<arc.x && angle>arc.y;
    if (outside) discard;

    float coverage=1.0;
    if (feather>0) {
        vec2 wrapped=fract((angle-arc+turn*.5)/turn);
        vec2 edge=abs(wrapped*turn-turn*.5);
        coverage=min(1.0,min(edge.x,edge.y)/feather);
    }
    // A tangent whose alpha rounds to zero must not erase a weaker ring.
    if (wave.a*coverage<=0.5/255.0) discard;
    field=vec4(0.5*tangent+0.5,(wave.b/strength)*scale*coverage,wave.a*coverage);
}
