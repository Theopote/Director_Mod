package com.director.season;

import com.director.core.container.BlockStore;
import com.director.core.container.Container;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.SnowBlock;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * DIR-037 / DIR-040-02: Unified composition boundary between Minecraft real world,
 * container base blocks, and temporary seasonal overlays (snow/ice).
 *
 * <p>Semantics:
 * <ul>
 *   <li>Real world base block: vanilla terrain, buildings, and natural/user snow.</li>
 *   <li>Container effective block: the building block owned by a container snapshot.</li>
 *   <li>Seasonal temporary overlay: non-destructive visual snow/ice owned by Director.</li>
 *   <li>User permanent edit: always wins over temporary overlays.</li>
 * </ul>
 */
public final class SeasonComposition {
    private static final Logger LOGGER = LoggerFactory.getLogger(SeasonComposition.class);

    public enum Side {
        CLIENT,
        SERVER,
        UNKNOWN
    }

    public enum OwnershipState {
        NONE,
        ACTIVE_SNOW,
        LEGACY_PLACED,
        IN_FLIGHT_RESTORE,
        OVERLAY_PROVENANCE,
        ACTIVE_ICE
    }

    /**
     * DIR-040-02: Distinguishes new temporary snow, historically polluted snapshots,
     * and legitimate natural/user snow.
     */
    public enum SnowCategory {
        /** Not a snow block. */
        NON_SNOW,
        /** Category A: temporary seasonal snow from the current Director session. */
        NEW_SESSION_TEMPORARY,
        /** Category B: snow found in a container snapshot with no current-session provenance (requires audit/confirmation). */
        HISTORICAL_POLLUTION_CANDIDATE,
        /** Category C: natural or user-placed snow baseline — must be preserved. */
        NATURAL_OR_USER_SNOW
    }

    public record BlockWriteTrace(
            BlockPos pos,
            String source,
            Side side,
            BlockState originalState,
            BlockState currentState,
            BlockState targetState,
            UUID containerId,
            OwnershipState seasonOwnership,
            long sessionId,
            float timelineTime) {}

    public record ContainerSnowAudit(
            UUID containerId,
            String containerName,
            List<BlockPos> newSessionTemporary,
            List<BlockPos> historicalCandidates,
            List<BlockPos> naturalOrUserSnow,
            int singleLayerCount,
            int multiLayerCount) {

        public int totalSnowEntries() {
            return newSessionTemporary.size() + historicalCandidates.size() + naturalOrUserSnow.size();
        }

        public List<BlockPos> cleanablePositions() {
            if (newSessionTemporary.isEmpty() && historicalCandidates.isEmpty()) {
                return List.of();
            }
            List<BlockPos> all = new ArrayList<>(newSessionTemporary.size() + historicalCandidates.size());
            all.addAll(newSessionTemporary);
            all.addAll(historicalCandidates);
            return Collections.unmodifiableList(all);
        }
    }

    private static final int DEFAULT_DIAG_BUDGET = 64;
    private static final int MAX_TRACE_BUFFER = 256;

    private static volatile boolean diagnosticsEnabled = false;
    private static volatile BlockPos watchPos;
    private static volatile int diagBudget = DEFAULT_DIAG_BUDGET;
    private static final Deque<BlockWriteTrace> traceBuffer = new ArrayDeque<>(MAX_TRACE_BUFFER);

    private SeasonComposition() {}

    public static void setDiagnosticsEnabled(boolean enabled) {
        diagnosticsEnabled = enabled;
        if (enabled) {
            diagBudget = DEFAULT_DIAG_BUDGET;
        } else {
            watchPos = null;
            diagBudget = DEFAULT_DIAG_BUDGET;
            synchronized (traceBuffer) {
                traceBuffer.clear();
            }
        }
    }

    public static void setDiagnosticsBudget(int budget) {
        diagBudget = Math.max(0, Math.min(4096, budget));
    }

    public static void watch(BlockPos pos) {
        watchPos = pos == null ? null : pos.toImmutable();
        diagBudget = DEFAULT_DIAG_BUDGET;
        diagnosticsEnabled = watchPos != null;
    }

    public static boolean diagnosticsEnabled() {
        return diagnosticsEnabled;
    }

    public static List<BlockWriteTrace> recentTraces() {
        synchronized (traceBuffer) {
            return List.copyOf(traceBuffer);
        }
    }

    public static void clearTraces() {
        synchronized (traceBuffer) {
            traceBuffer.clear();
        }
    }

    /** True when season currently tracks this cell as temporary snow. */
    public static boolean ownsSnow(BlockPos pos) {
        return pos != null && SeasonSnowManager.get().ownsPosition(pos);
    }

