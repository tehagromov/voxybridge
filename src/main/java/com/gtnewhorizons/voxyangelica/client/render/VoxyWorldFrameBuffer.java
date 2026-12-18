package com.gtnewhorizons.voxyangelica.client.render;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.shader.Framebuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;

@SideOnly(Side.CLIENT)
public class VoxyWorldFrameBuffer extends Framebuffer {
    //Vanilla's Framebuffer attaches the depth as a renderbuffer, which cannot be
    //sampled. Voxy needs the vanilla scene depth as a texture so it can do
    //stencil-depth masking of the closer (=wrongly drawn) voxel terrain, so this
    //variant attaches a real depth texture instead of a depth renderbuffer.

    //Second depth texture (+ its own FBO) holding a snapshot of the world depth
    //taken *before* vanilla clears the depth buffer for the hand pass. Vanilla's
    //EntityRenderer.renderWorld does GL11.glClear(GL_DEPTH_BUFFER_BIT) right
    //before renderHand, so this framebuffer's own depth attachment only ever
    //contains sky + hand by the time the render-loop mixin can look at it -
    //which is why the voxy stencil mask classified every loaded chunk as "no
    //terrain" and the final composite depth test accepted LoD pixels in front of
    //nothing at all (LoD painted over the vanilla chunks, caves showing through).
    //NB: declared WITHOUT initializers on purpose. Framebuffer's constructor
    //calls the overridden createFramebuffer(), and Java runs subclass field
    //initializers only AFTER super() returns - so an `= -1` here would wipe the GL
    //names createFramebuffer just stored, leaving savedDepthObject at -1 forever
    //and every capture silently bailing. 0 therefore means "not created yet".
    public int savedDepthBuffer;
    public int savedDepthObject;

    //The SAME scene depth as savedDepthBuffer but WITH the vanilla cloud layer in
    //it, captured right after the cloud pass. The LoD mask must stay terrain-only
    //(a binary mask can only "block" cloud pixels, which cuts cloud-shaped holes
    //through the LoD terrain), so clouds are kept out of savedDepthBuffer and the
    //composite decides per pixel against this one: a cloud in front of the LoD
    //still hides it, a cloud behind it no longer punches a hole. Same "no
    //initializers" rule as savedDepthObject above.
    public int sceneDepthBuffer;
    public int sceneDepthObject;

    public VoxyWorldFrameBuffer(int width, int height) {
        super(width, height, true);
    }

