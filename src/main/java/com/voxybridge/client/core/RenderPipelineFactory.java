package com.voxybridge.client.core;

import com.voxybridge.client.core.rendering.hierachical.AsyncNodeManager;
import com.voxybridge.client.core.rendering.hierachical.HierarchicalOcclusionTraverser;
import com.voxybridge.client.core.rendering.hierachical.NodeCleaner;

import java.util.function.BooleanSupplier;

public class RenderPipelineFactory {
    public static AbstractRenderPipeline createPipeline(RenderProperties properties, AsyncNodeManager nodeManager, NodeCleaner nodeCleaner, HierarchicalOcclusionTraverser traversal, BooleanSupplier frexSupplier) {
        return new NormalRenderPipeline(properties, nodeManager, nodeCleaner, traversal, frexSupplier);
    }
}