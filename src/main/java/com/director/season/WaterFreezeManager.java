package com.director.season;

import com.director.timeline.playback.season.SeasonSample;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkSectionPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.Heightmap;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * DIR-041 / R4.4: Unified client-thread water-freeze manager supporting both:
 * <ul>
 *   <li><b>VIRTUAL</b> (default): non-destructive overlay ice rendered via
 *       {@link SeasonOverlayRenderer} with local water-mesh suppression in
 *       {@link com.director.mixin.BlockRenderManagerMixin}. Performs ZERO world
 *       {@code setBlockState} calls and ZERO {@code FluidState} mutations.</li>
 *   <li><b>LEGACY</b>: client-side {@code Blocks.ICE} block replacement retained for
 *       explicit backward compatibility.</li>
 * </ul>
 */
public final class WaterFreezeManager {
    private static final WaterFreezeManager INSTANCE = new WaterFreezeManager();

    private static final int RADIUS = 128;
    private static final int LEGACY_BUDGET = 1024;
    private static final int VIRTUAL_SCAN_BUDGET = 1024;
    private static final int VIRTUAL_EVAL_BUDGET = 8192;

    /** Cached exposed water surface cell (independent of current freezeStrength). */
    public record WaterSurfaceCell(
            BlockPos pos,
            float iceNoise,
            int shoreDistance,
            float threshold,
            BlockState originalWaterState) {
        public WaterSurfaceCell {
            pos = pos.toImmutable();
        }
    }

    // ========= Shared / LEGACY state =========
    private final Map<BlockPos, BlockState> originalWaterStates = new LinkedHashMap<>();
    private final Map<BlockPos, BlockState> ownedIceStates = new HashMap<>();
    private final List<BlockPos> candidates = new ArrayList<>();
    private SeasonSample lastSample;
    private ClientWorld ownerWorld;
    private BlockPos center;
    private int evaluationCursor;
    private int remainingEvaluations;
    private int chunkStamp;
    private final SeasonScanWindow scanWindow = new SeasonScanWindow(RADIUS);
    private boolean applyingFreezeBlocks;

    // ========= DIR-041 VIRTUAL state =========
    /** Discovered exposed water surface cells in the rolling scan window. */
    private final Map<BlockPos, WaterSurfaceCell> waterSurfaceCache = new ConcurrentHashMap<>();
    /** XZ column -> water surface positions for O(1) local invalidation. */
    private final Map<Long, Set<BlockPos>> waterByColumn = new ConcurrentHashMap<>();
    /** Active virtual ice positions (thread-safe reads by FluidRenderer mixin, snow, and actors). */
    private final Set<BlockPos> virtualIcePositions = ConcurrentHashMap.newKeySet();
    /** ChunkKey (cx,cz) -> virtual ice positions for frustum-local render walks. */
    private final Map<Long, Set<BlockPos>> virtualIceByChunk = new ConcurrentHashMap<>();
    /** Dirty virtual ice chunk keys for incremental SeasonOverlayRenderer cache updates. */
    private final Set<Long> dirtyVirtualIceChunks = ConcurrentHashMap.newKeySet();
    /** Monotonic data version bumped only when virtual ice membership changes. */
    private final AtomicLong iceDataVersion = new AtomicLong(1L);
    /** Coalesced client chunk sections needing water-mesh rebuild this tick. */
    private final Set<Long> pendingSectionRebuilds = new HashSet<>();
    /** Ordered evaluation queue for deterministic organic freeze/thaw transitions. */
    private boolean virtualCoverageDirty = false;
    private final ArrayDeque<BlockPos> virtualEvalQueue = new ArrayDeque<>();

    private WaterFreezeManager() {}

    public static WaterFreezeManager get() {
        return INSTANCE;
    }

    public void onSeasonSampleUpdated(SeasonSample sample) {
        applySeasonSample(sample);
    }

    public void onSeasonSampleChanged(SeasonSample sample) {
        applySeasonSample(sample);
    }

