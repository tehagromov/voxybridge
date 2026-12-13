#version 450 core

//Debug visualisation of the depth texture the voxy pipeline samples as its
//"vanilla scene depth" (the stencil mask source and the final composite's
//depth-test source). Black means the depth still holds the clear value, i.e.
//nothing was ever drawn at that pixel; any colour means real geometry.
//mode 0: near-binary "is there anything here at all" view.
//mode 1: log ramp, so a hand at ~0.3 blocks and terrain at thousands of blocks
//are both visible (raw depth cannot separate them: with near 0.05 / far
//RD*32 every terrain pixel past ~50 blocks sits within 1e-3 of the FAR value).

layout(binding = 0) uniform sampler2D depthTex;
layout(location = 1) uniform float mode;

#import <voxy:util/depthutils.glsl>

out vec4 colour;
in vec2 UV;

void main() {
    float d = texture(depthTex, UV).r;
    //Distance from the depth clear value. Forward-Z clears to FAR (1.0) and
    //reverse-Z to FAR (0.0); terrain moves away from it either way.
#ifdef USE_REVERSE_Z
    float delta = d - FAR;
#else
    float delta = FAR - d;
#endif

    if (delta <= 0.0) {
        colour = vec4(0.0, 0.0, 0.0, 1.0);
    } else if (mode < 0.5) {
        colour = vec4(vec3(clamp(delta / 0.0005, 0.0, 1.0)), 1.0);
    } else {
        float t = clamp((log2(delta) + 24.0) / 24.0, 0.0, 1.0);
        colour = vec4(t, t * t * 0.75, 1.0 - t, 1.0);
    }
}
