// A separate filter on the same live atlas keeps the flight sprites' nearest sampling intact.
layout(set=0, binding=1) uniform sampler2D backgroundAtlas;

vec4 backgroundPixel(vec2 uv, vec4 color, float radius) {
    // RC10 disables blending for the picture. One hardware-filtered lookup per pixel.
    if (radius == 0.0) return vec4(textureLod(backgroundAtlas, uv, 0.0).rgb * color.rgb, 1.0);

    // Approximate SmoothParticle minification over the tiny star quads only.
    // The dynamic atlas has no mip chain shared across unrelated materials.
    vec2 d = radius / vec2(textureSize(backgroundAtlas, 0));
    vec4 texel = textureLod(backgroundAtlas, uv + d, 0.0)
               + textureLod(backgroundAtlas, uv - d, 0.0)
               + textureLod(backgroundAtlas, uv + vec2(d.x, -d.y), 0.0)
               + textureLod(backgroundAtlas, uv + vec2(-d.x, d.y), 0.0);
    return 0.25 * texel * color;
}
