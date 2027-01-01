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
layout(location=4) flat out vec4 bounds;
layout(location=5) out vec4 maskUV;
struct Tile { vec4 rect, axis, color, region; };
layout(std430,set=0,binding=1) readonly buffer Instances { Tile sprites[]; };
#endif

const vec2 corners[6] = vec2[](vec2(-1,-1),vec2(1,-1),vec2(1,1),
                               vec2(-1,-1),vec2(1,1),vec2(-1,1));

void main() {
    local = corners[gl_VertexIndex % 6];
    vec2 axis = orientation.xy;
    style = orientation.zw;
#ifdef SAMPLED
    if (style.x >= 29.0 && style.x <= 31.0) {
        const int quad[6] = int[](0,1,2,0,2,3);
        const int strip[6] = int[](0,1,3,0,3,2);
        int q = gl_VertexIndex / 6, i = gl_VertexIndex % 6;
        int offset = style.x == 29.0 ? 2*q + strip[i] : style.x == 30.0 ? 4*q + quad[i] : gl_VertexIndex;
        Tile vertex = sprites[gl_InstanceIndex + offset];
        uv = vertex.rect.zw;
        tint = orientation; // optional padded storage size. Colour varies per vertex.
        maskUV = vertex.color;
        bounds = region;
        gl_Position = vec4((vertex.rect.xy - camera.center) * camera.scale, 0, 1);
        return;
    }
    if (style.x == 8.5) {
        // Hyperspace uses four independent positions and UVs from a shared 15 by 15 mesh.
        // Clamp to the entire image so adjacent cells share the same bilinear taps.
        vec2 lower = local.x < 0.0 ? rect.xy : rect.zw;
        vec2 upper = local.x < 0.0 ? color.xy : axis;
        vec2 p = local.y < 0.0 ? lower : upper;
        vec2 cell = vec2(floor(color.w / 15.0),mod(color.w,15.0));
        vec2 st = (cell + 0.5 + 0.5 * local) / 15.0;
        bounds = region;
        uv = mix(region.xy,region.zw,vec2(st.x,1.0-st.y));
        tint = vec4(unpackUnorm4x8(uint(color.z)).bgr,1.0);
        gl_Position = vec4((p - camera.center) * camera.scale, 0, 1);
        return;
    }
    if (style.x == 26.0) {
        vec2 dir = vec2(cos(axis.x), sin(axis.x));
        vec2 p = rect.xy + mat2(dir, vec2(-dir.y,dir.x)) * (0.5 * local * rect.zw);
        uv = vec2(axis.y,style.y) + (0.5 + 0.5 * local) * color.xy;
        style.x = 24.0;
        bounds = region;
        tint = vec4(unpackUnorm4x8(uint(color.z)).bgr,color.w);
        gl_Position = vec4((p - camera.center) * camera.scale, 0, 1);
        return;
    }
    if (style.x == 28.0) {
        // Smooth world segment, with width measured in screen pixels and color at each end.
        vec2 delta = rect.zw - rect.xy;
        bounds = vec4(.5 * length(delta) / camera.pixel,.5 * style.y,0,0);
        maskUV = region;
        local *= bounds.xy + .5;
        axis = normalize(delta);
        vec2 p = rect.xy - camera.center + .5 * delta + mat2(axis,vec2(-axis.y,axis.x)) * local * camera.pixel;
        tint = color;
        gl_Position = vec4(p * camera.scale, 0, 1);
        return;
    }
    if (int(style.x) == 25) {
        // DebrisPiece uses a world-sized square and a constant 1.5 pixel line.
        style.y = 0.5 * rect.z / camera.pixel;
        local *= style.y + 1.5;
        tint = color;
        gl_Position = vec4((rect.xy - camera.center + local * camera.pixel) * camera.scale, 0, 1);
        return;
    }
    if (style.x == 24.0 || style.x == 27.0) {
        // GL_QUAD_STRIP uses the diagonal from the current inner vertex to the next outer one.
        Tile next = sprites[gl_InstanceIndex + 1];
        vec4 pair = local.y < 0.0 ? rect : next.rect;
        vec2 p = local.x < 0.0 ? pair.xy : pair.zw;
        uv = vec2(local.x < 0.0 ? axis.x : axis.y,local.y < 0.0 ? style.y : next.axis.w);
        tint = color;
        maskUV = local.y < 0.0 ? color : next.color;
        bounds = region;
        gl_Position = vec4((p - camera.center) * camera.scale, 0, 1);
        return;
    }
    if (style.x == 21.0 || style.x == 22.0) {
        // SHD1 stores two endpoint alphas and RGB as exactly representable integers.
        const int corner[6] = int[](0,1,2,0,2,3);
        int i = corner[gl_VertexIndex];
        vec2 levels = vec2(mod(color.w,256.0), floor(color.w/256.0)) / 255.0;
        vec2 p = i == 0 ? rect.xy : i == 1 ? rect.zw : axis;
        if (style.x == 21.0) {
            // Fan center, two rim vertices, then a degenerate second triangle.
            float a = i == 1 ? color.x : color.y;
            uv = i == 0 ? vec2(0.5) : 0.5 + 0.5 * vec2(cos(a),sin(a));
            local.x = i == 0 ? 0.0 : i == 1 ? levels.x : levels.y;
        } else {
            if (i == 3) p = color.xy;
            uv = vec2(0.0, i == 1 || i == 2 ? 1.0 : 0.0);
            local.x = i < 2 ? levels.x : levels.y;
        }
        tint = region;
        style.y = color.z;
        gl_Position = vec4((p - camera.center) * camera.scale, 0, 1);
        return;
    }
#endif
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
    maskUV = vec4(0);
    if (style.x==18 || style.x==19)
        maskUV = vec4(world,style.y,min(gl_InstanceIndex,sprites.length()));
    if ((style.x==15 || style.x==16) && style.y>=0 && style.y<min(gl_InstanceIndex,sprites.length())) {
        Tile hull = sprites[int(style.y)];
        vec2 axis = hull.axis.xy;
        vec2 m = (world-hull.rect.xy) * mat2(axis, vec2(-axis.y,axis.x));
        // RC10's stencil uses a slightly inset ship sprite.
        m = vec2(.5) + m * vec2(1,-1) / max(hull.rect.zw-2,vec2(1));
        maskUV = vec4(mix(hull.region.xy,hull.region.zw,m),m);
    }
    bounds = region;
    uv = mix(region.xy, region.zw, vec2(0.5) + local * vec2(0.5, -0.5));
#endif
}
