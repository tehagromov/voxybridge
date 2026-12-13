struct BlockModel {
    uint faceData[6];
    uint flagsA;
    uint colourTint;
    uint customId;
    //Vertical size of the block in blocks: 1 for a full cube, 1/8..1 for a snow
    //layer, 1/16 for a carpet. These blocks keep their cube quads but are
    //squashed down to this height, which is how vanilla draws them (drawing a
    //full cube is what put whole blocks of snow on the terrain). 0 = full cube.
    float height;
    uint _pad[6];
};

float modelHeight(BlockModel model) {
    return model.height > 0.0 ? model.height : 1.0;
}

//TODO: FIXME: this isnt actually correct cause depending on the face (i think) it could be 1/64 th of a position off
// but im going to assume that since we are dealing with huge render distances, this shouldent matter that much
float extractFaceIndentation(uint faceData) {
    uint enc = (faceData>>16)&63u;
    enc += uint(enc==63u);//convert 63 to 64 cause of pain reasons
    return float(enc)/64.0;
}

vec4 extractFaceSizes(uint faceData) {
    return (vec4(faceData&0xFu, (faceData>>4)&0xFu, (faceData>>8)&0xFu, (faceData>>12)&0xFu)/16.0)+vec4(0.0,1.0/16.0,0.0,1.0/16.0);
}

uint faceHasAlphaCuttout(uint faceData) {
    return (faceData>>22)&1u;
}

//TODO: try and get rid of
uint faceHasAlphaCuttoutOverride(uint faceData) {
    return (faceData>>23)&1u;
}

uint faceTintState(uint faceData) {
    return (faceData>>24)&3u;
}

//Cross-shaped block (tall grass, flowers, saplings, crops, reeds): the four
//corners span two diagonal planes instead of an axis aligned face.
bool modelIsCross(BlockModel model) {
    return ((model.flagsA)&1u) != 0;
}

bool modelHasBiomeLUT(BlockModel model) {
    return ((model.flagsA)&2u) != 0;
}

bool modelIsTranslucent(BlockModel model) {
    return ((model.flagsA)&4u) != 0;
}

bool modelIsShaded(BlockModel model) {
    return ((model.flagsA)&8u) != 0;
}