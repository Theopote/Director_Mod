package com.director.season;

import com.director.export.video.VideoExportManager;
import com.director.timeline.playback.TimelineSamplingContext;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.season.TimelineSeasonController;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Shared render-time season progress and capture barrier.
 * Column dirty notes may arrive from the server thread (chunk packets / visibility writes)
 * while the render thread flushes — the dirty set must be concurrency-safe.
 *
 * <p>Export capture must not treat a single {@link WaterFreezeManager#tick} as season
 * convergence (DIR-043-01). {@link #awaitTerrain()} advances one budgeted batch, keeps
 * the barrier closed while scan/eval/dirty columns remain, and only releases after actors
 * have been synced to the current {@link WaterFreezeManager#iceDataVersion()}.</p>
 */
public final class SeasonWorldEffects {
    private static final Logger LOGGER = LoggerFactory.getLogger(SeasonWorldEffects.class);

    private static volatile int settleFrames;
    /** DIR-067-03: Monotonic render-frame counter so tick() + awaitTerrain() decrement settleFrames at most once per render frame. */
    private static long renderFrameCounter;
    private static long lastSettleDecrementRenderFrame = -1L;
    /** Suppress invalidate work during session clear / owned restores (DIR-036). */
    private static volatile boolean suppressExternalInvalidate;
    /** Prevents nested flush; notes may still enqueue for the next drain. */
    private static boolean flushing;
    /** Coalesced XZ columns that need geometry refresh; flushed once per tick. */
    private static final Set<Long> dirtyColumns = ConcurrentHashMap.newKeySet();
    /**
     * Ice data version last successfully applied to {@code ActorRuntimeController}.
     * Export must wait until this matches {@link WaterFreezeManager#iceDataVersion()} (DIR-043-01).
     */
    private static volatile long actorsSyncedIceVersion = Long.MIN_VALUE;
    /** Test seam for DIR-043-02; production leaves null and uses ActorRuntimeController. */
    private static volatile Consumer<Boolean> actorRefreshHook;
    /** Test seam for DIR-045-02 fault injection on named clear steps; production leaves null. */
    private static volatile Consumer<String> clearStepHook;

    /** Outcome of {@link #clear()} for callers and tests (DIR-045-02). */
    public enum ClearOutcome {
        SUCCESS,
        PARTIAL_FAILURE,
        WORLD_UNAVAILABLE
    }

    private SeasonWorldEffects() {}

    /**
     * DIR-045-03: only Director mode or an in-flight export may own/start a season session.
     * WorldRenderer still calls {@link #tick()} every frame; without this gate a post-close
     * tick would call {@link SeasonBackend#beginSession()} and revive a closed session.
     */
    static boolean hasLegitimateSessionOwner() {
        try {
            if (VideoExportManager.getInstance().isExporting() || SeasonBackend.isExportHold()) {
                return true;
            }
        } catch (RuntimeException ignored) {
            // export manager unavailable in some headless fixtures
        }
        try {
            return com.director.client.DirectorClientController.getInstance().isDirectorModeActive();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    public static Vec3d cameraPosition(MinecraftClient client) {
        var runtime = CameraRuntime.getInstance();
        if (runtime.isTimelineOwner()) return runtime.getCurrentSample().position();
        return client.gameRenderer.getCamera().getPos();
    }

    public static int loadedChunkStamp(ClientWorld world, BlockPos pos, int radius) {
        int hash = 1, cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
        for (int x = cx - radius; x <= cx + radius; x++)
            for (int z = cz - radius; z <= cz + radius; z++)
                hash = 31 * hash + (world.getChunkManager().isChunkLoaded(x, z) ? 1 : 0);
        return hash;
    }

    public static void terrainChanged() {
        settleFrames = 2;
        // DIR-068-04: Bind to the current renderFrameCounter so a mid-frame terrainChanged()
        // never consumes the in-progress render frame; settling begins on the next render frame.
        lastSettleDecrementRenderFrame = renderFrameCounter;
    }

    /**
     * Hot path from chunk writes: only enqueue a column. Never invalidate/write synchronously
     * (DIR-036-01/02 regression from per-write season hooks).
     */
    public static void noteExternalBlockWrite(BlockPos pos) {
        if (pos == null || suppressExternalInvalidate) {
            return;
        }
        dirtyColumns.add(packColumn(pos.getX(), pos.getZ()));
    }

    /**
     * Explicit, safe notification (tests / controlled callers). Still no world writes here.
     */
    public static void notifyExternalBlockChange(BlockPos pos) {
        noteExternalBlockWrite(pos);
        flushDirtyColumns();
        terrainChanged();
    }

    private static void flushDirtyColumns() {
        if (dirtyColumns.isEmpty() || suppressExternalInvalidate || flushing) {
            return;
        }
        // Drain atomically: ConcurrentHashMap keySet never throws CME under concurrent noteExternalBlockWrite.
        // Do not suppress notes during drain — server visibility must still enqueue for the next tick.
        Set<Long> batch = new HashSet<>(Math.max(16, dirtyColumns.size()));
        dirtyColumns.removeIf(batch::add);
        if (batch.isEmpty()) {
            return;
        }
        flushing = true;
        try {
            for (long column : batch) {
                BlockPos pos = new BlockPos(unpackX(column), 0, unpackZ(column));
                SeasonSnowManager.get().invalidateColumn(pos);
                WaterFreezeManager.get().invalidateColumn(pos);
            }
            com.director.timeline.playback.weather.WeatherParticleController.getInstance()
                    .invalidateGroundCache();
            if (!SeasonBackend.isVirtual()) {
                terrainChanged();
            }
        } finally {
            flushing = false;
        }
    }

    public static void tick() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.gameRenderer == null) return;
        // DIR-045-03: do not revive a season session from a stray WorldRenderer callback.
        if (!hasLegitimateSessionOwner()) {
            return;
        }
        SeasonBackend.beginSession();
        renderFrameCounter++;
        long t0 = System.nanoTime();
        int dirtyBefore = dirtyColumns.size();
        flushDirtyColumns();
        SeasonPerfStats.get().dirtyColumnsFlushed.addAndGet(Math.max(0, dirtyBefore - dirtyColumns.size()));
        Vec3d pos = cameraPosition(client);
        var snow = SeasonSnowManager.get();
        var ice = WaterFreezeManager.get();
        boolean work = snow.hasPendingWork() || ice.hasPendingWork();
        // DIR-041-05: evaluate virtual ice BEFORE virtual snow so frozen water surfaces
        // immediately act as logical snow support surfaces in the same tick.
        ice.tick(client.world, pos);
        snow.tick(client.world, pos);
        TimelineSeasonController.getInstance().flushRerender(false);
        if (!SeasonBackend.isVirtual() && (work || snow.hasPendingWork() || ice.hasPendingWork())) terrainChanged();
        else decrementSettleFramesOncePerRenderFrame(settled(client));
        SeasonPerfStats.get().tickNanos.addAndGet(System.nanoTime() - t0);
        SeasonPerfStats.get().tickCount.incrementAndGet();
    }

    /**
     * One budgeted season settle step for export / capture barriers.
     *
     * @return {@code true} when the scene is still pending and capture must wait
     */
    public static boolean awaitTerrain() {
        long waitStarted = System.nanoTime();
        // Export / capture is a legitimate owner; refuse to begin a session from orphan awaits.
        if (!hasLegitimateSessionOwner() && !SeasonBackend.isSessionActive()) {
            return false;
        }
        if (hasLegitimateSessionOwner()) {
            SeasonBackend.beginSession();
        }
        TimelineSeasonController.getInstance().flushRerender(true);
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null) return false;
        flushDirtyColumns();
        Vec3d pos = cameraPosition(client);
        // DIR-041-05 / DIR-042-05 / DIR-043-01: ice first (one budgeted tick ≠ convergence),
        // sync actors to the resulting iceDataVersion, then snow.
        WaterFreezeManager.get().tick(client.world, pos);
        boolean actorsPending = syncActorsToIceVersion(requiresStrictActorSample());
        SeasonSnowManager.get().tick(client.world, pos);
        SeasonSnowManager.get().flushPendingApplications(client.world);
        boolean dirtyPending = !dirtyColumns.isEmpty();
        boolean rerenderPending = TimelineSeasonController.getInstance().hasPendingRerender();
        boolean seasonPending = SeasonSnowManager.get().hasPendingWork()
                || WaterFreezeManager.get().hasPendingWork()
                || dirtyPending
                || rerenderPending
                || actorsPending;
        decrementSettleFramesOncePerRenderFrame(settled(client));
        // In VIRTUAL mode, snow/ice overlays do not write world blocks; only gate on
        // settleFrames when an explicit tint rerender was requested (terrainChanged()),
        // avoiding false 10s timeouts and 3x slowdown from unrelated Sodium chunk rebuilds.
        boolean pending = seasonPending
                || (SeasonBackend.isVirtual() ? settleFrames > 0 : (settleFrames > 0 || !settled(client)));
        if (pending) {
            SeasonPerfStats.get().exportAwaitCalls.incrementAndGet();
            SeasonPerfStats.get().exportAwaitNanos.addAndGet(System.nanoTime() - waitStarted);
        }
        return pending;
    }

    /**
     * DIR-043-01 / DIR-043-02: keep actors aligned with the latest virtual ice membership.
     *
     * @param strict when true (video export / EXPORT|HEADLESS sampling), actor refresh failures
     *               abort the sample instead of silently capturing a wrong frame
     * @return {@code true} when actors still need another sync attempt
     */
    static boolean syncActorsToIceVersion(boolean strict) {
        if (!SeasonBackend.isVirtual()) {
            actorsSyncedIceVersion = WaterFreezeManager.get().iceDataVersion();
            return false;
        }
        long iceVersion = WaterFreezeManager.get().iceDataVersion();
        if (actorsSyncedIceVersion == iceVersion) {
            return false;
        }
        try {
            refreshActorsAfterIceChange(strict);
            actorsSyncedIceVersion = iceVersion;
            SeasonPerfStats.get().exportActorIceSyncs.incrementAndGet();
            return false;
        } catch (RuntimeException failure) {
            if (strict) {
                throw failure;
            }
            LOGGER.warn("[Season] actor refresh after ice change failed (preview continues)", failure);
            // Preview: leave actorsSyncedIceVersion stale so a later settle can retry.
            return true;
        }
    }

    /** True during formal video export or a strict sampling scope (EXPORT / HEADLESS). */
    static boolean requiresStrictActorSample() {
        if (VideoExportManager.getInstance().isExporting()) {
            return true;
        }
        return TimelineSamplingContext.current().isStrict();
    }

    private static void refreshActorsAfterIceChange(boolean strict) {
        Consumer<Boolean> hook = actorRefreshHook;
        if (hook != null) {
            try {
                hook.accept(strict);
            } catch (RuntimeException failure) {
                throw wrapActorRefreshFailure(failure, strict);
            }
            return;
        }
        try {
            com.director.actor.runtime.ActorRuntimeController.getInstance().update();
        } catch (RuntimeException failure) {
            throw wrapActorRefreshFailure(failure, strict);
        }
    }

    private static RuntimeException wrapActorRefreshFailure(RuntimeException failure, boolean strict) {
        if (!strict) {
            return failure;
        }
        return new IllegalStateException(
                "导出场景采样失败：虚拟冰面变化后演员刷新异常 — " + failure.getMessage(), failure);
    }

    /** Test-only actor refresh seam (DIR-043-02). Pass {@code null} to restore production path. */
    static void setActorRefreshHookForTest(Consumer<Boolean> hook) {
        actorRefreshHook = hook;
    }

    /** Test helper: ice version actors were last synced to. */
    static long actorsSyncedIceVersionForTest() {
        return actorsSyncedIceVersion;
    }

    /** Test helper: mark actors as already synced to the given ice version. */
    static void markActorsSyncedIceVersionForTest(long iceVersion) {
        actorsSyncedIceVersion = iceVersion;
    }

    /**
     * Called after a successful production actor sample so export barriers do not force a
     * redundant refresh when ice membership did not change (DIR-043-01).
     */
    public static void markActorsSyncedToCurrentIce() {
        actorsSyncedIceVersion = WaterFreezeManager.get().iceDataVersion();
    }

    private static boolean settled(MinecraftClient client) {
        if (com.director.lighting.PointLightRuntime.buildSnapshots().activeJobs() != 0) return false;
        // Under Sodium, Vanilla BuiltChunk#needsRebuild() / isTerrainRenderComplete() are not
        // driven by Vanilla ChunkBuilder and can remain false indefinitely after tint rerenders.
        // Container section upload readiness is gated separately by WholeContainerRenderSections.
        if (com.director.compat.SodiumRenderCompatState.isSodiumLoaded()) {
            return true;
        }
        if (!client.worldRenderer.isTerrainRenderComplete()) return false;
        for (var chunk : client.worldRenderer.getBuiltChunks())
            if (chunk.needsRebuild() && (chunk.getCurrentRenderData()
                    != net.minecraft.client.render.chunk.ChunkRenderData.HIDDEN || chunk.shouldBuild()))
                return false;
        return true;
    }

    /**
     * DIR-067-03 / DIR-068-04: Production settle-frame decrement shared directly by tick(),
     * awaitTerrain(), and regression tests (no duplicated test condition).
     */
    static void decrementSettleFramesOncePerRenderFrame(boolean isSettled) {
        if (settleFrames > 0 && lastSettleDecrementRenderFrame != renderFrameCounter && isSettled) {
            settleFrames--;
            lastSettleDecrementRenderFrame = renderFrameCounter;
        }
    }

    /** Test-only helper to advance renderFrameCounter identically to tick(). */
    static void advanceRenderFrameForTest() {
        renderFrameCounter++;
    }

    static int settleFramesForTest() {
        return settleFrames;
    }

    /**
     * DIR-067-05: Worker-thread-safe diagnostic summary reading ONLY volatile / concurrent /
     * atomic fields (never touches render-thread-only scanWindow or HashMap caches).
     */
    public static String safeTimeoutDiagnostics() {
        return String.format("dirtyCols=%d settleFrames=%d actorsSynced=%s",
                dirtyColumns.size(),
                settleFrames,
                actorsSyncedIceVersion == WaterFreezeManager.get().iceDataVersion());
    }

    /** Render-thread diagnostic summary (kept for render-thread callers). */
    public static String awaitDiagnostics() {
        return String.format("snowPending=%s icePending=%s dirtyCols=%d settleFrames=%d actorsSynced=%s",
                SeasonSnowManager.get().hasPendingWork(),
                WaterFreezeManager.get().hasPendingWork(),
                dirtyColumns.size(),
                settleFrames,
                actorsSyncedIceVersion == WaterFreezeManager.get().iceDataVersion());
    }

    /**
     * DIR-044-04 / DIR-045-02: idempotent season teardown.
     * Continues remaining steps when one fails; ends the backend session only when
     * ownership-critical restore steps succeed. Throws on partial failure so
     * {@link com.director.client.DirectorModeCleanup} can retry.
     */
    public static void clear() {
        ClearOutcome outcome = clearInternal(worldAvailable());
        if (outcome == ClearOutcome.PARTIAL_FAILURE) {
            throw new IllegalStateException("季节清理未完成：所有权恢复失败，将在下一安全生命周期点重试");
        }
    }

    /** Same as {@link #clear()} but returns the outcome without throwing (tests / diagnostics). */
    public static ClearOutcome clearReturningOutcome() {
        return clearInternal(worldAvailable());
    }

    private static boolean worldAvailable() {
        MinecraftClient client = MinecraftClient.getInstance();
        return client != null && client.world != null;
    }

    private static ClearOutcome clearInternal(boolean worldLive) {
        suppressExternalInvalidate = true;
        dirtyColumns.clear();
        RuntimeException firstFailure = null;
        boolean snowOk = true;
        boolean iceOk = true;
        try {
            // Playback-state only — ownership restore is explicit below (avoids nested double-clear races).
            firstFailure = runClearStep(firstFailure, "TimelineSeasonController",
                    () -> TimelineSeasonController.getInstance().clearPlaybackState());
            snowOk = runOwnershipStep("SeasonSnowManager", () -> SeasonSnowManager.get().shutdown());
            if (!snowOk && firstFailure == null) {
                firstFailure = new IllegalStateException("SeasonSnowManager shutdown failed");
            }
            iceOk = runOwnershipStep("WaterFreezeManager", () -> WaterFreezeManager.get().clearAll());
            if (!iceOk && firstFailure == null) {
                firstFailure = new IllegalStateException("WaterFreezeManager clearAll failed");
            }
            firstFailure = runClearStep(firstFailure, "SeasonOverlayRenderer",
                    () -> SeasonOverlayRenderer.get().invalidateCache());
            settleFrames = 0;
            lastSettleDecrementRenderFrame = -1L;
            actorsSyncedIceVersion = Long.MIN_VALUE;
            actorRefreshHook = null;
            firstFailure = runClearStep(firstFailure, "SeasonPerfStats",
                    () -> SeasonPerfStats.get().reset());
        } finally {
            suppressExternalInvalidate = false;
        }

        boolean ownershipOk = snowOk && iceOk;
        if (ownershipOk) {
            SeasonBackend.endSession();
            if (firstFailure != null) {
                LOGGER.warn("[Season] clear finished with non-ownership failures", firstFailure);
            }
            return ClearOutcome.SUCCESS;
        }

        if (!worldLive) {
            // Cannot retry world writes; abandon leftover ownership to avoid cross-world pollution.
            LOGGER.warn("[Season] ownership restore incomplete and world unavailable — abandoning session",
                    firstFailure);
            SeasonBackend.endSession();
            return ClearOutcome.WORLD_UNAVAILABLE;
        }

        LOGGER.error("[Season] ownership restore incomplete; keeping session lock for retry", firstFailure);
        return ClearOutcome.PARTIAL_FAILURE;
    }

    private static RuntimeException runClearStep(RuntimeException first, String name, Runnable step) {
        try {
            invokeClearStep(name, step);
            return first;
        } catch (RuntimeException failure) {
            LOGGER.warn("[Season] clear step failed: {}", name, failure);
            if (first == null) {
                return failure;
            }
            first.addSuppressed(failure);
            return first;
        }
    }

    private static boolean runOwnershipStep(String name, Runnable step) {
        try {
            invokeClearStep(name, step);
            return true;
        } catch (RuntimeException failure) {
            LOGGER.warn("[Season] ownership clear step failed: {}", name, failure);
            return false;
        }
    }

    private static void invokeClearStep(String name, Runnable step) {
        Consumer<String> hook = clearStepHook;
        if (hook != null) {
            hook.accept(name);
        }
        step.run();
    }

    /** Test-only clear-step fault injection (DIR-045-05). Pass {@code null} to clear. */
    static void setClearStepHookForTest(Consumer<String> hook) {
        clearStepHook = hook;
    }

    /** Test helper: drive {@link #clearInternal} with an explicit world-live flag. */
    static ClearOutcome clearInternalForTest(boolean worldLive) {
        return clearInternal(worldLive);
    }

    /** Test/package: whether external invalidate is currently suppressed. */
    static boolean isExternalInvalidateSuppressed() {
        return suppressExternalInvalidate;
    }

    private static long packColumn(int x, int z) {
        return ((long) x << 32) ^ (z & 0xffffffffL);
    }

    private static int unpackX(long column) {
        return (int) (column >> 32);
    }

    private static int unpackZ(long column) {
        return (int) column;
    }
}
