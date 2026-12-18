package com.gtnewhorizons.voxyangelica.client.core.rendering.section.backend;

import com.gtnewhorizons.voxyangelica.client.core.AbstractRenderPipeline;
import com.gtnewhorizons.voxyangelica.client.core.RenderProperties;
import com.gtnewhorizons.voxyangelica.client.core.gl.shader.Shader;
import com.gtnewhorizons.voxyangelica.client.core.gl.shader.ShaderType;
import com.gtnewhorizons.voxyangelica.client.core.model.ModelStore;
import com.gtnewhorizons.voxyangelica.client.core.rendering.Viewport;
import com.gtnewhorizons.voxyangelica.client.core.rendering.section.geometry.IGeometryData;
import com.gtnewhorizons.voxyangelica.common.Logger;

import java.lang.reflect.InvocationTargetException;
import java.util.List;

//Takes in mesh ids from the hierachical traversal and may perform more culling then renders it
public abstract class AbstractSectionRenderer <T extends Viewport<T>, J extends IGeometryData> {
    public interface FactoryConstructor<VIEWPORT extends Viewport<VIEWPORT>, GEODATA extends IGeometryData> {
        AbstractSectionRenderer<VIEWPORT, GEODATA> create(AbstractRenderPipeline pipeline, ModelStore modelStore, GEODATA geometryData);
    }

    public record Factory<VIEWPORT extends Viewport<VIEWPORT>, GEODATA extends IGeometryData>(Class<? extends AbstractSectionRenderer<VIEWPORT, GEODATA>> clz, FactoryConstructor<VIEWPORT, GEODATA> constructor) {
        public AbstractSectionRenderer<VIEWPORT, GEODATA> create(AbstractRenderPipeline pipeline, ModelStore store, IGeometryData geometryData) {
            return this.constructor.create(pipeline, store, (GEODATA) geometryData);
        }

        public static <VIEWPORT2 extends Viewport<VIEWPORT2>, GEODATA2 extends IGeometryData> Factory<VIEWPORT2, GEODATA2> create(Class<? extends AbstractSectionRenderer<VIEWPORT2, GEODATA2>> clz) {
            var constructors = clz.getConstructors();
            if (constructors.length != 1) {
                Logger.error("Render backend " + clz.getCanonicalName() + " had more then 1 constructor");
                return null;
            }
            var constructor = constructors[0];
            var params = constructor.getParameterTypes();
            if (params.length != 3 || params[0] != AbstractRenderPipeline.class || params[1] != ModelStore.class || !IGeometryData.class.isAssignableFrom(params[2])) {
                Logger.error("Render backend " + clz.getCanonicalName() + " had invalid constructor");
                return null;
            }
            return new Factory<>(clz, (a,b,c)-> {
                try {
                    return (AbstractSectionRenderer<VIEWPORT2, GEODATA2>) constructor.newInstance(a,b,c);
                } catch (InstantiationException | IllegalAccessException | InvocationTargetException e) {
                    throw new RuntimeException(e);
                }
            });
        }
    }


    protected final J geometryManager;
    protected final ModelStore modelStore;
    protected final RenderProperties properties;
    protected AbstractSectionRenderer(RenderProperties properties, ModelStore modelStore, J geometryManager) {
        this.properties = properties;
        this.geometryManager = geometryManager;
        this.modelStore = modelStore;
    }

    public abstract void renderOpaque(T viewport);
    public abstract void buildDrawCalls(T viewport);
    public abstract void renderTemporal(T viewport);
    public void postOpaquePreperation(T viewport){}
    public abstract void renderTranslucent(T viewport);
    public abstract T createViewport();
    public abstract void free();

    public J getGeometryManager() {
        return this.geometryManager;
    }

    public void addDebug(List<String> lines) {}

    //Vanilla 1.7.10 directional face shading (no AO): the same constants
    //RenderBlocks uses. Upstream reads them from ClientLevel.cardinalLighting;
    //here they are fixed (DH-port left this empty, breaking quads3.vert).
    protected static void addDirectionalFaceTint(Shader.Builder<?> builder, Object cl) {
        builder.define("NO_SHADE_FACE_TINT", 1.0f);
        builder.define("UP_FACE_TINT", 1.0f);
        builder.define("DOWN_FACE_TINT", 0.5f);
        builder.define("Z_AXIS_FACE_TINT", 0.8f);
        builder.define("X_AXIS_FACE_TINT", 0.6f);
    }

    protected static Shader tryCompilePatchedOrNormal(Shader.Builder<?> builder, String shader, String original) {
        boolean patched = shader != original;
        try {
            return builder.clone()
                    .defineIf("PATCHED_SHADER", patched)
                    .addSource(ShaderType.FRAGMENT, shader)
                    .compile();
        } catch (RuntimeException e) {
            if (patched) {
                Logger.error("Failed to compile shader patch, using normal pipeline to prevent errors", e);
                return tryCompilePatchedOrNormal(builder, original, original);
            } else {
                throw e;
            }
        }
    }
}