package com.gtnewhorizons.voxyangelica.client.core;

import com.gtnewhorizons.voxyangelica.client.core.rendering.hierachical.AsyncNodeManager;
import com.gtnewhorizons.voxyangelica.client.core.rendering.hierachical.HierarchicalOcclusionTraverser;
import com.gtnewhorizons.voxyangelica.client.core.rendering.hierachical.NodeCleaner;

import java.util.function.BooleanSupplier;

public class RenderPipelineFactory {
    public static AbstractRenderPipeline createPipeline(RenderProperties properties, AsyncNodeManager nodeManager, NodeCleaner nodeCleaner, HierarchicalOcclusionTraverser traversal, BooleanSupplier frexSupplier) {
        return new NormalRenderPipeline(properties, nodeManager, nodeCleaner, traversal, frexSupplier);
    }
}