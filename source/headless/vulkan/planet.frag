#version 450
#extension GL_GOOGLE_include_directive : require
layout(set=0,binding=0) uniform sampler2D atlas;
layout(location=0) in vec2 uv;
layout(location=1) in vec4 tint;
layout(location=2) flat in vec4 sheet;
layout(location=0) out vec4 pixel;
#include "mip.glsl"

void main() {
    pixel=tint*mipPixel(uv,sheet);
}
