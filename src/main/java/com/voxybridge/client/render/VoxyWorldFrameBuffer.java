package com.voxybridge.client.render;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.shader.Framebuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;

import java.lang.reflect.Field;

@SideOnly(Side.CLIENT)
public class VoxyWorldFrameBuffer extends Framebuffer {
    //Vanilla attaches the depth as a renderbuffer, which cannot be sampled. Voxy
    //needs the vanilla scene depth as a texture, so this variant makes sure a
    //depth texture exists - but it must NOT override createFramebuffer():
    //Angelica's Iris mixin injects into that method to force a depth *texture*
    //and to record its id in `iris$depthTextureId`. An override skips the
    //injection, that field stays -1, and Iris throws NPE in
    //DeferredWorldRenderingPipeline.prepareRenderTargets (getInfo(-1) -> null).

    //Snapshot of the world depth taken *before* vanilla clears the depth buffer
    //for the hand pass (EntityRenderer.renderWorld does glClear(DEPTH) right
    //before renderHand). Without it the LoD mask classified every loaded chunk
    //as "no terrain" and the composite drew LoD over the chunks.
    //NB: no initializers on purpose: Framebuffer's constructor calls the
    //overridden createBindFramebuffer(), and Java runs subclass field
    //initializers only AFTER super() returns, so `= -1` here would wipe the GL
    //names created during construction. 0 means "not created yet".
    public int savedDepthBuffer;
    public int savedDepthObject;

    //Same scene depth, but with the vanilla cloud layer in it, captured right
    //after the cloud pass. The mask must stay terrain-only, so the composite
    //tests against this one per pixel instead.
    public int sceneDepthBuffer;
    public int sceneDepthObject;

    private static Field IRIS_DEPTH_TEXTURE_FIELD;
    private static boolean irisFieldResolved;

    public VoxyWorldFrameBuffer(int width, int height) {
        super(width, height, true);
    }

    /**
     * Depth attachment as a sampler-ready texture id, or 0 when none exists.
     *
     * <p>With a shader pack loaded the depth texture belongs to Iris; without
     * one this class replaces the vanilla depth renderbuffer with a texture of
     * its own and that id is kept in {@code depthBuffer}.
     */
    public int getDepthTextureId() {
        final int irisId = irisDepthTextureId();
        if (irisId > 0) {
            return irisId;
        }
        return this.depthBuffer > 0 ? this.depthBuffer : 0;
    }

    private int irisDepthTextureId() {
        if (!irisFieldResolved) {
            irisFieldResolved = true;
            try {
                IRIS_DEPTH_TEXTURE_FIELD = Framebuffer.class.getDeclaredField("iris$depthTextureId");
            } catch (Throwable t) {
                IRIS_DEPTH_TEXTURE_FIELD = null;
            }
        }
        if (IRIS_DEPTH_TEXTURE_FIELD == null) {
            return 0;
        }
        try {
            return IRIS_DEPTH_TEXTURE_FIELD.getInt(this);
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * Vanilla (plus the Iris mixins) have already created the framebuffer and
     * bound it. Add what this mod needs: a sampled depth attachment when Iris is
     * absent, and the two depth snapshots.
     */
    @Override
    public void createBindFramebuffer(int width, int height) {
        super.createBindFramebuffer(width, height);
        installExtraTargets(Math.max(width, 1), Math.max(height, 1));
    }

    private void installExtraTargets(int width, int height) {
        if (!OpenGlHelper.isFramebufferEnabled() || this.framebufferObject <= 0) {
            return;
        }
        this.framebufferWidth = width;
        this.framebufferHeight = height;
        this.framebufferTextureWidth = width;
        this.framebufferTextureHeight = height;

        //-- depth source ---------------------------------------------------
        //Iris makes the depth texture inside createFramebuffer; when it is
        //present nothing to do. Otherwise swap vanilla's renderbuffer for a
        //texture so the LoD can sample it.
        if (irisDepthTextureId() <= 0 && this.depthBuffer > 0 && this.useDepth) {
            this.replaceDepthRenderbufferWithTexture(width, height);
        }

        //-- snapshots ------------------------------------------------------
        if (this.savedDepthObject > 0) {
            GL30.glDeleteFramebuffers(this.savedDepthObject);
            this.savedDepthObject = 0;
        }
        if (this.savedDepthBuffer > 0) {
            TextureUtil.deleteTexture(this.savedDepthBuffer);
            this.savedDepthBuffer = 0;
        }
        this.savedDepthBuffer = createDepthTexture(width, height);
        this.savedDepthObject = createDepthOnlyFramebuffer(this.savedDepthBuffer);

        if (this.sceneDepthObject > 0) {
            GL30.glDeleteFramebuffers(this.sceneDepthObject);
            this.sceneDepthObject = 0;
        }
        if (this.sceneDepthBuffer > 0) {
            TextureUtil.deleteTexture(this.sceneDepthBuffer);
            this.sceneDepthBuffer = 0;
        }
        this.sceneDepthBuffer = createDepthTexture(width, height);
        this.sceneDepthObject = createDepthOnlyFramebuffer(this.sceneDepthBuffer);

        com.voxybridge.common.Logger.info("VOXYDEPTHCAP snapshots"
                + " size=" + width + "x" + height
                + " saved tex=" + this.savedDepthBuffer + " fbo=" + this.savedDepthObject
                + " scene tex=" + this.sceneDepthBuffer + " fbo=" + this.sceneDepthObject
                + " depthTex=" + getDepthTextureId() + " iris=" + (irisDepthTextureId() > 0));

        //Leave the world target bound, as vanilla's createFramebuffer does.
        OpenGlHelper.func_153171_g(OpenGlHelper.field_153198_e, this.framebufferObject);
        this.checkFramebufferComplete();
        this.unbindFramebufferTexture();
    }

    private void replaceDepthRenderbufferWithTexture(int width, int height) {
        final int renderbuffer = this.depthBuffer;
        this.depthBuffer = createDepthTexture(width, height);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, this.framebufferObject);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
                GL11.GL_TEXTURE_2D, this.depthBuffer, 0);
        //The old renderbuffer is no longer attached; free it.
        OpenGlHelper.func_153184_g(renderbuffer);
    }

    private static int createDepthTexture(int width, int height) {
        final int texture = TextureUtil.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL14.GL_DEPTH_COMPONENT24, width, height, 0,
                GL11.GL_DEPTH_COMPONENT, GL11.GL_UNSIGNED_INT, (java.nio.ByteBuffer) null);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        return texture;
    }

    private static int createDepthOnlyFramebuffer(int depthTexture) {
        final int framebuffer = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
                GL11.GL_TEXTURE_2D, depthTexture, 0);
        final int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            com.voxybridge.common.Logger.warn("VOXYDEPTHCAP incomplete snapshot FBO 0x"
                    + Integer.toHexString(status));
        }
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        return framebuffer;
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
            com.voxybridge.common.Logger.info("VOXYDEPTHCAP world depth snapshot "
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
        //Without Iris the depth attachment is our own texture: free it here and
        //let vanilla skip it (it would try to delete it as a renderbuffer).
        if (irisDepthTextureId() <= 0 && this.depthBuffer > 0) {
            TextureUtil.deleteTexture(this.depthBuffer);
            this.depthBuffer = -1;
        }
        //Vanilla removes the framebuffer object, the colour texture and (with
        //Iris) the depth texture; the Iris mixins hook this call.
        super.deleteFramebuffer();
    }
}
