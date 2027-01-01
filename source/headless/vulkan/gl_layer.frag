#version 450
layout(binding=0) uniform sampler2D overlay;
layout(location=0) out vec4 color;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    color = texelFetch(overlay,p,0);
}
