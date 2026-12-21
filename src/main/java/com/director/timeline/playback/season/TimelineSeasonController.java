package com.director.timeline.playback.season;

import com.director.client.world.WorldRenderOverride;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.playback.AbstractModelTimelinePlaybackController;
import com.director.timeline.playback.TimelinePlaybackThreading;
import net.minecraft.client.MinecraftClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 季节轨道播放控制器。
 *
 * @see TimelinePlaybackThreading
 */
public final class TimelineSeasonController extends AbstractModelTimelinePlaybackController<SeasonSample> {

    private static final Logger LOGGER = LoggerFactory.getLogger(TimelineSeasonController.class);
    private static final TimelineSeasonController INSTANCE = new TimelineSeasonController();

    private static final long RERENDER_THROTTLE_MS = 100;

    private final SeasonTrackSampler sampler = new SeasonTrackSampler();
    private long lastRerenderTimestamp = 0;
    /** DIR-068-02: Separate requested / enqueued / dispatched generations for rerender lifecycle. */
    private long rerenderRequestedGeneration = 0L;
    private long rerenderEnqueuedGeneration = 0L;
    private long rerenderDispatchedGeneration = 0L;
    private Float previewTime;

    private TimelineSeasonController() {
        super(LOGGER, true);
        currentSample = SeasonSample.disabled();
    }

    public static TimelineSeasonController getInstance() {
        return INSTANCE;
    }

    @Override
    protected String logTag() {
        return "TimelineSeason";
    }

    @Override
    protected TrackType expectedTrackType() {
        return TrackType.SEASON;
    }

    public TimelineTrack getActiveSeasonTrack() {
        return getActiveTrack();
    }

    public void setActiveSeasonTrack(TimelineTrack track) {
        previewTime = null;
        activateTrack(track);
    }

    @Override
    public synchronized void setEnabled(boolean enabled) {
        this.enabled = enabled;
        previewTime = null;
        if (enabled) rebuildFromActiveTrack();
        else {
            setCurrentSample(SeasonSample.disabled());
            cleanupSeasonEffects();
        }
    }

    @Override
    protected void onModelDetached() {
        previewTime = null;
        sampler.clear();
        setCurrentSample(SeasonSample.disabled());
        cleanupSeasonEffects();
    }

    @Override
    protected void onModelAttached(TimelineModel model) {
        logger.info("[TimelineSeason] init 完成，activeSeasonTrack = {}",
                activeTrack != null ? activeTrack.getName() : "<none>");
    }

    @Override
    protected void onModelStructureChanged() {
        if (timelineModel == null) {
            logger.warn("[TimelineSeason] onModelStructureChanged() - timelineModel 为 null，跳过处理");
            return;
        }
        if (logger.isDebugEnabled()) {
            logger.debug("[TimelineSeason] onModelStructureChanged() - 开始处理模型结构变更");
        }
        super.onModelStructureChanged();
    }

    @Override
    protected void onModelStructureChangedComplete() {
        if (logger.isDebugEnabled()) {
            logger.debug("[TimelineSeason] 模型变更完成，激活轨道: {}, 关键帧数: {}",
                    activeTrack != null ? activeTrack.getName() : "<none>",
                    sampler.hasKeyframes() ? "有" : "无");
        }
    }

    public synchronized void onTimelineTick(float timelineTime) {
        previewTime = null;
        if (!enabled || timelineModel == null) {
            if (currentSample == null || !currentSample.enabled) {
                return;
            }
            setCurrentSample(SeasonSample.disabled());
            propagateToWorld();
            return;
        }

        if (!isPlaybackTrackLive(activeTrack) || sampler.isEmpty()) {
            if (currentSample == null || !currentSample.enabled) {
                return;
            }
            setCurrentSample(SeasonSample.disabled());
            propagateToWorld();
            return;
        }

        SeasonSample sample = sampler.sampleAt(timelineTime);
        if (currentSample != null && currentSample.equals(sample)) {
            return;
        }
        setCurrentSample(sample);
        propagateToWorld();
    }

