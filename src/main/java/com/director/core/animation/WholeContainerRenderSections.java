package com.director.core.animation;

import com.director.compat.SodiumRenderCompatState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkSectionPos;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongPredicate;

/**
 * Render-thread section handoff coordinator with per-section generation readiness tracking,
 * bounded dirty-section scheduling budgets, and optional Sodium 0.7.3 GPU upload confirmation
 * (Phase 2.6.5.3-B.3-B, DIR-062-02 through DIR-062-11).
 *
 * <p>Unifies Vanilla and Sodium paths around explicit monotonic generations:
 * {@code requestedGen -> submittedGen -> inFlight(submitFrame -> meshGen) -> readyGen}.
 * When Sodium upload-ack hooks ({@code RenderSectionManager#createRebuildTask} +
 * {@code RenderSection#setLastUploadFrame}) are active, readiness is confirmed by actual GPU
 * upload + {@code updateSectionInfo} completion; otherwise it safely degrades to the 4-frame /
 * 250ms estimated grace window and reports {@code estimatedReadyCount} separately from
 * {@code uploadAcknowledgements}.</p>
 */
public final class WholeContainerRenderSections {
    private static final WholeContainerRenderSections INSTANCE = new WholeContainerRenderSections();
    private static final int MAX_TRACKED_GENERATIONS = 8192;
    private static final int MAX_INFLIGHT_TASKS_PER_SECTION = 8;

    /** Estimated-ready fallback grace window when Sodium upload-ack hook is unavailable. */
    private static final int SODIUM_UPLOAD_GRACE_FRAMES = 4;
    private static final long SODIUM_UPLOAD_GRACE_NANOS = 250_000_000L;
    /** Safety timeout when upload-ack IS active so a far-culled section can never deadlock handoff. */
    private static final long SODIUM_ACK_SAFETY_TIMEOUT_NANOS = 1_500_000_000L;
    /** Default bounded per-frame Sodium dirty scheduling budget (DIR-062-02). */
    public static final int DEFAULT_SODIUM_DIRTY_MAX_SECTIONS_PREVIEW = 16;
    public static final int DEFAULT_SODIUM_DIRTY_MAX_SECTIONS_EXPORT = 32;
    public static final long DEFAULT_SODIUM_DIRTY_BUDGET_NANOS = 2_000_000L;
    private static final long ANTI_STARVATION_NANOS = 150_000_000L;
    private static final int NEAR_CAMERA_SECTION_DIST_SQ = 25;

    private static final boolean SODIUM_LOADED = detectSodium();

    @FunctionalInterface
    public interface SectionRebuildCallback {
        void schedule(int sectionX, int sectionY, int sectionZ);
    }

    @FunctionalInterface
    public interface PrioritySectionRebuildCallback {
        void schedule(int sectionX, int sectionY, int sectionZ, boolean important);
    }

    private static final class SodiumSectionState {
        long requestedGen;
        long submittedGen;
        long readyGen;
        long firstRequestedNanos;
        long lastRequestedNanos;
        long lastSubmittedNanos;
        long graceUntilFrame;
        long graceUntilNanos;
        boolean dirtyQueued;
        long dirtyQueuedNanos;
        boolean dirtyExportPriority;
        final LinkedHashMap<Integer, Long> inFlightTaskGenByFrame = new LinkedHashMap<>(4);

        boolean isPending() {
            return dirtyQueued || readyGen < requestedGen;
        }

        boolean isInFlight() {
            return !dirtyQueued && submittedGen >= requestedGen && readyGen < requestedGen;
        }

        boolean graceExpired(long frameIndex, long nowNanos) {
            return frameIndex >= graceUntilFrame && nowNanos >= graceUntilNanos;
        }
    }

