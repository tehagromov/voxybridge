package com.voxybridge.loading;

import cpw.mods.fml.relauncher.IFMLLoadingPlugin;
import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.mixin.Mixins;

import java.util.Map;

@IFMLLoadingPlugin.MCVersion("1.7.10")
@IFMLLoadingPlugin.Name("VoxyAngelica")
@IFMLLoadingPlugin.TransformerExclusions("com.voxybridge.loading")
public class VoxyAngelicaTweaker implements IFMLLoadingPlugin {
    public VoxyAngelicaTweaker() {
        MixinBootstrap.init();
        Mixins.addConfiguration("mixins.voxybridge.json");
    }
    @Override
    public String[] getASMTransformerClass() {
        return new String[0];
    }

    @Override
    public String getModContainerClass() {
        return null;
    }

    @Override
    public String getSetupClass() {
        return null;
    }

    @Override
    public void injectData(Map<String, Object> data) {
    }

    @Override
    public String getAccessTransformerClass() {
        return null;
    }
}