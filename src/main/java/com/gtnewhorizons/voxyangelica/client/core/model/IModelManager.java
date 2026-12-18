package com.gtnewhorizons.voxyangelica.client.core.model;

//Port of the model-manager API surface consumed by the terrain mesher.
//Implemented by the 1.7.10 model factory/bakery once it is in place.
public interface IModelManager {
    //blockId -> client model id table (raw, for the fast path)
    int[] _unsafeRawAccess();

    long getModelMetadataFromClientId(int clientId);

    int getFluidClientStateId(int clientBlockStateId);

    int getModelId(int blockId);

    boolean hasModelForBlockId(int blockId);
}