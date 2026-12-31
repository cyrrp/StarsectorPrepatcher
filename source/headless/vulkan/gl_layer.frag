#version 450
layout(binding=0) uniform sampler2D overlay;
layout(push_constant) uniform Target { ivec2 extent; ivec2 source; };
layout(location=0) out vec4 color;

void main() {
    // Nearest logical texel at the physical pixel center, including exact half-way ties.
    ivec2 size = source.x > 0 ? source : textureSize(overlay,0);
    ivec2 p = (2*ivec2(gl_FragCoord.xy)+1)*size/(2*extent);
#ifdef PANEL
    color = texelFetch(overlay,p,0);
#else
    p.y = textureSize(overlay,0).y - 1 - p.y;
    // Legacy GL callbacks can write unreliable alpha with glBlendFunc.
    color = vec4(texelFetch(overlay,p,0).rgb,1);
#endif
}