    @Override
    public synchronized void previewAt(float timeSeconds) {
        previewTime = Float.isFinite(timeSeconds) ? Math.max(0, timeSeconds) : 0;
        if (!enabled || !isPlaybackTrackLive(activeTrack) || sampler.isEmpty()) {
            // Mute/disable/empty must clear seasonal world effects (DIR-028-R01 / DIR-035-05).
            if (currentSample != null && currentSample.enabled) {
                setCurrentSample(SeasonSample.disabled());
                propagateToWorld();
            }
            return;
        }
        SeasonSample sample = sampler.sampleAt(timeSeconds);
        // Match onTimelineTick: always commit enabled and disabled samples so scrub/undo
        // cannot leave a stale override when the sampler returns disabled.
        if (currentSample != null && currentSample.equals(sample)) {
            return;
        }
        setCurrentSample(sample);
        propagateToWorld();
        logger.debug("[TimelineSeason] 预览季节 @ {}s: {}", timeSeconds, sample);
    }

    public synchronized void previewAtKeyframeTime(float keyframeTime) {
        previewAt(keyframeTime);
    }

    @Override
    public synchronized void rebuildFromActiveTrack() {
        if (!isValidTrack(activeTrack)) {
            sampler.clear();
            setCurrentSample(SeasonSample.disabled());
            propagateToWorld();
            cleanupSeasonEffects();
            return;
        }

        sampler.setFromTrack(activeTrack);

        if (enabled && isPlaybackTrackLive(activeTrack) && timelineModel != null && !sampler.isEmpty()) {
            setCurrentSample(sampler.sampleAt(previewTime != null ? previewTime : currentTimelineTime()));
            propagateToWorld();
            logger.debug("[TimelineSeason] 重新构建轨道，已更新当前时间点的季节状态");
        } else {
            setCurrentSample(SeasonSample.disabled());
            propagateToWorld();
            cleanupSeasonEffects();
        }

        if (logger.isDebugEnabled()) {
            logger.debug("[TimelineSeason] Rebuild from track '{}', keyframes = {}",
                    activeTrack != null ? activeTrack.getName() : "<none>",
                    sampler.getKeyframes().size());
        }
    }

    @Override
    public synchronized SeasonSample getCurrentSample() {
        if (currentSample == null) {
            currentSample = SeasonSample.disabled();
        }
        return currentSample;
    }

    /**
     * DIR-045-02: drop playback/sample state without restoring world ownership.
     * {@link com.director.season.SeasonWorldEffects#clear()} owns snow/ice restore ordering.
     */
    public synchronized void clearPlaybackState() {
        init(null);
        sampler.clear();
        setCurrentSample(SeasonSample.disabled());
    }

    @Override
    public synchronized void clear() {
        clearPlaybackState();
        cleanupSeasonEffects();
    }

    @Override
    protected boolean computeHasOverride() {
        if (!enabled || !isPlaybackTrackLive(activeTrack) || !sampler.hasKeyframes() || currentSample == null || !currentSample.enabled) {
            return false;
        }
        return currentSample.hasAnyEffect();
    }

    @Override
    protected void publishRenderSnapshot() {
        WorldRenderOverride.publishSeason(hasOverride(), currentSample);
    }

    @Override
    protected void onDisabled() {
        currentSample = SeasonSample.disabled();
    }

    @Override
    protected void onSampleApplied(SeasonSample sample) {
        propagateToWorld();
    }

    @Override
    protected void onOverrideCleared(boolean fullReset) {
        if (fullReset) {
            cleanupSeasonEffects();
        }
    }

    private void setCurrentSample(SeasonSample sample) {
        SeasonSample before = currentSample;
        currentSample = sample;
        commitState();
        if (before == null || !before.grassTint.equals(sample.grassTint) || !before.foliageTint.equals(sample.foliageTint)) {
            markRerenderRequested();
            com.director.season.SeasonWorldEffects.terrainChanged();
        }
        flushRerender(false);
    }

