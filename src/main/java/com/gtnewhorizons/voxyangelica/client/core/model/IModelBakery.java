package com.gtnewhorizons.voxyangelica.client.core.model;

//MC-agnostic contract of the block-model bakery subsystem, consumed by the
//render generation service. The 1.7.10 model bakery implements this interface
//once it is in place.
public interface IModelBakery {
    IModelManager factory();

    void requestBlockBake(int blockId);
}