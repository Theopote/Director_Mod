package com.director.season;

import com.director.core.animation.BlockAnimationRenderer;
import com.director.core.animation.BlockAnimationSnapshot;
import com.director.core.container.visibility.BlockVisualStateManager;
import com.director.export.video.VideoExportManager;
import net.minecraft.block.Blocks;
import net.minecraft.block.SnowBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * DIR-038 / R4.1: batch-render virtual snow from SeasonSnowManager without world BlockState writes.
 * Uses the same textured block path as timeline overlays (not per-snow entities).
 */
public final class SeasonOverlayRenderer {
    private static final SeasonOverlayRenderer INSTANCE = new SeasonOverlayRenderer();
    private static final int PREVIEW_LIMIT = 8000;

    private SeasonOverlayRenderer() {}

    public static SeasonOverlayRenderer get() {
        return INSTANCE;
    }

    public void render(MatrixStack matrices, VertexConsumerProvider consumers, Vec3d camera) {
        if (!SeasonBackend.isVirtual()) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null) {
            return;
        }
        List<SeasonSnowManager.VirtualSnowCell> cells = SeasonSnowManager.get().virtualSnowCells();
        if (cells.isEmpty()) {
            return;
        }
        boolean exporting = VideoExportManager.getInstance().isExporting();
        Iterable<SeasonSnowManager.VirtualSnowCell> candidates = cells;
        if (!exporting && cells.size() > PREVIEW_LIMIT) {
            var nearest = new PriorityQueue<SeasonSnowManager.VirtualSnowCell>(
                    PREVIEW_LIMIT,
                    Comparator.comparingDouble((SeasonSnowManager.VirtualSnowCell c) ->
                            c.pos().getSquaredDistance(camera)).reversed());
            for (SeasonSnowManager.VirtualSnowCell cell : cells) {
                if (nearest.size() < PREVIEW_LIMIT) {
                    nearest.add(cell);
                } else if (cell.pos().getSquaredDistance(camera) < nearest.peek().pos().getSquaredDistance(camera)) {
                    nearest.poll();
                    nearest.add(cell);
                }
            }
            candidates = nearest;
        }
        var entries = new ArrayList<BlockVisualStateManager.RenderEntry>();
        for (SeasonSnowManager.VirtualSnowCell cell : candidates) {
            int layers = Math.max(1, Math.min(8, cell.layers()));
            var state = Blocks.SNOW.getDefaultState().with(SnowBlock.LAYERS, layers);
            var snapshot = new BlockAnimationSnapshot(cell.pos(), state);
            snapshot.markFullyVisible();
            snapshot.setTransform(null);
            entries.add(new BlockVisualStateManager.RenderEntry(
                    cell.pos(), state, BlockVisualStateManager.BlockVisualState.normal(), null, null, snapshot));
        }
        BlockAnimationRenderer.renderEntries(client.world, matrices, consumers, entries);
    }
}
