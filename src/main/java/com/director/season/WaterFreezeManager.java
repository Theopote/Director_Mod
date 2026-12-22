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
import net.minecraft.world.World;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * DIR-041 / DIR-042 (R4.4-R1): Unified client-thread water-freeze manager supporting:
 * <ul>
 *   <li><b>VIRTUAL</b> (default): non-destructive overlay ice rendered via
 *       {@link SeasonOverlayRenderer} with local water-mesh suppression in
 *       {@link com.director.mixin.BlockRenderManagerMixin}. Zero {@code setBlockState}
 *       and zero {@code FluidState} mutations.</li>
 *   <li><b>LEGACY</b>: client-side {@code Blocks.ICE} block replacement retained for
 *       explicit backward compatibility.</li>
 * </ul>
 *
 * <p>R4.4-R1 fixes:
 * <ul>
 *   <li>DIR-042-01: Separated {@link #virtualIceByColumn} from {@link #waterByColumn} and
 *       reconciles active virtual ice against newly scanned column water on every rescan.</li>
 *   <li>DIR-042-02: Distinguishes chunk unload vs leaving scan window while loaded, scheduling
 *       local section rebuilds to restore vanilla water meshes for loaded retired chunks.</li>
 *   <li>DIR-042-03: Bounded shoreline neighborhood invalidation (radius <= 8) for existing
 *       cached water columns when a shoreline changes.</li>
 *   <li>DIR-042-04: Delta-only evaluation queue rebuilds + queue/sort/rebuild stats.</li>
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

    /**
     * Production world-read & section-rebuild seam so unit tests can exercise the exact
     * production {@link #tickVirtualWithAccess} state machine without Minecraft bootstrap.
     */
    interface VirtualWorldAccess {
        Object worldIdentity();
        boolean isChunkLoaded(int chunkX, int chunkZ);
        int loadedChunkStamp(BlockPos center, int radiusChunks);
        /** Returns exposed still water surface at (x, z), or null if none/covered/solid. */
        BlockPos findExposedWaterSurface(int x, int z);
        /** Returns true if {@code pos} currently holds still water. */
        boolean isStillWater(BlockPos pos);
        /** Returns original water BlockState if available (may be null in headless tests). */
        BlockState blockStateOrNull(BlockPos pos);
        /** Returns true if {@code pos} is a solid/non-water shore block. */
        boolean isShoreBlock(BlockPos pos);
        /** Requests local client chunk-section rebuild to restore/suppress water mesh. */
        void scheduleSectionRebuild(int sectionX, int sectionY, int sectionZ);
    }

    private static final class ClientVirtualWorldAccess implements VirtualWorldAccess {
        private final ClientWorld world;

        ClientVirtualWorldAccess(ClientWorld world) {
            this.world = world;
        }

        @Override
        public Object worldIdentity() {
            return world;
        }

        @Override
        public boolean isChunkLoaded(int chunkX, int chunkZ) {
            return world.getChunkManager().isChunkLoaded(chunkX, chunkZ);
        }

        @Override
        public int loadedChunkStamp(BlockPos center, int radiusChunks) {
            return SeasonWorldEffects.loadedChunkStamp(world, center, radiusChunks);
        }

        private BlockState effectiveState(BlockPos pos) {
            return com.director.core.container.visibility.BlockVisualStateManager.getInstance()
                    .resolveEffectiveVisualBlockState(world, pos);
        }

        @Override
        public BlockPos findExposedWaterSurface(int x, int z) {
            int realTopY = world.getTopPosition(Heightmap.Type.WORLD_SURFACE, new BlockPos(x, 0, z)).getY() - 1;
            int virtualTopY = com.director.core.container.visibility.BlockVisualStateManager.getInstance()
                    .maxRenderEntryYInColumn(world.getRegistryKey(), x, z);
            int startY = Math.min(Math.max(realTopY, virtualTopY), world.getTopYInclusive());
            int minY = world.getBottomY();
            if (startY < minY) {
                return null;
            }
            BlockPos.Mutable cursor = new BlockPos.Mutable(x, startY, z);
            for (int y = startY; y >= minY; y--) {
                cursor.setY(y);
                BlockState state = effectiveState(cursor);
                if (state.isAir() || state.isOf(Blocks.SNOW)) {
                    continue;
                }
                if (state.isOf(Blocks.WATER) && state.getFluidState().isStill()) {
                    return cursor.toImmutable();
                }
                return null;
            }
            return null;
        }

        @Override
        public boolean isStillWater(BlockPos pos) {
            BlockState state = effectiveState(pos);
            return state.isOf(Blocks.WATER) && state.getFluidState().isStill();
        }

        @Override
        public BlockState blockStateOrNull(BlockPos pos) {
            return effectiveState(pos);
        }

        @Override
        public boolean isShoreBlock(BlockPos pos) {
            if (!isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                return false;
            }
            BlockState state = effectiveState(pos);
            return !state.isAir() && !state.isOf(Blocks.WATER) && !state.isOf(Blocks.ICE);
        }

        @Override
        public void scheduleSectionRebuild(int sectionX, int sectionY, int sectionZ) {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.worldRenderer == null || client.world != world) {
                return;
            }
            int minX = sectionX << 4, minY = sectionY << 4, minZ = sectionZ << 4;
            if (!client.isOnThread()) {
                client.execute(() -> {
                    if (client.worldRenderer != null && client.world == world) {
                        client.worldRenderer.scheduleBlockRenders(minX, minY, minZ, minX + 15, minY + 15, minZ + 15);
                    }
                });
                return;
            }
            client.worldRenderer.scheduleBlockRenders(minX, minY, minZ, minX + 15, minY + 15, minZ + 15);
        }
    }

    // ========= Shared / LEGACY state =========
    private final Map<BlockPos, BlockState> originalWaterStates = new LinkedHashMap<>();
    private final Map<BlockPos, BlockState> ownedIceStates = new HashMap<>();
    private final List<BlockPos> candidates = new ArrayList<>();
    private SeasonSample lastSample;
    private ClientWorld ownerWorld;
    private volatile Object ownerWorldIdentity;
    private BlockPos center;
    private int evaluationCursor;
    private int remainingEvaluations;
    private int chunkStamp;
    private final SeasonScanWindow scanWindow = new SeasonScanWindow(RADIUS);
    private boolean applyingFreezeBlocks;

    // ========= DIR-041 / DIR-042 VIRTUAL state =========
    /** Discovered exposed water surface cells in the rolling scan window. */
    private final Map<BlockPos, WaterSurfaceCell> waterSurfaceCache = new ConcurrentHashMap<>();
    /** XZ column -> cached water surface positions (geometry index only). */
    private final Map<Long, Set<BlockPos>> waterByColumn = new ConcurrentHashMap<>();
    /** DIR-042-01: XZ column -> active virtual ice positions (independent from waterByColumn!). */
    private final Map<Long, Set<BlockPos>> virtualIceByColumn = new ConcurrentHashMap<>();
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
    /** Last active VirtualWorldAccess (used to flush rebuilds on clear/close). */
    private VirtualWorldAccess activeWorldAccess;
    /** Delta evaluation queue for deterministic organic freeze/thaw transitions. */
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
                SeasonPerfStats.get().iceEvalQueueRemaining.set(0);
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
     * DIR-035-02 / DIR-036 / DIR-042-01 / DIR-042-03: mark a column (and bounded shoreline
     * neighbors within {@link IceTargetSampler#MAX_SHORE_SEARCH_RADIUS} that already have cached
     * water) dirty after external terrain/container edits.
     *
     * <p>Never writes world blocks here and never drops {@link #virtualIceByColumn} prematurely
     * (prevents 1-frame flicker when water still exists; rescan reconciles and evicts stale ice).
     */
    public void invalidateColumn(BlockPos pos) {
        if (pos == null || applyingFreezeBlocks) {
            return;
        }
        if (SeasonBackend.isVirtual()) {
            invalidateWaterGeometryColumn(pos.getX(), pos.getZ(), true);
            // DIR-042-03: bounded shoreline neighborhood invalidation for existing cached water only.
            int cx = pos.getX();
            int cz = pos.getZ();
            int maxR = IceTargetSampler.MAX_SHORE_SEARCH_RADIUS;
            if (!waterByColumn.isEmpty()) {
                for (int dx = -maxR; dx <= maxR; dx++) {
                    for (int dz = -maxR; dz <= maxR; dz++) {
                        if (dx == 0 && dz == 0) {
                            continue;
                        }
                        int nx = cx + dx;
                        int nz = cz + dz;
                        if (waterByColumn.containsKey(columnKey(nx, nz))) {
                            invalidateWaterGeometryColumn(nx, nz, false);
                        }
                    }
                }
            }
            virtualCoverageDirty = true;
            return;
        }
        // LEGACY: Keep ownedIceStates / originalWaterStates; clearAll/restoreOwned handles session exit.
        scanWindow.invalidate(pos);
        remainingEvaluations = candidates.size();
    }

    private void invalidateWaterGeometryColumn(int x, int z, boolean alwaysRequeue) {
        long colKey = columnKey(x, z);
        Set<BlockPos> cachedCols = waterByColumn.remove(colKey);
        if (cachedCols != null) {
            for (BlockPos p : cachedCols) {
                waterSurfaceCache.remove(p);
            }
            scanWindow.invalidate(new BlockPos(x, 0, z));
        } else if (alwaysRequeue) {
            scanWindow.invalidate(new BlockPos(x, 0, z));
        }
    }

    // ========= Public VIRTUAL queries =========

    /** True when VIRTUAL mode currently renders ice at {@code pos}. Thread-safe. */
    public boolean isVirtualIceAt(BlockPos pos) {
        return pos != null && SeasonBackend.isVirtual() && virtualIcePositions.contains(pos);
    }

    /** DIR-042-05: world-qualified virtual ice query for ActorGroundTerrain. */
    public boolean isVirtualIceAt(World world, BlockPos pos) {
        if (pos == null || !SeasonBackend.isVirtual()) {
            return false;
        }
        if (world != null && ownerWorldIdentity != null && ownerWorldIdentity != world) {
            return false;
        }
        return virtualIcePositions.contains(pos);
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
        if (world == null || cameraPos == null
                || com.director.persistence.ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
            return;
        }
        if (SeasonBackend.isVirtual()) {
            ClientVirtualWorldAccess access = (activeWorldAccess instanceof ClientVirtualWorldAccess cwa
                    && cwa.world == world) ? cwa : new ClientVirtualWorldAccess(world);
            ownerWorld = world;
            tickVirtualWithAccess(access, cameraPos, VIRTUAL_SCAN_BUDGET, VIRTUAL_EVAL_BUDGET);
            return;
        }
        if (ownerWorld != world) {
            restoreOwned();
            resetLegacyGeometry();
            ownerWorld = world;
            ownerWorldIdentity = world;
        }
        tickLegacy(world, cameraPos);
    }

    /**
     * Production VIRTUAL tick state machine (shared directly by live ClientWorld and
     * DIR-042-06 production-path unit tests).
     */
    void tickVirtualWithAccess(VirtualWorldAccess access, Vec3d cameraPos, int scanBudget, int evalBudget) {
        if (access == null || cameraPos == null) {
            return;
        }
        Object worldId = access.worldIdentity();
        if (ownerWorldIdentity != worldId) {
            // World/dimension switch: clear virtual data without applying old rebuilds to new world
            clearVirtualIceOverlay(false);
            resetVirtualGeometry();
            ownerWorldIdentity = worldId;
        }
        activeWorldAccess = access;

        float freeze = coverage();
        if (freeze <= IceTargetSampler.MIN_ACTIVE_FREEZE) {
            if (!virtualIcePositions.isEmpty()) {
                clearVirtualIceOverlay(true);
            }
            flushPendingSectionRebuilds(access);
            SeasonPerfStats.get().totalIceCells.set(0);
            SeasonPerfStats.get().iceWaterCacheSize.set(waterSurfaceCache.size());
            SeasonPerfStats.get().iceEvalQueueRemaining.set(0);
            return;
        }

        BlockPos camBlock = BlockPos.ofFloored(cameraPos);
        int stamp = access.loadedChunkStamp(camBlock, 8);
        boolean recentered = center == null
                || Math.floorDiv(camBlock.getX(), 16) != Math.floorDiv(center.getX(), 16)
                || Math.floorDiv(camBlock.getZ(), 16) != Math.floorDiv(center.getZ(), 16)
                || stamp != chunkStamp;
        if (recentered) {
            scanWindow.moveTo(camBlock, c -> access.isChunkLoaded(
                    SeasonScanWindow.x(c) >> 4, SeasonScanWindow.z(c) >> 4));
            retireVirtualOutsideWindow(access);
            center = new BlockPos(Math.floorDiv(camBlock.getX(), 16) * 16 + 8, 0,
                    Math.floorDiv(camBlock.getZ(), 16) * 16 + 8);
            chunkStamp = stamp;
        }

        // 1. Discover exposed water surfaces within per-tick scan budget (ZERO world writes)
        int scanned = 0;
        while (scanned < scanBudget) {
            Long column = scanWindow.poll();
            if (column == null) {
                break;
            }
            int x = SeasonScanWindow.x(column);
            int z = SeasonScanWindow.z(column);
            if (!access.isChunkLoaded(x >> 4, z >> 4)) {
                continue;
            }
            scanWindow.visited(column);
            scanned++;

            BlockPos surface = access.findExposedWaterSurface(x, z);
            // DIR-042-01: always reconcile active virtual ice in column (x, z) against discovered surface.
            // Evicts any stale virtual ice if water disappeared OR changed Y height, with ZERO flicker if unchanged.
            reconcileColumnVirtualIce(x, z, surface);

            if (surface == null) {
                Set<BlockPos> staleWater = waterByColumn.remove(columnKey(x, z));
                if (staleWater != null) {
                    for (BlockPos p : staleWater) {
                        waterSurfaceCache.remove(p);
                    }
                }
                continue;
            }

            float iceNoise = NoiseField.iceCoverage(surface);
            int shoreDist = estimateShoreDistance(access, surface);
            float threshold = IceTargetSampler.computeThreshold(iceNoise, shoreDist);
            WaterSurfaceCell cell = new WaterSurfaceCell(
                    surface, iceNoise, shoreDist, threshold, access.blockStateOrNull(surface));
            waterSurfaceCache.put(surface, cell);
            Set<BlockPos> colSet = waterByColumn.computeIfAbsent(columnKey(x, z), k -> ConcurrentHashMap.newKeySet());
            // Remove any old-height water cache entry in this column
            colSet.removeIf(old -> {
                if (!old.equals(surface)) {
                    waterSurfaceCache.remove(old);
                    return true;
                }
                return false;
            });
            colSet.add(surface);
            applyVirtualTarget(cell, freeze);
        }

        // 2. DIR-042-04: when freezeStrength changed, enqueue ONLY delta cells whose frozen state flips
        if (virtualCoverageDirty) {
            virtualCoverageDirty = false;
            rebuildVirtualEvalQueue(freeze);
        }

        // 3. Process bounded virtual evaluations (pure math + map update, zero world writes)
        int remainingBudget = evalBudget;
        while (remainingBudget-- > 0 && !virtualEvalQueue.isEmpty()) {
            BlockPos pos = virtualEvalQueue.pollFirst();
            WaterSurfaceCell cell = waterSurfaceCache.get(pos);
            if (cell == null) {
                continue;
            }
            boolean loaded = access.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4);
            if (!loaded) {
                if (removeVirtualIce(pos, false)) {
                    notifySnowColumnChanged(pos);
                }
                continue;
            }
            // Verify water still exists in real world (protects against container solid replacement)
            if (!access.isStillWater(pos)) {
                waterSurfaceCache.remove(pos);
                Set<BlockPos> col = waterByColumn.get(columnKey(pos.getX(), pos.getZ()));
                if (col != null) {
                    col.remove(pos);
                }
                if (removeVirtualIce(pos, true)) {
                    notifySnowColumnChanged(pos);
                }
                continue;
            }
            applyVirtualTarget(cell, freeze);
        }

        flushPendingSectionRebuilds(access);
        SeasonPerfStats.get().totalIceCells.set(virtualIcePositions.size());
        SeasonPerfStats.get().iceWaterCacheSize.set(waterSurfaceCache.size());
        SeasonPerfStats.get().iceEvalQueueRemaining.set(virtualEvalQueue.size());
    }

    /**
     * DIR-042-01: Reconcile active virtual ice in column (x, z) against the newly scanned
     * {@code currentWaterSurface}. Any active virtual ice at a different Y (or any ice when
     * {@code currentWaterSurface == null}) is immediately evicted, requesting section rebuild
     * and snow-column invalidation. Active ice at the exact same {@code currentWaterSurface}
     * is untouched (zero flicker).
     */
    private void reconcileColumnVirtualIce(int x, int z, BlockPos currentWaterSurface) {
        long colKey = columnKey(x, z);
        Set<BlockPos> activeInCol = virtualIceByColumn.get(colKey);
        if (activeInCol == null || activeInCol.isEmpty()) {
            return;
        }
        List<BlockPos> stale = null;
        for (BlockPos existing : activeInCol) {
            if (currentWaterSurface == null || !existing.equals(currentWaterSurface)) {
                if (stale == null) {
                    stale = new ArrayList<>(2);
                }
                stale.add(existing);
            }
        }
        if (stale != null) {
            for (BlockPos oldPos : stale) {
                if (removeVirtualIce(oldPos, true)) {
                    notifySnowColumnChanged(oldPos);
                }
            }
        }
    }

    /**
     * DIR-042-04: Delta-only evaluation queue rebuild — only queues cached water cells whose
     * target frozen state differs from their current virtual ice state, eliminating starvation
     * and cutting sort overhead during continuous freezeStrength changes.
     */
    private void rebuildVirtualEvalQueue(float freeze) {
        long t0 = System.nanoTime();
        virtualEvalQueue.clear();
        if (waterSurfaceCache.isEmpty()) {
            SeasonPerfStats.get().iceEvalQueueRemaining.set(0);
            return;
        }
        List<WaterSurfaceCell> delta = new ArrayList<>();
        for (WaterSurfaceCell cell : waterSurfaceCache.values()) {
            boolean currentlyFrozen = virtualIcePositions.contains(cell.pos());
            boolean desiredFrozen = IceTargetSampler.sample(
                    cell.pos(), freeze, cell.iceNoise(), cell.shoreDistance(), true).frozen();
            if (currentlyFrozen != desiredFrozen) {
                delta.add(cell);
            }
        }
        if (!delta.isEmpty()) {
            delta.sort((a, b) -> {
                boolean aThawing = virtualIcePositions.contains(a.pos());
                boolean bThawing = virtualIcePositions.contains(b.pos());
                double pa = aThawing ? (1.0 - a.threshold()) : a.threshold();
                double pb = bThawing ? (1.0 - b.threshold()) : b.threshold();
                int cmp = Double.compare(pa, pb);
                if (cmp != 0) {
                    return cmp;
                }
                return Long.compare(
                        NoiseField.spatialOrderKey(a.pos().getX(), a.pos().getZ()),
                        NoiseField.spatialOrderKey(b.pos().getX(), b.pos().getZ()));
            });
            for (WaterSurfaceCell cell : delta) {
                virtualEvalQueue.addLast(cell.pos());
            }
        }
        SeasonPerfStats.get().iceEvalQueueRebuilds.incrementAndGet();
        SeasonPerfStats.get().iceEvalQueueSortNanos.addAndGet(System.nanoTime() - t0);
        SeasonPerfStats.get().iceEvalQueueRemaining.set(virtualEvalQueue.size());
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
        long colKey = columnKey(key.getX(), key.getZ());
        virtualIceByChunk.computeIfAbsent(ck, k -> ConcurrentHashMap.newKeySet()).add(key);
        virtualIceByColumn.computeIfAbsent(colKey, k -> ConcurrentHashMap.newKeySet()).add(key);
        dirtyVirtualIceChunks.add(ck);
        bumpIceDataVersion();
        SeasonPerfStats.get().iceStateChanges.incrementAndGet();
        markSectionForRebuild(key);
        return true;
    }

    private boolean removeVirtualIce(BlockPos pos, boolean rebuildSection) {
        if (pos == null || !virtualIcePositions.remove(pos)) {
            return false;
        }
        long ck = chunkKey(pos);
        long colKey = columnKey(pos.getX(), pos.getZ());
        Set<BlockPos> chunk = virtualIceByChunk.get(ck);
        if (chunk != null && chunk.remove(pos) && chunk.isEmpty()) {
            virtualIceByChunk.remove(ck, chunk);
        }
        Set<BlockPos> col = virtualIceByColumn.get(colKey);
        if (col != null && col.remove(pos) && col.isEmpty()) {
            virtualIceByColumn.remove(colKey, col);
        }
        dirtyVirtualIceChunks.add(ck);
        bumpIceDataVersion();
        SeasonPerfStats.get().iceStateChanges.incrementAndGet();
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
        virtualIceByColumn.clear();
        dirtyVirtualIceChunks.clear();
        bumpIceDataVersion();
        SeasonOverlayRenderer.get().invalidateIceCache();
        SeasonPerfStats.get().totalIceCells.set(0);
        if (rebuildSections && activeWorldAccess != null) {
            flushPendingSectionRebuilds(activeWorldAccess);
        } else if (!rebuildSections) {
            pendingSectionRebuilds.clear();
        }
    }

    /**
     * DIR-042-02: Retire water/ice cells that left the scan window or whose chunk unloaded.
     * Distinguishes chunk-unloaded (release data only) vs chunk-still-loaded (release virtual ice
     * AND schedule local section rebuild so suppressed vanilla water meshes reappear!).
     */
    private void retireVirtualOutsideWindow(VirtualWorldAccess access) {
        // 1. Retire water cache entries outside window or in unloaded chunks
        if (!waterSurfaceCache.isEmpty()) {
            Iterator<Map.Entry<BlockPos, WaterSurfaceCell>> it = waterSurfaceCache.entrySet().iterator();
            while (it.hasNext()) {
                BlockPos pos = it.next().getKey();
                boolean loaded = access.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4);
                boolean keep = scanWindow.contains(pos) && loaded;
                if (!keep) {
                    it.remove();
                    Set<BlockPos> col = waterByColumn.get(columnKey(pos.getX(), pos.getZ()));
                    if (col != null) {
                        col.remove(pos);
                        if (col.isEmpty()) {
                            waterByColumn.remove(columnKey(pos.getX(), pos.getZ()), col);
                        }
                    }
                    if (removeVirtualIce(pos, loaded)) {
                        notifySnowColumnChanged(pos);
                    }
                }
            }
        }
        // 2. Also sweep any virtualIcePositions whose water cache was previously invalidated
        if (!virtualIcePositions.isEmpty()) {
            List<BlockPos> toRetire = null;
            for (BlockPos pos : virtualIcePositions) {
                boolean loaded = access.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4);
                if (!scanWindow.contains(pos) || !loaded) {
                    if (toRetire == null) {
                        toRetire = new ArrayList<>();
                    }
                    toRetire.add(pos);
                }
            }
            if (toRetire != null) {
                for (BlockPos pos : toRetire) {
                    boolean loaded = access.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4);
                    if (removeVirtualIce(pos, loaded)) {
                        notifySnowColumnChanged(pos);
                    }
                }
            }
        }
    }

    private void resetVirtualGeometry() {
        waterSurfaceCache.clear();
        waterByColumn.clear();
        virtualIceByColumn.clear();
        virtualEvalQueue.clear();
        virtualCoverageDirty = false;
        center = null;
        scanWindow.clear();
        pendingSectionRebuilds.clear();
    }

    /**
     * Bounded local shore-distance search (radius <= {@link IceTargetSampler#MAX_SHORE_SEARCH_RADIUS}).
     * Returns 1 when immediately adjacent to a non-water solid shore block, up to
     * {@code MAX_SHORE_SEARCH_RADIUS + 1} for open water. Never performs unbounded world searches.
     */
    private static int estimateShoreDistance(VirtualWorldAccess access, BlockPos surface) {
        int sx = surface.getX();
        int sy = surface.getY();
        int sz = surface.getZ();
        BlockPos.Mutable cursor = new BlockPos.Mutable();
        int maxR = IceTargetSampler.MAX_SHORE_SEARCH_RADIUS;
        for (int r = 1; r <= maxR; r++) {
            for (int d = -r; d <= r; d++) {
                if (access.isShoreBlock(cursor.set(sx + d, sy, sz - r))
                        || access.isShoreBlock(cursor.set(sx + d, sy, sz + r))) {
                    return r;
                }
            }
            for (int d = -r + 1; d < r; d++) {
                if (access.isShoreBlock(cursor.set(sx - r, sy, sz + d))
                        || access.isShoreBlock(cursor.set(sx + r, sy, sz + d))) {
                    return r;
                }
            }
        }
        return maxR + 1;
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

    private void flushPendingSectionRebuilds(VirtualWorldAccess access) {
        if (pendingSectionRebuilds.isEmpty()) {
            return;
        }
        if (access == null || access.worldIdentity() != ownerWorldIdentity) {
            pendingSectionRebuilds.clear();
            return;
        }
        for (long section : pendingSectionRebuilds) {
            int cx = ChunkSectionPos.unpackX(section);
            int cy = ChunkSectionPos.unpackY(section);
            int cz = ChunkSectionPos.unpackZ(section);
            access.scheduleSectionRebuild(cx, cy, cz);
            SeasonPerfStats.get().iceSectionRebuilds.incrementAndGet();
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
                    SeasonBackend.noteLegacyWorldOwnership();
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
        clearVirtualIceOverlay(activeWorldAccess != null);
        resetVirtualGeometry();
        restoreOwned();
        resetLegacyGeometry();
        ownerWorld = null;
        ownerWorldIdentity = null;
        activeWorldAccess = null;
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

    WaterSurfaceCell cachedWaterCellForTest(BlockPos pos) {
        return pos == null ? null : waterSurfaceCache.get(pos);
    }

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

    void seedVirtualWaterAndFreezeForTest(BlockPos pos, int shoreDistance, float freezeStrength) {
        BlockPos key = pos.toImmutable();
        float noise = NoiseField.iceCoverage(key);
        float threshold = IceTargetSampler.computeThreshold(noise, shoreDistance);
        WaterSurfaceCell cell = new WaterSurfaceCell(key, noise, shoreDistance, threshold, null);
        waterSurfaceCache.put(key, cell);
        waterByColumn.computeIfAbsent(columnKey(key.getX(), key.getZ()), k -> ConcurrentHashMap.newKeySet()).add(key);
        applyVirtualTarget(cell, IceTargetSampler.applyFreezeLimit(freezeStrength));
    }

    void putVirtualIceForTest(BlockPos pos) {
        BlockPos key = pos.toImmutable();
        float noise = NoiseField.iceCoverage(key);
        WaterSurfaceCell cell = new WaterSurfaceCell(key, noise, 1, 0f, null);
        waterSurfaceCache.put(key, cell);
        waterByColumn.computeIfAbsent(columnKey(key.getX(), key.getZ()), k -> ConcurrentHashMap.newKeySet()).add(key);
        addVirtualIce(key);
    }

    void evictColumnForTest(BlockPos pos) {
        if (pos == null) return;
        reconcileColumnVirtualIce(pos.getX(), pos.getZ(), null);
        Set<BlockPos> col = waterByColumn.remove(columnKey(pos.getX(), pos.getZ()));
        if (col != null) {
            for (BlockPos p : col) {
                waterSurfaceCache.remove(p);
            }
        }
    }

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
