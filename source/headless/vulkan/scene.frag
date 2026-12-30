#version 450
layout(location=0) in vec2 local;
layout(location=1) flat in vec2 style;
layout(location=2) flat in vec4 tint;
layout(location=0) out vec4 pixel;
#ifdef SAMPLED
layout(location=3) in vec2 uv;
layout(set=0, binding=0) uniform sampler2D atlas;
#endif

// Small procedural test sprites. Local +X is the ship's bow, local +Y the splinter's tip.
void main() {
    float x = local.x, y = abs(local.y);
    int kind = int(style.x);
    pixel = tint;
#ifdef SAMPLED
    if (kind == 5) {
        pixel *= textureLod(atlas, uv, 0.0);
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
        if (abs(length(local)-0.965) > 0.026 || abs(atan(local.y,x)) > style.y * 0.5) discard;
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
