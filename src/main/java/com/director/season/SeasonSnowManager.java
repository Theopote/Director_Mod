package com.director.season;

import com.director.timeline.playback.season.SeasonSample;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.FluidBlock;
import net.minecraft.block.LeavesBlock;
import net.minecraft.block.PlantBlock;
import net.minecraft.block.SnowBlock;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.Heightmap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.*;
import java.util.Collections;

/** Client-thread geometry discovery and bounded application of timeline snow targets.
 * Only owned visual changes are restored; server/user edits take precedence.
 */
public class SeasonSnowManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(SeasonSnowManager.class);

    // === 单例（线程安全，使用静态内部类持有者模式） ===

    private static final class InstanceHolder {
        private static final SeasonSnowManager INSTANCE = new SeasonSnowManager();
    }

    public static SeasonSnowManager get() {
        return InstanceHolder.INSTANCE;
    }

    // ========= 配置参数 =========

    /** 扫描范围（以 chunk 为单位）：玩家中心 ±8 → 17×17 chunk */
    private static final int SCAN_RADIUS_CHUNKS = 8;

    /** 最大雪层数（SnowBlock LAYERS 支持 1~8 层） */
    private static final int MAX_LAYERS = 8;
    private static final float MAX_EFFECTIVE_COVERAGE = 0.97f;


    /** 每 tick 最多推进多少个 LEGACY 雪层动画记录，避免大雪场景全量遍历。 */
    private static final int MAX_SNOW_ANIMATIONS_PER_TICK = 512;

    /** VIRTUAL 模式无真实世界方块写入，每 tick 可推进更多虚拟覆雪单元以消除过渡滞后。 */
    private static final int MAX_VIRTUAL_ANIMATIONS_PER_TICK = 8192;

    /** 每 tick 最多扫描多少个 X/Z 列，避免一次性读取大量世界状态。 */
    private static final int GEOMETRY_SCAN_COLUMNS_PER_TICK = 512;

    /** Rolling full-density world-column cache; movement preserves its overlap. */
    private final SeasonScanWindow scanWindow = new SeasonScanWindow(128);

    // ========= 状态 =========


    /** 当前的季节采样（由 TimelineSeasonController 推送） */
    private volatile SeasonSample currentSample = SeasonSample.disabled();

    /** 雪记录映射（位置 → 雪记录） */
    private final Map<BlockPos, SnowRecord> snowMap = new ConcurrentHashMap<>();

    /** DIR-038: XZ column → snow positions (avoids O(n) invalidate scans). */
    private final Map<Long, Set<BlockPos>> snowByColumn = new ConcurrentHashMap<>();

    /** DIR-038: XZ column → geometry cache positions. */
    private final Map<Long, Set<BlockPos>> geometryByColumn = new ConcurrentHashMap<>();

    /**
     * Positions season wrote or tracked this Director session (survives melt ownership drop).
     * Used so container snapshots cannot re-bake temporary snow after melt (DIR-038-01).
     */
    private final Set<BlockPos> sessionTouched = ConcurrentHashMap.newKeySet();

    /**
     * DIR-039-01: baseline before season overlay (non-air). Absent + {@link #sessionOriginalWasAir}
     * means the overlay sat on air. Survives {@link #untrackSnow}.
     */
    private final Map<BlockPos, BlockState> sessionOriginals = new ConcurrentHashMap<>();
    private final Set<BlockPos> sessionOriginalWasAir = ConcurrentHashMap.newKeySet();

    /**
     * DIR-039-01: cells where LEGACY mode actually wrote {@code Blocks.SNOW} this session.
     * Only these (plus active snowMap restores) may be cleared from the real world on close.
     * sessionTouched alone is never enough to delete world snow.
     */
    private final Set<BlockPos> sessionSeasonPlaced = ConcurrentHashMap.newKeySet();

    /** Bumped when a new Director session starts or closes. */
    private final java.util.concurrent.atomic.AtomicLong sessionGeneration =
            new java.util.concurrent.atomic.AtomicLong(1);

    /**
     * DIR-040-01: generation of the most recent session that actually wrote/tracked snow.
     * Used to detect a newly reopened session without letting idempotent close calls
     * (e.g. restoreAll(null)) cancel an in-flight server restore plan.
     */
    private final java.util.concurrent.atomic.AtomicLong activeSnowGeneration =
            new java.util.concurrent.atomic.AtomicLong(0);

    /** Monotonic identifier for immutable {@link SnowRestorePlan} instances. */
    private final java.util.concurrent.atomic.AtomicLong restorePlanSequence =
            new java.util.concurrent.atomic.AtomicLong(0);

    /**
     * DIR-040-01: in-flight server restore plans retained until the integrated server
     * finishes restoring them (or a newer session supersedes them). Keeps provenance
     * visible to container visibility while async server restore is pending.
     */
    private final Map<Long, SnowRestorePlan> inFlightServerPlans = new ConcurrentHashMap<>();

    /** Most recently created restore plan (observable for diagnostics and regression tests). */
    private volatile SnowRestorePlan lastRestorePlan;

    /**
     * DIR-039-01: token for in-flight close restores. Only incremented when a non-empty
     * restore plan is scheduled or a new session starts modifying snow.
     */
    private final java.util.concurrent.atomic.AtomicLong purgeToken =
            new java.util.concurrent.atomic.AtomicLong(0);

    /** DIR-039-02: bumped when virtual snow membership or display layers change. */
    private final java.util.concurrent.atomic.AtomicLong snowDataVersion =
            new java.util.concurrent.atomic.AtomicLong(1);

    /** ChunkKey (cx,cz) → virtual snow cells for partitioned render walks. */
    private final Map<Long, Map<BlockPos, Integer>> virtualByChunk = new ConcurrentHashMap<>();

    /** DIR-040-05: dirty virtual chunk partitions for incremental renderer cache updates. */
    private final Set<Long> dirtyVirtualChunks = ConcurrentHashMap.newKeySet();

    /** 当前仍需要推进层数动画的位置。 */
    private final Set<BlockPos> snowAnimationQueue = ConcurrentHashMap.newKeySet();

    public record VirtualSnowCell(BlockPos pos, int layers) {}

    /** 覆盖评估代际，用于避免每次分配 activePositions 集合。 */
    private int coverageGeneration = 0;

    /** 避免重复提交扫描任务 */
    private volatile boolean scanRunning = false;

    /** World owning the cached visual changes. */
    private ClientWorld ownerWorld;
    private int loadedChunkStamp;

    // ========= 两阶段扫描状态 =========

    /**
     * 几何缓存：所有可能放置积雪的位置及其噪声/属性信息。
     * 
     * <p>由主线程分批扫描后整体替换引用。
     * 使用 volatile 保证可见性。
     */
    private volatile Map<BlockPos, CachedSnowPos> geometryCache = Collections.emptyMap();

    /** 上次几何扫描的中心位置 */
    private volatile BlockPos lastGeometryScanCenter = null;

    /** 几何缓存是否需要重新扫描（玩家移动/世界变化时设置） */
    private volatile boolean geometryCacheDirty = true;

    /** 覆盖计算是否需要更新（当 snowAmount/snowThickness/snowlineHeight 变化时设置） */
    private volatile boolean coverageNeedsUpdate = true;

    /** 主线程分批几何扫描状态。 */
    private GeometryScanState activeGeometryScan = null;

    // ========= 数据结构 =========

    /**
     * 雪记录（跟踪每个位置的雪状态）。
     * 
     */
    static class SnowRecord {
        /** 原始方块状态，用于完整恢复天然雪层或空气等原始状态 */
        BlockState originalState;

        /** 当前雪层数（1~8，直接对应 SnowBlock.LAYERS 值） */
        int currentLayers;

        /** 目标雪层数（0~8，由 SeasonSample.snowAmount 决定，0 = 无雪） */
        volatile int targetLayers;

        /** 融雪延迟（tick 数，用于随机偏移，避免所有雪同步变化） */
        volatile int meltDelay;

        /** 是否仅允许单层（用于树叶等需要保持单层效果的方块） */
        boolean singleLayerOnly;

        /** 最近一次被覆盖评估命中的代际。 */
        int lastCoverageGeneration;

        /**
         * World no longer shows our snow (e.g. container hide → AIR), but session restore
         * must still reclaim if snow reappears from an intermediate container snapshot.
         */
        boolean displaced;

        SnowRecord() {
            this.currentLayers = 0;
            this.targetLayers = 0;
            this.meltDelay = 0;
            this.singleLayerOnly = false;
            this.lastCoverageGeneration = 0;
            this.displaced = false;
        }
    }

    /**
     * 缓存的积雪位置信息（几何扫描阶段产生，覆盖计算阶段使用）。
     * 
     * <p>存储位置的几何属性（噪声值、叶子标记、原始方块），
     * 这些属性只与世界地形有关，不随季节参数变化。
     * 覆盖计算时只需使用这些缓存信息 + 当前季节参数即可，无需访问世界。
     */
    private static class CachedSnowPos {
        final BlockPos pos;
        final float noiseValue;
        final float thicknessNoise;
        final SnowTargetSampler.SurfaceType surfaceType;
        final BlockState originalState;

        CachedSnowPos(BlockPos pos, float noiseValue, float thicknessNoise,
                      SnowTargetSampler.SurfaceType surfaceType, BlockState originalState) {
            this.pos = pos;
            this.noiseValue = noiseValue;
            this.thicknessNoise = thicknessNoise;
            this.surfaceType = surfaceType;
            this.originalState = originalState;
        }
    }

    private SeasonSnowManager() {
    }

    // ====================================================
    // 入口 1：季节采样更新（由 TimelineSeasonController 调用）
    // ====================================================

    /**
     * 接收季节采样更新（v3.0 API）。
     * 
     * <p>兼容现有代码：同时支持 `onSeasonSampleUpdated` 和 `onSeasonSampleChanged`。
     * 
     * @param sample 季节采样，如果为 null 表示没有季节覆盖
     */
    public void onSeasonSampleUpdated(SeasonSample sample) {
        onSeasonSampleChanged(sample);
    }

    /**
     * 接收季节采样更新（v4.0 两阶段架构）。
     * 
     * <p>只标记覆盖计算需要更新，不再触发昂贵的几何重新扫描。
     * 几何缓存只在玩家移动时才更新，覆盖率评估使用缓存数据实时计算。
     * 
     * @param sample 季节采样，如果为 null 表示没有季节覆盖
     */
    public void onSeasonSampleChanged(SeasonSample sample) {
        SeasonSample newSample = sample != null ? sample : SeasonSample.disabledCopy();
        
        // 如果参数没有变化，跳过 — DIR-035-01: identical targets must not reset scan/settle work.
        if (newSample.equals(this.currentSample)) {
            return;
        }
        
        SeasonSample oldSample = this.currentSample;
        this.currentSample = newSample.copy();
        
        // ⭐ 两阶段架构：只标记覆盖计算需要更新
        // 几何缓存（可放雪的位置）不受 snowAmount/thickness 变化影响
        // 覆盖率计算使用缓存数据，成本极低，无需节流
        this.coverageNeedsUpdate = true;
        
        // 如果 snowAmount 变小（融雪过渡），清除延迟加速响应
        if (newSample.snowAmount < oldSample.snowAmount) {
            for (SnowRecord rec : snowMap.values()) {
                rec.meltDelay = 0;
            }
        }
    }

    /**
     * DIR-035-02 / DIR-037-04: local geometry invalidation when an external system changes a column.
     * Re-queues only that XZ column — does not restart a full-window scan (avoids thrash while building).
     */
    public void invalidateColumn(BlockPos pos) {
        if (pos == null || applyingSeasonBlocks) {
            return;
        }
        // geometryCache / scanWindow are client-thread only; server callers must enqueue instead.
        net.minecraft.client.MinecraftClient client = net.minecraft.client.MinecraftClient.getInstance();
        if (client != null && !client.isOnThread()) {
            SeasonWorldEffects.noteExternalBlockWrite(pos);
            return;
        }
        SeasonPerfStats.get().invalidateColumns.incrementAndGet();
        scanWindow.invalidate(pos);
        long key = columnKey(pos.getX(), pos.getZ());
        Set<BlockPos> geom = geometryByColumn.remove(key);
        Map<BlockPos, CachedSnowPos> cache = geometryCache;
        if (geom != null && !cache.isEmpty()) {
            for (BlockPos p : geom) {
                cache.remove(p);
            }
        }
        coverageNeedsUpdate = true;
        Set<BlockPos> snowCols = snowByColumn.get(key);
        if (snowCols != null) {
            snowAnimationQueue.addAll(snowCols);
        }
    }

    public boolean ownsPosition(BlockPos pos) {
        return pos != null && snowMap.containsKey(pos);
    }

    public boolean wasTouchedThisSession(BlockPos pos) {
        return pos != null && sessionTouched.contains(pos);
    }

    /** VIRTUAL backend: cells that should be drawn as overlay snow. */
    public List<VirtualSnowCell> virtualSnowCells() {
        if (!SeasonBackend.isVirtual() || snowMap.isEmpty()) {
            return List.of();
        }
        ArrayList<VirtualSnowCell> out = new ArrayList<>(snowMap.size());
        for (Map.Entry<BlockPos, SnowRecord> e : snowMap.entrySet()) {
            SnowRecord rec = e.getValue();
            // DIR-039-04: display uses animated currentLayers only (not max with target).
            int layers = displayLayers(rec);
            if (layers > 0) {
                out.add(new VirtualSnowCell(e.getKey(), layers));
            }
        }
        return out;
    }

    /** DIR-039-02: chunk → (pos → display layers) for frustum-local walks. */
    public Map<Long, Map<BlockPos, Integer>> virtualSnowByChunk() {
        return virtualByChunk;
    }

    /** DIR-040-05: drain modified virtual chunk keys for incremental render-cache updates. */
    public Set<Long> drainDirtyVirtualChunks() {
        if (dirtyVirtualChunks.isEmpty()) {
            return Set.of();
        }
        Set<Long> drained = new HashSet<>(dirtyVirtualChunks.size());
        dirtyVirtualChunks.removeIf(drained::add);
        return drained;
    }

    public long snowDataVersion() {
        return snowDataVersion.get();
    }

    public long sessionGeneration() {
        return sessionGeneration.get();
    }

    /**
     * DIR-039-04: unified display thickness — the animated current layer count.
     * Target alone must not paint snow before the animation step advances currentLayers.
     */
    static int displayLayers(SnowRecord rec) {
        if (rec == null || rec.displaced) {
            return 0;
        }
        return Math.max(0, rec.currentLayers);
    }

    /**
     * DIR-039-01: container must not restore SNOW when this cell is an active overlay or an
     * overlay placed on air/non-snow (temporary). Natural/user snow baselines are not rejected.
     */
    public boolean shouldRejectSnowRestore(BlockPos pos) {
        if (pos == null) {
            return false;
        }
        if (ownsPosition(pos) || sessionSeasonPlaced.contains(pos) || hasInFlightServerRestore(pos)) {
            return true;
        }
        return isSeasonOverlayProvenance(pos);
    }

    /**
     * True when this session treated the cell as season overlay on a non-snow base (or air).
     * Does not alone authorize deleting world snow — see {@link #sessionSeasonPlaced}.
     */
    public boolean isSeasonOverlayProvenance(BlockPos pos) {
        if (pos == null || !sessionTouched.contains(pos)) {
            return false;
        }
        boolean hasNonAir = sessionOriginals.containsKey(pos);
        boolean originalIsSnow = false;
        if (hasNonAir) {
            BlockState orig = sessionOriginals.get(pos);
            // Avoid touching Blocks when original is null; isSnowBlock is bootstrap-safe via identity checks in tests.
            originalIsSnow = orig != null && isSnowBlockState(orig);
        }
        return overlayProvenanceDecision(
                true,
                hasNonAir,
                sessionOriginalWasAir.contains(pos),
                originalIsSnow);
    }

    /** Uses {@link SnowBlock} instanceof — avoids forcing {@link Blocks} class init in unit tests. */
    private static boolean isSnowBlockState(BlockState state) {
        return state != null && state.getBlock() instanceof SnowBlock;
    }

    /**
     * Testable provenance rule without requiring a live world.
     * Natural/user snow baselines ({@code originalIsSnow}) are never treated as temporary overlays.
     */
    static boolean overlayProvenanceDecision(boolean touched, boolean hasNonAirOriginal,
                                             boolean wasAir, boolean originalIsSnow) {
        if (!touched) {
            return false;
        }
        if (originalIsSnow) {
            return false;
        }
        // Air baseline, unknown baseline, or non-snow solid baseline → season overlay claim.
        return wasAir || !hasNonAirOriginal || hasNonAirOriginal;
    }

    /** True if LEGACY wrote snow here this session or has an in-flight server restore for it. */
    public boolean seasonPlacedWorldSnow(BlockPos pos) {
        return pos != null && (sessionSeasonPlaced.contains(pos) || hasInFlightServerRestore(pos));
    }

    /** True while an async integrated-server restore plan is still pending for this cell. */
    public boolean hasInFlightServerRestore(BlockPos pos) {
        if (pos == null || inFlightServerPlans.isEmpty()) {
            return false;
        }
        for (SnowRestorePlan plan : inFlightServerPlans.values()) {
            if (!plan.isServerCompleted() && plan.contains(pos)) {
                return true;
            }
        }
        return false;
    }

    public int pendingServerRestorePlanCount() {
        return inFlightServerPlans.size();
    }

    public SnowRestorePlan lastRestorePlan() {
        return lastRestorePlan;
    }

    private static long columnKey(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    private static long chunkKey(BlockPos pos) {
        return columnKey(pos.getX() >> 4, pos.getZ() >> 4);
    }

    private void rememberSessionOriginal(BlockPos key, BlockState original) {
        if (original == null || original.isAir()) {
            sessionOriginalWasAir.add(key);
            sessionOriginals.remove(key);
        } else {
            sessionOriginalWasAir.remove(key);
            sessionOriginals.putIfAbsent(key, original);
        }
    }

    private void markSeasonPlaced(BlockPos pos) {
        if (pos == null || SeasonBackend.isVirtual()) {
            return;
        }
        sessionSeasonPlaced.add(pos.toImmutable());
        activeSnowGeneration.set(sessionGeneration.get());
    }

    private void clearSeasonPlaced(BlockPos pos) {
        if (pos != null) {
            sessionSeasonPlaced.remove(pos);
        }
    }

    private void bumpSnowDataVersion() {
        snowDataVersion.incrementAndGet();
        SeasonPerfStats.get().snowDataVersionBumps.incrementAndGet();
    }

    private void syncVirtualChunkIndex(BlockPos key, SnowRecord rec) {
        if (key == null) {
            return;
        }
        long ck = chunkKey(key);
        int layers = displayLayers(rec);
        if (!SeasonBackend.isVirtual() || layers <= 0) {
            Map<BlockPos, Integer> chunk = virtualByChunk.get(ck);
            if (chunk != null && chunk.remove(key) != null) {
                if (chunk.isEmpty()) {
                    virtualByChunk.remove(ck, chunk);
                }
                dirtyVirtualChunks.add(ck);
                bumpSnowDataVersion();
            }
            return;
        }
        Map<BlockPos, Integer> chunk = virtualByChunk.computeIfAbsent(ck, k -> new ConcurrentHashMap<>());
        Integer prev = chunk.put(key, layers);
        if (prev == null || prev != layers) {
            dirtyVirtualChunks.add(ck);
            bumpSnowDataVersion();
        }
    }

    private void trackSnow(BlockPos pos, SnowRecord rec) {
        BlockPos key = pos.toImmutable();
        snowMap.put(key, rec);
        sessionTouched.add(key);
        rememberSessionOriginal(key, rec.originalState);
        activeSnowGeneration.set(sessionGeneration.get());
        snowByColumn.computeIfAbsent(columnKey(key.getX(), key.getZ()), k -> ConcurrentHashMap.newKeySet()).add(key);
        syncVirtualChunkIndex(key, rec);
    }

    private void untrackSnow(BlockPos pos) {
        if (pos == null) {
            return;
        }
        snowMap.remove(pos);
        Set<BlockPos> col = snowByColumn.get(columnKey(pos.getX(), pos.getZ()));
        if (col != null) {
            col.remove(pos);
            if (col.isEmpty()) {
                snowByColumn.remove(columnKey(pos.getX(), pos.getZ()), col);
            }
        }
        syncVirtualChunkIndex(pos, null);
    }

    private void indexGeometry(BlockPos pos) {
        geometryByColumn.computeIfAbsent(columnKey(pos.getX(), pos.getZ()), k -> ConcurrentHashMap.newKeySet())
                .add(pos.toImmutable());
    }

    private void clearGeometryIndex() {
        geometryByColumn.clear();
    }

    public BlockState sessionOriginalState(BlockPos pos) {
        if (pos == null) {
            return null;
        }
        SnowRecord rec = snowMap.get(pos);
        if (rec != null) {
            return rec.originalState;
        }
        if (sessionOriginalWasAir.contains(pos)) {
            return null;
        }
        BlockState orig = sessionOriginals.get(pos);
        if (orig != null) {
            return orig;
        }
        for (SnowRestorePlan plan : inFlightServerPlans.values()) {
            SnowRestorePlan.Entry entry = plan.get(pos);
            if (entry != null) {
                return entry.originalWasAir() ? null : entry.originalState();
            }
        }
        return null;
    }

    /** Client-thread only; server must enqueue via {@link SeasonWorldEffects#noteExternalBlockWrite}. */
    public void onBaseBlockCommitted(BlockPos pos) {
        if (pos == null) {
            return;
        }
        invalidateColumn(pos); // redirects off-thread to noteExternalBlockWrite
        if (snowMap.containsKey(pos)) {
            snowAnimationQueue.add(pos.toImmutable());
        }
    }

    /**
     * True when container visibility may clear ServerWorld snow as a season leftover.
     * Keeps working after melt: {@link #sessionSeasonPlaced} is retained until {@link #restoreAll}.
     */
    public boolean mayClearSeasonLeftoverSnow(BlockPos pos) {
        if (pos == null) {
            return false;
        }
        if (ownsPosition(pos) || sessionSeasonPlaced.contains(pos) || hasInFlightServerRestore(pos)) {
            return true;
        }
        // Overlay-on-air/non-snow provenance: safe to clear even after melt untrack.
        return isSeasonOverlayProvenance(pos);
    }

    record SnowRecordDiag(BlockState original, int currentLayers, int targetLayers, boolean displaced) {}

    SnowRecordDiag diag(BlockPos pos) {
        SnowRecord rec = pos == null ? null : snowMap.get(pos);
        if (rec == null) {
            return null;
        }
        return new SnowRecordDiag(rec.originalState, rec.currentLayers, rec.targetLayers, rec.displaced);
    }

    /** Drain the apply queue with the normal per-tick budget; used by export await loops. */
    public void flushPendingApplications(ClientWorld world) {
        if (world == null || snowAnimationQueue.isEmpty()) {
            return;
        }
        animateSnowLayers(world);
    }

    /** Package/test: current desired sample without world mutation. */
    SeasonSample desiredSample() {
        return currentSample;
    }

    /**
     * DIR-036-01: session restore writes originalState only when the world still shows snow
     * we tracked (any layer). Never wipe non-snow / natural blocks / container AIR.
     */
    static boolean shouldRestoreOwnedSnow(BlockState actual, SnowRecord rec) {
        if (actual == null || rec == null) {
            return false;
        }
        return actual.isOf(Blocks.SNOW);
    }

    /** Package/test: retained ownership count (includes displaced). */
    int trackedSnowCount() {
        return snowMap.size();
    }

    /** Package/test: seed a tracked record without world writes. */
    void putTrackedSnowForTest(BlockPos pos, BlockState original, int currentLayers, boolean displaced) {
        SnowRecord rec = new SnowRecord();
        rec.originalState = original;
        rec.currentLayers = currentLayers;
        rec.targetLayers = currentLayers;
        rec.displaced = displaced;
        trackSnow(pos, rec);
    }

    /** Package/test: mark LEGACY world-write provenance without touching the world. */
    void markSeasonPlacedForTest(BlockPos pos) {
        if (pos != null) {
            sessionSeasonPlaced.add(pos.toImmutable());
        }
    }

    /** Package/test: change target without advancing currentLayers (DIR-039-04). */
    void setTargetLayersForTest(BlockPos pos, int targetLayers) {
        SnowRecord rec = pos == null ? null : snowMap.get(pos);
        if (rec != null) {
            rec.targetLayers = Math.max(0, Math.min(MAX_LAYERS, targetLayers));
        }
    }

    /** Package/test: drop active snowMap ownership but keep sessionTouched (post-melt sanitize). */
    void dropActiveOwnershipKeepSessionTouchForTest(BlockPos pos) {
        untrackSnow(pos);
    }

    /** Package/test helpers for ownership decisions. */
    boolean sessionTouchedForTest(BlockPos pos) {
        return wasTouchedThisSession(pos);
    }

    boolean mayClearWorldSnowForTest(BlockPos pos) {
        return mayClearSeasonLeftoverSnow(pos);
    }

    private boolean applyingSeasonBlocks;
    
    // ====================================================
    // 入口 2：每 tick 调用（由客户端 Tick）
    // ====================================================

    /**
     * 每 tick 调用（v4.0 两阶段架构）。
     * 
     * <p>两阶段扫描：
     * <ol>
     *   <li><b>几何发现</b>（主线程分批，仅在玩家移动时）：扫描世界，缓存所有可放雪位置</li>
     *   <li><b>覆盖评估</b>（主线程，每次参数变化时）：基于缓存数据 + 当前阈值快速计算覆盖</li>
     * </ol>
     * 
     * <p>这确保季节过渡时（autumn→winter、winter→spring）的积雪/融雪能即时响应
     * snowAmount 变化，无需等待耗时的世界扫描。
     * 
     * @param world 客户端世界
     * @param cameraPos 摄像机位置（用于确定扫描中心）
     */
    public void tick(ClientWorld world, Vec3d cameraPos) {
        if (world == null || com.director.persistence.ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
            return;
        }

        if (ownerWorld != world) {
            SeasonSample desired = currentSample.copy();
            restoreAll(ownerWorld);
            ownerWorld = world;
            currentSample = desired;
            geometryCacheDirty = true;
            coverageNeedsUpdate = true;
        }
        int stamp = SeasonWorldEffects.loadedChunkStamp(world, BlockPos.ofFloored(cameraPos), SCAN_RADIUS_CHUNKS);
        if (stamp != loadedChunkStamp) { loadedChunkStamp = stamp; geometryCacheDirty = true; }

        // 1) 执行主线程任务（放雪/融雪）




        // 2) 判断当前是否需要积雪
        boolean noSnowDesired = !currentSample.enabled
                || currentSample.snowAmount <= 0.01f
                || currentSample.snowThickness <= 0;

        if (noSnowDesired) {
            cancelGeometryScan();
            // 不需要积雪
            if (!snowMap.isEmpty()) {
                // ⭐ 有残留雪需要融化 → 目标设 0，继续运行动画逐层移除
                meltAllSnow();
            } else {
                // 确实没有任何残留雪，跳过后续逻辑
                return;
            }
        } else {
            // 需要积雪 → 执行几何扫描 + 覆盖评估
            BlockPos playerPos = BlockPos.ofFloored(cameraPos);

            // 3) 检查是否需要几何重新扫描（玩家移动超过阈值或首次扫描）
            boolean needsGeometry = geometryCacheDirty
                    || lastGeometryScanCenter == null
                    || Math.floorDiv(playerPos.getX(),16) != Math.floorDiv(lastGeometryScanCenter.getX(),16)
                    || Math.floorDiv(playerPos.getZ(),16) != Math.floorDiv(lastGeometryScanCenter.getZ(),16);
            // DIR-037-04: column invalidates re-queue into scanWindow; resume without full dirty restart.
            boolean needsColumnRefresh = !needsGeometry && scanWindow.pending();

            if ((needsGeometry || needsColumnRefresh) && !scanRunning) {
                if (needsGeometry) {
                    geometryCacheDirty = false;
                    startGeometryScan(world, playerPos);
                } else {
                    resumeColumnScan(world, lastGeometryScanCenter != null ? lastGeometryScanCenter : playerPos);
                }
            }
            processGeometryScanBatch(world);

            // 4) ⭐ 覆盖评估（纯数学计算，无世界访问，成本极低）
            //    每次 snowAmount/snowThickness/snowlineHeight 变化时都会执行
            //    这是实现平滑季节过渡的关键
            if (coverageNeedsUpdate) {
                Map<BlockPos, CachedSnowPos> cache = this.geometryCache;
                if (!cache.isEmpty()) {
                    coverageNeedsUpdate = false;
                    updateCoverageFromCache(world, cache, currentSample);
                } else if (!scanRunning && lastGeometryScanCenter != null) {
                    coverageNeedsUpdate = false;
                }
            }
        }

        // 5) ⭐ 动画更新 — 无论堆雪还是融雪，只要 snowMap 非空就必须运行
        if (!snowMap.isEmpty()) {
            animateSnowLayers(world);
        }
        SeasonPerfStats.get().snapshotSizes(geometryCache.size(), snowMap.size(), snowAnimationQueue.size());
    }

    // ====================================================
    // 阶段 1：几何发现（主线程分批运行，仅在玩家移动时运行）
    // ====================================================

    /**
     * 扫描玩家周围的区域，缓存所有可以放置积雪的位置及其属性。
     * 
     * <p>此方法只关心"几何可行性"：哪些位置可以放雪？噪声值是多少？
     * 不应用任何 snowAmount 阈值 —— 阈值留给 {@link #updateCoverageFromCache} 实时处理。
     * 
     * <p>性能优化：
     * <ul>
     *   <li>固定世界坐标的逐列采样，移动只扫描新增范围。</li>
     *   <li>只使用 {@link #findSnowPlacePosition} 查找最顶部位置（避免多层扫描开销）</li>
     * </ul>
     * 
     * @param world 客户端世界
     * @param playerPos 玩家位置（扫描中心）
     */
    private void startGeometryScan(ClientWorld world, BlockPos playerPos) {
        scanWindow.moveTo(playerPos,c->world.getChunkManager().isChunkLoaded(SeasonScanWindow.x(c)>>4,SeasonScanWindow.z(c)>>4));
        var retained = new HashMap<>(geometryCache);
        retained.keySet().removeIf(pos -> !scanWindow.contains(pos) || !scanWindow.wasVisited(pos));
        activeGeometryScan = new GeometryScanState(world, playerPos, retained);
        scanRunning = true;
        LOGGER.debug("[SeasonSnowManager] 开始分批几何扫描，中心 {}", playerPos);
    }

    /** Process pending invalidated columns without recentering or copying the whole cache. */
    private void resumeColumnScan(ClientWorld world, BlockPos center) {
        Map<BlockPos, CachedSnowPos> live = geometryCache;
        if (live.isEmpty()) {
            live = new HashMap<>();
            geometryCache = live;
        } else if (!(live instanceof HashMap)) {
            live = new HashMap<>(live);
            geometryCache = live;
            rebuildGeometryIndex(live);
        }
        activeGeometryScan = new GeometryScanState(world, center, live);
        scanRunning = true;
        coverageNeedsUpdate = true;
    }

    private void rebuildGeometryIndex(Map<BlockPos, CachedSnowPos> cache) {
        clearGeometryIndex();
        for (BlockPos p : cache.keySet()) {
            indexGeometry(p);
        }
    }

    private void cancelGeometryScan() {
        activeGeometryScan = null;
        scanRunning = false;
    }

    private void processGeometryScanBatch(ClientWorld world) {
        GeometryScanState scan = activeGeometryScan;
        if (scan == null) {
            return;
        }
        if (scan.world != world) {
            cancelGeometryScan();
            geometryCacheDirty = true;
            return;
        }

        int processed = 0;
        while (!scan.complete && processed < GEOMETRY_SCAN_COLUMNS_PER_TICK) {
            Long column = scanWindow.poll();
            if (column == null) { scan.complete = true; break; }
            scanGeometryColumn(scan, column);
            processed++;
        }

        if (processed > 0) {
            this.geometryCache = scan.cache;
            this.coverageNeedsUpdate = true;
        }
        if (scan.complete) {
            this.geometryCache = scan.cache;
            this.lastGeometryScanCenter = scan.center;
            this.coverageNeedsUpdate = true;
            this.activeGeometryScan = null;
            this.scanRunning = false;
            rebuildGeometryIndex(scan.cache);
            LOGGER.debug("[SeasonSnowManager] 几何扫描完成，缓存 {} 个位置", scan.cache.size());
        }
    }

    private void scanGeometryColumn(GeometryScanState scan, long column) {
        int wx = SeasonScanWindow.x(column), wz = SeasonScanWindow.z(column);
        if (!scan.world.getChunkManager().isChunkLoaded(wx >> 4, wz >> 4)) return;
        scanWindow.visited(column);

        BlockPos snowPlacePos = findSnowPlacePosition(scan.world, wx, wz);
        if (snowPlacePos == null) {
            return;
        }

        float noiseValue = NoiseField.snowCoverage(snowPlacePos);
        float thicknessNoise = NoiseField.snowThickness(snowPlacePos);
        SnowTargetSampler.SurfaceType surfaceType = classifySurface(scan.world, snowPlacePos);
        SnowRecord owned = snowMap.get(snowPlacePos);
        BlockState originalState = owned != null ? owned.originalState : scan.world.getBlockState(snowPlacePos);

        scan.cache.put(snowPlacePos, new CachedSnowPos(
                snowPlacePos, noiseValue, thicknessNoise, surfaceType, originalState));
        indexGeometry(snowPlacePos);
        SeasonPerfStats.get().scanColumnsProcessed.incrementAndGet();
    }

    // ====================================================
    // 阶段 2：覆盖评估（主线程，每次参数变化时运行）
    // ====================================================

    /**
     * 基于几何缓存和当前季节参数，快速计算积雪覆盖范围和目标层数。
     * 
     * <p>⭐ 这是实现平滑季节过渡的核心：
     * <ul>
     *   <li>autumn→winter：snowAmount 从 0 渐增到 0.8 → 覆盖区域从中心向外逐步扩展</li>
     *   <li>winter→spring：snowAmount 从 0.8 渐减到 0 → 覆盖区域从边缘向内逐步收缩</li>
     * </ul>
     * 
     * <p>纯数学运算，不访问世界方块，成本极低（~1ms for 50K entries）。
     * 
     * @param world 客户端世界（仅用于创建新 SnowRecord 时读取当前方块状态）
     * @param cache 几何缓存（从后台线程获取）
     * @param sample 当前季节采样
     */
    private void updateCoverageFromCache(ClientWorld world, Map<BlockPos, CachedSnowPos> cache, SeasonSample sample) {
        float snowAmount = applyCoverageLimit(sample.snowAmount);
        int snowThickness = sample.snowThickness;
        float snowY = sample.snowlineHeight;

        if (snowAmount <= 0f || snowThickness <= 0) {
            // 无雪 → 所有位置目标设为 0
            for (Map.Entry<BlockPos, SnowRecord> entry : snowMap.entrySet()) {
                SnowRecord rec = entry.getValue();
                setTargetLayers(entry.getKey(), rec, 0);
                rec.meltDelay = 0;
            }
            return;
        }

        int generation = ++coverageGeneration;

        for (CachedSnowPos csp : cache.values()) {
            SnowTargetSampler.SnowTarget target = SnowTargetSampler.sample(
                    csp.pos,
                    sample.snowAmount,
                    snowThickness,
                    snowY,
                    csp.noiseValue,
                    csp.thicknessNoise,
                    csp.surfaceType,
                    true);
            if (!target.present()) {
                continue;
            }

            // 更新或创建 SnowRecord
            SnowRecord rec = snowMap.get(csp.pos);
            if (rec == null) {
                rec = new SnowRecord();
                rec.originalState = csp.originalState;
                try {
                    BlockState currentState = world.getBlockState(csp.pos);
                    if (!SeasonBackend.isVirtual() && currentState.isOf(Blocks.SNOW)) {
                        rec.currentLayers = currentState.get(SnowBlock.LAYERS);
                    } else {
                        rec.currentLayers = 0;
                        if (rec.originalState == null) {
                            rec.originalState = currentState.isOf(Blocks.SNOW)
                                    ? Blocks.AIR.getDefaultState() : currentState;
                        }
                    }
                } catch (Exception e) {
                    rec.currentLayers = 0;
                }
                rec.meltDelay = 0;
                trackSnow(csp.pos, rec);
            }
            rec.singleLayerOnly = csp.surfaceType == SnowTargetSampler.SurfaceType.LEAVES;
            rec.lastCoverageGeneration = generation;
            setTargetLayers(csp.pos, rec, target.targetLayers());
        }

        // 不在活跃集合中的位置 → 设置目标为 0（融雪）
        for (Map.Entry<BlockPos, SnowRecord> entry : snowMap.entrySet()) {
            if (entry.getValue().lastCoverageGeneration != generation) {
                SnowRecord rec = entry.getValue();
                setTargetLayers(entry.getKey(), rec, 0);
                rec.meltDelay = 0;
            }
        }
        reindexSnowColumns();
    }

    private void reindexSnowColumns() {
        snowByColumn.clear();
        for (BlockPos pos : snowMap.keySet()) {
            snowByColumn.computeIfAbsent(columnKey(pos.getX(), pos.getZ()), k -> ConcurrentHashMap.newKeySet())
                    .add(pos);
            sessionTouched.add(pos);
        }
    }

    // ====================================================
    // 动画更新（主线程）
    // ====================================================

    /**
     * DIR-040-03/04: Select up to {@code budget} queued positions in deterministic organic
     * noise-contour order (patch centers first when growing, patch edges first when melting,
     * tie-broken by spatial hash) rather than HashMap bucket order, eliminating linear stripes.
     */
    List<BlockPos> selectOrderedAnimationBatch(Collection<BlockPos> queue, int budget) {
        if (queue == null || queue.isEmpty() || budget <= 0) {
            return List.of();
        }
        List<BlockPos> candidates = new ArrayList<>(queue);
        candidates.sort((a, b) -> {
            SnowRecord ra = snowMap.get(a);
            SnowRecord rb = snowMap.get(b);
            double pa = animationPriority(a, ra);
            double pb = animationPriority(b, rb);
            int cmp = Double.compare(pa, pb);
            if (cmp != 0) {
                return cmp;
            }
            return Long.compare(
                    NoiseField.spatialOrderKey(a.getX(), a.getZ()),
                    NoiseField.spatialOrderKey(b.getX(), b.getZ()));
        });
        return candidates.size() <= budget ? candidates : candidates.subList(0, budget);
    }

    private static double animationPriority(BlockPos pos, SnowRecord rec) {
        float noise = NoiseField.snowCoverage(pos);
        if (rec != null && rec.targetLayers < rec.currentLayers) {
            // Melting: edges (higher noise threshold) melt first, interior melts last.
            return 1.0 - noise;
        }
        // Accumulating: patch interiors (lower noise threshold) appear first, edges expand outward.
        return noise;
    }

    /** Apply the latest timeline target; VIRTUAL updates overlay state only (no snow BlockState writes). */
    private void animateSnowLayers(ClientWorld world) {
        boolean virtual = SeasonBackend.isVirtual();
        int budget = virtual ? MAX_VIRTUAL_ANIMATIONS_PER_TICK : MAX_SNOW_ANIMATIONS_PER_TICK;
        List<BlockPos> batch = selectOrderedAnimationBatch(snowAnimationQueue, budget);
        for (BlockPos pos : batch) {
            snowAnimationQueue.remove(pos);
            SnowRecord rec = snowMap.get(pos);
            if (rec == null) { continue; }
            if (!world.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                untrackSnow(pos); continue;
            }
            BlockState actual = resolveSurfaceBlockState(world, pos);
            sessionTouched.add(pos.toImmutable());

            if (virtual) {
                // Base solid (building) occupies the snow cell → release overlay; rescan finds new roof.
                if (!actual.isAir() && !actual.isOf(Blocks.SNOW)) {
                    untrackSnow(pos);
                    scanWindow.invalidate(pos);
                    coverageNeedsUpdate = true;
                    continue;
                }
                // Only strip world snow we previously placed in LEGACY (sessionSeasonPlaced).
                // VIRTUAL must not delete natural/user snow just because a virtual record exists.
                if (actual.isOf(Blocks.SNOW) && sessionSeasonPlaced.contains(pos)) {
                    applyingSeasonBlocks = true;
                    try {
                        BlockState restore = rec.originalState != null && !rec.originalState.isOf(Blocks.SNOW)
                                ? rec.originalState : Blocks.AIR.getDefaultState();
                        world.setBlockState(pos, restore, 3);
                        SeasonPerfStats.get().worldWrites.incrementAndGet();
                        clearSeasonPlaced(pos);
                    } finally {
                        applyingSeasonBlocks = false;
                    }
                    actual = Blocks.AIR.getDefaultState();
                }
                if (rec.targetLayers == 0) {
                    rec.currentLayers = 0;
                    syncVirtualChunkIndex(pos, rec);
                    untrackSnow(pos);
                } else if (actual.isOf(Blocks.SNOW) && actual.get(SnowBlock.LAYERS) >= rec.targetLayers) {
                    // Natural/user snow is already at least as thick: avoid Z-fighting duplicate overlay.
                    rec.currentLayers = 0;
                    rec.displaced = false;
                    syncVirtualChunkIndex(pos, rec);
                } else if (rec.currentLayers != rec.targetLayers) {
                    // DIR-039-04: advance display thickness toward target.
                    rec.currentLayers = rec.targetLayers;
                    rec.displaced = false;
                    syncVirtualChunkIndex(pos, rec);
                }
                continue;
            }

            // —— LEGACY world-block path ——
            if (actual.isOf(Blocks.SNOW)) {
                int layers = actual.get(SnowBlock.LAYERS);
                if (rec.currentLayers != layers) {
                    rec.currentLayers = layers;
                }
                rec.displaced = false;
            } else if (!actual.isAir()) {
                untrackSnow(pos);
                scanWindow.invalidate(pos);
                coverageNeedsUpdate = true;
                SeasonComposition.diag("snow-release-base", pos, actual, null, null);
                continue;
            } else {
                rec.displaced = true;
                rec.currentLayers = 0;
                if (rec.targetLayers == 0) {
                    untrackSnow(pos);
                    continue;
                }
                rec.displaced = false;
            }
            applyingSeasonBlocks = true;
            try {
                if (rec.targetLayers == 0) {
                    if (actual.isOf(Blocks.SNOW) && (sessionSeasonPlaced.contains(pos) || shouldRestoreOwnedSnow(actual, rec))) {
                        BlockState restore = rec.originalState != null
                                ? rec.originalState : Blocks.AIR.getDefaultState();
                        world.setBlockState(pos, restore, 3);
                        SeasonPerfStats.get().worldWrites.incrementAndGet();
                        SeasonComposition.diag("snow-melt", pos, actual, restore, restore);
                        // Keep sessionSeasonPlaced until restoreAll / external edit so container
                        // visibility can still clear ServerWorld copies (DIR-038 melt regression).
                    }
                    untrackSnow(pos);
                } else if (actual.isAir() || actual.isOf(Blocks.SNOW)) {
                    BlockState snow = Blocks.SNOW.getDefaultState().with(SnowBlock.LAYERS, rec.targetLayers);
                    world.setBlockState(pos, snow, 3);
                    SeasonBackend.noteLegacyWorldOwnership();
                    SeasonPerfStats.get().worldWrites.incrementAndGet();
                    markSeasonPlaced(pos);
                    rec.currentLayers = rec.targetLayers;
                    rec.displaced = false;
                    SeasonComposition.diag("snow-place", pos, actual, snow, snow);
                } else {
                    untrackSnow(pos);
                    continue;
                }
            } finally {
                applyingSeasonBlocks = false;
            }
        }
    }

    public boolean hasPendingWork() {
        boolean desired = currentSample.enabled && currentSample.snowAmount > .01f && currentSample.snowThickness > 0;
        return !snowAnimationQueue.isEmpty()
                || (desired && (geometryCacheDirty || lastGeometryScanCenter == null || scanRunning
                || coverageNeedsUpdate || scanWindow.pending()));
    }

    /**
     * DIR-037-01 pure decision helper for tests: what to do when animating a tracked cell.
     * 0=apply overlay/melt, 1=release (solid base), 2=wait/reactivate on air.
     */
    static int runtimeAction(boolean actualIsSnow, boolean actualIsAir, boolean displaced,
                             int currentLayers, int targetLayers) {
        if (actualIsSnow) {
            return 0;
        }
        if (!actualIsAir) {
            return 1;
        }
        if (targetLayers == 0) {
            return 1; // release empty melted cell
        }
        return 0; // place onto air
    }

    private static class GeometryScanState {
        final ClientWorld world;
        final BlockPos center;
        final Map<BlockPos, CachedSnowPos> cache;
        boolean complete;
        GeometryScanState(ClientWorld world, BlockPos center, Map<BlockPos, CachedSnowPos> retained) {
            this.world=world;
            this.center=new BlockPos(Math.floorDiv(center.getX(),16)*16+8,center.getY(),Math.floorDiv(center.getZ(),16)*16+8);
            this.cache=retained;
        }
    }

    // ====================================================
    // 全局融化
    // ====================================================

    /**
     * 清除所有雪（退出导演模式时调用）。
     * 
     * @param animate 是否使用动画（false = 立即恢复，true = 设置目标为 0 让动画处理）
     */
    private void meltAllSnow() {
        for (var entry : snowMap.entrySet()) setTargetLayers(entry.getKey(), entry.getValue(), 0);
    }

    /**
     * 退出导演模式 / 禁用季节系统时，完全恢复我们修改的所有雪。
     *
     * <p>DIR-040-01：先构建完整且不可变的 {@link SnowRestorePlan}，再分别驱动客户端恢复
     * 与集成服务端恢复。客户端恢复不得从恢复计划中移除任何坐标；幂等的二次空关闭
     * （{@code world == null} 且无新状态）不得取消仍在排队中的服务端恢复任务。
     */
    public void restoreAll(ClientWorld world) {

        // 立即禁用季节采样，避免后续 tick 重新生成雪
        this.currentSample = SeasonSample.disabled();
        this.coverageNeedsUpdate = false;
        this.geometryCacheDirty = false;

        // 清除几何缓存
        this.geometryCache = Collections.emptyMap();
        this.lastGeometryScanCenter = null;
        cancelGeometryScan();
        scanWindow.clear();

        // Unit tests or idempotent second close call with no owner world:
        // NEVER bump purgeToken when nothing needs restoring, otherwise an in-flight
        // integrated-server restore from the first close call would be aborted.
        if (world == null) {
            boolean hadSessionData = !snowMap.isEmpty() || !sessionSeasonPlaced.isEmpty() || !sessionTouched.isEmpty();
            if (hadSessionData) {
                sessionGeneration.incrementAndGet();
                clearSessionStateOnly();
            }
            return;
        }

        boolean virtual = SeasonBackend.isVirtual();
        SnowRestorePlan plan = buildRestorePlan(world.getRegistryKey(), virtual);
        lastRestorePlan = plan;

        // Advance session generation so any future session gets a fresh generation id.
        sessionGeneration.incrementAndGet();

        int clientRestored = 0;
        if (!plan.isEmpty()) {
            long token = purgeToken.incrementAndGet();
            inFlightServerPlans.put(plan.planId(), plan);

            // 1) Client restore — reads immutable plan without mutating it.
            clientRestored = executeRestorePlan(world, plan, false, virtual);
            plan.markClientCompleted(clientRestored);

            // 2) Server restore — receives the EXACT SAME complete immutable plan.
            scheduleIntegratedServerSnowRestore(world, plan, token);
        } else {
            plan.markClientCompleted(0);
            plan.markServerCompleted(0);
        }

        clearSessionStateOnly();

        if (clientRestored > 0) {
            LOGGER.info("[SeasonSnowManager] 已立即清除所有积雪并恢复原始方块，共恢复 {} 个位置 (planId={}, totalEntries={})",
                    clientRestored, plan.planId(), plan.size());
        } else {
            LOGGER.debug("[SeasonSnowManager] 无需恢复积雪 (planId={})", plan.planId());
        }
    }

    /**
     * DIR-040-01: Build an immutable, complete restore plan from LEGACY-placed cells and
     * actively tracked non-virtual cells. {@link #sessionTouched} alone is NEVER included.
     */
    SnowRestorePlan buildRestorePlan(net.minecraft.registry.RegistryKey<net.minecraft.world.World> worldKey,
                                     boolean virtualBackend) {
        long planId = restorePlanSequence.incrementAndGet();
        long gen = sessionGeneration.get();
        Map<BlockPos, SnowRestorePlan.Entry> entries = new LinkedHashMap<>();

        // 1. All cells where LEGACY mode actually wrote Blocks.SNOW this session.
        for (BlockPos rawPos : sessionSeasonPlaced) {
            if (rawPos == null) continue;
            BlockPos pos = rawPos.toImmutable();
            SnowRecord rec = snowMap.get(pos);
            BlockState orig = resolveRecordedOriginal(pos, rec);
            boolean wasAir = orig == null || sessionOriginalWasAir.contains(pos);
            entries.put(pos, new SnowRestorePlan.Entry(
                    pos, orig, wasAir, true, rec != null, rec != null ? rec.currentLayers : 0));
        }

        // 2. All actively tracked cells (only for LEGACY; VIRTUAL never writes real snow).
        if (!virtualBackend) {
            for (Map.Entry<BlockPos, SnowRecord> e : snowMap.entrySet()) {
                BlockPos pos = e.getKey().toImmutable();
                if (entries.containsKey(pos)) {
                    continue;
                }
                SnowRecord rec = e.getValue();
                BlockState orig = resolveRecordedOriginal(pos, rec);
                boolean wasAir = orig == null || sessionOriginalWasAir.contains(pos);
                entries.put(pos, new SnowRestorePlan.Entry(
                        pos, orig, wasAir, false, true, rec != null ? rec.currentLayers : 0));
            }
        }

        return new SnowRestorePlan(planId, gen, worldKey, entries);
    }

    private BlockState resolveRecordedOriginal(BlockPos pos, SnowRecord rec) {
        if (rec != null && rec.originalState != null) {
            return rec.originalState;
        }
        BlockState stored = sessionOriginals.get(pos);
        if (stored != null) {
            return stored;
        }
        return null;
    }

    /**
     * Package/test abstraction for applying a {@link SnowRestorePlan} to any world-like
     * block storage (real ClientWorld, real ServerWorld, or simulated test world).
     */
    interface BlockRestoreTarget {
        boolean isChunkLoaded(int chunkX, int chunkZ);
        BlockState getBlockState(BlockPos pos);
        void setBlockState(BlockPos pos, BlockState state);
    }

    int executeRestorePlan(net.minecraft.world.World world, SnowRestorePlan plan,
                           boolean isServer, boolean virtualBackend) {
        if (world == null || plan == null || plan.isEmpty()) {
            return 0;
        }
        return executeRestorePlan(new BlockRestoreTarget() {
            @Override
            public boolean isChunkLoaded(int chunkX, int chunkZ) {
                return world.getChunkManager().isChunkLoaded(chunkX, chunkZ);
            }

            @Override
            public BlockState getBlockState(BlockPos pos) {
                return world.getBlockState(pos);
            }

            @Override
            public void setBlockState(BlockPos pos, BlockState state) {
                world.setBlockState(pos, state, 3);
            }
        }, plan, isServer, virtualBackend);
    }

    int executeRestorePlan(BlockRestoreTarget target, SnowRestorePlan plan,
                           boolean isServer, boolean virtualBackend) {
        if (target == null || plan == null || plan.isEmpty()) {
            return 0;
        }
        int restored = 0;
        applyingSeasonBlocks = !isServer;
        try {
            for (SnowRestorePlan.Entry entry : plan.entries().values()) {
                BlockPos pos = entry.pos();
                try {
                    if (!target.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                        continue;
                    }
                    // If a newer Director session has already reclaimed this cell, never clobber it.
                    if (isServer && isReclaimedByNewerSession(pos, plan.sessionGeneration())) {
                        continue;
                    }
                    BlockState actual = target.getBlockState(pos);
                    if (!SnowRestorePlan.shouldApplyRestore(actual, entry, virtualBackend)) {
                        continue;
                    }
                    BlockState restoreState = entry.resolvedRestoreState();
                    target.setBlockState(pos, restoreState);
                    SeasonPerfStats.get().worldWrites.incrementAndGet();
                    SeasonComposition.traceWrite(
                            isServer ? "season-server-restore" : "season-client-restore",
                            isServer ? SeasonComposition.Side.SERVER : SeasonComposition.Side.CLIENT,
                            pos,
                            entry.originalState(),
                            actual,
                            restoreState,
                            null,
                            plan.sessionGeneration());
                    restored++;
                } catch (Exception ex) {
                    LOGGER.warn("[SeasonSnowManager] 恢复方块失败 (server={}): {}", isServer, pos, ex);
                }
            }
        } finally {
            if (!isServer) {
                applyingSeasonBlocks = false;
            }
        }
        return restored;
    }

    private boolean isReclaimedByNewerSession(BlockPos pos, long planSessionGeneration) {
        return activeSnowGeneration.get() > planSessionGeneration
                && (snowMap.containsKey(pos) || sessionSeasonPlaced.contains(pos));
    }

    /**
     * Integrated-server execution of the full immutable {@link SnowRestorePlan}.
     * Only aborts if a newer non-empty restore plan superseded this token or world identity
     * no longer matches. Never aborts due to an idempotent {@code restoreAll(null)}.
     */
    private void scheduleIntegratedServerSnowRestore(ClientWorld clientWorld,
                                                     SnowRestorePlan plan,
                                                     long expectedToken) {
        if (clientWorld == null || plan == null || plan.isEmpty()) {
            return;
        }
        net.minecraft.client.MinecraftClient client = net.minecraft.client.MinecraftClient.getInstance();
        if (client == null || client.getServer() == null) {
            inFlightServerPlans.remove(plan.planId());
            return;
        }
        net.minecraft.server.MinecraftServer server = client.getServer();
        net.minecraft.registry.RegistryKey<net.minecraft.world.World> key = plan.worldKey();
        plan.markServerScheduled();
        server.execute(() -> {
            try {
                if (expectedToken != purgeToken.get()) {
                    LOGGER.debug("[SeasonSnowManager] 跳过被更新计划取代的服务端积雪恢复任务 planId={} token={} current={}",
                            plan.planId(), expectedToken, purgeToken.get());
                    return;
                }
                net.minecraft.server.world.ServerWorld serverWorld = server.getWorld(key);
                if (serverWorld == null || !serverWorld.getRegistryKey().equals(key)) {
                    return;
                }
                int cleared = executeRestorePlan(serverWorld, plan, true, false);
                plan.markServerCompleted(cleared);
                if (cleared > 0) {
                    LOGGER.info("[SeasonSnowManager] 已在集成服务端恢复 {} 处 LEGACY 会话积雪 (planId={}, totalEntries={})",
                            cleared, plan.planId(), plan.size());
                }
            } finally {
                inFlightServerPlans.remove(plan.planId());
            }
        });
    }

    /** Package/test helper: clear in-flight plans on test teardown. */
    void clearInFlightServerPlansForTest() {
        inFlightServerPlans.clear();
        lastRestorePlan = null;
    }

    /**
     * Bootstrap-safe generic restore target so unit tests can verify exact client/server
     * state transitions without requiring Fabric's Minecraft registry bootstrap.
     */
    interface StateRestoreTarget<S> {
        boolean isChunkLoaded(int chunkX, int chunkZ);
        S getState(BlockPos pos);
        boolean isSnow(S state);
        S resolveRestoreState(SnowRestorePlan.Entry entry);
        void setState(BlockPos pos, S state);
    }

    <S> int executeRestorePlanGeneric(StateRestoreTarget<S> target, SnowRestorePlan plan,
                                      boolean isServer, boolean virtualBackend) {
        if (target == null || plan == null || plan.isEmpty()) {
            return 0;
        }
        int restored = 0;
        applyingSeasonBlocks = !isServer;
        try {
            for (SnowRestorePlan.Entry entry : plan.entries().values()) {
                BlockPos pos = entry.pos();
                if (!target.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                    continue;
                }
                if (isServer && isReclaimedByNewerSession(pos, plan.sessionGeneration())) {
                    continue;
                }
                S actual = target.getState(pos);
                if (!SnowRestorePlan.shouldApplyRestoreMetadata(target.isSnow(actual), entry, virtualBackend)) {
                    continue;
                }
                S restoreState = target.resolveRestoreState(entry);
                if (Objects.equals(actual, restoreState)) {
                    continue;
                }
                target.setState(pos, restoreState);
                SeasonPerfStats.get().worldWrites.incrementAndGet();
                restored++;
            }
        } finally {
            if (!isServer) {
                applyingSeasonBlocks = false;
            }
        }
        return restored;
    }

    /** Package/test helper: register a plan as in-flight and execute it against a generic test server target. */
    <S> int completeServerRestorePlanGenericForTest(StateRestoreTarget<S> serverTarget, SnowRestorePlan plan) {
        if (plan == null) return 0;
        inFlightServerPlans.put(plan.planId(), plan);
        try {
            int cleared = executeRestorePlanGeneric(serverTarget, plan, true, false);
            plan.markServerCompleted(cleared);
            return cleared;
        } finally {
            inFlightServerPlans.remove(plan.planId());
        }
    }

    /** Package/test helper: register a plan as in-flight without completing it yet. */
    void registerInFlightServerPlanForTest(SnowRestorePlan plan) {
        if (plan != null) {
            inFlightServerPlans.put(plan.planId(), plan);
        }
    }

    /** Package/test helper: register a plan as in-flight and execute it against a test server target. */
    int completeServerRestorePlanForTest(BlockRestoreTarget serverTarget, SnowRestorePlan plan) {
        if (plan == null) return 0;
        inFlightServerPlans.put(plan.planId(), plan);
        try {
            int cleared = executeRestorePlan(serverTarget, plan, true, false);
            plan.markServerCompleted(cleared);
            return cleared;
        } finally {
            inFlightServerPlans.remove(plan.planId());
        }
    }

    private void clearSessionStateOnly() {
        snowMap.clear();
        snowByColumn.clear();
        snowAnimationQueue.clear();
        clearGeometryIndex();
        virtualByChunk.clear();
        dirtyVirtualChunks.clear();
        sessionTouched.clear();
        sessionOriginals.clear();
        sessionOriginalWasAir.clear();
        sessionSeasonPlaced.clear();
        bumpSnowDataVersion();
        SeasonOverlayRenderer.get().invalidateCache();
    }

    // ====================================================
    // 主线程任务执行
    // ====================================================

    /**
     * 将任务加入主线程队列。
     */
    /**
     * 将覆盖度限制在安全范围内，保证即便参数为 1 也会保留少量未覆盖区域。
     */
    private float applyCoverageLimit(float coverage) {
        if (coverage <= 0f) {
            return 0f;
        }
        return Math.min(MAX_EFFECTIVE_COVERAGE, Math.min(1f, coverage));
    }

    /**
     * 根据基准厚度和位置噪声计算目标雪层数，并可选强制为单层。
     */
    /**
     * DIR-040-04: Classify the supporting surface below {@code snowPos} for natural thickness & edge behavior.
     */
    private BlockState resolveSurfaceBlockState(ClientWorld world, BlockPos pos) {
        if (SeasonBackend.isVirtual()) {
            return com.director.core.container.visibility.BlockVisualStateManager.getInstance()
                    .resolveEffectiveVisualBlockState(world, pos);
        }
        return world.getBlockState(pos);
    }

    private SnowTargetSampler.SurfaceType classifySurface(ClientWorld world, BlockPos snowPos) {
        if (world == null || snowPos == null) {
            return SnowTargetSampler.SurfaceType.SOLID_FLAT;
        }
        BlockState below = resolveSurfaceBlockState(world, snowPos.down());
        Block block = below.getBlock();
        if (block instanceof LeavesBlock) {
            return SnowTargetSampler.SurfaceType.LEAVES;
        }
        if (block instanceof net.minecraft.block.StairsBlock
                || block instanceof net.minecraft.block.SlabBlock) {
            return SnowTargetSampler.SurfaceType.SLOPE_OR_STAIR;
        }
        return SnowTargetSampler.SurfaceType.SOLID_FLAT;
    }

    // ====================================================
    // 工具方法
    // ====================================================

    /**
     * 寻找可以放置积雪的位置（符合Minecraft原版逻辑）。
     * 积雪可以放置在：
     * 1. 固体方块上（如草方块、石头等）
     * 2. 某些透明方块上（如树叶、玻璃等），如果这些方块支持积雪
     * 3. 不能放置在空气、水、岩浆等上
     * 
     * <p>修改：现在会检查所有可以放置积雪的方块，而不仅仅是顶部。
     * 只要方块能放置积雪，并且方块上面是空气或雪，就会返回该位置。
     * 
     * @return 可以放置积雪的位置（雪层的位置），如果找不到则返回null
     */
    private BlockPos findSnowPlacePosition(ClientWorld world, int x, int z) {
        try {
            // 使用 Minecraft 1.21.4 的 API：getTopPosition() 作为起始点，同时覆盖虚拟容器方块最高 Y（导出期真实世界冻结）
            BlockPos topPos = world.getTopPosition(Heightmap.Type.WORLD_SURFACE, new BlockPos(x, 0, z));
            int virtualTopY = SeasonBackend.isVirtual()
                    ? com.director.core.container.visibility.BlockVisualStateManager.getInstance()
                            .maxRenderEntryYInColumn(world.getRegistryKey(), x, z)
                    : Integer.MIN_VALUE;
            int baseStartY = Math.max(topPos.getY() + 10, virtualTopY == Integer.MIN_VALUE ? Integer.MIN_VALUE : virtualTopY + 1);
            int startY = Math.min(baseStartY, world.getTopYInclusive()); // 从顶部向下检查，允许检查上方10格与虚拟建筑顶面
            int endY = Math.max(world.getBottomY(), -64);

            BlockPos.Mutable mutable = new BlockPos.Mutable(x, startY, z);

            // 从顶部向下查找暴露在天空下的最顶层可积雪表面（遇到屋顶/流体/非空气顶面立即停止，避免建筑内部积雪）
            for (int y = startY; y >= endY; y--) {
                mutable.setY(y);
                BlockState state = resolveSurfaceBlockState(world, mutable);

                // 跳过空气和雪本身
                if (state.isAir() || state.isOf(Blocks.SNOW)) {
                    continue;
                }

                // DIR-041-05: VIRTUAL 结冰水面可作为积雪的逻辑支撑面（不在真实世界写冰块或雪层）。
                // 未结冰的流体/天然冰面直接停止，不向水下或室内穿透。
                if (state.getBlock() instanceof FluidBlock) {
                    if (SeasonBackend.isVirtual() && WaterFreezeManager.get().isVirtualIceAt(mutable)) {
                        BlockPos abovePos = mutable.up();
                        BlockState aboveState = resolveSurfaceBlockState(world, abovePos);
                        if (aboveState.isAir() || aboveState.isOf(Blocks.SNOW)) {
                            return abovePos.toImmutable();
                        }
                    }
                    return null;
                }
                if (state.isOf(Blocks.ICE) || state.isOf(Blocks.FROSTED_ICE)) {
                    return null;
                }

                // 检查这个方块是否可以放置积雪
                if (!canPlaceSnowOn(state, world, mutable)) {
                    // 任何实体/有碰撞箱的屋顶阻挡物均阻断天空，不向建筑内部穿透
                    if (state.isSolidBlock(world, mutable) || !state.getCollisionShape(world, mutable).isEmpty()) {
                        return null;
                    }
                    // 细小植物等：不在此放置积雪，同时也不在其下方叠加覆盖植物
                    return null;
                }

                // 检查上方是否可以放置积雪（必须是空气或雪）
                BlockPos abovePos = mutable.up();
                BlockState aboveState = resolveSurfaceBlockState(world, abovePos);
                if (!aboveState.isAir() && !aboveState.isOf(Blocks.SNOW)) {
                    // 上方已被非空气/非雪方块占据，下方属于被遮挡区域，直接停止
                    return null;
                }

                // 找到可以放置积雪的位置，返回积雪应该放置的位置（上方）
                return abovePos.toImmutable();
            }

            return null;
        } catch (Exception e) {
            LOGGER.warn("[SeasonSnowManager] 查找积雪放置位置失败 ({}, {})", x, z, e);
            return null;
        }
    }

    /**
     * 检查方块是否可以放置积雪（符合Minecraft原版逻辑）。
     * 
     * <p>规则：
     * <ul>
     *   <li>✅ 实体方块（草方块、石头、建筑方块等）可以放置积雪</li>
     *   <li>✅ 某些透明方块（如树叶、玻璃等）可以放置积雪</li>
     *   <li>❌ 植物方块（如竹子、草、花等）不能放置积雪（太细）</li>
     *   <li>❌ 流体、空气、雪本身不能放置积雪</li>
     *   <li>❌ 冰面（ICE、FROSTED_ICE）不能放置积雪</li>
     * </ul>
     * 
     * @param state 方块状态
     * @param world 世界
     * @param pos 方块位置
     * @return 是否可以放置积雪
     */
    private boolean canPlaceSnowOn(BlockState state, ClientWorld world, BlockPos pos) {
        // 不能是空气
        if (state.isAir()) {
            return false;
        }

        // 不能是流体
        if (state.getBlock() instanceof FluidBlock) {
            return false;
        }

        // 不能是雪本身
        if (state.isOf(Blocks.SNOW)) {
            return false;
        }

        // ⭐ 不能是冰面（ICE、FROSTED_ICE）
        if (state.isOf(Blocks.ICE) || state.isOf(Blocks.FROSTED_ICE)) {
            return false;
        }

        // 排除植物方块（如竹子、草、花等），因为它们太细，不适合放置积雪
        Block block = state.getBlock();
        if (block instanceof PlantBlock) {
            return false;
        }
        
        // 特别排除竹子（BambooBlock）
        if (block == Blocks.BAMBOO) {
            return false;
        }
        
        // 排除其他细小的植物方块（如草、花、蕨类等）
        // 这些方块通常不是固体，但有碰撞箱，我们需要排除它们
        // 注意：Blocks.GRASS_BLOCK 是草方块（实体方块），应该允许放置积雪
        // 这里排除的是植物（如高草、花等）
        if (block == Blocks.FERN || 
            block == Blocks.LARGE_FERN ||
            block == Blocks.TALL_GRASS ||
            block == Blocks.DANDELION ||
            block == Blocks.POPPY ||
            block == Blocks.BLUE_ORCHID ||
            block == Blocks.ALLIUM ||
            block == Blocks.AZURE_BLUET ||
            block == Blocks.RED_TULIP ||
            block == Blocks.ORANGE_TULIP ||
            block == Blocks.WHITE_TULIP ||
            block == Blocks.PINK_TULIP ||
            block == Blocks.OXEYE_DAISY ||
            block == Blocks.CORNFLOWER ||
            block == Blocks.LILY_OF_THE_VALLEY ||
            block == Blocks.SUNFLOWER ||
            block == Blocks.LILAC ||
            block == Blocks.ROSE_BUSH ||
            block == Blocks.PEONY) {
            return false;
        }

        // 固体方块可以放置积雪（草方块、石头、建筑方块等）
        if (state.isSolidBlock(world, pos)) {
            return true;
        }

        // 某些透明方块也可以放置积雪（如树叶、玻璃等）
        // 这些方块有碰撞箱，可以支撑积雪
        // 但我们已经排除了植物方块，所以这里主要是树叶、玻璃等
        return !state.getCollisionShape(world, pos).isEmpty();
    }


    // ====================================================
    // 可选：在世界卸载时关闭线程
    // ====================================================

    /**
     * 关闭工作线程（在世界卸载时调用，可选）。
     */
    public void shutdown() {
        restoreAll(ownerWorld);
        ownerWorld = null;
    }

    private void setTargetLayers(BlockPos pos, SnowRecord rec, int targetLayers) {
        if (pos == null || rec == null) {
            return;
        }
        int clampedTarget = Math.max(0, Math.min(MAX_LAYERS, targetLayers));
        if (rec.targetLayers != clampedTarget) {
            rec.targetLayers = clampedTarget;
        }
        if (rec.currentLayers != rec.targetLayers) {
            snowAnimationQueue.add(pos);
        } else {
            snowAnimationQueue.remove(pos);
        }
    }
}