    public void applySeasonSample(SeasonSample sample) {
        float before = coverage();
        SeasonSample next = sample == null ? null : sample.copy();
        // DIR-035-01 / DIR-041-06: identical freeze targets must not restart evaluation work.
        if (Objects.equals(lastSample, next)) {
            return;
        }
        lastSample = next;
        float after = coverage();
        if (SeasonBackend.isVirtual()) {
            if (after <= IceTargetSampler.MIN_ACTIVE_FREEZE) {
                clearVirtualIceOverlay(true);
                virtualCoverageDirty = false;
                virtualEvalQueue.clear();
            } else if (before != after) {
                virtualCoverageDirty = true;
            }
            return;
        }
        // LEGACY path
        if (after <= IceTargetSampler.MIN_ACTIVE_FREEZE) {
            restoreOwned();
            remainingEvaluations = 0;
        } else if (before != after) {
            remainingEvaluations = candidates.size();
        }
    }

    /**
     * DIR-035-02 / DIR-036 / DIR-041-03: mark a column dirty after external terrain/container edits.
     * Never writes world blocks here. In VIRTUAL mode, drops stale water/ice records in that column
     * immediately so disappearing water or newly placed solids never leave floating virtual ice.
     */
    public void invalidateColumn(BlockPos pos) {
        if (pos == null || applyingFreezeBlocks) {
            return;
        }
        scanWindow.invalidate(pos);
        long colKey = columnKey(pos.getX(), pos.getZ());
        if (SeasonBackend.isVirtual()) {
            // Drop cached geometry for this column and re-queue rescan without prematurely
            // flashing ice off if water is still present; next tick evicts if water vanished.
            Set<BlockPos> cachedCols = waterByColumn.remove(colKey);
            if (cachedCols != null) {
                for (BlockPos p : cachedCols) {
                    waterSurfaceCache.remove(p);
                }
            }
            virtualCoverageDirty = true;
            return;
        }
        // LEGACY: Keep ownedIceStates / originalWaterStates; clearAll/restoreOwned handles session exit.
        remainingEvaluations = candidates.size();
    }

    // ========= Public VIRTUAL queries =========

    /** True when VIRTUAL mode currently renders ice at {@code pos}. Thread-safe. */
    public boolean isVirtualIceAt(BlockPos pos) {
        return pos != null && SeasonBackend.isVirtual() && virtualIcePositions.contains(pos);
    }

    /** Fast check to skip collision/render hooks when no virtual ice exists. */
    public boolean hasVirtualIce() {
        return SeasonBackend.isVirtual() && !virtualIcePositions.isEmpty();
    }

    public int virtualIceCount() {
        return SeasonBackend.isVirtual() ? virtualIcePositions.size() : 0;
    }

    public Set<BlockPos> virtualIcePositionsView() {
        return SeasonBackend.isVirtual() ? Collections.unmodifiableSet(virtualIcePositions) : Set.of();
    }

    public Map<Long, Set<BlockPos>> virtualIceByChunk() {
        return virtualIceByChunk;
    }

    public long iceDataVersion() {
        return iceDataVersion.get();
    }

    public Set<Long> drainDirtyVirtualIceChunks() {
        if (dirtyVirtualIceChunks.isEmpty()) {
            return Set.of();
        }
        Set<Long> drained = new HashSet<>(dirtyVirtualIceChunks.size());
        dirtyVirtualIceChunks.removeIf(drained::add);
        return drained;
    }

    // ========= Existing ownership / compatibility API =========

    public boolean ownsPosition(BlockPos pos) {
        if (pos == null) {
            return false;
        }
        return SeasonBackend.isVirtual()
                ? virtualIcePositions.contains(pos)
                : ownedIceStates.containsKey(pos);
    }

    public BlockState sessionOriginalState(BlockPos pos) {
        if (pos == null) {
            return null;
        }
        if (SeasonBackend.isVirtual()) {
            WaterSurfaceCell cell = waterSurfaceCache.get(pos);
            return cell != null ? cell.originalWaterState() : null;
        }
        return originalWaterStates.get(pos);
    }

