package com.gtnewhorizons.voxyangelica.common.config.section;

import com.gtnewhorizons.voxyangelica.common.config.IMappingStorage;
import com.gtnewhorizons.voxyangelica.common.config.IStoredSectionPositionIterator;
import com.gtnewhorizons.voxyangelica.common.world.WorldSection;

public abstract class SectionStorage implements IMappingStorage, IStoredSectionPositionIterator {
    public abstract int loadSection(WorldSection into);

    public abstract void saveSection(WorldSection section);
}