    private void propagateToWorld() {
        if (hasOverride() && currentSample != null) {
            try {
                com.director.season.SeasonSnowManager.get().onSeasonSampleUpdated(currentSample);
            } catch (Exception e) {
                logger.warn("[TimelineSeason] Failed to propagate to SeasonSnowManager", e);
            }
            try {
                com.director.season.WaterFreezeManager.get().applySeasonSample(currentSample);
            } catch (Exception e) {
                logger.warn("[TimelineSeason] Failed to propagate to WaterFreezeManager", e);
            }
        } else {
            try {
                com.director.season.SeasonSnowManager.get().onSeasonSampleUpdated(null);
            } catch (Exception e) {
                logger.warn("[TimelineSeason] Failed to clear SeasonSnowManager", e);
            }
            try {
                com.director.season.WaterFreezeManager.get().applySeasonSample(null);
            } catch (Exception e) {
                logger.warn("[TimelineSeason] Failed to clear WaterFreezeManager", e);
            }
        }
    }

    /** DIR-068-02: True when a tint rerender is waiting for throttle or queued on the client thread. */
    public synchronized boolean hasPendingRerender() {
        return rerenderRequestedGeneration > rerenderDispatchedGeneration;
    }

    synchronized void markRerenderRequested() {
        rerenderRequestedGeneration++;
    }

    /**
     * DIR-068-01 / DIR-068-02: Minimal client dispatch seam so unit tests exercise the exact
     * production rerender lifecycle (world/renderer/session binding, coalescing, failure retry,
     * and non-clearing of newer requests) without requiring a live MinecraftClient.
     */
    interface RerenderDispatchHost {
        Object currentWorld();
        Object currentRenderer();
        long currentSessionGeneration();
        boolean isOnRenderThread();
        void executeOnRenderThread(Runnable task);
        void performRebuild(Object world, Object renderer);
    }

    private static final RerenderDispatchHost LIVE_HOST = new RerenderDispatchHost() {
        @Override
        public Object currentWorld() {
            MinecraftClient client = MinecraftClient.getInstance();
            return client != null ? client.world : null;
        }

        @Override
        public Object currentRenderer() {
            MinecraftClient client = MinecraftClient.getInstance();
            return client != null ? client.worldRenderer : null;
        }

        @Override
        public long currentSessionGeneration() {
            return com.director.client.WorldPlaySession.currentGeneration();
        }

        @Override
        public boolean isOnRenderThread() {
            MinecraftClient client = MinecraftClient.getInstance();
            return client != null && client.isOnThread();
        }

        @Override
        public void executeOnRenderThread(Runnable task) {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null) {
                client.execute(task);
            }
        }