    /**
     * DIR-038-01: true if season touched this cell during the current Director session,
     * even after melt removed active ownership — used to keep temporary snow out of snapshots.
     */
    public static boolean wasSeasonSnow(BlockPos pos) {
        return pos != null && (SeasonSnowManager.get().wasTouchedThisSession(pos)
                || SeasonSnowManager.get().hasInFlightServerRestore(pos));
    }

    public static OwnershipState ownershipState(BlockPos pos) {
        if (pos == null) {
            return OwnershipState.NONE;
        }
        SeasonSnowManager snow = SeasonSnowManager.get();
        if (snow.ownsPosition(pos)) {
            return OwnershipState.ACTIVE_SNOW;
        }
        if (snow.hasInFlightServerRestore(pos)) {
            return OwnershipState.IN_FLIGHT_RESTORE;
        }
        if (snow.seasonPlacedWorldSnow(pos)) {
            return OwnershipState.LEGACY_PLACED;
        }
        if (snow.isSeasonOverlayProvenance(pos)) {
            return OwnershipState.OVERLAY_PROVENANCE;
        }
        if (ownsIce(pos)) {
            return OwnershipState.ACTIVE_ICE;
        }
        return OwnershipState.NONE;
    }

    /**
     * Reject container restore of {@link Blocks#SNOW} only when provenance says this cell is a
     * Director season overlay (active ownership, LEGACY placed, in-flight server restore, or
     * overlay-on-air/non-snow baseline).
     * Natural snow, user-placed snow, and designed snow in snapshots must still restore.
     */
    public static boolean rejectSnowAsContainerBase(BlockPos pos, BlockState desired) {
        if (pos == null || desired == null || !isSnowState(desired)) {
            return false;
        }
        return SeasonSnowManager.get().shouldRejectSnowRestore(pos);
    }

    /** Test helper: reject decision without BlockState bootstrap. */
    static boolean rejectSnowRestoreDecision(boolean ownsSnow, boolean seasonOverlayProvenance) {
        return ownsSnow || seasonOverlayProvenance;
    }

    /** True when season currently tracks this cell as temporary ice. */
    public static boolean ownsIce(BlockPos pos) {
        return pos != null && WaterFreezeManager.get().ownsPosition(pos);
    }

    public static boolean ownsOverlay(BlockPos pos) {
        return ownsSnow(pos) || ownsIce(pos);
    }

    /**
     * True when the world currently holds temporary seasonal snow on a cell that had an AIR
     * baseline (so container timeline preparation must not mistake it for a visible container block).
     */
    public static boolean isTemporarySeasonSnowOnAir(BlockPos pos, BlockState worldState) {
        if (pos == null || worldState == null || !isSnowState(worldState)) {
            return false;
        }
        if (!rejectSnowAsContainerBase(pos, worldState)) {
            return false;
        }
        BlockState baseline = SeasonSnowManager.get().sessionOriginalState(pos);
        return baseline == null || baseline.isAir();
    }

    /**
     * Unified base-block resolution for container snapshot capture (creation, live intake,
     * hide-capture, WorldSnapshotManager). Never bakes season-owned temporary overlays.
     * Natural / user snow & ice (not season-owned) are preserved unchanged.
     */
    public static BlockState baseStateForCapture(World world, BlockPos pos, BlockState current) {
        return baseStateForCapture(world, pos, current, null, Side.UNKNOWN);
    }

    public static BlockState baseStateForCapture(World world, BlockPos pos, BlockState current,
                                                 UUID containerId, Side side) {
        if (pos == null || current == null) {
            return current;
        }
        if (isSnowState(current) && SeasonSnowManager.get().shouldRejectSnowRestore(pos)) {
            BlockState base = resolveSnowBaseline(pos);
            traceWrite("capture-snow", side, pos, base, current, base, containerId,
                    SeasonSnowManager.get().sessionGeneration());
            return base;
        }
        if (ownsIce(pos) && current.isOf(Blocks.ICE)) {
            BlockState original = WaterFreezeManager.get().sessionOriginalState(pos);
            BlockState base = original != null ? original : Blocks.WATER.getDefaultState();
            traceWrite("capture-ice", side, pos, original, current, base, containerId,
                    SeasonSnowManager.get().sessionGeneration());
            return base;
        }
        return current;
    }

    /**
     * Unified base-block resolution for container persistence (containers.dat save).
     * Ensures temporary seasonal snow from the current session is never serialized as container data.
     */
    public static BlockState baseStateForPersistence(BlockPos pos, BlockState storedState, UUID containerId) {
        if (pos == null || storedState == null) {
            return storedState;
        }
        if (isSnowState(storedState) && SeasonSnowManager.get().shouldRejectSnowRestore(pos)) {
            BlockState base = resolveSnowBaseline(pos);
            traceWrite("persist-sanitize-snow", Side.SERVER, pos, base, storedState, base, containerId,
                    SeasonSnowManager.get().sessionGeneration());
            return base;
        }
        if (ownsIce(pos) && storedState.isOf(Blocks.ICE)) {
            BlockState original = WaterFreezeManager.get().sessionOriginalState(pos);
            return original != null ? original : Blocks.WATER.getDefaultState();
        }
        return storedState;
    }

