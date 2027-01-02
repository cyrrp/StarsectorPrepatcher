#version 450
layout(set=0,binding=0) uniform sampler2D first;
layout(set=1,binding=0) uniform sampler2D second;
layout(set=2,binding=0) uniform sampler2D stipple;
layout(location=0) in vec4 color;
layout(location=1) in vec3 uv0;
layout(location=2) in vec3 uv1;
layout(location=3) noperspective in vec3 distancePx;
layout(location=4) in float fog;
layout(location=0) out vec4 result;
layout(push_constant) uniform Settings {
    vec4 constantColor[2];
    ivec2 env;
    int alphaFunc;
    float alphaRef;
    vec4 fogColor;
    int fogMode;
    float density, start, end;
    int effect;
    float radius, phase;
    int factor, pattern, height;
} s;

// GL11 texture environment, evaluated in increasing unit order.
vec4 apply(int mode,vec4 color,vec4 texel,vec4 constantColor) {
    if (mode==0x1e01) return texel; // REPLACE
    if (mode==0x2101) return vec4(mix(color.rgb,texel.rgb,texel.a),color.a);
    if (mode==0x0104) return vec4(min(vec3(1),color.rgb+texel.rgb),color.a*texel.a);
    if (mode==0x0be2) return vec4(mix(color.rgb,constantColor.rgb,texel.rgb),color.a*texel.a);
    return color*texel;
}

bool pass(float value) {
    if (s.alphaFunc==0 || s.alphaFunc==0x207) return true;
    // Use panel precision for the alpha test before stencil writes. A
    // sub-quantum tap from a transparent ship edge must not open the mask.
    float alpha=round(clamp(value,0.,1.)*255.);
    float ref=round(s.alphaRef*255.);
    if (s.alphaFunc==0x201) return alpha<ref;
    if (s.alphaFunc==0x202) return alpha==ref;
    if (s.alphaFunc==0x203) return alpha<=ref;
    if (s.alphaFunc==0x204) return alpha>ref;
    if (s.alphaFunc==0x205) return alpha!=ref;
    if (s.alphaFunc==0x206) return alpha>=ref;
    return false;
}

void main() {
    if (s.effect==5) {
        result=texture(first,uv0.xy);
        if (s.env.y!=0) {
            ivec4 i=ivec4(round(result*255.));
            result=vec4(texelFetch(second,ivec2(i.r,0),0).r,texelFetch(second,ivec2(i.g,0),0).g,
                        texelFetch(second,ivec2(i.b,0),0).b,texelFetch(second,ivec2(i.a,0),0).a);
        }
        if (!pass(result.a)) discard;
        return;
    }
    vec4 p=color;
    if (s.env.x!=0) {
        vec4 texel=textureProj(first,uv0);
        if (s.effect==4 && texel.a==0) discard;
        p=apply(s.env.x,p,texel,s.constantColor[0]);
    }
    if (s.env.y!=0) p=apply(s.env.y,p,textureProj(second,uv1),s.constantColor[1]);
    if (s.effect==1 || s.effect==3) {
        int bit=int(floor(distancePx.x+s.phase))/s.factor;
        if ((s.pattern&(1<<(bit&15)))==0) discard;
        if (s.effect==1) {
            float side=s.radius-abs(distancePx.y);
            float cap=min(distancePx.x,distancePx.z-distancePx.x);
            vec2 k=clamp(vec2(side,cap)+.5,0.,1.);
            if (k.x*k.y<=0) discard;
            p.a*=k.x*k.y;
        }
    } else if (s.effect==2) {
        float k=clamp(s.radius+.5-length(distancePx.xy),0.,1.);
        if (k<=0) discard;
        p.a*=k;
    } else if (s.effect==8) {
        ivec2 xy=ivec2(int(gl_FragCoord.x),s.height-1-int(gl_FragCoord.y));
        if (texelFetch(stipple,xy&31,0).a==0) discard;
    }
    if (!pass(p.a)) discard;
    if (s.fogMode!=0) {
        float d=s.density*fog;
        float visibility=s.fogMode==0x2601 ? (s.end-fog)/(s.end-s.start)
            : exp(s.fogMode==0x801 ? -d*d : -d);
        p.rgb=mix(s.fogColor.rgb,p.rgb,clamp(visibility,0.,1.));
    }
    result=p;
}
