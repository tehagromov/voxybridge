package com.gtnewhorizons.voxyangelica.client.core.model;

import com.gtnewhorizons.voxyangelica.common.voxelization.Mapper;

import java.util.List;

//The MC-coupled block-model bakery subsystem. The 1.7.10 implementation (to be
//filled in) bakes block models into the model store (SSBO + atlas) and pumps
//model metadata to the section mesher through the IModelManager contract, which
//is also exposed as an IModelBakery for the render generation service.
public interface ModelBakerySubsystem extends IModelBakery {
    ModelStore getStore();

    //Processes the queued baking work within the given cpu time budget (nanoseconds)
    void tick(long totalBudget);

    //Completes any in-flight work and frees all gpu resources
    void shutdown();

    void addBiome(Mapper.BiomeEntry biomeEntry);

    void addDebugData(List<String> debug);

    boolean areQueuesEmpty();
}