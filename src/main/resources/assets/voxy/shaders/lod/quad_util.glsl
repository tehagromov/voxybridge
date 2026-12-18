#import <voxy:lod/pos_util.glsl>
#import <voxy:lod/lighting.glsl>
//Common utility functions for decoding and operating on quads

vec3 swizzelDataAxis(uint axis, vec3 data) {
    return mix(mix(data.zxy,data.xzy,bvec3(axis==0)),data,bvec3(axis==1));
}

vec4 getFaceSize(uint faceData) {
    float EPSILON = 0.00005f;

    vec4 faceOffsetsSizes = extractFaceSizes(faceData);

    //Expand the quads by a very small amount (because of the subtraction after this also becomes an implicit add)
    faceOffsetsSizes.xz -= vec2(EPSILON);

    //Make the end relative to the start
    faceOffsetsSizes.yw -= faceOffsetsSizes.xz;

    return faceOffsetsSizes;
}


vec2 taaOffset = vec2(0);//TODO: compute this

struct QuadData {
    uvec4 attributeData;

    float lodScale;
    //Vertical size of the block (see BlockModel.height): 1 for a full cube.
    float height;
    uint axis;
    //0 = axis aligned face, 1/2 = the two diagonal planes of a cross block.
    //Nonzero ignores axis/quadSizeAddin when placing corners.
    uint cross;
    //Used for computing the 4 corners of the quad
    vec3 basePoint;
    vec2 quadSizeAddin;
    vec2 uvCorner;
};

uint makeQuadFlags(uint faceData, uint modelId, ivec2 quadSize, const in BlockModel model, uint face) {
    //bit: 0-use cuttout, 1-dont use mipmaps, 2|3-tint state, 4|6-face, 8|11-width, 12|15-height, 16|31-model id
    uint flags = 0;

    flags |= modelId<<16;//Model id
    flags |= (uint(quadSize.x-1)<<8)|(uint(quadSize.y-1)<<12);//quad size

    {//Cuttout
        flags |= faceHasAlphaCuttout(faceData);
        flags |= uint(any(greaterThan(quadSize, ivec2(1)))) & faceHasAlphaCuttoutOverride(faceData);
    }

    //Cross plants are a single 16px tile standing alone in the atlas: any mip
    //level mixes in the neighbouring face slots (and, at coarser levels, the
    //neighbouring models), which reads as a smeared/crumpled texture. Bit 1
    //forces the fragment shader to sample level 0 for them.
    if (modelIsCross(model)) {
        flags |= 2u;
    }

    flags |= faceTintState(faceData)<<2;
    flags |= face<<4;//Face

    return flags;
}

uint packVec4(vec4 vec) {
    uvec4 vec_=uvec4(vec*255)<<uvec4(24,16,8,0);
    return vec_.x|vec_.y|vec_.z|vec_.w;
}


#ifndef PATCHED_SHADER
float computeDirectionalFaceTint(bool isShaded, uint face);
#endif

uvec3 makeRemainingAttributes(const in BlockModel model, const in Quad quad, uint lodLevel, uint face) {
    uvec3 attributes = uvec3(0);

    uint lighting = extractLightId(quad);

    //Apply model colour tinting
    uint tintColour = model.colourTint;

    if (modelHasBiomeLUT(model)) {
        //Biome tint: when the world-space colour map is ready, pass a marker
        //(high bit + table index) and let the fragment shader sample the map
        //at the pixel's world position - that gives a smooth gradient across
        //biome borders instead of a hard line per quad. The per-biome LUT is
        //only the fallback.
#ifndef PATCHED_SHADER
        if (biomeMapInfo.w > 0.5) {
            tintColour = 0x80000000u | (tintColour / 512u);
        } else
#endif
        {
            tintColour = colourData[tintColour + extractBiomeId(quad)];
        }
    }

    #ifdef PATCHED_SHADER
    attributes.x = lighting;
    attributes.y = tintColour;
    #else
    bool isTranslucent = modelIsTranslucent(model);

    //afak, these are the same variable in vanilla, (i.e. shaded == ao)
    bool isShaded = modelIsShaded(model);
    bool hasAO = isShaded;

    vec4 tinting = getLighting(lighting);

    uint conditionalTinting = 0;
    if (tintColour != uint(-1)) {
        conditionalTinting = tintColour;
    }

    uint addin = 0;
    if (!isTranslucent) {
        tinting.w = 0.0;
        //Encode the face, the lod level and
        uint encodedData = 0;
        encodedData |= face;
        encodedData |= (lodLevel<<3);
        encodedData |= uint(hasAO)<<6;
        addin = encodedData;
    }

    tinting.rgb *= computeDirectionalFaceTint(isShaded, face);

    attributes.x = packVec4(tinting);
    attributes.y = conditionalTinting;
    attributes.z = addin|(face<<8);
    #endif

    return attributes;
}

