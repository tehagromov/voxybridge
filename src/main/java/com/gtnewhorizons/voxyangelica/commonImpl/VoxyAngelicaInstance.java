package com.gtnewhorizons.voxyangelica.commonImpl;

import com.gtnewhorizons.voxyangelica.common.config.section.FileSectionStorage;
import com.gtnewhorizons.voxyangelica.common.config.section.SectionStorage;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Loader;

import java.io.File;

public class VoxyAngelicaInstance extends VoxyInstance {

    private static volatile VoxyAngelicaInstance INSTANCE;

    private volatile File activeWorldDir;

    public static VoxyAngelicaInstance getInstance() {
        if (INSTANCE == null) {
            synchronized (VoxyAngelicaInstance.class) {
                if (INSTANCE == null) {
                    if (FMLCommonHandler.instance() == null || FMLCommonHandler.instance().getSide() == null) {
                        return null;
                    }
                    INSTANCE = new VoxyAngelicaInstance();
                }
            }
        }
        return INSTANCE;
    }

    private VoxyAngelicaInstance() {
    }

    //Side-effect-free peek (unlike getInstance, never creates): the instance is
    //never registered with VoxyCommon, so isRenderingEnabled must consult this.
    public static boolean isAvailable() {
        VoxyAngelicaInstance inst = INSTANCE;
        return inst != null && inst.isRunning();
    }

    //Sets the folder of the currently loaded save, so each world keeps its own lod data
    public void setActiveWorldDir(File dir) {
        this.activeWorldDir = dir;
    }

    @Override
    protected SectionStorage createStorage(WorldIdentifier identifier) {
        File baseDir = this.activeWorldDir != null
            ? new File(this.activeWorldDir, "voxyangelica")
            : new File(Loader.instance().getConfigDir(), "voxyangelica");
        return new FileSectionStorage(new File(baseDir, "world_" + Long.toHexString(identifier.getLongHash())));
    }
}