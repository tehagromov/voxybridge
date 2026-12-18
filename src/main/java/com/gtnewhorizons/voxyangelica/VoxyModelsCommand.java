package com.gtnewhorizons.voxyangelica;

import java.util.List;

import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.util.ChatComponentText;

import com.gtnewhorizons.voxyangelica.client.core.VoxyRenderSystem;
import com.gtnewhorizons.voxyangelica.client.core.model.ClientModelBakery;
import com.gtnewhorizons.voxyangelica.client.core.model.ModelBakerySubsystem;

//TEMP diagnostics: dumps baked-model tile average colours to the log.
public class VoxyModelsCommand extends CommandBase {
    @Override
    public String getCommandName() {
        return "voxymodels";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/voxymodels [wire <0|1|2|3>] [nofog <on|off>] [unifiedfog <on|off>] [stencil <on|off>]"
                + " [fog <on|off>] [fogcap <0..1>] [fade <on|off>] [fadewidth <blocks>]"
                + " [render <on|off>] [depth <off|raw|ramp>] [depthconv <on|off>] [diag <on|off>]";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 0;
    }

    //Chat text for the LoD integration toggles; /voxymodels itself is the model
    //dump, so an unknown subcommand must not silently fall through into it.
    private static final java.util.Set<String> SUBCOMMANDS = new java.util.HashSet<>(java.util.Arrays.asList(
            "wire", "nofog", "unifiedfog", "stencil", "fog", "fogcap", "fade", "fadewidth", "depth", "depthconv",
            "render", "diag", "lagk"));

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        //Any throwable used to escape into CommandHandler and surface as
        //"Произошла ошибка при выполнении этой команды" with only a stack trace in
        //the log; the dump below walks live GL/model state, so it is the most
        //likely place to trip over a half-initialised render system.
        try {
            processCommand0(sender, args);
        } catch (Throwable t) {
            //Log the args: without them a failure like the Gson
            //StackOverflowError is unattributable to any subcommand.
            com.gtnewhorizons.voxyangelica.common.Logger.warn("VOXYCMD failed: " + t
                    + " args=" + java.util.Arrays.toString(args));
            for (StackTraceElement e : t.getStackTrace()) {
                com.gtnewhorizons.voxyangelica.common.Logger.warn("VOXYCMD   at " + e);
            }
            sender.addChatMessage(new ChatComponentText("voxy: " + t));
        }
    }

    private void processCommand0(ICommandSender sender, String[] args) {
        if (args.length >= 1 && !SUBCOMMANDS.contains(args[0])) {
            sender.addChatMessage(new ChatComponentText(getCommandUsage(sender)));
            return;
        }
        if (args.length == 1) {
            //Known subcommand without its value (e.g. bare "/voxymodels
            //fadewidth"): show usage instead of falling through to the tile
            //audit dump. Bare "/voxymodels" (no args) still runs the audit.
            sender.addChatMessage(new ChatComponentText(getCommandUsage(sender)));
            return;
        }
        if (args.length >= 2 && args[0].equals("unifiedfog")) {
            //Single fog for chunks and LoD: the vanilla air fog is stretched from
            //its own 144..192 range out to the LoD haze range, so the chunk wall
            //is no longer painted solid sky colour where the LoD starts.
            boolean on = !args[1].equals("off");
            com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.unifiedVanillaFog = on;
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYCMD /voxymodels unifiedfog " + (on ? "on" : "off"));
            sender.addChatMessage(new ChatComponentText("voxy unified vanilla fog -> " + (on ? "ON" : "OFF")));
            return;
        }
        if (args.length >= 2 && args[0].equals("depthconv")) {
            //Window depth -> ndc conversion in the composite's inverse projection.
            //See VoxyLodRenderer.depthDecodeFix: without it every reconstructed
            //distance is ~2x, so the LoD haze saturates the fog cap past ~2.3 km.
            boolean on = !args[1].equals("off");
            com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.depthDecodeFix = on;
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYCMD /voxymodels depthconv " + (on ? "on" : "off"));
            sender.addChatMessage(new ChatComponentText("voxy depth window->ndc fix -> " + (on ? "ON" : "OFF")
                    + (on ? "" : " (distances doubled: LoD haze saturates ~2x too early)")));
            return;
        }
        if (args.length >= 2 && args[0].equals("wire")) {
            try {
                int state = Integer.parseInt(args[1]);
                com.gtnewhorizons.voxyangelica.client.VoxyClient.setOcclusionDebugState(state);
                sender.addChatMessage(new ChatComponentText("voxy wire state -> " + state + " (0=normal, 3=wireframe)"));
            } catch (NumberFormatException e) {
                sender.addChatMessage(new ChatComponentText("usage: /voxymodels wire <0|1|2|3>"));
            }
            return;
        }
        if (args.length >= 2 && args[0].equals("nofog")) {
            boolean off = !args[1].equals("off");
            com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.noVanillaFog = off;
            sender.addChatMessage(new ChatComponentText("voxy vanilla fog kill -> " + off));
            return;
        }
        if (args.length >= 2 && args[0].equals("stencil")) {
            boolean kill = !args[1].equals("on");
            com.gtnewhorizons.voxyangelica.client.VoxyClient.setStencilKill(kill);
            sender.addChatMessage(new ChatComponentText("voxy stencil kill -> " + kill));
            return;
        }
        if (args.length >= 2 && args[0].equals("fog")) {
            boolean on = args[1].equals("on");
            com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.noLoDFog = !on;
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYCMD /voxymodels fog " + (on ? "on" : "off")
                    + " -> noLoDFog=" + com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.noLoDFog);
            sender.addChatMessage(new ChatComponentText("voxy LoD fog/fade -> " + (on ? "ON" : "OFF")));
            return;
        }
        if (args.length >= 2 && args[0].equals("fogcap")) {
            //Live fog strength: the composite shader caps its fog lerp at
            //endParams.z, so this scales how far the far field is allowed to
            //converge into the vanilla fog colour. 1.0 = old behaviour (flat
            //sky-coloured slab at range), 0 = no fog on the LoD at all.
            float value;
            try {
                value = Float.parseFloat(args[1]);
            } catch (NumberFormatException e) {
                sender.addChatMessage(new ChatComponentText("usage: /voxymodels fogcap <0..1>"));
                return;
            }
            value = Math.max(0.0f, Math.min(1.0f, value));
            com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.lodFogStrength = value;
            //Persist so a tuned value survives a restart: VoxyRenderSystem applies
            //lod_fog_strength from voxy-config.json when the render system starts.
            com.gtnewhorizons.voxyangelica.client.config.VoxyConfig.CONFIG.lodFogStrength = value;
            com.gtnewhorizons.voxyangelica.client.config.VoxyConfig.CONFIG.save();
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYCMD /voxymodels fogcap " + value
                    + " -> lodFogStrength=" + com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.lodFogStrength);
            sender.addChatMessage(new ChatComponentText("voxy LoD fog strength -> " + value
                    + " (1.0 = grey slab at range, 0 = no LoD fog)"));
            return;
        }
        if (args.length >= 2 && args[0].equals("fadewidth")) {
            //Live veil width: how many blocks past the vanilla chunk edge the LoD
            //fades from invisible to fully opaque. Too wide and the whole band
            //next to the loaded chunks goes translucent and reads as grey/white.
            float value;
            try {
                value = Float.parseFloat(args[1]);
            } catch (NumberFormatException e) {
                sender.addChatMessage(new ChatComponentText("usage: /voxymodels fadewidth <blocks> (0 = no veil)"));
                return;
            }
            value = Math.max(0.0f, Math.min(512.0f, value));
            com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.lodFadeWidth = value;
            com.gtnewhorizons.voxyangelica.client.config.VoxyConfig.CONFIG.lodFadeWidth = value;
            com.gtnewhorizons.voxyangelica.client.config.VoxyConfig.CONFIG.save();
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYCMD /voxymodels fadewidth " + value
                    + " -> lodFadeWidth=" + com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.lodFadeWidth);
            sender.addChatMessage(new ChatComponentText("voxy LoD fade width -> " + value + " blocks"
                    + (value < 1f ? " (veil off: LoD opaque at the chunk edge)" : "")));
            return;
        }
        if (args.length >= 2 && args[0].equals("fade")) {
            boolean on = args[1].equals("on");
            com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.noLoDFade = !on;
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYCMD /voxymodels fade " + (on ? "on" : "off")
                    + " -> noLoDFade=" + com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.noLoDFade);
            sender.addChatMessage(new ChatComponentText("voxy LoD fade -> " + (on ? "ON" : "OFF")));
            return;
        }
        if (args.length >= 2 && args[0].equals("diag")) {
            boolean on = args[1].equals("on");
            com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.diagReadbacks = on;
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYCMD /voxymodels diag " + (on ? "on" : "off"));
            sender.addChatMessage(new ChatComponentText("voxy diag readbacks -> " + (on ? "ON" : "OFF")));
            return;
        }
        if (args.length >= 2 && args[0].equals("lagk")) {
            float k;
            try {
                k = Float.parseFloat(args[1]);
            } catch (NumberFormatException e) {
                sender.addChatMessage(new ChatComponentText("usage: /voxymodels lagk <float>"));
                return;
            }
            com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.lagK = k;
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYCMD /voxymodels lagk " + k);
            sender.addChatMessage(new ChatComponentText("voxy lagK -> " + k));
            return;
        }
        if (args.length >= 2 && args[0].equals("depth")) {
            String what = args[1].toLowerCase();
            boolean on = !what.equals("off");
            com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.debugDepth = on;
            com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.debugDepthMode = what.equals("raw") ? 0.0F : 1.0F;
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYCMD /voxymodels depth " + what
                    + " -> debugDepth=" + on + " mode="
                    + com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.debugDepthMode);
            sender.addChatMessage(new ChatComponentText("voxy depth view -> " + what
                    + (on ? " (black = nothing drawn there, i.e. LoD will paint over it)" : "")));
            return;
        }
        if (args.length >= 2 && args[0].equals("cloudcut")) {
            //Per-pixel occlusion of the LoD by the vanilla scene depth. Off is the
            //escape hatch: it falls back to the binary stencil mask only.
            boolean on = args[1].equals("on");
            com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.cloudDepthCut = on;
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYCMD /voxymodels cloudcut " + (on ? "on" : "off"));
            sender.addChatMessage(new ChatComponentText("voxy LoD cut by scene depth -> " + (on ? "ON" : "OFF")));
            return;
        }
        if (args.length >= 2 && args[0].equals("render")) {
            boolean on = args[1].equals("on");
            com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.noRender = !on;
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYCMD /voxymodels render " + (on ? "on" : "off"));
            sender.addChatMessage(new ChatComponentText("voxy LoD render -> " + (on ? "ON" : "OFF")));
            return;
        }
        VoxyRenderSystem system = VoxyRenderSystem.ACTIVE;
        if (system == null) {
            sender.addChatMessage(new ChatComponentText("voxy render system not active"));
            return;
        }
        ModelBakerySubsystem service = system.getModelService();
        if (!(service instanceof ClientModelBakery)) {
            //NB: service is null until the bakery subsystem exists (early after a
            //world load/teleport), and service.getClass() on null used to NPE out
            //of processCommand - which is exactly what a chat client reports as
            //"Произошла ошибка при выполнении этой команды".
            sender.addChatMessage(new ChatComponentText("unexpected bakery: "
                    + (service == null ? "null" : service.getClass())));
            return;
        }
        List<String> lines = ((ClientModelBakery) service).debugTileLines(60);
        for (String line : lines) {
            com.gtnewhorizons.voxyangelica.common.Logger.warn("VOXYMODELS " + line);
        }
        //Two-step GL audit (no GL context on the server thread): first call
        //schedules, second call (a few seconds later) prints VOXYGLTILE lines.
        ClientModelBakery bakery = (ClientModelBakery) service;
        List<String> gl = bakery.takeGlAuditLines();
        if (gl == null) {
            bakery.requestGlAudit();
            sender.addChatMessage(new ChatComponentText("dumped " + lines.size()
                + " RAM lines; GL audit scheduled - run /voxymodels again in a few seconds"));
        } else {
            for (String line : gl) {
                com.gtnewhorizons.voxyangelica.common.Logger.warn("VOXYGLTILE " + line);
            }
            sender.addChatMessage(new ChatComponentText("dumped " + lines.size() + " RAM + " + gl.size() + " GL lines"));
        }
    }
}
