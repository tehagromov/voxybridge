package com.gtnewhorizons.voxyangelica.common.util;

public abstract class TrackedObject {
    private final boolean[] freedRef = new boolean[1];

    protected TrackedObject() {
        this(true);
    }

    protected TrackedObject(boolean shouldTrack) {
    }

    protected TrackedObject(Object forObj, boolean shouldTrack) {
    }

    protected void free0() {
        if (this.freedRef[0]) {
            throw new IllegalStateException("Object " + this + " was double freed.");
        }
        this.freedRef[0] = true;
    }

    public abstract void free();

    public void assertNotFreed() {
        if (isFreed()) {
            throw new IllegalStateException("Object " + this + " should not be free, but is");
        }
    }

    public boolean isFreed() {
        return this.freedRef[0];
    }

    public static final class TrackedObjectObject extends TrackedObject {
        private TrackedObjectObject(Object forObj) {
            super(forObj, true);
        }

        @Override
        public void free() {
            this.free0();
        }
    }

    public static TrackedObject createTrackedObject(Object forObj) {
        return new TrackedObjectObject(forObj);
    }
}