    /**
     * Container base write hook. Safe only on the client thread; server callers must use
     * {@link SeasonWorldEffects#noteExternalBlockWrite} via {@link SeasonComposition#notifyBaseBlockCommitted}.
     */
    public void onBaseBlockCommitted(BlockPos pos) {
        if (pos == null) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client != null && !client.isOnThread()) {
            SeasonWorldEffects.noteExternalBlockWrite(pos);
            return;
        }
        invalidateColumn(pos);
        if (SeasonBackend.isVirtual() || ownerWorld == null || !ownedIceStates.containsKey(pos)) {
            return;
        }
        BlockState actual = ownerWorld.getBlockState(pos);
        if (actual.isOf(Blocks.WATER)) {
            remainingEvaluations = Math.max(remainingEvaluations, 1);
            if (!candidates.contains(pos)) {
                candidates.add(pos.toImmutable());
            }
            evaluateLegacy(pos);
        } else if (!actual.isOf(Blocks.ICE)) {
            ownedIceStates.remove(pos);
            originalWaterStates.remove(pos);
            candidates.remove(pos);
            SeasonComposition.diag("ice-release-base", pos, actual, null, null);
        }
    }

    // ========= Main client tick =========

    public void tick(ClientWorld world, Vec3d cameraPos) {
        if (world == null || cameraPos == null) {
            return;
        }
        if (ownerWorld != world) {
            if (SeasonBackend.isVirtual()) {
                clearVirtualIceOverlay(false);
                resetVirtualGeometry();
            } else {
                restoreOwned();
                resetLegacyGeometry();
            }
            ownerWorld = world;
        }

        if (SeasonBackend.isVirtual()) {
            tickVirtual(world, cameraPos);
            return;
        }
        tickLegacy(world, cameraPos);
    }

    private void tickVirtual(ClientWorld world, Vec3d cameraPos) {
        float freeze = coverage();
        if (freeze <= IceTargetSampler.MIN_ACTIVE_FREEZE) {
            if (!virtualIcePositions.isEmpty()) {
                clearVirtualIceOverlay(true);
            }
            flushPendingSectionRebuilds();
            SeasonPerfStats.get().totalIceCells.set(0);
            return;
        }

        BlockPos camBlock = BlockPos.ofFloored(cameraPos);
        int stamp = SeasonWorldEffects.loadedChunkStamp(world, camBlock, 8);
        boolean recentered = center == null
                || Math.floorDiv(camBlock.getX(), 16) != Math.floorDiv(center.getX(), 16)
                || Math.floorDiv(camBlock.getZ(), 16) != Math.floorDiv(center.getZ(), 16)
                || stamp != chunkStamp;
        if (recentered) {
            scanWindow.moveTo(camBlock, c -> world.getChunkManager().isChunkLoaded(
                    SeasonScanWindow.x(c) >> 4, SeasonScanWindow.z(c) >> 4));
            retireVirtualOutsideWindow();
            center = new BlockPos(Math.floorDiv(camBlock.getX(), 16) * 16 + 8, 0,
                    Math.floorDiv(camBlock.getZ(), 16) * 16 + 8);
            chunkStamp = stamp;
        }

        // 1. Discover exposed water surfaces within per-tick scan budget (ZERO world writes)
        boolean discoveredAny = false;
        for (int n = 0; n < VIRTUAL_SCAN_BUDGET; n++) {
            Long column = scanWindow.poll();
            if (column == null) {
                break;
            }
            int x = SeasonScanWindow.x(column);
            int z = SeasonScanWindow.z(column);
            if (!world.getChunkManager().isChunkLoaded(x >> 4, z >> 4)) {
                continue;
            }
            scanWindow.visited(column);
            BlockPos surface = findExposedWaterSurface(world, x, z);
            if (surface == null) {
                // Ensure any stale water/ice in this column is gone
                evictColumnVirtualState(x, z);
                continue;
            }
            BlockState state = world.getBlockState(surface);
            float iceNoise = NoiseField.iceCoverage(surface);
            int shoreDist = estimateShoreDistance(world, surface);
            float threshold = IceTargetSampler.computeThreshold(iceNoise, shoreDist);
            WaterSurfaceCell cell = new WaterSurfaceCell(surface, iceNoise, shoreDist, threshold, state);
            waterSurfaceCache.put(surface, cell);
            waterByColumn.computeIfAbsent(columnKey(x, z), k -> ConcurrentHashMap.newKeySet()).add(surface);
            applyVirtualTarget(cell, freeze);
            discoveredAny = true;
        }

        // 2. When freezeStrength changed, enqueue cached water surfaces in organic threshold order
        if (virtualCoverageDirty) {
            virtualCoverageDirty = false;
            rebuildVirtualEvalQueue(freeze);
        }

        // 3. Process bounded virtual evaluations (fast: pure math + map update, zero world writes)
        int evalBudget = VIRTUAL_EVAL_BUDGET;
        while (evalBudget-- > 0 && !virtualEvalQueue.isEmpty()) {
            BlockPos pos = virtualEvalQueue.pollFirst();
            WaterSurfaceCell cell = waterSurfaceCache.get(pos);
            if (cell == null) {
                continue;
            }
            if (!world.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                if (removeVirtualIce(pos, false)) {
                    notifySnowColumnChanged(pos);
                }
                continue;
            }
            // Verify water still exists in real world (protects against container solid replacement)
            BlockState actual = world.getBlockState(pos);
            if (!actual.isOf(Blocks.WATER)) {
                waterSurfaceCache.remove(pos);
                if (removeVirtualIce(pos, true)) {
                    notifySnowColumnChanged(pos);
                }
                continue;
            }
            applyVirtualTarget(cell, freeze);
        }

        if (discoveredAny || !pendingSectionRebuilds.isEmpty()) {
            flushPendingSectionRebuilds();
        }
        SeasonPerfStats.get().totalIceCells.set(virtualIcePositions.size());
    }

    private void rebuildVirtualEvalQueue(float freeze) {
        virtualEvalQueue.clear();
        if (waterSurfaceCache.isEmpty()) {
            return;
        }
        List<WaterSurfaceCell> cells = new ArrayList<>(waterSurfaceCache.values());
        cells.sort((a, b) -> {
            // Prioritize shore-first / low-threshold when freezing, high-threshold when thawing
            boolean aFrozen = virtualIcePositions.contains(a.pos());
            boolean bFrozen = virtualIcePositions.contains(b.pos());
            double pa = aFrozen ? (1.0 - a.threshold()) : a.threshold();
            double pb = bFrozen ? (1.0 - b.threshold()) : b.threshold();
            int cmp = Double.compare(pa, pb);
            if (cmp != 0) {
                return cmp;
            }
            return Long.compare(
                    NoiseField.spatialOrderKey(a.pos().getX(), a.pos().getZ()),
                    NoiseField.spatialOrderKey(b.pos().getX(), b.pos().getZ()));
        });
        for (WaterSurfaceCell cell : cells) {
            virtualEvalQueue.addLast(cell.pos());
        }
    }

    private void applyVirtualTarget(WaterSurfaceCell cell, float freeze) {
        IceTargetSampler.IceTarget target = IceTargetSampler.sample(
                cell.pos(), freeze, cell.iceNoise(), cell.shoreDistance(), true);
        if (target.frozen()) {
            if (addVirtualIce(cell.pos())) {
                notifySnowColumnChanged(cell.pos());
            }
        } else {
            if (removeVirtualIce(cell.pos(), true)) {
                notifySnowColumnChanged(cell.pos());
            }
        }
    }

    private boolean addVirtualIce(BlockPos pos) {
        BlockPos key = pos.toImmutable();
        if (!virtualIcePositions.add(key)) {
            return false;
        }
        long ck = chunkKey(key);
        virtualIceByChunk.computeIfAbsent(ck, k -> ConcurrentHashMap.newKeySet()).add(key);
        dirtyVirtualIceChunks.add(ck);
        bumpIceDataVersion();
        markSectionForRebuild(key);
        return true;
    }

    private boolean removeVirtualIce(BlockPos pos, boolean rebuildSection) {
        if (pos == null || !virtualIcePositions.remove(pos)) {
            return false;
        }
        long ck = chunkKey(pos);
        Set<BlockPos> chunk = virtualIceByChunk.get(ck);
        if (chunk != null && chunk.remove(pos)) {
            if (chunk.isEmpty()) {
                virtualIceByChunk.remove(ck, chunk);
            }
        }
        dirtyVirtualIceChunks.add(ck);
        bumpIceDataVersion();
        if (rebuildSection) {
            markSectionForRebuild(pos);
        }
        return true;
    }

    private void clearVirtualIceOverlay(boolean rebuildSections) {
        if (virtualIcePositions.isEmpty()) {
            return;
        }
        for (BlockPos pos : virtualIcePositions) {
            if (rebuildSections) {
                markSectionForRebuild(pos);
            }
            notifySnowColumnChanged(pos);
        }
        virtualIcePositions.clear();
        virtualIceByChunk.clear();
        dirtyVirtualIceChunks.clear();
        bumpIceDataVersion();
        SeasonOverlayRenderer.get().invalidateIceCache();
        SeasonPerfStats.get().totalIceCells.set(0);
        if (rebuildSections) {
            flushPendingSectionRebuilds();
        }
    }

    private void retireVirtualOutsideWindow() {
        if (waterSurfaceCache.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<BlockPos, WaterSurfaceCell>> it = waterSurfaceCache.entrySet().iterator();
        while (it.hasNext()) {
            BlockPos pos = it.next().getKey();
            boolean keep = scanWindow.contains(pos)
                    && ownerWorld != null
                    && ownerWorld.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4);
            if (!keep) {
                it.remove();
                Set<BlockPos> col = waterByColumn.get(columnKey(pos.getX(), pos.getZ()));
                if (col != null) {
                    col.remove(pos);
                    if (col.isEmpty()) {
                        waterByColumn.remove(columnKey(pos.getX(), pos.getZ()), col);
                    }
                }
                if (removeVirtualIce(pos, false)) {
                    notifySnowColumnChanged(pos);
                }
            }
        }
    }

    private void evictColumnVirtualState(int x, int z) {
        Set<BlockPos> col = waterByColumn.remove(columnKey(x, z));
        if (col == null) {
            return;
        }
        for (BlockPos p : col) {
            waterSurfaceCache.remove(p);
            if (removeVirtualIce(p, true)) {
                notifySnowColumnChanged(p);
            }
        }
    }

    private void resetVirtualGeometry() {
        waterSurfaceCache.clear();
        waterByColumn.clear();
        virtualEvalQueue.clear();
        virtualCoverageDirty = false;
        center = null;
        scanWindow.clear();
        pendingSectionRebuilds.clear();
    }

    /**
     * Finds the sky-exposed water surface at column (x, z).
     * Underground water, natural ice, and covered pools return null.
     */
    private static BlockPos findExposedWaterSurface(ClientWorld world, int x, int z) {
        BlockPos surface = world.getTopPosition(Heightmap.Type.WORLD_SURFACE, new BlockPos(x, 0, z)).down();
        if (surface.getY() < world.getBottomY()) {
            return null;
        }
        BlockState state = world.getBlockState(surface);
        if (!state.isOf(Blocks.WATER)) {
            return null;
        }
        // Only still / top-level water surfaces (exclude waterfalls / steep flowing water).
        if (!state.getFluidState().isStill()) {
            return null;
        }
        return surface.toImmutable();
    }

    /**
     * Bounded local shore-distance search (radius <= {@link IceTargetSampler#MAX_SHORE_SEARCH_RADIUS}).
     * Returns 1 when immediately adjacent to a non-water solid shore block, up to
     * {@code MAX_SHORE_SEARCH_RADIUS + 1} for open water. Never performs unbounded world searches.
     */
    private static int estimateShoreDistance(ClientWorld world, BlockPos surface) {
        int sx = surface.getX();
        int sy = surface.getY();
        int sz = surface.getZ();
        BlockPos.Mutable cursor = new BlockPos.Mutable();
        int maxR = IceTargetSampler.MAX_SHORE_SEARCH_RADIUS;
        for (int r = 1; r <= maxR; r++) {
            for (int d = -r; d <= r; d++) {
                if (isShoreBlock(world, cursor.set(sx + d, sy, sz - r))
                        || isShoreBlock(world, cursor.set(sx + d, sy, sz + r))) {
                    return r;
                }
            }
            for (int d = -r + 1; d < r; d++) {
                if (isShoreBlock(world, cursor.set(sx - r, sy, sz + d))
                        || isShoreBlock(world, cursor.set(sx + r, sy, sz + d))) {
                    return r;
                }
            }
        }
        return maxR + 1;
    }

    private static boolean isShoreBlock(ClientWorld world, BlockPos pos) {
        if (!world.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
            return false;
        }
        BlockState state = world.getBlockState(pos);
        return !state.isAir() && !state.isOf(Blocks.WATER) && !state.isOf(Blocks.ICE);
    }

    /** One-way DAG notification: virtual ice change invalidates snow in that column only. */
    private static void notifySnowColumnChanged(BlockPos pos) {
        if (pos == null) {
            return;
        }
        try {
            SeasonSnowManager.get().invalidateColumn(pos);
        } catch (Exception ignored) {
            // safe in headless tests
        }
    }

    private void bumpIceDataVersion() {
        iceDataVersion.incrementAndGet();
        SeasonPerfStats.get().iceDataVersionBumps.incrementAndGet();
    }

    private void markSectionForRebuild(BlockPos pos) {
        if (pos == null) {
            return;
        }
        pendingSectionRebuilds.add(ChunkSectionPos.asLong(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4));
    }

    private void flushPendingSectionRebuilds() {
        if (pendingSectionRebuilds.isEmpty()) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.worldRenderer == null) {
            pendingSectionRebuilds.clear();
            return;
        }
        for (long section : pendingSectionRebuilds) {
            int cx = ChunkSectionPos.unpackX(section);
            int cy = ChunkSectionPos.unpackY(section);
            int cz = ChunkSectionPos.unpackZ(section);
            int minX = cx << 4, minY = cy << 4, minZ = cz << 4;
            client.worldRenderer.scheduleBlockRenders(minX, minY, minZ, minX + 15, minY + 15, minZ + 15);
        }
        pendingSectionRebuilds.clear();
    }

    // ========= LEGACY path (retained for explicit seasonBackend=LEGACY compatibility) =========

    private void tickLegacy(ClientWorld world, Vec3d cameraPos) {
        if (coverage() <= IceTargetSampler.MIN_ACTIVE_FREEZE) {
            return;
        }
        BlockPos pos = BlockPos.ofFloored(cameraPos);
        int stamp = SeasonWorldEffects.loadedChunkStamp(world, pos, 8);
        if (center == null
                || Math.floorDiv(pos.getX(), 16) != Math.floorDiv(center.getX(), 16)
                || Math.floorDiv(pos.getZ(), 16) != Math.floorDiv(center.getZ(), 16)
                || stamp != chunkStamp) {
            scanWindow.moveTo(pos, c -> world.getChunkManager().isChunkLoaded(
                    SeasonScanWindow.x(c) >> 4, SeasonScanWindow.z(c) >> 4));
            retireLegacyOutsideWindow();
            center = new BlockPos(Math.floorDiv(pos.getX(), 16) * 16 + 8, 0,
                    Math.floorDiv(pos.getZ(), 16) * 16 + 8);
            chunkStamp = stamp;
        }
        for (int n = 0; n < LEGACY_BUDGET; n++) {
            Long column = scanWindow.poll();
            if (column == null) {
                break;
            }
            int x = SeasonScanWindow.x(column), z = SeasonScanWindow.z(column);
            if (!world.getChunkManager().isChunkLoaded(x >> 4, z >> 4)) {
                continue;
            }
            scanWindow.visited(column);
            BlockPos surface = world.getTopPosition(Heightmap.Type.WORLD_SURFACE, new BlockPos(x, 0, z)).down();
            BlockState state = world.getBlockState(surface);
            if (state.isOf(Blocks.WATER) && !originalWaterStates.containsKey(surface)) {
                originalWaterStates.put(surface, state);
                candidates.add(surface);
                evaluateLegacy(surface);
            }
        }
        for (int n = 0; n < LEGACY_BUDGET && remainingEvaluations > 0 && !candidates.isEmpty(); n++, remainingEvaluations--) {
            if (evaluationCursor >= candidates.size()) {
                evaluationCursor = 0;
            }
            evaluateLegacy(candidates.get(evaluationCursor++));
        }
    }

    private void evaluateLegacy(BlockPos pos) {
        if (!ownerWorld.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
            return;
        }
        BlockState actual = ownerWorld.getBlockState(pos), owned = ownedIceStates.get(pos);
        // DIR-037: container/base took the cell — release without rewriting solids (no water↔ice flicker).
        if (owned != null && !actual.equals(owned) && !actual.isOf(Blocks.WATER) && !actual.isOf(Blocks.ICE)) {
            ownedIceStates.remove(pos);
            originalWaterStates.remove(pos);
            return;
        }
        if (owned != null && actual.isOf(Blocks.WATER)) {
            ownedIceStates.remove(pos);
        }
        applyingFreezeBlocks = true;
        try {
            if (NoiseField.iceCoverage(pos) < coverage()) {
                if (actual.isOf(Blocks.WATER)) {
                    originalWaterStates.put(pos, actual);
                    BlockState ice = Blocks.ICE.getDefaultState();
                    ownerWorld.setBlockState(pos, ice, 3);
                    SeasonPerfStats.get().iceWorldWrites.incrementAndGet();
                    ownedIceStates.put(pos, ice);
                    SeasonComposition.diag("ice-place", pos, actual, ice, ice);
                }
            } else if (ownedIceStates.containsKey(pos)) {
                BlockState water = originalWaterStates.get(pos);
                if (water != null && actual.isOf(Blocks.ICE)) {
                    ownerWorld.setBlockState(pos, water, 3);
                    SeasonPerfStats.get().iceWorldWrites.incrementAndGet();
                    SeasonComposition.diag("ice-melt", pos, actual, water, water);
                }
                ownedIceStates.remove(pos);
            }
        } finally {
            applyingFreezeBlocks = false;
        }
    }

    private void restoreOwned() {
        if (ownerWorld != null) {
            for (var e : ownedIceStates.entrySet()) {
                BlockPos pos = e.getKey();
                if (ownerWorld.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)
                        && ownerWorld.getBlockState(pos).equals(e.getValue())) {
                    ownerWorld.setBlockState(pos, originalWaterStates.get(pos), 3);
                    SeasonPerfStats.get().iceWorldWrites.incrementAndGet();
                }
            }
        }
        ownedIceStates.clear();
    }

    private void retireLegacyOutsideWindow() {
        Iterator<BlockPos> it = candidates.iterator();
        while (it.hasNext()) {
            BlockPos pos = it.next();
            if (scanWindow.contains(pos) && ownerWorld.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                continue;
            }
            BlockState owned = ownedIceStates.remove(pos), original = originalWaterStates.remove(pos);
            if (owned != null && ownerWorld.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)
                    && ownerWorld.getBlockState(pos).equals(owned)) {
                ownerWorld.setBlockState(pos, original, 3);
                SeasonPerfStats.get().iceWorldWrites.incrementAndGet();
            }
            it.remove();
        }
        evaluationCursor = 0;
        remainingEvaluations = candidates.size();
    }

    private void resetLegacyGeometry() {
        originalWaterStates.clear();
        candidates.clear();
        center = null;
        scanWindow.clear();
        evaluationCursor = 0;
        remainingEvaluations = 0;
    }

    private float coverage() {
        return lastSample != null && lastSample.enabled && Float.isFinite(lastSample.freezeStrength)
                ? IceTargetSampler.applyFreezeLimit(lastSample.freezeStrength) : 0f;
    }

    public boolean hasPendingWork() {
        if (coverage() <= IceTargetSampler.MIN_ACTIVE_FREEZE) {
            return false;
        }
        if (SeasonBackend.isVirtual()) {
            return center == null || scanWindow.pending() || virtualCoverageDirty || !virtualEvalQueue.isEmpty();
        }
        return center == null || scanWindow.pending() || remainingEvaluations > 0;
    }

    public void clearAll() {
        lastSample = null;
        clearVirtualIceOverlay(ownerWorld != null);
        resetVirtualGeometry();
        restoreOwned();
        resetLegacyGeometry();
        ownerWorld = null;
    }

    /** World unload is reusable; there is no permanently closed singleton executor. */
    public void shutdown() {
        clearAll();
    }

    public void tick() {
        var mc = MinecraftClient.getInstance();
        if (mc != null && mc.world != null && mc.player != null) {
            tick(mc.world, mc.player.getEntityPos());
        }
    }

    // ========= Package / test helpers =========

    boolean hasOwnedIceForTest(BlockPos surface) {
        return ownsPosition(surface);
    }

    void putOwnedIceForTest(BlockPos surface, BlockState originalWater, BlockState ice) {
        if (SeasonBackend.isVirtual()) {
            seedVirtualWaterAndFreezeForTest(surface, 1, 1.0f);
            return;
        }
        originalWaterStates.put(surface.toImmutable(), originalWater);
        ownedIceStates.put(surface.toImmutable(), ice);
        if (!candidates.contains(surface)) {
            candidates.add(surface.toImmutable());
        }
    }

    /** Package/test: seed a water surface cell and evaluate virtual freeze without world writes. */
    void seedVirtualWaterAndFreezeForTest(BlockPos pos, int shoreDistance, float freezeStrength) {
        BlockPos key = pos.toImmutable();
        float noise = NoiseField.iceCoverage(key);
        float threshold = IceTargetSampler.computeThreshold(noise, shoreDistance);
        WaterSurfaceCell cell = new WaterSurfaceCell(key, noise, shoreDistance, threshold, null);
        waterSurfaceCache.put(key, cell);
        waterByColumn.computeIfAbsent(columnKey(key.getX(), key.getZ()), k -> ConcurrentHashMap.newKeySet()).add(key);
        applyVirtualTarget(cell, IceTargetSampler.applyFreezeLimit(freezeStrength));
    }

    /** Package/test: directly add a virtual ice cell (for snow/actor composition tests). */
    void putVirtualIceForTest(BlockPos pos) {
        BlockPos key = pos.toImmutable();
        float noise = NoiseField.iceCoverage(key);
        WaterSurfaceCell cell = new WaterSurfaceCell(key, noise, 1, 0f, null);
        waterSurfaceCache.put(key, cell);
        waterByColumn.computeIfAbsent(columnKey(key.getX(), key.getZ()), k -> ConcurrentHashMap.newKeySet()).add(key);
        addVirtualIce(key);
    }

    /** Package/test: simulate rescan discovering that water vanished or was replaced by solid. */
    void evictColumnForTest(BlockPos pos) {
        if (pos == null) return;
        evictColumnVirtualState(pos.getX(), pos.getZ());
        if (removeVirtualIce(pos, false)) {
            notifySnowColumnChanged(pos);
        }
    }

    /** Package/test: re-evaluate all cached virtual water cells at a given freezeStrength. */
    void evaluateAllVirtualForTest(float freezeStrength) {
        float effective = IceTargetSampler.applyFreezeLimit(freezeStrength);
        if (effective <= IceTargetSampler.MIN_ACTIVE_FREEZE) {
            clearVirtualIceOverlay(false);
            return;
        }
        for (WaterSurfaceCell cell : waterSurfaceCache.values()) {
            applyVirtualTarget(cell, effective);
        }
    }

    private static long columnKey(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    private static long chunkKey(BlockPos pos) {
        return columnKey(pos.getX() >> 4, pos.getZ() >> 4);
    }
}
