package com.gtnewhorizons.voxyangelica.client.render;

import com.gtnewhorizons.voxyangelica.common.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL33;

//Saves the GL state vanilla/Angelica rely on across frames and restores it
//after the raw-GL LoD pass (which bypasses their trackers), then re-syncs the
//tracker beliefs. Without this the HUD/text/clouds break: our programs, VAOs,
//texture binds and blend state leak into vanilla draws, and Angelica skips the
//rebinds it thinks are redundant. LWJGL2 API (2.9.4 runtime).
public final class GlStateSaver {
    private static final int UNITS = 8;

    private final int activeTexture;
    private final int[] boundTextures = new int[UNITS];
    private final int[] boundSamplers = new int[UNITS];
    private final int program;
    private final int vao;
    private final int arrayBuffer;
    private final int elementBuffer;
    private final int readFb;
    private final int drawFb;
    private final int[] viewport = new int[4];
    private final boolean blend;
    private final boolean depthTest;
    private final boolean cullFace;
    private final boolean alphaTest;
    private final boolean fog;
    private final boolean stencilTest;
    private final boolean polygonOffsetFill;
    private final int unpackAlignment;
    private final int blendSrcRgb;
    private final int blendDstRgb;
    private final int blendSrcAlpha;
    private final int blendDstAlpha;
    private final int blendEqRgb;
    private final int blendEqAlpha;
    private final int depthFunc;
    private final boolean depthMask;
    private final int stencilFunc;
    private final int stencilRef;
    private final int stencilValueMask;
    private final int stencilFail;
    private final int stencilZfail;
    private final int stencilZpass;
    private final int stencilWriteMask;
    private final int cullFaceMode;
    private final int frontFace;
    private final boolean scissorTest;
    private final int[] scissorBox = new int[4];
    //GL Provoking-vertex convention: our MDIC draws set FIRST_VERTEX_CONVENTION
    //and never restore it. If vanilla/Angelica assumes the default LAST, flat
    //shaded geometry (hand!) gets wrong colours -> solid black hand. Guarded:
    //LWJGL2 exposes the query, but stay safe on odd drivers.
    private final int provokingVertex;
    private final boolean haveProvokingVertex;
    //Uniform/storage buffer bindings: our LoD shader binds its uniform block
    //at index 0, which is where Angelica/Iris keep theirs. Leaving it dirty
    //breaks later draws in the frame (black hand, broken terrain).
    private final int[] uboBindings = new int[4];
    private final int[] ssboBindings = new int[6];
    //NOTE: UBOs deliberately not saved/restored. Our pass binds uniform
    //buffers at indices 1+ only; vanilla 1.7.10 uses no UBOs and Angelica's
    //FFP UBO lives at index 0 (LWJGL2 exposes no indexed UBO query, and we
    //never touch it), so there is nothing to preserve.

