#version 330 core

layout(binding = 0) uniform sampler2D depthTex;
layout(location = 1) uniform vec2 scaleFactor;

#import <voxy:util/depthutils.glsl>

in vec2 UV;
void main() {
    gl_FragDepth = NEAR;
    float d = texture(depthTex, UV*scaleFactor).r;
    //The sky/void keeps the depth clear value, which is exactly FAR (1.0
    //forward-Z, 0.0 reverse-Z) for the whole frame - no rendered fragment can
    //land on it. The old 1e-3 window was far too wide for this projection
    //(near 0.05, far = renderDistanceChunks*16*2): normalized depth already
    //reaches 1-1e-3 at ~40 blocks, so every vanilla chunk beyond ~40 blocks was
    //classified "empty" (stencil stays 1 = "no mc terrain") and the LoD render
    //pass filled over them - the "LoD painting the chunks / caves showing
    //through" bug. 1e-5 (~167 levels at 24-bit) still catches the exact clear
    //value while leaving real terrain, which lives at <=1-9.8e-5 even at the
    //RD 16 edge (~256 blocks), classified as terrain.
    #ifdef USE_REVERSE_Z
    if (d <= FAR + 0.00001f) {
        discard;
    }
    #else
    if (d >= FAR - 0.00001f) {
        discard;
    }
    #endif
}