    /**
     * Resolves the recorded non-overlay baseline for a snow position.
     * Preserves natural/user snow baseline if one was recorded; otherwise resolves to AIR or solid baseline.
     */
    public static BlockState resolveSnowBaseline(BlockPos pos) {
        BlockState original = SeasonSnowManager.get().sessionOriginalState(pos);
        if (original != null && !original.isAir()) {
            return original;
        }
        return Blocks.AIR.getDefaultState();
    }

    /**
     * Categorizes a snow entry inside a container snapshot to distinguish:
     * A) New session temporary snow (auto-repaired)
     * B) Historical pollution candidate from an older version (audit / user-confirmed cleanup only)
     * C) Natural or user-placed snow (preserved)
     */
    public static SnowCategory classifyContainerBlock(BlockPos pos, BlockState state) {
        if (pos == null || state == null || !isSnowState(state)) {
            return SnowCategory.NON_SNOW;
        }
        SeasonSnowManager snow = SeasonSnowManager.get();
        BlockState baseline = snow.sessionOriginalState(pos);
        boolean baselineIsSnow = baseline != null && isSnowState(baseline);
        return classifySnowProvenance(pos, true, baselineIsSnow);
    }

    /** Bootstrap-safe classification helper shared by live BlockState and unit tests. */
    static SnowCategory classifySnowProvenance(BlockPos pos, boolean isSnow, boolean recordedBaselineIsSnow) {
        if (pos == null || !isSnow) {
            return SnowCategory.NON_SNOW;
        }
        SeasonSnowManager snow = SeasonSnowManager.get();
        if (recordedBaselineIsSnow) {
            return SnowCategory.NATURAL_OR_USER_SNOW;
        }
        if (snow.shouldRejectSnowRestore(pos)) {
            return SnowCategory.NEW_SESSION_TEMPORARY;
        }
        if (snow.wasTouchedThisSession(pos)) {
            return SnowCategory.NATURAL_OR_USER_SNOW;
        }
        return SnowCategory.HISTORICAL_POLLUTION_CANDIDATE;
    }

    /**
     * Non-destructive audit of a container's BlockStore for snow entries.
     * Never mutates the container or world.
     */
    public static ContainerSnowAudit auditContainerSnow(Container container) {
        if (container == null) {
            return new ContainerSnowAudit(null, "", List.of(), List.of(), List.of(), 0, 0);
        }
        List<BlockPos> newTemp = new ArrayList<>();
        List<BlockPos> historical = new ArrayList<>();
        List<BlockPos> natural = new ArrayList<>();
        int singleLayer = 0;
        int multiLayer = 0;
        for (var e : container.getBlockStore().raw().entrySet()) {
            BlockPos pos = e.getKey();
            BlockStore.Entry entry = e.getValue();
            if (pos == null || entry == null || entry.state == null || !isSnowState(entry.state)) {
                continue;
            }
            int layers = 1;
            try {
                if (entry.state.contains(SnowBlock.LAYERS)) {
                    layers = entry.state.get(SnowBlock.LAYERS);
                }
            } catch (Exception ignored) {
                layers = 1;
            }
            if (layers > 1) {
                multiLayer++;
            } else {
                singleLayer++;
            }
            switch (classifyContainerBlock(pos, entry.state)) {
                case NEW_SESSION_TEMPORARY -> newTemp.add(pos.toImmutable());
                case HISTORICAL_POLLUTION_CANDIDATE -> historical.add(pos.toImmutable());
                case NATURAL_OR_USER_SNOW -> natural.add(pos.toImmutable());
                case NON_SNOW -> {}
            }
        }
        return new ContainerSnowAudit(
                container.getId(),
                container.getName(),
                Collections.unmodifiableList(newTemp),
                Collections.unmodifiableList(historical),
                Collections.unmodifiableList(natural),
                singleLayer,
                multiLayer);
    }

