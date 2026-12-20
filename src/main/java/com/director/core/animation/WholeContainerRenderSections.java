package com.director.core.animation;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkSectionPos;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongPredicate;

/**
 * Render-thread section handoff queue with per-section generation readiness tracking.
 *
 * <p>Tracks both pending rebuild requests and uploaded generations so callers can distinguish:
 * <ul>
 *   <li>request submitted (in {@code pending}, {@code uploadedGen < requestedGen})</li>
 *   <li>rebuilt and uploaded to GPU ({@code uploadedGen >= requestedGen}, not in {@code pending})</li>
 * </ul>
 * Only suppression transitions request rebuilds, never ordinary animation frames.</p>
 */
public final class WholeContainerRenderSections {
    private static final WholeContainerRenderSections INSTANCE = new WholeContainerRenderSections();
    private static final int MAX_TRACKED_GENERATIONS = 8192;
    /**
     * Minimum frames and wall-clock time to bridge Sodium's async chunk mesh + Iris shadow rebuild
     * so newly landed blocks never blink blank between virtual overlay exit and GPU mesh upload.
     * Measuring only frame count fails at 60–120 FPS (3 frames = 25–50ms < Sodium worker rebuild latency).
     */
    private static final int SODIUM_UPLOAD_GRACE_FRAMES = 4;
    private static final long SODIUM_UPLOAD_GRACE_NANOS = 250_000_000L;
    private static final boolean SODIUM_LOADED = detectSodium();

    @FunctionalInterface
    public interface SectionRebuildCallback {
        void schedule(int sectionX, int sectionY, int sectionZ);
    }

    private record SodiumGrace(long untilFrame, long untilNanos, long createdNanos, long lastRefreshNanos) {
        boolean expired(long frameIndex, long nowNanos) {
            return frameIndex >= untilFrame && nowNanos >= untilNanos;
        }
    }

    /** Throttled handoff diagnostics (DIR-058-02 / DIR-061-09). */
    public record Diagnostics(
            boolean sodiumMode, int pendingCount, int maxPendingObserved,
            long totalRequests, long sodiumGraceRefreshes, long sodiumGraceExpirations,
            double maxSodiumGraceHoldMs,
            double maxSingleHandoffGraceMs,
            long sodiumDirtyQueuedTotal, long sodiumDirtySubmittedTotal,
            int sodiumDirtyPendingCount, long sodiumDirtyScheduleFailures,
            double maxSodiumDirtyDrainMs, double oldestSodiumDirtyWaitMs) {}

