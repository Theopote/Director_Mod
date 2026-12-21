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
    private boolean rerenderPending;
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
            rerenderPending = true;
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

    /** Keep the final tint request pending when updates arrive inside the throttle window. */
    public synchronized void flushRerender(boolean force) {
        if (!rerenderPending) return;
        long now = System.currentTimeMillis();
        if (!force && now - lastRerenderTimestamp < RERENDER_THROTTLE_MS) return;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.worldRenderer == null) return;
        lastRerenderTimestamp = now;
        rerenderPending = false;
        Runnable rebuild = () -> {
            if (client.world == null || client.worldRenderer == null) return;
            client.world.reloadColor();
            var storage = ((com.director.mixin.accessor.LightWorldRendererAccessor) client.worldRenderer)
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
                client.worldRenderer.scheduleBlockRenders(
                        cx - blockRadius, client.world.getBottomY(), cz - blockRadius,
                        cx + blockRadius, client.world.getTopYInclusive(), cz + blockRadius);
            }
        };
        if (!client.isOnThread()) {
            client.execute(rebuild);
        } else {
            rebuild.run();
        }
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
