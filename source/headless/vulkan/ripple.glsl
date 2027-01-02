// RippleField::Ring. All rings share the same scale for decoding the completed field.
layout(push_constant) uniform Ripple {
    vec4 bounds;
    vec2 arc;
    float feather,flip,frame,scale,weight,strength;
};
