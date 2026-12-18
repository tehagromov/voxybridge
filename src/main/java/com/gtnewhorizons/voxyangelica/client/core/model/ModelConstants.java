package com.gtnewhorizons.voxyangelica.client.core.model;

//Shared model/bakery constants from the reference (ModelFactory/MODEL_STORE/MipGen).
public abstract class ModelConstants {
    public static final int MODEL_TEXTURE_SIZE = 16;
    public static final int LAYERS = Integer.numberOfTrailingZeros(MODEL_TEXTURE_SIZE);
    public static final int MODEL_SIZE = 64;
    public static final int MAX_MODELS = 1 << 16;
}