    public GlStateSaver() {
        this.activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        for (int i = 0; i < UNITS; i++) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + i);
            this.boundTextures[i] = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            this.boundSamplers[i] = GL11.glGetInteger(GL33.GL_SAMPLER_BINDING);
        }
        GL13.glActiveTexture(this.activeTexture);
        this.program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        this.vao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        this.arrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        this.elementBuffer = GL11.glGetInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        this.readFb = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        this.drawFb = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        GL11.glGetInteger(GL11.GL_VIEWPORT, java.nio.IntBuffer.wrap(this.viewport));
        this.blend = GL11.glIsEnabled(GL11.GL_BLEND);
        this.depthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        this.cullFace = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        this.alphaTest = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
        this.fog = GL11.glIsEnabled(GL11.GL_FOG);
        this.stencilTest = GL11.glIsEnabled(GL11.GL_STENCIL_TEST);
        this.polygonOffsetFill = GL11.glIsEnabled(GL11.GL_POLYGON_OFFSET_FILL);
        this.unpackAlignment = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
        this.blendSrcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        this.blendDstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        this.blendSrcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        this.blendDstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        this.blendEqRgb = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_RGB);
        this.blendEqAlpha = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_ALPHA);
        this.depthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
        this.depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        this.stencilFunc = GL11.glGetInteger(GL11.GL_STENCIL_FUNC);
        this.stencilRef = GL11.glGetInteger(GL11.GL_STENCIL_REF);
        this.stencilValueMask = GL11.glGetInteger(GL11.GL_STENCIL_VALUE_MASK);
        this.stencilFail = GL11.glGetInteger(GL11.GL_STENCIL_FAIL);
        this.stencilZfail = GL11.glGetInteger(GL11.GL_STENCIL_PASS_DEPTH_FAIL);
        this.stencilZpass = GL11.glGetInteger(GL11.GL_STENCIL_PASS_DEPTH_PASS);
        this.stencilWriteMask = GL11.glGetInteger(GL11.GL_STENCIL_WRITEMASK);
        this.cullFaceMode = GL11.glGetInteger(GL11.GL_CULL_FACE_MODE);
        this.frontFace = GL11.glGetInteger(GL11.GL_FRONT_FACE);
        this.scissorTest = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        //NB: Angelica's GLSM backend demands a 16-element buffer for any
        //glGetInteger, even for 4-element state like SCISSOR_BOX (direct 4
        //crashes with "must be at least 16"). Read into scratch, keep 4.
        java.nio.IntBuffer scissorScratch = java.nio.ByteBuffer.allocateDirect(16 * 4).order(java.nio.ByteOrder.nativeOrder()).asIntBuffer();
        GL11.glGetInteger(GL11.GL_SCISSOR_BOX, scissorScratch);
        scissorScratch.get(this.scissorBox);
        int provoking = 0;
        boolean haveProvoking = false;
        try {
            provoking = GL11.glGetInteger(org.lwjgl.opengl.GL32.GL_PROVOKING_VERTEX);
            haveProvoking = true;
        } catch (Throwable ignored) {
        }
        this.provokingVertex = provoking;
        this.haveProvokingVertex = haveProvoking;
        try {
            java.nio.IntBuffer one = java.nio.ByteBuffer.allocateDirect(64).order(java.nio.ByteOrder.nativeOrder()).asIntBuffer();
            java.lang.reflect.Method getIdx = Class.forName("org.lwjgl.opengl.GL30")
                    .getMethod("glGetIntegeri_v", int.class, int.class, java.nio.IntBuffer.class);
            for (int i = 0; i < this.uboBindings.length; i++) {
                one.clear();
                getIdx.invoke(null, org.lwjgl.opengl.GL31.GL_UNIFORM_BUFFER_BINDING, i, one);
                this.uboBindings[i] = one.get(0);
            }
            for (int i = 0; i < this.ssboBindings.length; i++) {
                one.clear();
                getIdx.invoke(null, org.lwjgl.opengl.GL43.GL_SHADER_STORAGE_BUFFER_BINDING, i, one);
                this.ssboBindings[i] = one.get(0);
            }
        } catch (Throwable ignored) {
        }
    }

    public void restore() {
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, this.readFb);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, this.drawFb);
        GL11.glViewport(this.viewport[0], this.viewport[1], this.viewport[2], this.viewport[3]);
        GL20.glUseProgram(this.program);
        GL30.glBindVertexArray(this.vao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, this.arrayBuffer);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, this.elementBuffer);
        for (int i = 0; i < UNITS; i++) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + i);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.boundTextures[i]);
            GL33.glBindSampler(i, this.boundSamplers[i]);
        }
        GL13.glActiveTexture(this.activeTexture);
        setEnabled(GL11.GL_BLEND, this.blend);
        setEnabled(GL11.GL_DEPTH_TEST, this.depthTest);
        setEnabled(GL11.GL_CULL_FACE, this.cullFace);
        setEnabled(GL11.GL_ALPHA_TEST, this.alphaTest);
        setEnabled(GL11.GL_FOG, this.fog);
        setEnabled(GL11.GL_STENCIL_TEST, this.stencilTest);
        setEnabled(GL11.GL_POLYGON_OFFSET_FILL, this.polygonOffsetFill);
        GL14.glBlendFuncSeparate(this.blendSrcRgb, this.blendDstRgb, this.blendSrcAlpha, this.blendDstAlpha);
        GL20.glBlendEquationSeparate(this.blendEqRgb, this.blendEqAlpha);
        GL11.glDepthFunc(this.depthFunc);
        GL11.glDepthMask(this.depthMask);
        GL11.glStencilFunc(this.stencilFunc, this.stencilRef, this.stencilValueMask);
        GL11.glStencilOp(this.stencilFail, this.stencilZfail, this.stencilZpass);
        GL11.glStencilMask(this.stencilWriteMask);
        GL11.glCullFace(this.cullFaceMode);
        GL11.glFrontFace(this.frontFace);
        setEnabled(GL11.GL_SCISSOR_TEST, this.scissorTest);
        GL11.glScissor(this.scissorBox[0], this.scissorBox[1], this.scissorBox[2], this.scissorBox[3]);
        if (this.haveProvokingVertex) {
            try {
                org.lwjgl.opengl.GL32.glProvokingVertex(this.provokingVertex);
            } catch (Throwable ignored) {
            }
        }
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, this.unpackAlignment);
        try {
            for (int i = 0; i < this.uboBindings.length; i++) {
                org.lwjgl.opengl.GL30.glBindBufferBase(org.lwjgl.opengl.GL31.GL_UNIFORM_BUFFER, i, this.uboBindings[i]);
            }
            for (int i = 0; i < this.ssboBindings.length; i++) {
                org.lwjgl.opengl.GL30.glBindBufferBase(org.lwjgl.opengl.GL43.GL_SHADER_STORAGE_BUFFER, i, this.ssboBindings[i]);
            }
        } catch (Throwable ignored) {
        }
        syncTrackerBeliefs();
    }

    private static boolean syncLogged;

    //Writes the restored program/VAO/active-unit/texture bindings back into
    //Angelica's tracker beliefs (reflection, runtime-only). Our raw binds are
    //invisible to the tracker; without this it keeps believing pre-pass values
    //and skips the rebinds vanilla needs (dead HUD/text/clouds).
    private void syncTrackerBeliefs() {
        try {
            Class<?> glsm = Class.forName("com.gtnewhorizons.angelica.glsm.GLStateManager");
            java.lang.reflect.Method ctxMethod = glsm.getDeclaredMethod("ctx");
            ctxMethod.setAccessible(true);
            Object ctx = ctxMethod.invoke(null);
            ctx.getClass().getField("activeProgram").setInt(ctx, this.program);
            ctx.getClass().getField("boundVAO").setInt(ctx, this.vao);
            Object activeStack = ctx.getClass().getField("activeTextureUnit").get(ctx);
            //Angelica stores the unit INDEX (raw - GL_TEXTURE0), but glGetInteger
            //(GL_ACTIVE_TEXTURE) returns the raw enum (0x84C0+). Writing the raw
            //value made every later tracker lookup index the unit array at 33984
            //-> AIOOBE in deferDeleteTexture/enableTexture on world unload.
            int activeUnit = this.activeTexture - GL13.GL_TEXTURE0;
            if (activeUnit < 0 || activeUnit > 31) {
                activeUnit = 0;
            }
            activeStack.getClass().getMethod("setValue", int.class).invoke(activeStack, activeUnit);
            Object unitArray = ctx.getClass().getField("textures").get(ctx);
            java.lang.reflect.Method getBindings = unitArray.getClass().getMethod("getTextureUnitBindings", int.class);
            for (int i = 0; i < UNITS; i++) {
                Object stack = getBindings.invoke(unitArray, i);
                stack.getClass().getMethod("setBinding", int.class).invoke(stack, this.boundTextures[i]);
            }
            try {
                ctx.getClass().getField("drawFramebuffer").setInt(ctx, this.drawFb);
                ctx.getClass().getField("readFramebuffer").setInt(ctx, this.readFb);
            } catch (NoSuchFieldException ignored) {
            }
            if (!syncLogged) {
                syncLogged = true;
                Logger.info("VoxyAngelica: synced Angelica tracker beliefs to restored GL state");
            }
        } catch (Throwable t) {
            //Angelica absent or internals renamed: raw restore still applies.
        }
    }

    private static void setEnabled(int cap, boolean enabled) {
        if (enabled) {
            GL11.glEnable(cap);
        } else {
            GL11.glDisable(cap);
        }
    }
}
