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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * DIR-038 / R4.2: batch-render virtual snow without world BlockState writes.
 * Caches RenderEntry objects by {@link SeasonSnowManager#snowDataVersion()}; camera motion only
 * changes which chunks are drawn (frustum / view-distance), not the entry cache itself.
 */
public final class SeasonOverlayRenderer {
    private static final SeasonOverlayRenderer INSTANCE = new SeasonOverlayRenderer();

    /**
     * Soft safety cap when view-distance still yields an extreme entry count (degraded mode).
     * Preview and export share the same frustum selection — this cap is only a last-resort brake.
     */
    private static final int SAFETY_ENTRY_CAP = 65536;

    private long cachedVersion = -1L;
    private Map<Long, List<BlockVisualStateManager.RenderEntry>> entriesByChunk = Map.of();
    private int cachedEntryCount;

    // DIR-041-04: independent chunk-partitioned render cache for virtual ice
    private long cachedIceVersion = -1L;
    private Map<Long, List<BlockVisualStateManager.RenderEntry>> iceEntriesByChunk = Map.of();
    private int cachedIceEntryCount;

    private SeasonOverlayRenderer() {}

    public static SeasonOverlayRenderer get() {
        return INSTANCE;
    }

    public void invalidateCache() {
        cachedVersion = -1L;
        entriesByChunk = Map.of();
        cachedEntryCount = 0;
        invalidateIceCache();
    }

    public void invalidateIceCache() {
        cachedIceVersion = -1L;
        iceEntriesByChunk = Map.of();
        cachedIceEntryCount = 0;
    }

    public void render(MatrixStack matrices, VertexConsumerProvider consumers, Vec3d camera) {
        renderFiltered(matrices, consumers, camera, true, true);
    }

    /** Renders opaque virtual snow in AFTER_ENTITIES (G-Buffer, before Iris deferred/weather/fog). */
    public void renderOpaque(MatrixStack matrices, VertexConsumerProvider consumers, Vec3d camera) {
        renderFiltered(matrices, consumers, camera, true, false);
    }

    /** Renders translucent virtual ice in END_MAIN (translucent pass). */
    public void renderTranslucent(MatrixStack matrices, VertexConsumerProvider consumers, Vec3d camera) {
        renderFiltered(matrices, consumers, camera, false, true);
    }

    private void renderFiltered(MatrixStack matrices, VertexConsumerProvider consumers, Vec3d camera,
                                boolean drawOpaqueSnow, boolean drawTranslucentIce) {
        if (!SeasonBackend.isVirtual()) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || camera == null) {
            return;
        }
        long t0 = System.nanoTime();
        int viewChunks = resolveViewDistanceChunks(client);
        int camCx = net.minecraft.util.math.MathHelper.floor(camera.x) >> 4;
        int camCz = net.minecraft.util.math.MathHelper.floor(camera.z) >> 4;
        boolean exporting = VideoExportManager.getInstance().isExporting();

        // DIR-072-05: Only prepare & collect snow during the opaque pass and ice during the
        // translucent pass — eliminates duplicate visibility scans & nearestCap sorts per frame.
        if (drawOpaqueSnow) {
            SeasonSnowManager snow = SeasonSnowManager.get();
            ensureEntryCache(snow);
            List<BlockVisualStateManager.RenderEntry> visible = entriesByChunk.isEmpty()
                    ? List.of()
                    : new ArrayList<>(Math.min(cachedEntryCount, SAFETY_ENTRY_CAP));
            int dirtyChunksVisited = 0;
            for (Map.Entry<Long, List<BlockVisualStateManager.RenderEntry>> e : entriesByChunk.entrySet()) {
                long key = e.getKey();
                int cx = (int) (key >> 32);
                int cz = (int) key;
                if (Math.abs(cx - camCx) > viewChunks || Math.abs(cz - camCz) > viewChunks) {
                    continue;
                }
                dirtyChunksVisited++;
                visible.addAll(e.getValue());
            }
            if (visible.size() > SAFETY_ENTRY_CAP) {
                visible = nearestCap(visible, camera, SAFETY_ENTRY_CAP);
                SeasonPerfStats.get().renderSafetyCaps.incrementAndGet();
            }
            SeasonPerfStats.get().visibleSnowCells.set(visible.size());
            SeasonPerfStats.get().totalSnowCells.set(cachedEntryCount);
            SeasonPerfStats.get().dirtyPartitions.set(dirtyChunksVisited);
            if (cachedVersion == snow.snowDataVersion()) {
                SeasonPerfStats.get().renderCacheHits.incrementAndGet();
            }
            if (!visible.isEmpty()) {
                BlockAnimationRenderer.renderEntries(client.world, matrices, consumers, visible);
            }
        }

        if (drawTranslucentIce) {
            WaterFreezeManager ice = WaterFreezeManager.get();
            ensureIceEntryCache(ice);
            List<BlockVisualStateManager.RenderEntry> visibleIce = iceEntriesByChunk.isEmpty()
                    ? List.of()
                    : new ArrayList<>(Math.min(cachedIceEntryCount, SAFETY_ENTRY_CAP));
            for (Map.Entry<Long, List<BlockVisualStateManager.RenderEntry>> e : iceEntriesByChunk.entrySet()) {
                long key = e.getKey();
                int cx = (int) (key >> 32);
                int cz = (int) key;
                if (Math.abs(cx - camCx) > viewChunks || Math.abs(cz - camCz) > viewChunks) {
                    continue;
                }
                visibleIce.addAll(e.getValue());
            }
            if (visibleIce.size() > SAFETY_ENTRY_CAP) {
                visibleIce = nearestCap(visibleIce, camera, SAFETY_ENTRY_CAP);
                SeasonPerfStats.get().renderSafetyCaps.incrementAndGet();
            }
            SeasonPerfStats.get().visibleIceCells.set(visibleIce.size());
            SeasonPerfStats.get().totalIceCells.set(cachedIceEntryCount);
            if (!visibleIce.isEmpty()) {
                BlockAnimationRenderer.renderEntries(client.world, matrices, consumers, visibleIce);
            }
        }

        SeasonPerfStats.get().renderPrepareNanos.addAndGet(System.nanoTime() - t0);
        SeasonPerfStats.get().noteExporting(exporting);
    }

    private void ensureEntryCache(SeasonSnowManager snow) {
        long version = snow.snowDataVersion();
        if (version == cachedVersion && !entriesByChunk.isEmpty()) {
            return;
        }
        Map<Long, Map<BlockPos, Integer>> byChunk = snow.virtualSnowByChunk();
        Set<Long> dirtyChunks = snow.drainDirtyVirtualChunks();

        // DIR-040-05: Incremental partition rebuild when cache is already warm and only a subset
        // of chunk partitions changed (e.g. container building appearing/disappearing).
        if (cachedVersion >= 0 && !entriesByChunk.isEmpty() && !dirtyChunks.isEmpty() && !byChunk.isEmpty()) {
            Map<Long, List<BlockVisualStateManager.RenderEntry>> updated = new HashMap<>(entriesByChunk);
            int count = cachedEntryCount;
            for (Long ck : dirtyChunks) {
                List<BlockVisualStateManager.RenderEntry> oldList = updated.remove(ck);
                if (oldList != null) {
                    count -= oldList.size();
                }
                Map<BlockPos, Integer> cells = byChunk.get(ck);
                if (cells != null && !cells.isEmpty()) {
                    List<BlockVisualStateManager.RenderEntry> list = new ArrayList<>(cells.size());
                    for (Map.Entry<BlockPos, Integer> cell : cells.entrySet()) {
                        list.add(toEntry(cell.getKey(), cell.getValue()));
                        count++;
                        SeasonPerfStats.get().renderEntriesCreated.incrementAndGet();
                    }
                    updated.put(ck, list);
                }
            }
            entriesByChunk = updated;
            cachedEntryCount = Math.max(0, count);
            cachedVersion = version;
            SeasonPerfStats.get().meshRebuilds.incrementAndGet();
            return;
        }

        if (byChunk.isEmpty()) {
            // Fallback: rebuild from flat list when index empty but cells exist.
            List<SeasonSnowManager.VirtualSnowCell> cells = snow.virtualSnowCells();
            Map<Long, List<BlockVisualStateManager.RenderEntry>> rebuilt = new HashMap<>();
            int count = 0;
            for (SeasonSnowManager.VirtualSnowCell cell : cells) {
                long key = chunkKey(cell.pos());
                rebuilt.computeIfAbsent(key, k -> new ArrayList<>()).add(toEntry(cell.pos(), cell.layers()));
                count++;
                SeasonPerfStats.get().renderEntriesCreated.incrementAndGet();
            }
            entriesByChunk = rebuilt;
            cachedEntryCount = count;
            cachedVersion = version;
            SeasonPerfStats.get().meshRebuilds.incrementAndGet();
            return;
        }

        Map<Long, List<BlockVisualStateManager.RenderEntry>> rebuilt = new HashMap<>();
        int count = 0;
        for (Map.Entry<Long, Map<BlockPos, Integer>> chunk : byChunk.entrySet()) {
            List<BlockVisualStateManager.RenderEntry> list = new ArrayList<>(chunk.getValue().size());
            for (Map.Entry<BlockPos, Integer> cell : chunk.getValue().entrySet()) {
                list.add(toEntry(cell.getKey(), cell.getValue()));
                count++;
                SeasonPerfStats.get().renderEntriesCreated.incrementAndGet();
            }
            rebuilt.put(chunk.getKey(), list);
        }
        entriesByChunk = rebuilt;
        cachedEntryCount = count;
        cachedVersion = version;
        SeasonPerfStats.get().meshRebuilds.incrementAndGet();
    }

    private void ensureIceEntryCache(WaterFreezeManager ice) {
        long version = ice.iceDataVersion();
        if (version == cachedIceVersion && (!iceEntriesByChunk.isEmpty() || !ice.hasVirtualIce())) {
            return;
        }
        Map<Long, Set<BlockPos>> byChunk = ice.virtualIceByChunk();
        Set<Long> dirtyChunks = ice.drainDirtyVirtualIceChunks();

        // Incremental dirty-chunk rebuild when warm
        if (cachedIceVersion >= 0 && !iceEntriesByChunk.isEmpty() && !dirtyChunks.isEmpty() && !byChunk.isEmpty()) {
            Map<Long, List<BlockVisualStateManager.RenderEntry>> updated = new HashMap<>(iceEntriesByChunk);
            int count = cachedIceEntryCount;
            for (Long ck : dirtyChunks) {
                List<BlockVisualStateManager.RenderEntry> oldList = updated.remove(ck);
                if (oldList != null) {
                    count -= oldList.size();
                }
                Set<BlockPos> cells = byChunk.get(ck);
                if (cells != null && !cells.isEmpty()) {
                    List<BlockVisualStateManager.RenderEntry> list = new ArrayList<>(cells.size());
                    for (BlockPos pos : cells) {
                        list.add(toIceEntry(pos));
                        count++;
                        SeasonPerfStats.get().renderEntriesCreated.incrementAndGet();
                    }
                    updated.put(ck, list);
                }
            }
            iceEntriesByChunk = updated;
            cachedIceEntryCount = Math.max(0, count);
            cachedIceVersion = version;
            SeasonPerfStats.get().iceMeshRebuilds.incrementAndGet();
            return;
        }

        if (byChunk.isEmpty()) {
            iceEntriesByChunk = Map.of();
            cachedIceEntryCount = 0;
            cachedIceVersion = version;
            return;
        }

        Map<Long, List<BlockVisualStateManager.RenderEntry>> rebuilt = new HashMap<>(byChunk.size());
        int count = 0;
        for (Map.Entry<Long, Set<BlockPos>> chunk : byChunk.entrySet()) {
            Set<BlockPos> cells = chunk.getValue();
            if (cells == null || cells.isEmpty()) {
                continue;
            }
            List<BlockVisualStateManager.RenderEntry> list = new ArrayList<>(cells.size());
            for (BlockPos pos : cells) {
                list.add(toIceEntry(pos));
                count++;
                SeasonPerfStats.get().renderEntriesCreated.incrementAndGet();
            }
            rebuilt.put(chunk.getKey(), list);
        }
        iceEntriesByChunk = rebuilt;
        cachedIceEntryCount = count;
        cachedIceVersion = version;
        SeasonPerfStats.get().iceMeshRebuilds.incrementAndGet();
    }

    /**
     * DIR-041-04: Visual state for virtual ice overlays.
     * Uses {@code suppressWorldRendering=true} and {@code depthWrite=true}; BlockAnimationRenderer
     * detects {@code Blocks.ICE}'s {@code BlockRenderLayer.TRANSLUCENT} and routes it to
     * {@code WholeContainerRenderLayers.FADED} (translucent blending + depth write + AO + neighbor culling).
     */
    static BlockVisualStateManager.BlockVisualState virtualIceVisualState() {
        return BlockVisualStateManager.BlockVisualState.normal().withSuppressWorldRendering(true);
    }

    private static BlockVisualStateManager.RenderEntry toIceEntry(BlockPos pos) {
        var state = Blocks.ICE.getDefaultState();
        var snapshot = new BlockAnimationSnapshot(pos, state);
        snapshot.markFullyVisible();
        snapshot.setTransform(null);
        return new BlockVisualStateManager.RenderEntry(
                pos, state, virtualIceVisualState(), null, null, snapshot);
    }

    /**
     * Visual state for virtual snow overlays: opaque solid terrain pass with depth write AND
     * {@code suppressWorldRendering=true} so {@link BlockAnimationRenderer} renders the native
     * {@code Blocks.SNOW} model with full AO, smooth lighting, and neighbor face culling
     * (without {@code suppressWorldRendering=true}, BlockAnimationRenderer skips NORMAL entries).
     */
    static BlockVisualStateManager.BlockVisualState virtualSnowVisualState() {
        return BlockVisualStateManager.BlockVisualState.normal().withSuppressWorldRendering(true);
    }

    private static BlockVisualStateManager.RenderEntry toEntry(BlockPos pos, int layers) {
        int clamped = Math.max(1, Math.min(8, layers));
        var state = Blocks.SNOW.getDefaultState().with(SnowBlock.LAYERS, clamped);
        var snapshot = new BlockAnimationSnapshot(pos, state);
        snapshot.markFullyVisible();
        snapshot.setTransform(null);
        return new BlockVisualStateManager.RenderEntry(
                pos, state, virtualSnowVisualState(), null, null, snapshot);
    }

    private static int resolveViewDistanceChunks(MinecraftClient client) {
        try {
            int rd = client.options.getViewDistance().getValue();
            return Math.max(2, Math.min(32, rd + 1));
        } catch (Exception e) {
            return 8;
        }
    }

    private static long chunkKey(BlockPos pos) {
        return ((long) (pos.getX() >> 4) << 32) | ((pos.getZ() >> 4) & 0xffffffffL);
    }

    private static List<BlockVisualStateManager.RenderEntry> nearestCap(
            List<BlockVisualStateManager.RenderEntry> source, Vec3d camera, int cap) {
        if (source.size() <= cap) {
            return source;
        }
        source.sort(Comparator.comparingDouble(e -> e.pos().getSquaredDistance(camera)));
        return new ArrayList<>(source.subList(0, cap));
    }
}
