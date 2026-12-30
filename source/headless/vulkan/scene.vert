#version 450
layout(location=0) in vec4 rect;        // world x,y and full width,height
layout(location=1) in vec4 orientation; // cos,sin, control sprite, shield arc in radians
layout(location=2) in vec4 color;
layout(push_constant) uniform View { vec2 center; vec2 scale; float pixel; } camera;
layout(location=0) out vec2 local;
layout(location=1) flat out vec2 style;
layout(location=2) flat out vec4 tint;
#ifdef SAMPLED
layout(location=3) in vec4 region;
layout(location=3) out vec2 uv;
#endif

const vec2 corners[6] = vec2[](vec2(-1,-1),vec2(1,-1),vec2(1,1),
                               vec2(-1,-1),vec2(1,1),vec2(-1,1));

void main() {
    local = corners[gl_VertexIndex];
    vec2 axis = orientation.xy;
    style = orientation.zw;
    // A missile is a directional symbol. Keep it legible at fleet scale.
    vec2 size = orientation.z == 7.0 ? max(rect.zw, camera.pixel * vec2(7.0, 4.0)) : rect.zw;
    vec2 world = rect.xy + mat2(axis, vec2(-axis.y,axis.x)) * (0.5 * local * size);
    if (orientation.z == 6.0) {
        // A contrail strip has world endpoints in rect and two full widths in orientation.xy.
        vec2 d = rect.zw - rect.xy;
        vec2 normal = vec2(-d.y, d.x) / max(length(d), 0.000001);
        bool start = local.x < 0.0;
        world = (start ? rect.xy : rect.zw) + normal * (local.y * 0.5 * (start ? axis.x : axis.y));
        // Interpolate lateral distance and width separately to keep the bright centerline
        // straight across the two triangles of a tapered segment.
        style.y = axis.y / max(axis.x + axis.y, 0.000001);
        local.y *= start ? 1.0 - style.y : style.y;
    }
    gl_Position = vec4((world - camera.center) * camera.scale, 0, 1);
    tint = color;
#ifdef SAMPLED
    // Local Y is upward, TXR1 rows run downward.
    uv = mix(region.xy, region.zw, vec2(0.5) + local * vec2(0.5, -0.5));
#endif
}
