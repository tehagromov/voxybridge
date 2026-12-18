package com.gtnewhorizons.voxyangelica.client.core.rendering;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

//MC-agnostic port of the upstream viewport selector. The upstream logic also
//selected per-pass viewports for iris shadow passes and vivecraft eyes; on
//1.7.10 the shader-mod shadow pass is detected through the injected
//shadowPassActive supplier and vivecraft support is not applicable.
public class ViewportSelector <T extends Viewport<?>> {
    private final Supplier<T> creator;
    private final T defaultViewport;
    private final Map<Object, T> extraViewports = new HashMap<>();//TODO should maybe be a weak hashmap with value cleanup queue thing?

    private final BooleanSupplier shadowPassActive;

    public ViewportSelector(Supplier<T> viewportCreator) {
        this(viewportCreator, () -> false);
    }

    public ViewportSelector(Supplier<T> viewportCreator, BooleanSupplier shadowPassActive) {
        this.shadowPassActive = shadowPassActive;
        this.creator = viewportCreator;
        this.defaultViewport = viewportCreator.get();
    }

    private T getOrCreate(Object holder) {
        return this.extraViewports.computeIfAbsent(holder, a->this.creator.get());
    }

    private static final Object SHADOW_PASS_OBJECT = new Object();
    public T getViewport() {
        T viewport = null;
        if (this.shadowPassActive.getAsBoolean()) {
            viewport = this.getOrCreate(SHADOW_PASS_OBJECT);
        }

        if (viewport == null) {
            viewport = this.defaultViewport;
        }
        return viewport;
    }

    public void free() {
        this.defaultViewport.delete();
        this.extraViewports.values().forEach(Viewport::delete);
        this.extraViewports.clear();
    }
}