    private static boolean detectSodium() {
        try {
            return net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private Object world;
    private long generation;
    private long renderFrameIndex;
    private long totalRequests, sodiumGraceRefreshes, sodiumGraceExpirations;
    private long sodiumDirtyQueuedTotal, sodiumDirtySubmittedTotal, sodiumDirtyScheduleFailures;
    private int maxPendingObserved;
    private double maxSodiumGraceHoldMs, maxSingleHandoffGraceMs, maxSodiumDirtyDrainMs;
    private final Set<Long> pending = new LinkedHashSet<>();
    private final Map<Long, Long> requestedGeneration = new HashMap<>();
    private final Map<Long, Long> uploadedGeneration = new HashMap<>();
    private final Map<Long, SodiumGrace> sodiumGraceUntilFrame = new HashMap<>();
    /** Coalesced chunk sections whose suppression changed under Sodium and must be marked dirty (value = first-queued nanos). */
    private final Map<Long, Long> pendingSodiumDirtySections = new java.util.LinkedHashMap<>();
    private Boolean sodiumModeOverride;

    public static WholeContainerRenderSections getInstance() { return INSTANCE; }

    public synchronized boolean isSodiumMode() {
        return sodiumModeOverride != null ? sodiumModeOverride : SODIUM_LOADED;
    }

    /** Test-only seam to exercise Sodium dirty-section scheduling without Sodium installed. */
    public synchronized void setSodiumModeOverrideForTest(Boolean override) {
        this.sodiumModeOverride = override;
    }

    public synchronized Diagnostics diagnostics(Object currentWorld) {
        switchWorld(currentWorld);
        int currentPending = pendingCount(currentWorld);
        double oldestWaitMs = 0.0;
        if (!pendingSodiumDirtySections.isEmpty()) {
            long now = System.nanoTime();
            long oldestNanos = Long.MAX_VALUE;
            for (long ts : pendingSodiumDirtySections.values()) {
                if (ts < oldestNanos) oldestNanos = ts;
            }
            if (oldestNanos < now) {
                oldestWaitMs = (now - oldestNanos) / 1_000_000.0;
            }
        }
        return new Diagnostics(isSodiumMode(), currentPending, maxPendingObserved,
                totalRequests, sodiumGraceRefreshes, sodiumGraceExpirations,
                maxSodiumGraceHoldMs, maxSingleHandoffGraceMs,
                sodiumDirtyQueuedTotal, sodiumDirtySubmittedTotal,
                pendingSodiumDirtySections.size(), sodiumDirtyScheduleFailures,
                maxSodiumDirtyDrainMs, oldestWaitMs);
    }

    public synchronized void onRenderFrame(Object currentWorld) {
        switchWorld(currentWorld);
        renderFrameIndex++;
        pruneExpiredSodiumGrace(System.nanoTime());
    }

    private void pruneExpiredSodiumGrace(long now) {
        if (sodiumGraceUntilFrame.isEmpty()) return;
        var it = sodiumGraceUntilFrame.values().iterator();
        while (it.hasNext()) {
            SodiumGrace grace = it.next();
            if (grace.expired(renderFrameIndex, now)) {
                double cumulativeHoldMs = (now - grace.createdNanos()) / 1_000_000.0;
                double singleWaitMs = (now - grace.lastRefreshNanos()) / 1_000_000.0;
                if (cumulativeHoldMs > maxSodiumGraceHoldMs) maxSodiumGraceHoldMs = cumulativeHoldMs;
                if (singleWaitMs > maxSingleHandoffGraceMs) maxSingleHandoffGraceMs = singleWaitMs;
                sodiumGraceExpirations++;
                it.remove();
            }
        }
    }

    public synchronized void request(Object currentWorld, BlockPos pos) {
        switchWorld(currentWorld);
        if (currentWorld == null || pos == null) return;
        totalRequests++;
        if (isSodiumMode()) {
            long key = ChunkSectionPos.asLong(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
            long now = System.nanoTime();
            SodiumGrace prev = sodiumGraceUntilFrame.get(key);
            long created = prev != null ? prev.createdNanos() : now;
            if (prev != null) sodiumGraceRefreshes++;
            sodiumGraceUntilFrame.put(key, new SodiumGrace(
                    renderFrameIndex + SODIUM_UPLOAD_GRACE_FRAMES,
                    now + SODIUM_UPLOAD_GRACE_NANOS,
                    created,
                    now));
            // Also dirty 1-block boundary neighbor sections so BlockOcclusionCache re-evaluates exposed faces.
            int x = pos.getX() >> 4, y = pos.getY() >> 4, z = pos.getZ() >> 4;
            for (int sx = x - ((pos.getX() & 15) == 0 ? 1 : 0);
                    sx <= x + ((pos.getX() & 15) == 15 ? 1 : 0); sx++)
                for (int sy = y - ((pos.getY() & 15) == 0 ? 1 : 0);
                        sy <= y + ((pos.getY() & 15) == 15 ? 1 : 0); sy++)
                    for (int sz = z - ((pos.getZ() & 15) == 0 ? 1 : 0);
                            sz <= z + ((pos.getZ() & 15) == 15 ? 1 : 0); sz++) {
                        sodiumDirtyQueuedTotal++;
                        pendingSodiumDirtySections.putIfAbsent(ChunkSectionPos.asLong(sx, sy, sz), now);
                    }
            if (sodiumGraceUntilFrame.size() > maxPendingObserved) {
                maxPendingObserved = sodiumGraceUntilFrame.size();
            }
            return;
        }
        long gen = ++generation;
        int x = pos.getX() >> 4, y = pos.getY() >> 4, z = pos.getZ() >> 4;
        for (int sx = x - ((pos.getX() & 15) == 0 ? 1 : 0);
                sx <= x + ((pos.getX() & 15) == 15 ? 1 : 0); sx++)
            for (int sy = y - ((pos.getY() & 15) == 0 ? 1 : 0);
                    sy <= y + ((pos.getY() & 15) == 15 ? 1 : 0); sy++)
                for (int sz = z - ((pos.getZ() & 15) == 0 ? 1 : 0);
                        sz <= z + ((pos.getZ() & 15) == 15 ? 1 : 0); sz++) {
                    long key = ChunkSectionPos.asLong(sx, sy, sz);
                    pending.add(key);
                    requestedGeneration.put(key, gen);
                }
        pruneSettledGenerationsIfNeeded();
    }

    public synchronized void requestSection(Object currentWorld, long sectionKey) {
        switchWorld(currentWorld);
        if (currentWorld == null) return;
        long gen = ++generation;
        pending.add(sectionKey);
        requestedGeneration.put(sectionKey, gen);
        pruneSettledGenerationsIfNeeded();
    }

    public synchronized boolean isSectionPending(Object currentWorld, long sectionKey) {
        switchWorld(currentWorld);
        if (currentWorld == null) return false;
        if (isSodiumMode()) {
            SodiumGrace grace = sodiumGraceUntilFrame.get(sectionKey);
            return grace != null && !grace.expired(renderFrameIndex, System.nanoTime());
        }
        if (pending.contains(sectionKey)) return true;
        Long req = requestedGeneration.get(sectionKey);
        if (req == null) return false;
        return uploadedGeneration.getOrDefault(sectionKey, 0L) < req;
    }

    public boolean isBlockSectionPending(Object currentWorld, BlockPos pos) {
        if (currentWorld == null || pos == null) return false;
        long key = ChunkSectionPos.asLong(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
        return isSectionPending(currentWorld, key);
    }

    public synchronized long requestedGeneration(Object currentWorld, long sectionKey) {
        switchWorld(currentWorld);
        return requestedGeneration.getOrDefault(sectionKey, 0L);
    }

    public synchronized long uploadedGeneration(Object currentWorld, long sectionKey) {
        switchWorld(currentWorld);
        return uploadedGeneration.getOrDefault(sectionKey, 0L);
    }

    public synchronized Set<Long> take(Object currentWorld) {
        switchWorld(currentWorld);
        var result = Set.copyOf(pending);
        for (long key : result) {
            long req = requestedGeneration.getOrDefault(key, 0L);
            if (req > 0L) {
                uploadedGeneration.put(key, req);
            }
        }
        pending.clear();
        return result;
    }

    /** A failed/unavailable rebuild stays queued. Budgets never discard unprocessed sections. */
    public int drain(Object currentWorld, int maxSections, long deadlineNanos, LongPredicate rebuild) {
        return drainAndUpload(currentWorld, maxSections, deadlineNanos, rebuild, null);
    }

    /**
     * Drains up to {@code maxSections} within {@code deadlineNanos}, runs {@code uploadAction},
     * and only marks sections as uploaded AFTER {@code uploadAction} completes. If a newer
     * request arrived for a section during rebuild/upload, that section stays pending.
     */
    public int drainAndUpload(Object currentWorld, int maxSections, long deadlineNanos,
                              LongPredicate rebuild, Runnable uploadAction) {
        List<long[]> batch;
        synchronized (this) {
            switchWorld(currentWorld);
            if (pending.isEmpty() || maxSections <= 0) {
                return 0;
            }
            batch = new ArrayList<>(Math.min(maxSections, pending.size()));
            var iterator = pending.iterator();
            while (iterator.hasNext() && batch.size() < maxSections) {
                long section = iterator.next();
                long reqGen = requestedGeneration.getOrDefault(section, 0L);
                batch.add(new long[]{section, reqGen});
            }
        }

        List<long[]> rebuilt = new ArrayList<>(batch.size());
        int attempted = 0;
        for (long[] item : batch) {
            if (System.nanoTime() >= deadlineNanos) {
                break;
            }
            attempted++;
            if (rebuild.test(item[0])) {
                rebuilt.add(item);
            }
        }

        if (!rebuilt.isEmpty() && uploadAction != null) {
            uploadAction.run();
        }

        if (!rebuilt.isEmpty()) {
            synchronized (this) {
                if (world != currentWorld) {
                    return attempted;
                }
                for (long[] item : rebuilt) {
                    long section = item[0];
                    long builtGen = item[1];
                    long currentReq = requestedGeneration.getOrDefault(section, 0L);
                    long prevUploaded = uploadedGeneration.getOrDefault(section, 0L);
                    if (builtGen > prevUploaded) {
                        uploadedGeneration.put(section, builtGen);
                    }
                    // Only remove from pending if no newer request invalidated this section in the meantime.
                    if (currentReq <= builtGen) {
                        pending.remove(section);
                    }
                }
                pruneSettledGenerationsIfNeeded();
            }
        }
        return attempted;
    }

    /**
     * Drains deduplicated dirty sections queued by suppression transitions under Sodium and invokes
     * {@code callback} (outside the lock) so {@code WorldRenderer.scheduleChunkRender} triggers
     * immediate Sodium section remeshing even during non-destructive {@code EXPORT}.
     *
     * <p>DIR-061-09: Exception-safe — if {@code callback.schedule} throws midway, the failed section
     * and all remaining unsubmitted sections are re-queued so no dirty section is silently lost.</p>
     */
    public int drainSodiumDirtySections(Object currentWorld, SectionRebuildCallback callback) {
        List<Map.Entry<Long, Long>> toSchedule;
        synchronized (this) {
            switchWorld(currentWorld);
            if (pendingSodiumDirtySections.isEmpty() || callback == null) {
                return 0;
            }
            toSchedule = new ArrayList<>(pendingSodiumDirtySections.entrySet());
            pendingSodiumDirtySections.clear();
        }
        long started = System.nanoTime();
        int submitted = 0;
        try {
            for (var entry : toSchedule) {
                long sectionKey = entry.getKey();
                callback.schedule(
                        ChunkSectionPos.unpackX(sectionKey),
                        ChunkSectionPos.unpackY(sectionKey),
                        ChunkSectionPos.unpackZ(sectionKey));
                submitted++;
            }
        } catch (Throwable failure) {
            synchronized (this) {
                if (world == currentWorld) {
                    sodiumDirtyScheduleFailures++;
                    for (int i = submitted; i < toSchedule.size(); i++) {
                        var unsubmitted = toSchedule.get(i);
                        pendingSodiumDirtySections.putIfAbsent(unsubmitted.getKey(), unsubmitted.getValue());
                    }
                }
            }
            throw failure;
        } finally {
            double drainMs = (System.nanoTime() - started) / 1_000_000.0;
            synchronized (this) {
                if (world == currentWorld) {
                    sodiumDirtySubmittedTotal += submitted;
                    if (drainMs > maxSodiumDirtyDrainMs) maxSodiumDirtyDrainMs = drainMs;
                }
            }
        }
        return submitted;
    }

    public synchronized int pendingCount(Object currentWorld) {
        switchWorld(currentWorld);
        if (isSodiumMode()) {
            pruneExpiredSodiumGrace(System.nanoTime());
            return Math.max(sodiumGraceUntilFrame.size(), pendingSodiumDirtySections.size());
        }
        return pending.size();
    }

    public synchronized int trackedGenerationCount() {
        return requestedGeneration.size();
    }

    public synchronized void reset(Object nextWorld) {
        pending.clear();
        requestedGeneration.clear();
        uploadedGeneration.clear();
        sodiumGraceUntilFrame.clear();
        pendingSodiumDirtySections.clear();
        totalRequests = sodiumGraceRefreshes = sodiumGraceExpirations = 0L;
        sodiumDirtyQueuedTotal = sodiumDirtySubmittedTotal = sodiumDirtyScheduleFailures = 0L;
        maxPendingObserved = 0;
        maxSodiumGraceHoldMs = maxSingleHandoffGraceMs = maxSodiumDirtyDrainMs = 0.0;
        world = nextWorld;
    }

    private void switchWorld(Object currentWorld) {
        if (world != currentWorld) {
            pending.clear();
            requestedGeneration.clear();
            uploadedGeneration.clear();
            sodiumGraceUntilFrame.clear();
        pendingSodiumDirtySections.clear();
            totalRequests = sodiumGraceRefreshes = sodiumGraceExpirations = 0L;
            maxPendingObserved = 0;
            maxSodiumGraceHoldMs = 0.0;
            world = currentWorld;
        }
    }

    private void pruneSettledGenerationsIfNeeded() {
        if (requestedGeneration.size() <= MAX_TRACKED_GENERATIONS) {
            return;
        }
        var it = requestedGeneration.entrySet().iterator();
        while (it.hasNext() && requestedGeneration.size() > MAX_TRACKED_GENERATIONS / 2) {
            var entry = it.next();
            long key = entry.getKey();
            if (!pending.contains(key) && uploadedGeneration.getOrDefault(key, 0L) >= entry.getValue()) {
                it.remove();
                uploadedGeneration.remove(key);
            }
        }
    }
}
