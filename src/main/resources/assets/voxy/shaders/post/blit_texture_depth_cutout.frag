#version 450 core

layout(binding = 0) uniform sampler2D depthTex;
//Live depth of the vanilla world framebuffer as it stands *after* vanilla's own
//hand pass: still the clear value everywhere except the held item (vanilla does
//GL11.glClear(GL_DEPTH_BUFFER_BIT) and then re-renders only the hand).
layout(binding = 7) uniform sampler2D liveDepthTex;
//Scene depth captured right after the vanilla cloud pass (chunks, water,
//entities, clouds) in the SAME vanilla window-depth space as the value this
//shader writes to gl_FragDepth.
layout(binding = 8) uniform sampler2D sceneDepthTex;
//1 = cut the LoD where the scene is nearer (/voxymodels cloudcut), 0 = off.
layout(location = 8) uniform float sceneDepthCut;
layout(location = 1) uniform mat4 invProjMat;
layout(location = 2) uniform mat4 projMat;
//1 = the depth texture holds GL window depth (ndc through the default depth
//range) and must be converted before the inverse projection sees it. See the
//conversion in main(); live-toggleable from /voxymodels depthconv.
layout(location = 7) uniform float depthNdcFix;

#ifdef EMIT_COLOUR
layout(binding = 3) uniform sampler2D colourTex;
#ifdef HAS_FOG
layout(location = 4) uniform vec4 endParams;
layout(location = 5) uniform vec4 fogColour;
#endif
#ifdef HAS_FADE
layout(location = 6) uniform vec4 fadeParams;
#endif
#endif

#import <voxy:util/depthutils.glsl>

out vec4 colour;
in vec2 UV;

vec3 rev3d(vec3 clip) {
    vec4 view = invProjMat * vec4(SCREEN2NDC(clip),1.0f);
    return view.xyz/view.w;
}

float projDepth(vec3 pos) {
    vec4 view = projMat * vec4(pos, 1);
    return view.z/view.w;
}

