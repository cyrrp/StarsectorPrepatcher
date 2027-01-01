#version 450
layout(binding=0) uniform sampler2D overlay;
layout(location=0) out vec4 color;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
#ifdef PANEL
    color = texelFetch(overlay,p,0);
#else
    p.y = textureSize(overlay,0).y - 1 - p.y;
    // Legacy GL callbacks can write unreliable alpha with glBlendFunc.
    color = vec4(texelFetch(overlay,p,0).rgb,1);
#endif
}
