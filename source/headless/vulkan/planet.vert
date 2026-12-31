#version 450
// A GLU sphere, an atmosphere strip and a corona quad share the same atlas.
// RC10 computes illumination at the sphere vertices before interpolating colors.
layout(push_constant) uniform Body {
    vec4 rect;          // clip-space center and signed radius on each axis
    vec4 rotation;      // tilt, pitch, angle in radians, detail (0 ring, -1 corona)
    vec4 region;
    vec4 material;
    vec4 light;         // relative position in sphere radii, enabled
    vec4 diffuse;       // primary RGB, material ambient multiplier
    vec4 secondary;
    vec4 secondColor;
};
layout(location=0) out vec2 uv;
layout(location=1) out vec4 tint;
layout(location=2) flat out vec4 sheet;

const float pi=3.141592653589793;
const ivec2 corner[6]=ivec2[6](ivec2(0,0),ivec2(1,0),ivec2(1,1),
                             ivec2(0,0),ivec2(1,1),ivec2(0,1));

mat2 turn(float a) {
    return mat2(cos(a),sin(a),-sin(a),cos(a));
}

void main() {
    int cell=gl_VertexIndex/6;
    ivec2 k=corner[gl_VertexIndex%6];
    int n=int(rotation.w);
    vec2 p;
    tint=material;
    sheet=region;
    if (n>0) {
        ivec2 ij=ivec2(cell/n,cell%n)+k;
        float rho=pi*float(ij.x)/n;
        float theta=2*pi*float(ij.y%n)/n;
        vec3 normal=vec3(-sin(theta)*sin(rho),cos(rho),-cos(theta)*sin(rho));
        // Rx(-90) is already in normal. Apply Ry(angle), Rx(pitch), Rz(tilt).
        normal.zx=turn(rotation.z)*normal.zx;
        normal.yz=turn(rotation.y)*normal.yz;
        normal.xy=turn(rotation.x)*normal.xy;
        p=normal.xy;
        uv=vec2(ij.yx)/n;
        if (light.w>0.0) {
            vec3 rgb=vec3(1.2*diffuse.a)+diffuse.rgb*max(0.0,dot(normal,normalize(light.xyz-normal)));
            if (secondary.w>0.0)
                rgb+=secondColor.rgb*(diffuse.a+max(0.0,dot(normal,normalize(secondary.xyz-normal))));
            tint.rgb=min(vec3(1.0),material.rgb*rgb);
        }
    } else if (n==0) {
        int j=cell+k.y;
        float angle=2*pi*j/64;
        p=vec2(cos(angle),sin(angle))*(1.0+(float(k.x)-.4)*rotation.x);
        uv=vec2(0.0,k.x==0 ? 1.0 : .01);
        // Absolute campaign lights fade the ring on the far side of the planet.
        if (light.y>0.0) {
            float delta=acos(clamp(cos(angle-light.x),-1.0,1.0));
            // RC10 closes the strip outside its loop with 1.5 even in the glow pass.
            tint.a*=mix(1.0,pow(max(0.0,1.0-delta/pi),j==64 ? 1.5 : light.z),light.y);
        }
        tint.a=floor(tint.a*255.0)/255.0;
    } else {
        p=2*vec2(k)-1;
        uv=vec2(.5)+vec2(.499,-.499)*p;
    }
    gl_Position=vec4(rect.xy+p*rect.zw,0,1);
}
