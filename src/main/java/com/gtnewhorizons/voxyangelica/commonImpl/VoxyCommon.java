package com.gtnewhorizons.voxyangelica.commonImpl;

import com.gtnewhorizons.voxyangelica.common.Logger;

public class VoxyCommon {
    public interface IInstanceFactory {
        VoxyInstance create();
    }
    private static VoxyInstance INSTANCE;
    private static IInstanceFactory FACTORY = null;

    public static void setInstanceFactory(IInstanceFactory factory) {
        if (FACTORY != null) {
            throw new IllegalStateException("Cannot set instance factory more than once");
        }
        FACTORY = factory;
    }

    public static VoxyInstance getInstance() {
        return INSTANCE;
    }

    public static boolean isAvailable() {
        return INSTANCE != null;
    }

    public static void shutdownInstance() {
        if (INSTANCE != null) {
            VoxyInstance instance = INSTANCE;
            INSTANCE = null;
            instance.shutdown();
        }
    }

    public static void createInstance() {
        if (FACTORY == null) {
            return;
        }
        if (INSTANCE != null) {
            throw new IllegalStateException("Cannot create multiple instances");
        }
        INSTANCE = FACTORY.create();
    }

    //This is hardcoded like this because people do not understand what they are doing
    public static boolean isVerificationFlagOn(String name) {
        return isVerificationFlagOn(name, false);
    }

    public static boolean isVerificationFlagOn(String name, boolean defaultOn) {
        return System.getProperty("voxy." + name, defaultOn ? "true" : "false").equals("true");
    }

    //Whether render bound positions are transformed for the unique world layout of the
    //Mine-In-Abyss world (GTNH 1.7.10 wiring enables this via JVM flag).
    public static final boolean IS_MINE_IN_ABYSS = Boolean.getBoolean("voxy.mineInAbyss");

    public static void breakpoint() {
        int debug = 0;
    }
}