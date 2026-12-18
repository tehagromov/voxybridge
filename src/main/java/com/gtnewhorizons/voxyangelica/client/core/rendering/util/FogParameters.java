package com.gtnewhorizons.voxyangelica.client.core.rendering.util;

//MC-agnostic stand-in for the fog-parameter data holder consumed by the
//render pipeline (upstream: sodium's FogParameters).
public final class FogParameters {
    private final float start;
    private final float end;
    private final float red;
    private final float green;
    private final float blue;
    private final float alpha;

    public FogParameters(float start, float end, float red, float green, float blue, float alpha) {
        this.start = start;
        this.end = end;
        this.red = red;
        this.green = green;
        this.blue = blue;
        this.alpha = alpha;
    }

    public float environmentalStart() {
        return this.start;
    }

    public float environmentalEnd() {
        return this.end;
    }

    public float red() {
        return this.red;
    }

    public float green() {
        return this.green;
    }

    public float blue() {
        return this.blue;
    }

    public float alpha() {
        return this.alpha;
    }
}