    /** Full B.3-B handoff and scheduling diagnostics (DIR-062-11). */
    public record Diagnostics(
            boolean sodiumMode,
            boolean uploadAckActive,
            long sessionEpoch,
            int pendingCount,
            int maxPendingObserved,
            long totalRequests,
            long sodiumGraceRefreshes,
            long sodiumGraceExpirations,
            double maxSodiumGraceHoldMs,
            double maxSingleHandoffGraceMs,
            long sodiumDirtyQueuedTotal,
            long sodiumDirtyCoalescedTotal,
            long sodiumDirtySubmittedTotal,
            int sodiumDirtyPendingCount,
            int inFlightSections,
            int readySections,
            long staleResultsDiscarded,
            long uploadAcknowledgements,
            long estimatedReadyCount,
            long schedulingBudgetExhausted,
            long sodiumDirtyScheduleFailures,
            double maxSodiumDirtyDrainMs,
            double oldestSodiumDirtyWaitMs,
            double maxMeshReadyLatencyMs,
            double exportSceneWaitMs,
            long handoffTimeouts) {}

    private static boolean detectSodium() {
        try {
            return net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private Object world;
    private long sessionEpoch = 1L;
    private long generation;
    private long renderFrameIndex;
    private long totalRequests, sodiumGraceRefreshes, sodiumGraceExpirations;
    private long sodiumDirtyQueuedTotal, sodiumDirtyCoalescedTotal, sodiumDirtySubmittedTotal, sodiumDirtyScheduleFailures;
    private long staleResultsDiscarded, uploadAcknowledgements, estimatedReadyCount;
    private long schedulingBudgetExhausted, handoffTimeouts;
    private int maxPendingObserved;
    private double maxSodiumGraceHoldMs, maxSingleHandoffGraceMs, maxSodiumDirtyDrainMs;
    private double maxMeshReadyLatencyMs, maxExportSceneWaitMs;

    // Vanilla path state
    private final Set<Long> pending = new LinkedHashSet<>();
    private final Map<Long, Long> requestedGeneration = new HashMap<>();
    private final Map<Long, Long> uploadedGeneration = new HashMap<>();

    // Sodium path state (unified generation + coalesced dirty queue)
    private final Map<Long, SodiumSectionState> sodiumSections = new HashMap<>();
    private final LinkedHashSet<Long> pendingSodiumDirtySections = new LinkedHashSet<>();

    private Boolean sodiumModeOverride;
    private Boolean uploadAckOverrideForTest;
    private long ackSafetyTimeoutNanos = SODIUM_ACK_SAFETY_TIMEOUT_NANOS;

    public static WholeContainerRenderSections getInstance() { return INSTANCE; }

    public synchronized boolean isSodiumMode() {
        return sodiumModeOverride != null ? sodiumModeOverride : SODIUM_LOADED;
    }

    public synchronized boolean isUploadAckActive() {
        if (uploadAckOverrideForTest != null) {
            return uploadAckOverrideForTest;
        }
        return SodiumRenderCompatState.isRealUploadAckAvailable();
    }

    /** Test-only seam to exercise Sodium dirty-section scheduling without Sodium installed. */
    public synchronized void setSodiumModeOverrideForTest(Boolean override) {
        this.sodiumModeOverride = override;
    }

    /** Test-only seam to test real upload-ack vs estimated-ready fallback deterministically. */
    public synchronized void setUploadAckOverrideForTest(Boolean override) {
        this.uploadAckOverrideForTest = override;
    }

    /** Test-only seam to test safety timeout recovery without sleeping. */
    public synchronized void setAckSafetyTimeoutNanosForTest(long timeoutNanos) {
        this.ackSafetyTimeoutNanos = timeoutNanos > 0 ? timeoutNanos : SODIUM_ACK_SAFETY_TIMEOUT_NANOS;
    }

    /** Bumps Director session epoch on close/reopen so stale async callbacks are ignored (DIR-062-04/09). */
    public synchronized void advanceSessionEpoch() {
        sessionEpoch++;
        pending.clear();
        requestedGeneration.clear();
        uploadedGeneration.clear();
        sodiumSections.clear();
        pendingSodiumDirtySections.clear();
    }

    public synchronized void recordExportSceneWaitMs(double waitMs) {
        if (waitMs > maxExportSceneWaitMs) {
            maxExportSceneWaitMs = waitMs;
        }
    }

    public synchronized Diagnostics diagnostics(Object currentWorld) {
        switchWorld(currentWorld);
        int currentPending = pendingCount(currentWorld);
        long now = System.nanoTime();
        double oldestWaitMs = 0.0;
        int inFlight = 0;
        int ready = 0;
        for (SodiumSectionState st : sodiumSections.values()) {
            if (st.dirtyQueued && st.dirtyQueuedNanos > 0 && st.dirtyQueuedNanos < now) {
                double w = (now - st.dirtyQueuedNanos) / 1_000_000.0;
                if (w > oldestWaitMs) oldestWaitMs = w;
            }
            if (st.isInFlight()) inFlight++;
            else if (!st.isPending() && st.readyGen > 0) ready++;
        }
        return new Diagnostics(
                isSodiumMode(),
                isUploadAckActive(),
                sessionEpoch,
                currentPending,
                maxPendingObserved,
                totalRequests,
                sodiumGraceRefreshes,
                sodiumGraceExpirations,
                maxSodiumGraceHoldMs,
                maxSingleHandoffGraceMs,
                sodiumDirtyQueuedTotal,
                sodiumDirtyCoalescedTotal,
                sodiumDirtySubmittedTotal,
                pendingSodiumDirtySections.size(),
                inFlight,
                ready,
                staleResultsDiscarded,
                uploadAcknowledgements,
                estimatedReadyCount,
                schedulingBudgetExhausted,
                sodiumDirtyScheduleFailures,
                maxSodiumDirtyDrainMs,
                oldestWaitMs,
                maxMeshReadyLatencyMs,
                maxExportSceneWaitMs,
                handoffTimeouts);
    }

    public synchronized void onRenderFrame(Object currentWorld) {
        switchWorld(currentWorld);
        renderFrameIndex++;
        pruneSettledAndExpiredSodium(System.nanoTime());
    }

    private void pruneSettledAndExpiredSodium(long now) {
        if (sodiumSections.isEmpty()) return;
        boolean ackActive = isUploadAckActive();
        for (SodiumSectionState st : sodiumSections.values()) {
            if (!st.isInFlight()) {
                continue;
            }
            if (!ackActive) {
                if (st.graceExpired(renderFrameIndex, now)) {
                    completeSodiumEstimated(st, now, false);
                }
            } else if (st.lastSubmittedNanos > 0 && (now - st.lastSubmittedNanos) >= ackSafetyTimeoutNanos) {
                completeSodiumEstimated(st, now, true);
            }
        }
        pruneSettledSodiumSectionsIfNeeded();
    }

    private void completeSodiumEstimated(SodiumSectionState st, long now, boolean timeout) {
        st.readyGen = Math.max(st.readyGen, st.submittedGen);
        st.inFlightTaskGenByFrame.clear();
        double cumulativeHoldMs = (now - st.firstRequestedNanos) / 1_000_000.0;
        double singleWaitMs = (now - st.lastRequestedNanos) / 1_000_000.0;
        if (cumulativeHoldMs > maxSodiumGraceHoldMs) maxSodiumGraceHoldMs = cumulativeHoldMs;
        if (singleWaitMs > maxSingleHandoffGraceMs) maxSingleHandoffGraceMs = singleWaitMs;
        sodiumGraceExpirations++;
        estimatedReadyCount++;
        if (timeout) {
            handoffTimeouts++;
        }
    }

    public synchronized void request(Object currentWorld, BlockPos pos) {
        request(currentWorld, pos, false);
    }

    public synchronized void request(Object currentWorld, BlockPos pos, boolean exportPriority) {
        switchWorld(currentWorld);
        if (currentWorld == null || pos == null) return;
        totalRequests++;
        long gen = ++generation;
        if (isSodiumMode()) {
            long now = System.nanoTime();
            int x = pos.getX() >> 4, y = pos.getY() >> 4, z = pos.getZ() >> 4;
            // Dirty the section and 1-block boundary neighbor sections so BlockOcclusionCache re-evaluates faces.
            for (int sx = x - ((pos.getX() & 15) == 0 ? 1 : 0);
                    sx <= x + ((pos.getX() & 15) == 15 ? 1 : 0); sx++) {
                for (int sy = y - ((pos.getY() & 15) == 0 ? 1 : 0);
                        sy <= y + ((pos.getY() & 15) == 15 ? 1 : 0); sy++) {
                    for (int sz = z - ((pos.getZ() & 15) == 0 ? 1 : 0);
                            sz <= z + ((pos.getZ() & 15) == 15 ? 1 : 0); sz++) {
                        enqueueSodiumSectionRequest(ChunkSectionPos.asLong(sx, sy, sz), gen, now, exportPriority);
                    }
                }
            }
            int currentPending = countPendingSodiumSections();
            if (currentPending > maxPendingObserved) {
                maxPendingObserved = currentPending;
            }
            pruneSettledSodiumSectionsIfNeeded();
            return;
        }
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

    private void enqueueSodiumSectionRequest(long sectionKey, long gen, long now, boolean exportPriority) {
        SodiumSectionState st = sodiumSections.computeIfAbsent(sectionKey, ignored -> new SodiumSectionState());
        boolean wasPending = st.isPending();
        if (wasPending) {
            sodiumGraceRefreshes++;
        } else {
            st.firstRequestedNanos = now;
        }
        st.requestedGen = Math.max(st.requestedGen, gen);
        st.lastRequestedNanos = now;
        st.graceUntilFrame = renderFrameIndex + SODIUM_UPLOAD_GRACE_FRAMES;
        st.graceUntilNanos = now + SODIUM_UPLOAD_GRACE_NANOS;
        sodiumDirtyQueuedTotal++;
        if (st.dirtyQueued) {
            sodiumDirtyCoalescedTotal++;
        } else {
            st.dirtyQueued = true;
            st.dirtyQueuedNanos = now;
            pendingSodiumDirtySections.add(sectionKey);
        }
        if (exportPriority) {
            st.dirtyExportPriority = true;
        }
    }

    public synchronized void requestSection(Object currentWorld, long sectionKey) {
        switchWorld(currentWorld);
        if (currentWorld == null) return;
        long gen = ++generation;
        if (isSodiumMode()) {
            enqueueSodiumSectionRequest(sectionKey, gen, System.nanoTime(), false);
            return;
        }
        pending.add(sectionKey);
        requestedGeneration.put(sectionKey, gen);
        pruneSettledGenerationsIfNeeded();
    }

    /**
     * DIR-062-05: Called on the render thread from {@code RenderSectionManager#createRebuildTask}
     * right when Sodium snapshots {@code LevelSlice} for {@code sectionKey}. Associates
     * {@code submitFrame} with the exact Director generation visible in that snapshot.
     */
    public synchronized void onSodiumMeshTaskCreated(Object currentWorld, long sectionKey, int submitFrame) {
        if (currentWorld == null || world != currentWorld) {
            return;
        }
        SodiumSectionState st = sodiumSections.get(sectionKey);
        if (st == null || st.requestedGen <= st.readyGen) {
            return;
        }
        long capturedGen = Math.max(st.requestedGen, st.submittedGen);
        if (st.inFlightTaskGenByFrame.size() >= MAX_INFLIGHT_TASKS_PER_SECTION) {
            Iterator<Integer> it = st.inFlightTaskGenByFrame.keySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
        st.inFlightTaskGenByFrame.put(submitFrame, capturedGen);
    }

    /**
     * DIR-062-05: Called on the render thread from {@code RenderSection#setLastUploadFrame}
     * strictly AFTER {@code RenderRegionManager#uploadResults} and {@code updateSectionInfo}.
     * Only advances {@code readyGen} to the generation captured when that task was created;
     * stale/out-of-order tasks can NEVER prematurely confirm a newer generation.
     */
    public synchronized void onSodiumSectionUploaded(Object currentWorld, long sectionKey, int uploadFrame) {
        if (currentWorld == null || world != currentWorld) {
            return;
        }
        SodiumSectionState st = sodiumSections.get(sectionKey);
        if (st == null) {
            return;
        }
        Long capturedGen = st.inFlightTaskGenByFrame.remove(uploadFrame);
        if (capturedGen == null) {
            if (st.isPending()) {
                staleResultsDiscarded++;
            }
            return;
        }
        if (capturedGen <= st.readyGen) {
            staleResultsDiscarded++;
            return;
        }
        st.readyGen = capturedGen;
        uploadAcknowledgements++;
        if (st.readyGen >= st.requestedGen) {
            st.inFlightTaskGenByFrame.clear();
            long now = System.nanoTime();
            double readyLatencyMs = (now - st.lastRequestedNanos) / 1_000_000.0;
            double cumHoldMs = (now - st.firstRequestedNanos) / 1_000_000.0;
            if (readyLatencyMs > maxMeshReadyLatencyMs) maxMeshReadyLatencyMs = readyLatencyMs;
            if (readyLatencyMs > maxSingleHandoffGraceMs) maxSingleHandoffGraceMs = readyLatencyMs;
            if (cumHoldMs > maxSodiumGraceHoldMs) maxSodiumGraceHoldMs = cumHoldMs;
        } else {
            // An older generation (e.g. Gen 10) finished after Gen 11 was requested; Gen 11 stays pending.
            staleResultsDiscarded++;
        }
    }

    /** DIR-062-05/09: Section unloaded in Sodium; drop pending state so it never blocks handoff. */
    public synchronized void onSodiumSectionUnloaded(Object currentWorld, long sectionKey) {
        if (currentWorld == null || world != currentWorld) {
            return;
        }
        pendingSodiumDirtySections.remove(sectionKey);
        sodiumSections.remove(sectionKey);
    }

    /** DIR-062-09: Sodium renderer torn down on world switch / resource reload. */
    public synchronized void onSodiumRendererDestroyed(Object currentWorld) {
        if (currentWorld == null || world != currentWorld) {
            return;
        }
        pendingSodiumDirtySections.clear();
        sodiumSections.clear();
    }

    public synchronized boolean isSectionPending(Object currentWorld, long sectionKey) {
        switchWorld(currentWorld);
        if (currentWorld == null) return false;
        if (isSodiumMode()) {
            SodiumSectionState st = sodiumSections.get(sectionKey);
            return st != null && st.isPending();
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
        if (isSodiumMode()) {
            SodiumSectionState st = sodiumSections.get(sectionKey);
            return st != null ? st.requestedGen : 0L;
        }
        return requestedGeneration.getOrDefault(sectionKey, 0L);
    }

    public synchronized long uploadedGeneration(Object currentWorld, long sectionKey) {
        switchWorld(currentWorld);
        if (isSodiumMode()) {
            SodiumSectionState st = sodiumSections.get(sectionKey);
            return st != null ? st.readyGen : 0L;
        }
        return uploadedGeneration.getOrDefault(sectionKey, 0L);
    }

    public synchronized long submittedGeneration(Object currentWorld, long sectionKey) {
        switchWorld(currentWorld);
        SodiumSectionState st = sodiumSections.get(sectionKey);
        return st != null ? st.submittedGen : 0L;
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

    /** Backward-compatible bounded drain helper using default preview budget. */
    public int drainSodiumDirtySections(Object currentWorld, SectionRebuildCallback callback) {
        if (callback == null) return 0;
        return drainSodiumDirtySections(
                currentWorld,
                DEFAULT_SODIUM_DIRTY_MAX_SECTIONS_PREVIEW,
                DEFAULT_SODIUM_DIRTY_BUDGET_NANOS,
                0, 0, 0,
                false,
                (sx, sy, sz, important) -> callback.schedule(sx, sy, sz));
    }

    private record SelectedDirtySection(long sectionKey, long submittedGen, boolean important,
                                        long queuedNanos, boolean exportPriority) {}

    /**
     * DIR-062-02 / DIR-062-03: Bounded, priority-tiered, exception-safe Sodium dirty-section drain.
     *
     * <p>Selects up to {@code maxSections} without full-queue sorting:
     * Tier 0 (export / anti-starvation >= 150ms, {@code important=true}) ->
     * Tier 1 (near camera <= 5 sections, {@code important=true}) ->
     * Tier 2 (distant background FIFO, {@code important=false}).
     * Stops when either {@code maxSections} or {@code budgetNanos} is reached, keeping remaining
     * sections queued for subsequent frames.</p>
     */
    public int drainSodiumDirtySections(
            Object currentWorld,
            int maxSections,
            long budgetNanos,
            int camSecX,
            int camSecY,
            int camSecZ,
            boolean exportMode,
            PrioritySectionRebuildCallback callback) {
        if (callback == null || maxSections <= 0) {
            return 0;
        }
        long started = System.nanoTime();
        long deadline = budgetNanos > 0 ? started + budgetNanos : Long.MAX_VALUE;
        List<SelectedDirtySection> selected;
        synchronized (this) {
            switchWorld(currentWorld);
            if (pendingSodiumDirtySections.isEmpty()) {
                return 0;
            }
            int limit = Math.min(maxSections, pendingSodiumDirtySections.size());
            List<Long> tier0 = new ArrayList<>(limit);
            List<Long> tier1 = new ArrayList<>(limit);
            List<Long> tier2 = new ArrayList<>(limit);

            for (long key : pendingSodiumDirtySections) {
                SodiumSectionState st = sodiumSections.get(key);
                if (st == null) continue;
                boolean starved = (started - st.dirtyQueuedNanos) >= ANTI_STARVATION_NANOS;
                if (exportMode || st.dirtyExportPriority || starved) {
                    if (tier0.size() < limit) tier0.add(key);
                } else {
                    int dx = ChunkSectionPos.unpackX(key) - camSecX;
                    int dy = ChunkSectionPos.unpackY(key) - camSecY;
                    int dz = ChunkSectionPos.unpackZ(key) - camSecZ;
                    if (dx * dx + dy * dy + dz * dz <= NEAR_CAMERA_SECTION_DIST_SQ) {
                        if (tier1.size() < limit) tier1.add(key);
                    } else if (tier2.size() < limit) {
                        tier2.add(key);
                    }
                }
                if (tier0.size() >= limit) {
                    break;
                }
            }

            selected = new ArrayList<>(limit);
            appendSelected(tier0, true, limit, selected);
            appendSelected(tier1, true, limit, selected);
            appendSelected(tier2, false, limit, selected);

            for (SelectedDirtySection item : selected) {
                pendingSodiumDirtySections.remove(item.sectionKey());
                SodiumSectionState st = sodiumSections.get(item.sectionKey());
                if (st != null) {
                    st.dirtyQueued = false;
                    st.dirtyExportPriority = false;
                }
            }
        }

        int submitted = 0;
        boolean hitTimeBudget = false;
        try {
            for (SelectedDirtySection item : selected) {
                if (submitted > 0 && System.nanoTime() >= deadline) {
                    hitTimeBudget = true;
                    break;
                }
                callback.schedule(
                        ChunkSectionPos.unpackX(item.sectionKey()),
                        ChunkSectionPos.unpackY(item.sectionKey()),
                        ChunkSectionPos.unpackZ(item.sectionKey()),
                        item.important());
                submitted++;
            }
        } catch (Throwable failure) {
            synchronized (this) {
                if (world == currentWorld) {
                    sodiumDirtyScheduleFailures++;
                    requeueUnsubmitted(selected, submitted);
                }
            }
            throw failure;
        } finally {
            long finished = System.nanoTime();
            double drainMs = (finished - started) / 1_000_000.0;
            synchronized (this) {
                if (world == currentWorld) {
                    for (int i = 0; i < submitted; i++) {
                        SelectedDirtySection item = selected.get(i);
                        SodiumSectionState st = sodiumSections.get(item.sectionKey());
                        if (st != null) {
                            st.submittedGen = Math.max(st.submittedGen, item.submittedGen());
                            st.lastSubmittedNanos = finished;
                            st.graceUntilFrame = renderFrameIndex + SODIUM_UPLOAD_GRACE_FRAMES;
                            st.graceUntilNanos = finished + SODIUM_UPLOAD_GRACE_NANOS;
                        }
                    }
                    if (hitTimeBudget && submitted < selected.size()) {
                        requeueUnsubmitted(selected, submitted);
                    }
                    if (!pendingSodiumDirtySections.isEmpty()) {
                        schedulingBudgetExhausted++;
                    }
                    sodiumDirtySubmittedTotal += submitted;
                    if (drainMs > maxSodiumDirtyDrainMs) maxSodiumDirtyDrainMs = drainMs;
                }
            }
        }
        return submitted;
    }

    private void appendSelected(List<Long> tier, boolean important, int limit, List<SelectedDirtySection> out) {
        for (long key : tier) {
            if (out.size() >= limit) return;
            SodiumSectionState st = sodiumSections.get(key);
            if (st == null) continue;
            out.add(new SelectedDirtySection(key, st.requestedGen, important, st.dirtyQueuedNanos, st.dirtyExportPriority));
        }
    }

    private void requeueUnsubmitted(List<SelectedDirtySection> selected, int fromIndex) {
        for (int i = fromIndex; i < selected.size(); i++) {
            SelectedDirtySection item = selected.get(i);
            SodiumSectionState st = sodiumSections.get(item.sectionKey());
            if (st != null && !st.dirtyQueued) {
                st.dirtyQueued = true;
                st.dirtyQueuedNanos = item.queuedNanos();
                st.dirtyExportPriority = st.dirtyExportPriority || item.exportPriority();
                pendingSodiumDirtySections.add(item.sectionKey());
            }
        }
    }

    private int countPendingSodiumSections() {
        int count = 0;
        for (SodiumSectionState st : sodiumSections.values()) {
            if (st.isPending()) count++;
        }
        return count;
    }

    public synchronized int pendingCount(Object currentWorld) {
        switchWorld(currentWorld);
        if (isSodiumMode()) {
            pruneSettledAndExpiredSodium(System.nanoTime());
            return countPendingSodiumSections();
        }
        return pending.size();
    }

    public synchronized int trackedGenerationCount() {
        return isSodiumMode() ? sodiumSections.size() : requestedGeneration.size();
    }

    public synchronized void reset(Object nextWorld) {
        clearStateForWorld(nextWorld);
    }

    private void switchWorld(Object currentWorld) {
        if (world != currentWorld) {
            clearStateForWorld(currentWorld);
        }
    }

    private void clearStateForWorld(Object nextWorld) {
        pending.clear();
        requestedGeneration.clear();
        uploadedGeneration.clear();
        sodiumSections.clear();
        pendingSodiumDirtySections.clear();
        totalRequests = sodiumGraceRefreshes = sodiumGraceExpirations = 0L;
        sodiumDirtyQueuedTotal = sodiumDirtyCoalescedTotal = sodiumDirtySubmittedTotal = sodiumDirtyScheduleFailures = 0L;
        staleResultsDiscarded = uploadAcknowledgements = estimatedReadyCount = 0L;
        schedulingBudgetExhausted = handoffTimeouts = 0L;
        maxPendingObserved = 0;
        maxSodiumGraceHoldMs = maxSingleHandoffGraceMs = maxSodiumDirtyDrainMs = 0.0;
        maxMeshReadyLatencyMs = maxExportSceneWaitMs = 0.0;
        world = nextWorld;
        sessionEpoch++;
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

    private void pruneSettledSodiumSectionsIfNeeded() {
        if (sodiumSections.size() <= MAX_TRACKED_GENERATIONS) {
            return;
        }
        var it = sodiumSections.entrySet().iterator();
        while (it.hasNext() && sodiumSections.size() > MAX_TRACKED_GENERATIONS / 2) {
            SodiumSectionState st = it.next().getValue();
            if (!st.isPending()) {
                it.remove();
            }
        }
    }
}
