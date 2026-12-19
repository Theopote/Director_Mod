package com.director.season;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.registry.RegistryKey;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * DIR-040-01: Immutable, self-contained restore plan shared independently by client and
 * integrated-server snow cleanup. Client execution never mutates or consumes entries needed
 * by the server restore task.
 */
public final class SnowRestorePlan {

    /**
     * Per-cell restore specification capturing baseline, ownership and LEGACY write proof.
     */
    public record Entry(
            BlockPos pos,
            BlockState originalState,
            boolean originalWasAir,
            boolean seasonPlaced,
            boolean activeTracked,
            int lastKnownLayers) {

        public Entry {
            pos = Objects.requireNonNull(pos, "pos").toImmutable();
        }

        /**
         * Resolves the safe BlockState to write when restoring this cell.
         * Never replaces natural/user snow with air if the recorded baseline was snow.
         */
        public BlockState resolvedRestoreState() {
            return resolvedRestoreState(Blocks.AIR.getDefaultState());
        }

        public BlockState resolvedRestoreState(BlockState airFallback) {
            if (originalState != null) {
                return originalState;
            }
            return airFallback;
        }

        public boolean hasNaturalSnowBaseline() {
            return isSnowState(originalState);
        }
    }

    private final long planId;
    private final long sessionGeneration;
    private final RegistryKey<World> worldKey;
    private final Map<BlockPos, Entry> entries;
    private final AtomicBoolean clientCompleted = new AtomicBoolean(false);
    private final AtomicBoolean serverScheduled = new AtomicBoolean(false);
    private final AtomicBoolean serverCompleted = new AtomicBoolean(false);
    private final AtomicInteger clientRestoredCount = new AtomicInteger(0);
    private final AtomicInteger serverRestoredCount = new AtomicInteger(0);

    public SnowRestorePlan(long planId,
                           long sessionGeneration,
                           RegistryKey<World> worldKey,
                           Map<BlockPos, Entry> entries) {
        this.planId = planId;
        this.sessionGeneration = sessionGeneration;
        this.worldKey = worldKey;
        if (entries == null || entries.isEmpty()) {
            this.entries = Map.of();
        } else {
            Map<BlockPos, Entry> copy = new LinkedHashMap<>(entries.size());
            for (Map.Entry<BlockPos, Entry> e : entries.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    copy.put(e.getKey().toImmutable(), e.getValue());
                }
            }
            this.entries = Collections.unmodifiableMap(copy);
        }
    }

    public long planId() {
        return planId;
    }

    public long sessionGeneration() {
        return sessionGeneration;
    }

    public RegistryKey<World> worldKey() {
        return worldKey;
    }

    public Map<BlockPos, Entry> entries() {
        return entries;
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public int size() {
        return entries.size();
    }

    public boolean contains(BlockPos pos) {
        return pos != null && entries.containsKey(pos);
    }

    public Entry get(BlockPos pos) {
        return pos == null ? null : entries.get(pos);
    }

    public boolean isClientCompleted() {
        return clientCompleted.get();
    }

    public boolean isServerScheduled() {
        return serverScheduled.get();
    }

    public boolean isServerCompleted() {
        return serverCompleted.get();
    }

    public int clientRestoredCount() {
        return clientRestoredCount.get();
    }

    public int serverRestoredCount() {
        return serverRestoredCount.get();
    }

    public void markClientCompleted(int restored) {
        clientRestoredCount.set(Math.max(0, restored));
        clientCompleted.set(true);
    }

    public void markServerScheduled() {
        serverScheduled.set(true);
    }

    public void markServerCompleted(int restored) {
        serverRestoredCount.set(Math.max(0, restored));
        serverCompleted.set(true);
    }

    public static boolean isSnowState(BlockState state) {
        return state != null && state.getBlock() instanceof net.minecraft.block.SnowBlock;
    }

    /**
     * Pure validation rule used before restoring a block on either client or server:
     * only restore when the world currently holds {@link Blocks#SNOW} and the entry has
     * LEGACY placement proof or active non-virtual ownership. Never overwrite user edits
     * (stone, wood, etc.) and never wipe natural snow to air when baseline was snow.
     */
    public static boolean shouldApplyRestore(BlockState currentWorldState, Entry entry, boolean virtualBackend) {
        if (currentWorldState == null || entry == null) {
            return false;
        }
        if (!isSnowState(currentWorldState)) {
            return false;
        }
        if (!shouldApplyRestoreMetadata(true, entry, virtualBackend)) {
            return false;
        }
        BlockState target = entry.resolvedRestoreState();
        // If baseline was already the exact same snow state, no write is needed.
        return !currentWorldState.equals(target);
    }

    /**
     * Bootstrap-safe metadata decision for unit tests without Minecraft registry bootstrap.
     */
    public static boolean shouldApplyRestoreMetadata(boolean currentIsSnow, Entry entry, boolean virtualBackend) {
        if (!currentIsSnow || entry == null) {
            return false;
        }
        if (virtualBackend && !entry.seasonPlaced()) {
            return false;
        }
        return entry.seasonPlaced() || entry.activeTracked();
    }
}