        @Override
        public void performRebuild(Object worldObj, Object rendererObj) {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || !(worldObj instanceof net.minecraft.client.world.ClientWorld world)
                    || !(rendererObj instanceof net.minecraft.client.render.WorldRenderer renderer)) {
                return;
            }
            world.reloadColor();
            var storage = ((com.director.mixin.accessor.LightWorldRendererAccessor) renderer)
                    .director$getLightChunkStorage();
            if (storage != null && !com.director.compat.SodiumRenderCompatState.isSodiumLoaded()) {
                for (var chunk : storage.chunks) {
                    chunk.scheduleRebuild(false);
                }
            } else {
                var cam = com.director.season.SeasonWorldEffects.cameraPosition(client);
                int rd = Math.max(2, Math.min(32, client.options.getClampedViewDistance()));
                int blockRadius = (rd + 1) << 4;
                int cx = net.minecraft.util.math.MathHelper.floor(cam.x);
                int cz = net.minecraft.util.math.MathHelper.floor(cam.z);
                renderer.scheduleBlockRenders(
                        cx - blockRadius, world.getBottomY(), cz - blockRadius,
                        cx + blockRadius, world.getTopYInclusive(), cz + blockRadius);
            }
        }
    };

    /** Keep the final tint request pending when updates arrive inside the throttle window. */
    public void flushRerender(boolean force) {
        flushRerender(force, LIVE_HOST, System.currentTimeMillis());
    }

    /**
     * DIR-068-01 / DIR-068-02: Enqueues at most one client-thread rebuild for the current
     * requested generation, bound to the creating world, renderer, and {@code WorldPlaySession}.
     * {@code rerenderDispatchedGeneration} advances only after the rebuild actually executes on
     * the matching world/session, and never clears a newer request.
     */
    void flushRerender(boolean force, RerenderDispatchHost host, long nowMs) {
        final Object expectedWorld;
        final Object expectedRenderer;
        final long expectedSession;
        final long requestGen;
        synchronized (this) {
            if (rerenderRequestedGeneration <= rerenderDispatchedGeneration) return;
            if (rerenderRequestedGeneration <= rerenderEnqueuedGeneration) return;
            if (!force && nowMs - lastRerenderTimestamp < RERENDER_THROTTLE_MS) return;
            expectedWorld = host.currentWorld();
            expectedRenderer = host.currentRenderer();
            if (expectedWorld == null || expectedRenderer == null) return;
            expectedSession = host.currentSessionGeneration();
            requestGen = rerenderRequestedGeneration;
            rerenderEnqueuedGeneration = requestGen;
        }
        Runnable rebuild = () -> {
            boolean stillValid = host.currentSessionGeneration() == expectedSession
                    && host.currentWorld() == expectedWorld
                    && host.currentRenderer() == expectedRenderer;
            if (!stillValid) {
                synchronized (this) {
                    // Release stale enqueue without mutating any newer session's pending request.
                    if (rerenderEnqueuedGeneration == requestGen) {
                        rerenderEnqueuedGeneration = rerenderDispatchedGeneration;
                    }
                    if (rerenderRequestedGeneration == requestGen) {
                        rerenderDispatchedGeneration = requestGen;
                    }
                }
                return;
            }
            boolean succeeded = false;
            try {
                host.performRebuild(expectedWorld, expectedRenderer);
                succeeded = true;
            } catch (RuntimeException failure) {
                logger.warn("[TimelineSeason] Season tint rerender failed", failure);
            } finally {
                synchronized (this) {
                    if (succeeded) {
                        if (requestGen > rerenderDispatchedGeneration) {
                            rerenderDispatchedGeneration = requestGen;
                        }
                        lastRerenderTimestamp = System.currentTimeMillis();
                    } else if (rerenderEnqueuedGeneration == requestGen) {
                        // Allow retry on next flush when rebuild failed.
                        rerenderEnqueuedGeneration = rerenderDispatchedGeneration;
                    }
                }
            }
        };
        if (!host.isOnRenderThread()) {
            try {
                host.executeOnRenderThread(rebuild);
            } catch (RuntimeException enqueueFailure) {
                synchronized (this) {
                    if (rerenderEnqueuedGeneration == requestGen) {
                        rerenderEnqueuedGeneration = rerenderDispatchedGeneration;
                    }
                }
                throw enqueueFailure;
            }
        } else {
            rebuild.run();
        }
    }

    /** Test-only reset for rerender lifecycle state. */
    synchronized void resetRerenderStateForTest() {
        lastRerenderTimestamp = 0L;
        rerenderRequestedGeneration = 0L;
        rerenderEnqueuedGeneration = 0L;
        rerenderDispatchedGeneration = 0L;
    }

    /** Independent snow/ice restore so one failure cannot skip the other (DIR-045-02). */
    private void cleanupSeasonEffects() {
        RuntimeException first = null;
        try {
            com.director.season.SeasonSnowManager.get().shutdown();
        } catch (RuntimeException snowFailure) {
            logger.warn("[TimelineSeason] SeasonSnowManager shutdown failed during cleanup", snowFailure);
            first = snowFailure;
        }
        try {
            com.director.season.WaterFreezeManager.get().clearAll();
        } catch (RuntimeException iceFailure) {
            logger.warn("[TimelineSeason] WaterFreezeManager clearAll failed during cleanup", iceFailure);
            if (first == null) {
                first = iceFailure;
            } else {
                first.addSuppressed(iceFailure);
            }
        }
        try {
            com.director.season.SeasonWorldEffects.terrainChanged();
            flushRerender(true);
        } catch (RuntimeException flushFailure) {
            logger.warn("[TimelineSeason] terrain flush failed during cleanup", flushFailure);
            if (first == null) {
                first = flushFailure;
            } else {
                first.addSuppressed(flushFailure);
            }
        }
        if (first != null) {
            throw first;
        }
    }
}