void main() {
    //depthTex is the pre-hand-clear terrain snapshot, so it cannot occlude the
    //LoD where the player's hand is: the hand is drawn after the snapshot into a
    //cleared depth buffer. liveDepthTex holds exactly that post-hand state, so a
    //pixel whose live depth is far from the clear value is the hand (it sits
    //centimetres from the eye) or the block outline, and the LoD must stay behind
    //both. Everything untouched by the hand still holds the clear value.
    //The epsilon must be tiny: vanilla's projection is near 0.05 / far RD*32, so
    //normalized depth is already 1 - 0.05/dist. The held item sits ~0.3-1 block
    //from the eye, i.e. only 0.05-0.17 away from the clear value at FAR - a
    //half-depth threshold (the first attempt) never fired. 0.02 still catches
    //anything within a couple of blocks while the untouched clear value lands on
    //exactly FAR and is never discarded. `live > 0.0` keeps an unbound/invalid
    //sampler (reads back 0.0) from discarding the whole screen.
    float live = texture(liveDepthTex, UV.xy).r;
    if (live > 0.0f && abs(FAR - live) > 0.02f) {
        discard;
    }

    float depth = texture(depthTex, UV.xy).r;
    if (depth == 0.0f || depth == 1.0f) {
        discard;
    }
    //WINDOW-DEPTH -> NDC. The LoD geometry's own depth is written by the
    //rasteriser (quads.frag never touches gl_FragDepth) using voxy's own
    //projection, whose m22/m32 are the zero-to-one variants (see
    //VoxyRenderSystem.computeProjectionMat: far/(near-far) and far*near/(near-far))
    //- i.e. it produces ndc z in [0,1]. Nothing on this stack enables
    //glClipControl, so GL still pushes that through the default depth range and
    //the texture holds (ndc+1)/2. SCREEN2NDC leaves z alone under
    //USE_ZERO_ONE_DEPTH, so the old code fed window depth in as if it were ndc.
    //That does not merely bias the result, it doubles the reconstructed range:
    //  D' = 2*far*D/(D+far)      (far = 16*3000 = 48000 here)
    //so 192 blocks decoded as 383, 1 km as 1966, and the LoD was hazed like a
    //surface twice as far away - at 1 km ~30% instead of ~14%, and everything
    //past ~2.3 km pinned at the fog cap, which is exactly the flat grey far
    //field. It also doubled the fade-in veil's reach, which is why a 192 block
    //veil looked like it washed half the world out.
    if (depthNdcFix > 0.5f) {
        depth = depth * 2.0f - 1.0f;
    }

    vec3 point = rev3d(vec3(UV.xy, depth));
    depth = projDepth(point);
    //projMat is the VANILLA projection (standard GL clip z in -1..1), while
    //the depth texture / gl_FragDepth / sceneDepthTex all use window depth
    //0..1 (forward-Z). NDC2SCREEN_DEPTH cannot be used here: under
    //USE_ZERO_ONE_DEPTH it is the identity because voxy's own zero-to-one
    //projection already yields ndc in 0..1. Leaving the vanilla ndc in -1..1
    //wrote a fragment depth of ~1 - near/d instead of ~1 - 2*near/d, i.e. the
    //LoD depth test treated every LoD surface as about twice as close as it
    //is, so far LoD leaked over the chunks. Map vanilla ndc to window depth
    //explicitly.
    depth = depth * 0.5f + 0.5f;
    //TODO: HERE make an option/define to emit the output depth as something other then the input (i.e. if voxy is reverse z and vanilla isnt, transform and emit as not reverrse z)
    depth = REDUCTION2(FAR+CLOSER_SIGN*(2.0f/((1<<24)-1)), depth);
    //BIAS: push the LoD microscopically away (CLOSER_SIGN-aware) so coplanar
    //LoD/vanilla surfaces always resolve in favour of the vanilla chunk.
    //~4 depth LSBs ~= 5cm at 100m: invisible, but breaks z-fighting ties.
    depth = depth - CLOSER_SIGN*(4.0f/((1<<24)-1));
    depth = NDC2SCREEN_DEPTH(depth);

    depth = gl_DepthRange.diff * depth + gl_DepthRange.near;//TODO: dont think this is right at all so should fix this

    if (sceneDepthCut > 0.5f) {
        //Per-pixel occlusion by the vanilla scene. The stencil mask can only say
        //"there is terrain here" and therefore has to treat every cloud pixel as
        //blocked, which punches cloud-shaped holes through LoD terrain that is in
        //front of the cloud. With the real scene depth: anything nearer than this
        //LoD fragment wins (clouds hide the LoD behind them), anything farther
        //loses (the LoD draws over a cloud it is in front of).
        //The tolerance asks the scene to be *clearly* nearer so coplanar LoD/chunk
        //surfaces do not flicker; CLOSER_SIGN flips it for reverse-Z.
        float sceneDepth = texture(sceneDepthTex, UV.xy).r;
        if (DEPTH_SCALAR_COMPARE(sceneDepth, depth + CLOSER_SIGN*(2.0f/((1<<24)-1)))) {
            discard;
        }
    }

    gl_FragDepth = depth;

    #ifdef EMIT_COLOUR
    colour = texture(colourTex, UV.xy);
    if (colour.a == 0.0) {
        discard;
    }
    #ifdef HAS_FOG
    if (fogColour.a>0.0){
        float fogLerp = clamp(fma(length(point.xyz),endParams.x,endParams.y),0,endParams.z);//512 is 32*16 which is the render distance in blocks
        //Fog was previously forced off (*0.0): distant LoDs stayed glaringly
        //bright/white against the fogged vanilla world ("no blur" + white film
        //complaints). The CPU side now stretches fogEnd far past the vanilla
        //edge (lodFadeEnd), so the LoD melts into the haze instead of going
        //flat grey by ~352m like the original range did.
        colour.rgb = mix(colour.rgb, fogColour.rgb, fogLerp*fogColour.a);
    }
    #endif
    #ifdef HAS_FADE
    //yes am aware how inefficent this is, this could all be packed into endParams.w
    if (fadeParams.x>0) {
        //Vanilla loads chunks in a SQUARE (chebyshev radius), not a circle:
        //a radial length() starts the veil while diagonal vanilla chunks are
        //still alive, draping semi-transparent LoD over real chunks. Match
        //the square so the handoff sits exactly on the chunk border.
        float len = fadeParams.x>1.5?length(point.xyz):max(abs(point.x), abs(point.z));
        colour.a *= 1-clamp(fma(len, fadeParams.z, fadeParams.y), 0,1);
    }
    //TODO: maybe discard if colour.a == 0?
    #endif
    //Faded-out LoD (inside the loaded-chunk radius via the fade-in) must not
    //write colour OR depth: discard so vanilla chunk pixels and their depth
    //stay untouched. Without this the alpha~0 fragments still wrote
    //gl_FragDepth and could z-fight with the chunk behind them.
    if (colour.a < 0.02) {
        discard;
    }
    #else
    colour = vec4(0);
    #endif

}