#version 450
layout(set=0,binding=0) uniform sampler2D black;
layout(set=1,binding=0) uniform sampler2D white;
layout(location=0) out vec4 color;

void main() {
    // Destination alpha belongs to RC10's masks. The two backgrounds measure
    // how much of the original world survives the complete sequence of blends.
    ivec2 p=ivec2(gl_FragCoord.xy);
    vec3 c=texelFetch(black,p,0).rgb;
    vec3 d=texelFetch(white,p,0).rgb-c;
    color=vec4(c,1.0-max(max(d.r,d.g),d.b));
}
