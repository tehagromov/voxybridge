package com.gtnewhorizons.voxyangelica.mixins.minecraft;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraft.client.shader.Framebuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@SideOnly(Side.CLIENT)
@Mixin(Minecraft.class)
public interface MinecraftAccessor {
    @Accessor("framebufferMc")
    void voxy$setFramebuffer(Framebuffer framebuffer);

    @Accessor("framebufferMc")
    Framebuffer voxy$getFramebuffer();
}