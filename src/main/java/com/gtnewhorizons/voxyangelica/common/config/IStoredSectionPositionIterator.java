package com.gtnewhorizons.voxyangelica.common.config;

import java.util.function.LongConsumer;

public interface IStoredSectionPositionIterator {
    void iteratePositions(int level, LongConsumer callback);
}