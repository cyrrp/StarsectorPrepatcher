// Live materials are packed without padding. A linear footprint must stay inside
// the sprite, including flipped frames and sub-texel regions of animated parts.
vec4 livePixel(vec2 at) {
    vec2 lo = min(bounds.xy, bounds.zw);
    vec2 hi = max(bounds.xy, bounds.zw);
    vec2 inset = 0.5 * min(1.0 / vec2(textureSize(atlas, 0)), hi - lo);
    return textureLod(atlas, clamp(at, lo + inset, hi - inset), 0.0);
}

vec4 backgroundPixel(vec2 uv, vec4 color, float radius) {
    // RC10 disables blending for the picture. One hardware-filtered lookup per pixel.
    if (radius == 0.0) return vec4(livePixel(uv).rgb * color.rgb, 1.0);

    // Approximate SmoothParticle minification over the tiny star quads only.
    // The dynamic atlas has no mip chain shared across unrelated materials.
    vec2 d = radius / vec2(textureSize(atlas, 0));
    vec4 texel = livePixel(uv + d)
               + livePixel(uv - d)
               + livePixel(uv + vec2(d.x, -d.y))
               + livePixel(uv + vec2(-d.x, d.y));
    return 0.25 * texel * color;
}
