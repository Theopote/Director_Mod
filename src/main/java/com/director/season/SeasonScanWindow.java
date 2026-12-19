package com.director.season;

import net.minecraft.util.math.BlockPos;
import java.util.*;
import java.util.function.LongPredicate;

/**
 * Bounded rolling column cache: recentering keeps visited overlap and queues only missing columns.
 *
 * <p>DIR-040-03/04: Pending columns are ordered in broad distance shells with deterministic
 * spatial-hash interleaving rather than linear square-ring perimeters, preventing carpet-like
 * rectangular band sweeps during initial geometry discovery.
 */
final class SeasonScanWindow {
    private static final int SHELL_WIDTH = 16;

    private final int radius;
    private final Set<Long> visited = new HashSet<>();
    private final ArrayDeque<Long> pending = new ArrayDeque<>();
    private final Set<Long> pendingSet = new HashSet<>();
    private int x, z;
    private boolean initialized;

    SeasonScanWindow(int radius) {
        this.radius = radius;
    }

    static long column(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    static int x(long column) {
        return (int) (column >> 32);
    }

    static int z(long column) {
        return (int) column;
    }

    boolean contains(int wx, int wz) {
        return initialized && Math.abs((long) wx - x) <= radius && Math.abs((long) wz - z) <= radius;
    }

    boolean contains(BlockPos pos) {
        return contains(pos.getX(), pos.getZ());
    }

    void moveTo(BlockPos pos, LongPredicate loaded) {
        x = Math.floorDiv(pos.getX(), 16) * 16 + 8;
        z = Math.floorDiv(pos.getZ(), 16) * 16 + 8;
        initialized = true;
        visited.removeIf(c -> !contains(x(c), z(c)) || !loaded.test(c));
        pending.clear();
        pendingSet.clear();

        int shellCount = (radius / SHELL_WIDTH) + 1;
        @SuppressWarnings("unchecked")
        List<Long>[] shells = new List[shellCount];
        for (int i = 0; i < shellCount; i++) {
            shells[i] = new ArrayList<>();
        }

        for (int wx = x - radius; wx <= x + radius; wx++) {
            for (int wz = z - radius; wz <= z + radius; wz++) {
                long c = column(wx, wz);
                if (visited.contains(c) || !loaded.test(c)) {
                    continue;
                }
                int chebyshev = Math.max(Math.abs(wx - x), Math.abs(wz - z));
                int shell = Math.min(shellCount - 1, chebyshev / SHELL_WIDTH);
                shells[shell].add(c);
            }
        }

        // Deterministically interleave columns inside each shell using world spatial hash
        // so batched discovery spreads evenly across the scene instead of sweeping linear bands.
        Comparator<Long> spatialComparator = Comparator.comparingLong(
                c -> NoiseField.spatialOrderKey(x(c), z(c)));
        for (List<Long> shell : shells) {
            if (shell.isEmpty()) {
                continue;
            }
            shell.sort(spatialComparator);
            for (long c : shell) {
                pending.addLast(c);
                pendingSet.add(c);
            }
        }
    }

    boolean wasVisited(BlockPos pos) {
        return visited.contains(column(pos.getX(), pos.getZ()));
    }

    /** Drop visited so the column is rediscovered; re-queue if still inside the window. */
    void invalidate(BlockPos pos) {
        long c = column(pos.getX(), pos.getZ());
        visited.remove(c);
        if (initialized && contains(pos.getX(), pos.getZ()) && pendingSet.add(c)) {
            pending.addFirst(c);
        }
    }

    Long poll() {
        Long c = pending.poll();
        if (c != null) {
            pendingSet.remove(c);
        }
        return c;
    }

    void visited(long column) {
        visited.add(column);
    }

    boolean pending() {
        return !pending.isEmpty();
    }

    void clear() {
        visited.clear();
        pending.clear();
        pendingSet.clear();
        initialized = false;
    }
}
