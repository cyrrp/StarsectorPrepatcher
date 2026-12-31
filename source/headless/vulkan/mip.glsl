// GL_REPEAT and linear filtering within one level, independent of atlas neighbors.
vec4 atlasLevel(vec2 st, ivec2 origin, ivec2 strip, ivec2 size, int level) {
    ivec2 extent = max(ivec2(1),size >> level);
    if (level > 0) origin = strip + ivec2(0,size.y-2*extent.y+max(0,level-findMSB(size.y)));
    vec2 p = st*extent - 0.5;
    ivec2 a = (ivec2(floor(p)) + extent) % extent;
    ivec2 b = (a + 1) % extent;
    a += origin;
    b += origin;
    vec2 f = fract(p);
    vec4 top = mix(texelFetch(atlas,a,0),texelFetch(atlas,ivec2(b.x,a.y),0),f.x);
    vec4 bottom = mix(texelFetch(atlas,ivec2(a.x,b.y),0),texelFetch(atlas,b,0),f.x);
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
    vec4 texel = atlasLevel(st,origin,strip,size,int(floor(lod)));
    if (fract(lod) > 0.0)
        texel = mix(texel,atlasLevel(st,origin,strip,size,int(ceil(lod))),fract(lod));
    return texel;
}
