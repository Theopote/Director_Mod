package com.director.client.renderer;

import com.director.core.animation.BlockAnimationRenderer;
import com.director.core.animation.BlockAnimationSnapshot;
import com.director.core.container.visibility.BlockVisualStateManager;
import com.director.export.video.VideoExportManager;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.PriorityQueue;

/** Non-timeline ghost states share the textured renderer; timeline entries render exactly once. */
public class BlockVisualOverlayRenderer {
    private static final int PREVIEW_OVERLAY_LIMIT = 5000;
    private static final BlockVisualOverlayRenderer INSTANCE = new BlockVisualOverlayRenderer();
    private BlockVisualOverlayRenderer() {}
    public static BlockVisualOverlayRenderer getInstance() { return INSTANCE; }

    public void renderOverlays(MatrixStack matrices, VertexConsumerProvider consumers, Vec3d camera) {
        var manager = BlockVisualStateManager.getInstance();
        var client = MinecraftClient.getInstance();
        if (client.world == null || !manager.hasActiveOverrides(client.world.getRegistryKey())) return;
        var level = client.world.getRegistryKey();
        var overlays = manager.getOverlayBlocks(level);
        if (overlays.isEmpty()) return;
        Collection<BlockPos> candidates = overlays;
        if (overlays.size() > PREVIEW_OVERLAY_LIMIT && !VideoExportManager.getInstance().isExporting()) {
            var nearestFirst = Comparator.<BlockPos>comparingDouble(pos -> pos.getSquaredDistance(camera))
                    .thenComparingLong(BlockPos::asLong);
            var nearest = new PriorityQueue<>(PREVIEW_OVERLAY_LIMIT, nearestFirst.reversed());
            for (BlockPos pos : overlays) {
                if (manager.hasRenderEntry(level, pos)) continue;
                if (nearest.size() < PREVIEW_OVERLAY_LIMIT) {
                    nearest.add(pos);
                } else if (nearestFirst.compare(pos, nearest.element()) < 0) {
                    nearest.remove();
                    nearest.add(pos);
                }
            }
            candidates = nearest;
        }

        var fallback = new ArrayList<BlockVisualStateManager.RenderEntry>();
        for (BlockPos pos : candidates) {
            if (manager.hasRenderEntry(level, pos)) continue;
            var visual = manager.getBlockState(level, pos);
            if (visual.isHidden() || visual.getAlphaMultiplier() <= 0 || visual.getAlphaMultiplier() >= 1) continue;
            var state = client.world.getBlockState(pos);
            if (state.isAir()) continue;
            var snapshot = new BlockAnimationSnapshot(pos, state);
            snapshot.markFullyVisible(); snapshot.setTransform(null);
            fallback.add(new BlockVisualStateManager.RenderEntry(pos, state, visual, null, null, snapshot));
        }
        BlockAnimationRenderer.renderEntries(client.world, matrices, consumers, fallback);
    }
}