void setupQuad(out QuadData quad, const in Quad rawQuad, uvec2 sPos, bool generateAttributes) {
    uint lodLevel = getLoDLevel(sPos);
    float lodScale = 1<<lodLevel;
    ivec3 baseSection = (getLoDPosition(sPos)<<lodLevel) - baseSectionPos;

    uint face = extractFace(rawQuad);
    //Faces 6/7 are the synthetic diagonals of a cross block: they are not in
    //the 6-entry faceData table, and their texture is the block's SIDE icon
    //(face 2 of the 3x2 atlas tile), so every attribute lookup is remapped.
    bool isCross = face >= 6u;
    uint shadeFace = isCross ? 2u : face;
    uint modelId = extractStateId(rawQuad);
    BlockModel model = modelData[modelId];
    quad.height = modelHeight(model);
    uint faceData = model.faceData[shadeFace];
    ivec2 quadSize = extractSize(rawQuad);

    if (generateAttributes) {
        quad.attributeData.x = makeQuadFlags(faceData, modelId, quadSize, model, shadeFace);
        quad.attributeData.yzw = makeRemainingAttributes(model, rawQuad, lodLevel, shadeFace);
    }

    quad.lodScale = lodScale;

    if (isCross) {
        //Full block, one block footprint: 4 corners are placed on a diagonal.
        //No face indentation and no quadSizeAddin (UV runs 0..1 across it).
        quad.axis = 0u;
        quad.cross = face - 5u;
        quad.basePoint = (extractPos(rawQuad)*lodScale)+vec3(baseSection<<5);
        quad.quadSizeAddin = vec2(1.0);
        quad.uvCorner = vec2(0.0);
        return;
    }

    vec4 faceSize = getFaceSize(faceData);
    #ifdef USE_SINGLE_TRI
    faceSize *= 2;
    #endif
    vec3 quadStart = extractPos(rawQuad);
    float depthOffset = extractFaceIndentation(faceData);
    //Non-full-height blocks (snow layer, carpet) must also pull their HORIZONTAL
    //face down to the layer height: squashing only the side faces left the top
    //plane a whole block above them, i.e. a floating slab with a gap. The
    //lateral end offset of the vertical faces must stay untouched.
    float endOffset = (1-depthOffset)*((face>>1) == 2u ? quad.height : 1.0);
    quadStart += swizzelDataAxis(face>>1, vec3(faceSize.xz, mix(depthOffset, endOffset, float(face&1u))));

    quad.axis = face>>1;
    quad.cross = 0u;
    quad.basePoint = (quadStart*lodScale)+vec3(baseSection<<5);
    #ifdef USE_SINGLE_TRI
    quad.quadSizeAddin = (faceSize.yw + (quadSize - 1)*2);
    #else
    quad.quadSizeAddin = faceSize.yw + quadSize - 1;
    #endif
    quad.uvCorner = faceSize.xz;
}

vec3 getQuadCornerPoint(in QuadData quad, uint cornerId) {
    vec2 cornerMask = vec2((cornerId>>1)&1u, cornerId&1u)*quad.lodScale;
    vec3 point;
    if (quad.cross != 0u) {
        //Two vertical planes through the block, corner-to-corner, vanilla
        //renderCrosses layout: plane 1 runs (0,0,0)->(1,1,1), plane 2 mirrors X.
        float cx = quad.cross == 1u ? cornerMask.x : (quad.lodScale - cornerMask.x);
        point = quad.basePoint + vec3(cx, cornerMask.y, cornerMask.x);
    } else {
        point = quad.basePoint + swizzelDataAxis(quad.axis,vec3(quad.quadSizeAddin*cornerMask,0));
    }
    //Squash a non-full-height block (snow layer, carpet) towards the cell floor:
    //the top face lands at the real layer height and the side faces span it, like
    //vanilla's squashed cube rather than a solid block or a floating flat plate.
    if (quad.cross == 0u && quad.height < 0.999f) {
        point.y = quad.basePoint.y + (point.y - quad.basePoint.y)*quad.height;
    }
    return point;
}

vec4 getQuadCornerPos(in QuadData quad, uint cornerId) {
    vec4 pos = MVP * vec4(getQuadCornerPoint(quad, cornerId), 1.0f);
    pos.xy += taaOffset*pos.w;
    return pos;
}

//World xz of a scene-space point -> biome colour map UV (xy=world placement).
vec2 getBiomeMapUV(vec3 point) {
    return (point.xz - biomeMapInfo.xy) * biomeMapInfo.z;
}

#ifndef USE_NV_BARRY
vec2 getCornerUV(const in QuadData quad, uint cornerId) {
    return quad.uvCorner + quad.quadSizeAddin*vec2((cornerId>>1)&1u, cornerId&1u);
}
#endif

#ifndef PATCHED_SHADER
float computeDirectionalFaceTint(bool isShaded, uint face) {
    //Apply face tint
    if (isShaded) {
        //just index on a const array with the face as an index, will be much faster
        // or use a vector and select/sum
        // but per face might be easier?


        if ((face>>1) == 1) {//NORTH, SOUTH
            return Z_AXIS_FACE_TINT;
        } else if ((face>>1) == 2) {//EAST, WEST
            return X_AXIS_FACE_TINT;
        } else if (face == 1) {//UP
            return UP_FACE_TINT;
        }
        //DOWN
        return DOWN_FACE_TINT;
    } else {
        return NO_SHADE_FACE_TINT;
    }
}
#endif