    /**
     * Targeted, explicit cleanup for user-confirmed historical snow pollution inside a container.
     * Removes confirmed snow coordinates from both the container's geometry and its BlockStore
     * (never blanket-deletes natural snow baselines or non-snow blocks).
     *
     * @return list of cleaned positions
     */
    public static List<BlockPos> cleanConfirmedHistoricalSnow(Container container, Set<BlockPos> confirmedPositions) {
        if (container == null || confirmedPositions == null || confirmedPositions.isEmpty()) {
            return List.of();
        }
        BlockStore store = container.getBlockStore();
        List<BlockPos> cleaned = new ArrayList<>();
        for (BlockPos pos : confirmedPositions) {
            if (pos == null) continue;
            BlockStore.Entry entry = store.get(pos);
            if (entry == null || entry.state == null || !isSnowState(entry.state)) {
                continue;
            }
            if (classifyContainerBlock(pos, entry.state) == SnowCategory.NATURAL_OR_USER_SNOW) {
                continue;
            }
            BlockPos immutable = pos.toImmutable();
            store.remove(immutable);
            cleaned.add(immutable);
            traceWrite("historical-snow-clean", Side.SERVER, immutable, entry.state, entry.state,
                    Blocks.AIR.getDefaultState(), container.getId(),
                    SeasonSnowManager.get().sessionGeneration());
        }
        for (BlockPos pos : cleaned) {
            container.removeBlock(pos);
        }
        return Collections.unmodifiableList(cleaned);
    }

    /**
     * Container restore: desired base is satisfied if world already matches, or only differs by
     * a season-owned overlay that must not force a container rewrite loop.
     */
    public static boolean baseSatisfied(BlockPos pos, BlockState desiredBase, BlockState actual) {
        if (desiredBase == null || actual == null) {
            return false;
        }
        if (desiredBase.equals(actual)) {
            return true;
        }
        // Season snow sits in a cell whose container base is typically AIR (above a solid).
        // Only while actively owned — after melt, wasSeasonSnow alone must NOT skip clearing leftover snow.
        if (desiredBase.isAir() && isSnowState(actual) && ownsSnow(pos)) {
            return true;
        }
        // Season ice overlays water that the container expects.
        if (desiredBase.isOf(Blocks.WATER) && actual.isOf(Blocks.ICE) && ownsIce(pos)) {
            return true;
        }
        return false;
    }

    /**
     * After container successfully writes a base block, ask season to re-evaluate the column.
     * Must only enqueue — container visibility runs on the server thread; season maps/caches
     * are client-thread state. Direct invalidate here caused ConcurrentModificationException.
     */
    public static void notifyBaseBlockCommitted(BlockPos pos) {
        notifyBaseBlockCommitted(pos, null, Side.SERVER, null, null);
    }

    public static void notifyBaseBlockCommitted(BlockPos pos, UUID containerId, Side side,
                                                BlockState before, BlockState after) {
        if (pos == null) {
            return;
        }
        SeasonWorldEffects.noteExternalBlockWrite(pos);
        traceWrite("base-committed", side, pos, null, before, after, containerId,
                SeasonSnowManager.get().sessionGeneration());
    }

    static boolean isSnowState(BlockState state) {
        return state != null && state.getBlock() instanceof SnowBlock;
    }

    static void diag(String source, BlockPos pos, BlockState before, BlockState desired, BlockState after) {
        traceWrite(source, Side.CLIENT, pos, SeasonSnowManager.get().sessionOriginalState(pos),
                before, desired != null ? desired : after, null, SeasonSnowManager.get().sessionGeneration());
    }

    /**
     * Optional, bounded block-level write tracing (disabled by default).
     */
    public static void traceWrite(String source,
                                  Side side,
                                  BlockPos pos,
                                  BlockState originalState,
                                  BlockState currentState,
                                  BlockState targetState,
                                  UUID containerId,
                                  long sessionId) {
        if (!diagnosticsEnabled || diagBudget <= 0) {
            return;
        }
        if (watchPos != null && (pos == null || !watchPos.equals(pos))) {
            return;
        }
        diagBudget--;
        OwnershipState ownership = ownershipState(pos);
        float t = timelineTime();
        BlockWriteTrace trace = new BlockWriteTrace(
                pos == null ? null : pos.toImmutable(),
                source,
                side == null ? Side.UNKNOWN : side,
                originalState,
                currentState,
                targetState,
                containerId,
                ownership,
                sessionId,
                t);
        synchronized (traceBuffer) {
            if (traceBuffer.size() >= MAX_TRACE_BUFFER) {
                traceBuffer.removeFirst();
            }
            traceBuffer.addLast(trace);
        }
        LOGGER.info(
                "[SeasonComposition] src={} side={} session={} t={} container={} pos={} orig={} cur={} target={} ownership={}",
                source, side, sessionId, t, containerId, pos, originalState, currentState, targetState, ownership);
    }

    private static float timelineTime() {
        try {
            var model = com.director.timeline.playback.TimelinePlaybackSampler.resolveModel();
            return model == null ? Float.NaN : model.getCurrentTime();
        } catch (Exception e) {
            return Float.NaN;
        }
    }
}
