// TextureLoader leaves fully transparent source pixels zero. Apply it before bilinear
// filtering, only on the file-backed base level. Lower levels already include that rule.
vec4 atlasTexel(ivec2 p, ivec2 origin, int level, int width) {
    if (width > 0 && (p.x >= width || p.y < 0)) return vec4(0.0);
    vec4 texel = texelFetch(atlas,origin+p,0);
    return level == 0 && texel.a == 0.0 ? vec4(0.0) : texel;
}

// GL_REPEAT and linear filtering within one level, independent of atlas neighbors.
vec4 atlasLevel(vec2 st, ivec2 origin, ivec2 strip, ivec2 size, int level, ivec2 image) {
    ivec2 extent = max(ivec2(1),size >> level);
    if (level > 0) origin = strip + ivec2(0,size.y-2*extent.y+max(0,level-findMSB(size.y)));
    vec2 p = fract(st)*extent - 0.5;
    ivec2 a = (ivec2(floor(p)) + extent) % extent;
    ivec2 b = (a + 1) % extent;
    // Repeat in storage space before removing the transparent top and right
    // margins. Either neighbour of a bilinear sample can be in the padding.
    if (image.y > 0) {
        a.y -= size.y-image.y;
        b.y -= size.y-image.y;
    }
    vec2 f = fract(p);
    vec4 top = mix(atlasTexel(a,origin,level,image.x),atlasTexel(ivec2(b.x,a.y),origin,level,image.x),f.x);
    vec4 bottom = mix(atlasTexel(ivec2(a.x,b.y),origin,level,image.x),atlasTexel(b,origin,level,image.x),f.x);
    return mix(top,bottom,f.y);
}

vec4 mipPixel(vec2 st, vec4 sheet) {
    ivec2 origin = ivec2(sheet.xy);
    ivec2 packed = sheet.z < 0.0 ? ivec2(-sheet.z,sheet.w) : ivec2(0);
    ivec2 levels = packed >> 14;
    int last = max(levels.x,levels.y);
    ivec2 strip = packed & 16383;
    ivec2 size = last > 0 ? (ivec2(1) << levels) : ivec2(sheet.zw);
    vec2 dx = dFdx(st*size), dy = dFdy(st*size);
    float lod = last > 0 ? clamp(0.5*log2(max(dot(dx,dx),dot(dy,dy))),0.0,float(last)) : 0.0;
    vec4 texel = atlasLevel(st,origin,strip,size,int(floor(lod)),ivec2(0));
    if (fract(lod) > 0.0)
        texel = mix(texel,atlasLevel(st,origin,strip,size,int(ceil(lod)),ivec2(0)),fract(lod));
    return texel;
}
