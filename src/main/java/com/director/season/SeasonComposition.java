package com.director.season;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.SnowBlock;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * DIR-037: lightweight composition between container base blocks and season overlays.
 * Container owns base world state; season owns temporary snow/ice on top of that base.
 * Does not rewrite the block animation engine.
 */
public final class SeasonComposition {
    private static final Logger LOGGER = LoggerFactory.getLogger(SeasonComposition.class);
    private static volatile boolean diagnosticsEnabled;
    private static volatile BlockPos watchPos;
    private static int diagBudget = 32;

    private SeasonComposition() {}

    public static void setDiagnosticsEnabled(boolean enabled) {
        diagnosticsEnabled = enabled;
        if (!enabled) {
            watchPos = null;
            diagBudget = 32;
        }
    }

    public static void watch(BlockPos pos) {
        watchPos = pos == null ? null : pos.toImmutable();
        diagBudget = 64;
        diagnosticsEnabled = watchPos != null;
    }

    public static boolean diagnosticsEnabled() {
        return diagnosticsEnabled;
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
        return pos != null && SeasonSnowManager.get().wasTouchedThisSession(pos);
    }

    /**
     * Reject container restore of {@link Blocks#SNOW} only when provenance says this cell is a
     * Director season overlay (active ownership or overlay-on-air/non-snow baseline).
     * Natural snow, user-placed snow, and designed snow in snapshots must still restore.
     */
    public static boolean rejectSnowAsContainerBase(BlockPos pos, BlockState desired) {
        if (pos == null || desired == null || !desired.isOf(Blocks.SNOW)) {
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
     * Capture base state for container snapshots: never bake season-owned temporary overlays.
     * Natural / user snow & ice (not season-owned) are preserved unchanged.
     */
    public static BlockState baseStateForCapture(World world, BlockPos pos, BlockState current) {
        if (world == null || pos == null || current == null) {
            return current;
        }
        if (current.isOf(Blocks.SNOW) && (ownsSnow(pos) || wasSeasonSnow(pos))) {
            BlockState original = SeasonSnowManager.get().sessionOriginalState(pos);
            BlockState base;
            if (original != null && original.isOf(Blocks.SNOW)) {
                // Natural / user baseline snow — keep it in the container snapshot.
                base = original;
            } else if (original != null && !original.isAir()) {
                base = original;
            } else {
                // Season overlay on air (or unknown air baseline).
                base = Blocks.AIR.getDefaultState();
            }
            diag("capture-snow", pos, current, base, null);
            return base;
        }
        if (ownsIce(pos) && current.isOf(Blocks.ICE)) {
            BlockState original = WaterFreezeManager.get().sessionOriginalState(pos);
            BlockState base = original != null ? original : Blocks.WATER.getDefaultState();
            diag("capture-ice", pos, current, base, null);
            return base;
        }
        return current;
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
        if (desiredBase.isAir() && actual.isOf(Blocks.SNOW) && ownsSnow(pos)) {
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
        if (pos == null) {
            return;
        }
        SeasonWorldEffects.noteExternalBlockWrite(pos);
        diag("base-committed", pos, null, null, null);
    }

    static void diag(String source, BlockPos pos, BlockState before, BlockState desired, BlockState after) {
        if (!diagnosticsEnabled || diagBudget <= 0) {
            return;
        }
        if (watchPos != null && (pos == null || !watchPos.equals(pos))) {
            return;
        }
        diagBudget--;
        SeasonSnowManager.SnowRecordDiag snow = SeasonSnowManager.get().diag(pos);
        LOGGER.info(
                "[SeasonComposition] src={} t={} pos={} before={} desired={} after={} snow(orig={},cur={},tgt={},displaced={}) iceOwned={}",
                source,
                timelineTime(),
                pos,
                before,
                desired,
                after,
                snow == null ? null : snow.original(),
                snow == null ? -1 : snow.currentLayers(),
                snow == null ? -1 : snow.targetLayers(),
                snow != null && snow.displaced(),
                ownsIce(pos));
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
