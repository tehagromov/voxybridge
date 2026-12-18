package com.gtnewhorizons.voxyangelica.client.config;

import com.gtnewhorizons.voxyangelica.client.core.NormalRenderPipeline;
import com.gtnewhorizons.voxyangelica.client.core.SSAO;
import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.commonImpl.VoxyCommon;
import com.gtnewhorizons.voxyangelica.commonImpl.VoxyAngelicaInstance;

import java.io.FileReader;
import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

public class VoxyConfig {
    private static final Gson GSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .setPrettyPrinting()
            .excludeFieldsWithModifiers(Modifier.PRIVATE)
            .create();

    public static VoxyConfig CONFIG = loadOrCreate();

    public boolean enabled = true;
    public boolean enableRendering = true;
    public boolean ingestEnabled = true;
    //Chunk pregenerator for the LoD ring beyond server view distance.
    //Slow background fill (see ChunkPregenerator); without it the far field
    //stays empty because those chunks never load on their own.
    public boolean enablePregenerator = true;
    public float sectionRenderDistance = 16;
    public int serviceThreads = 4;
    public float subDivisionSize = 64;
    public String fogMode;
    public String ssaoMode;
    //Albedo lift applied to the baked LoD tiles (see quads.frag). Too low renders
    //grey/dull, too high washes the LoD out; the useful range is roughly 1.0-2.2.
    //Requires a game restart (it is a shader #define, not a uniform).
    public float lodBrightness = 1.0f;
    //How far the LoD's far field is allowed to converge into the fog colour
    //(0..1). Live: /voxymodels fogcap <0..1> (also writes this file).
    //Default 0 (haze OFF): with the vanilla fog unified (see
    //VoxyLodRenderer.unifiedVanillaFog) the chunks already take their fog from
    //the same Angelica fog state the rest of the frame uses, and the LoD carried
    //a *second*, separate haze on top - its own range (rd..6km) and its own cap.
    //Measured on screen: LoD terrain at 192-400 blocks was unfogged dark green
    //(correct), but everything past ~2-4km sat at the cap, i.e. ~65-70% blended
    //into the bright sky, which is what reads as "the far LoD is grey". The LoD
    //data is only a few km deep around the player, so that cap covered most of
    //the visible LoD. Keeping the knob live: 0 = no LoD haze, 0.35 = gentle far
    //melt, 1.0 = the old flat sky-coloured slab.
    public float lodFogStrength = 0.0f;
    //Width of the LoD fade-in veil in blocks, measured from the vanilla chunk
    //edge outwards; 0 makes the LoD fully opaque right at the edge. The old 192
    //block ramp left the band next to the loaded chunks translucent and washed
    //out. Default 0 (veil off): with the vanilla fog unified there is no fogged
    //chunk band left to hide, and behind a translucent LoD is only sky, so a veil
    //can only ever wash the seam out.
    //Live: /voxymodels fadewidth <blocks> (also writes this file).
    public float lodFadeWidth = 0f;

    public SSAO.SSAOMode getSSAOMode() {
        //Default AUTO: the SSAO pass replaces colourSSAOTex (the texture the
        //final composite samples). The old default was OFF because computeAO
        //fed window depth into the inverse projections as if it were NDC, which
        //reconstructed surfaces at ~half distance and could darken the whole
        //opaque LoD to black. The depth conversion is fixed in ssao.comp now
        //(window -> NDC for both the LoD depth and the vanilla source depth), so
        //SSAO can be on by default. Set "ssao_mode": "off" in voxy-config.json
        //(restart required) to fall back to the passthrough.
        var DEFAULT = SSAO.SSAOMode.AUTO;
        if (this.ssaoMode == null) return DEFAULT;
        try {
            return SSAO.SSAOMode.valueOf(this.ssaoMode.toUpperCase(Locale.ROOT));
        } catch (Exception e) { return DEFAULT; }
    }

    public void setSSAOMode(SSAO.SSAOMode mode) {
        this.ssaoMode = mode.name().toLowerCase(Locale.ROOT);
    }


    public NormalRenderPipeline.FogMode getFogMode() {
        var DEFAULT = NormalRenderPipeline.FogMode.FOG_AND_FADE;
        if (this.fogMode == null) return DEFAULT;
        try {
            return NormalRenderPipeline.FogMode.valueOf(this.fogMode.toUpperCase(Locale.ROOT));
        } catch (Exception e) { return DEFAULT;}
    }

    public void setFogMode(NormalRenderPipeline.FogMode mode) {
        this.fogMode = mode.name().toLowerCase(Locale.ROOT);
    }


    private static VoxyConfig loadOrCreate() {
        var path = Paths.get("voxy-config.json");
        if (Files.exists(path)) {
            try (FileReader reader = new FileReader(path.toFile())) {
                var conf = GSON.fromJson(reader, VoxyConfig.class);
                if (conf != null) {
                    conf.save();
                    return conf;
                } else {
                    Logger.error("Failed to load voxy config, resetting");
                }
            } catch (IOException e) {
                Logger.error("Could not load config", e);
            } catch (JsonParseException e) {
                Logger.error("Could not parse config", e);
            }
            Logger.info("Error during config loading, creating new");
        } else {
            Logger.info("Config file doesnt exist, creating new");
        }
        var config = new VoxyConfig();
        config.save();
        return config;
    }

    public void save() {
        try {
            Files.write(Paths.get("voxy-config.json"), GSON.toJson(this).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Logger.error("Failed to write config file", e);
        }
    }

    public boolean isRenderingEnabled() {
        return (VoxyCommon.isAvailable() || VoxyAngelicaInstance.isAvailable()) && this.enabled && this.enableRendering;
    }
}