package com.voxybridge.common.config.section;

import com.voxybridge.common.config.IMappingStorage;
import com.voxybridge.common.config.IStoredSectionPositionIterator;
import com.voxybridge.common.world.WorldSection;

public abstract class SectionStorage implements IMappingStorage, IStoredSectionPositionIterator {
    public abstract int loadSection(WorldSection into);

    public abstract void saveSection(WorldSection section);
}