    @Override
    public void createFramebuffer(int width, int height) {
        this.framebufferWidth = width;
        this.framebufferHeight = height;
        this.framebufferTextureWidth = width;
        this.framebufferTextureHeight = height;

        if (!OpenGlHelper.isFramebufferEnabled()) {
            this.framebufferClear();
            return;
        }

        this.framebufferObject = OpenGlHelper.func_153165_e();
        this.framebufferTexture = TextureUtil.glGenTextures();
        this.depthBuffer = TextureUtil.glGenTextures();
        this.setFramebufferFilter(9728);

        GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.framebufferTexture);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, this.framebufferTextureWidth,
                this.framebufferTextureHeight, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (java.nio.ByteBuffer) null);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.depthBuffer);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL14.GL_DEPTH_COMPONENT24, this.framebufferTextureWidth,
                this.framebufferTextureHeight, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_UNSIGNED_INT, (java.nio.ByteBuffer) null);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);

        //Fresh GL names for the pre-hand-clear depth snapshot. Created (and
        //attached) before the main framebuffer object is bound below so
        //checkFramebufferComplete still validates the real target.
        //Re-entry (a window resize re-runs this while mc.framebuffer still points
        //at us) must not leak the previous pair.
        if (this.savedDepthObject > 0) {
            GL30.glDeleteFramebuffers(this.savedDepthObject);
            this.savedDepthObject = 0;
        }
        if (this.savedDepthBuffer > 0) {
            TextureUtil.deleteTexture(this.savedDepthBuffer);
            this.savedDepthBuffer = 0;
        }
        this.savedDepthBuffer = TextureUtil.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.savedDepthBuffer);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL14.GL_DEPTH_COMPONENT24, this.framebufferTextureWidth,
                this.framebufferTextureHeight, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_UNSIGNED_INT, (java.nio.ByteBuffer) null);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);

        this.savedDepthObject = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, this.savedDepthObject);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D,
                this.savedDepthBuffer, 0);
        int savedStatus = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        //Logged unconditionally (only happens at startup and on resize) so the
        //log always shows whether the pre-hand-clear capture target exists.
        com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYDEPTHCAP saved-depth FBO"
                + " size=" + this.framebufferTextureWidth + "x" + this.framebufferTextureHeight
                + " tex=" + this.savedDepthBuffer + " fbo=" + this.savedDepthObject
                + " status=0x" + Integer.toHexString(savedStatus)
                + " (complete=0x" + Integer.toHexString(GL30.GL_FRAMEBUFFER_COMPLETE) + ")");
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);

        if (this.sceneDepthObject > 0) {
            GL30.glDeleteFramebuffers(this.sceneDepthObject);
            this.sceneDepthObject = 0;
        }
        if (this.sceneDepthBuffer > 0) {
            TextureUtil.deleteTexture(this.sceneDepthBuffer);
            this.sceneDepthBuffer = 0;
        }
        this.sceneDepthBuffer = TextureUtil.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.sceneDepthBuffer);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL14.GL_DEPTH_COMPONENT24, this.framebufferTextureWidth,
                this.framebufferTextureHeight, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_UNSIGNED_INT, (java.nio.ByteBuffer) null);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);

        this.sceneDepthObject = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, this.sceneDepthObject);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D,
                this.sceneDepthBuffer, 0);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);

        OpenGlHelper.func_153171_g(OpenGlHelper.field_153198_e, this.framebufferObject);
        OpenGlHelper.func_153188_a(OpenGlHelper.field_153198_e, OpenGlHelper.field_153200_g, 3553,
                this.framebufferTexture, 0);
        OpenGlHelper.func_153188_a(OpenGlHelper.field_153198_e, OpenGlHelper.field_153201_h, 3553, this.depthBuffer, 0);

        this.checkFramebufferComplete();
        this.framebufferClear();
        this.unbindFramebufferTexture();
    }

    //Copies the framebuffer's current depth into savedDepthBuffer. Must be
    //called while the vanilla world render is still the active target (i.e.
    //before vanilla's own hand-pass depth clear) and rebinds this framebuffer
    //as the draw target so the rest of the world pass keeps rendering into it.
    public void captureDepthToSaved() {
        if (this.savedDepthObject <= 0 || this.framebufferObject <= 0) {
            return;
        }
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, this.framebufferObject);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, this.savedDepthObject);
        GL30.glBlitFramebuffer(0, 0, this.framebufferWidth, this.framebufferHeight,
                0, 0, this.framebufferWidth, this.framebufferHeight,
                GL11.GL_DEPTH_BUFFER_BIT, GL11.GL_NEAREST);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, this.framebufferObject);
        if (!captureLogged) {
            captureLogged = true;
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYDEPTHCAP world depth snapshot "
                    + this.framebufferWidth + "x" + this.framebufferHeight
                    + " tex=" + this.savedDepthBuffer + " fbo=" + this.savedDepthObject
                    + " err=0x" + Integer.toHexString(GL11.glGetError()));
        }
    }

    //Copies the depth as it stands (terrain + entities + clouds) into
    //sceneDepthBuffer and then puts the terrain-only snapshot back into the world
    //target, so the cloud layer neither reaches the LoD mask nor stays behind for
    //later passes.
    public void captureSceneDepthAndRestoreTerrain() {
        if (this.sceneDepthObject <= 0 || this.savedDepthObject <= 0) {
            return;
        }
        this.blitDepth(this.framebufferObject, this.sceneDepthObject);
        this.blitDepth(this.savedDepthObject, this.framebufferObject);
    }

    private void blitDepth(int srcFbo, int dstFbo) {
        if (srcFbo <= 0 || dstFbo <= 0) {
            return;
        }
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, srcFbo);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, dstFbo);
        GL30.glBlitFramebuffer(0, 0, this.framebufferWidth, this.framebufferHeight,
                0, 0, this.framebufferWidth, this.framebufferHeight,
                GL11.GL_DEPTH_BUFFER_BIT, GL11.GL_NEAREST);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, this.framebufferObject);
    }

    private static boolean captureLogged;

    @Override
    public void deleteFramebuffer() {
        if (OpenGlHelper.isFramebufferEnabled()) {
            this.unbindFramebufferTexture();
            this.unbindFramebuffer();

            if (this.savedDepthObject > 0) {
                GL30.glDeleteFramebuffers(this.savedDepthObject);
                this.savedDepthObject = 0;
            }

            if (this.savedDepthBuffer > 0) {
                TextureUtil.deleteTexture(this.savedDepthBuffer);
                this.savedDepthBuffer = 0;
            }

            if (this.sceneDepthObject > 0) {
                GL30.glDeleteFramebuffers(this.sceneDepthObject);
                this.sceneDepthObject = 0;
            }

            if (this.sceneDepthBuffer > 0) {
                TextureUtil.deleteTexture(this.sceneDepthBuffer);
                this.sceneDepthBuffer = 0;
            }

            if (this.depthBuffer > -1) {
                TextureUtil.deleteTexture(this.depthBuffer);
                this.depthBuffer = -1;
            }

            if (this.framebufferTexture > -1) {
                TextureUtil.deleteTexture(this.framebufferTexture);
                this.framebufferTexture = -1;
            }

            if (this.framebufferObject > -1) {
                OpenGlHelper.func_153171_g(OpenGlHelper.field_153198_e, 0);
                OpenGlHelper.func_153174_h(this.framebufferObject);
                this.framebufferObject = -1;
            }
        }
    }
}