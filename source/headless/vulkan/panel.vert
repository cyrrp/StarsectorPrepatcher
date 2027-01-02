#version 450
layout(location=0) in vec4 position;
layout(location=1) in vec4 ink;
layout(location=2) in vec4 texture0;
layout(location=3) in vec4 texture1;
layout(location=4) in vec4 extra;
layout(location=0) out vec4 color;
layout(location=1) out vec3 uv0;
layout(location=2) out vec3 uv1;
layout(location=3) noperspective out vec3 distancePx;
layout(location=4) out float fog;

void main() {
    gl_Position=vec4(position.x,-position.y,position.zw);
    color=ink;
    uv0=texture0.xyw;
    uv1=texture1.xyw;
    distancePx=extra.xyz;
    fog=extra.w;
}
