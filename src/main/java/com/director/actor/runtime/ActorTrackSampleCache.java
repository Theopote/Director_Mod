package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.prop.ActorPropTimelineSampler;
import com.director.actor.rig.skeleton.RigPose;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import com.director.timeline.playback.entity.ActorEventSources;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Per-track caches for playback, historical poses, and prop reconstruction.
 *
 * <p>Phase 2.8-G.2.2: All cache epochs use asset-level and dependency-scoped signatures
 * from {@link ActorCacheDependencies} rather than global library/track revisions, so editing
 * an unrelated actor or registering an unused asset/path/prop never invalidates this track.</p>
 */
final class ActorTrackSampleCache {
    private static final int HISTORY_CAPACITY = 64;

    record CommittedPose(Actor actor, EntitySample sample, RigPose pose) {}

    private record ClipEpoch(
            long trackRevision,
            long pathSig,
            long assetSig,
            long builtinSig,
            long rigSig,
            com.director.actor.group.ActorGroupClipInheritance.GroupCacheKey groupKey,
            int clockStyle) {}

    private record PoseEpoch(
            ClipEpoch clips,
            long relatedSig,
            int appearance) {}

    private record PropEpoch(
            PoseEpoch pose,
            long propSig) {}

    private record PlaybackEntry(int time, ClipEpoch epoch, EntitySample sample) {}
    private record PropEntry(int time, PropEpoch epoch, ActorPropTimelineSampler.Snapshot snapshot) {}

    private final ActorTrack track;
    private final EntityClipSampler sampler;
    /** Runtime-bound registry used for clockStyle &amp; custom rig lookup (B07); may be null for legacy callers. */
    private final ActorRegistry actorRegistry;
    private final ActorCacheDependencies.RelatedTrackResolver relatedTracks;
    private final Function<UUID, Integer> appearanceLookup;
    private final BoundedTimeCache<EntitySample> historicalClips = new BoundedTimeCache<>(HISTORY_CAPACITY);
    private final BoundedTimeCache<CommittedPose> historicalPoses = new BoundedTimeCache<>(HISTORY_CAPACITY);
    private final BoundedTimeCache<Boolean> absentPoses = new BoundedTimeCache<>(HISTORY_CAPACITY);
    private PlaybackEntry playback;
    private ClipEpoch historicalClipEpoch;
    private PoseEpoch historicalPoseEpoch;
    private PropEntry props;

    ActorTrackSampleCache(ActorTrack track, EntityClipSampler sampler) {
        this(track, sampler, null, null, null);
    }

    ActorTrackSampleCache(ActorTrack track, EntityClipSampler sampler, ActorRegistry actorRegistry) {
        this(track, sampler, actorRegistry, null, null);
    }

    ActorTrackSampleCache(
            ActorTrack track,
            EntityClipSampler sampler,
            ActorRegistry actorRegistry,
            ActorCacheDependencies.RelatedTrackResolver relatedTracks,
            Function<UUID, Integer> appearanceLookup) {
        this.track = track;
        this.sampler = sampler;
        this.actorRegistry = actorRegistry;
        this.relatedTracks = relatedTracks;
        this.appearanceLookup = appearanceLookup;
    }

    /** World changes discard derived samples while preserving the sampler's event history. */
    void clear() {
        playback = null;
        historicalClipEpoch = null;
        historicalClips.clear();
        historicalPoseEpoch = null;
        historicalPoses.clear();
        absentPoses.clear();
        props = null;
    }

    /** Cache the pre-relation sample without one-shot events or later placement changes. */
    EntitySample sampleClips(float time, long paths, boolean emitEvents) {
        return sampleClips(time, paths, emitEvents, List.of());
    }

    EntitySample sampleClips(float time, long paths, boolean emitEvents,
                             List<ActorEventSources.PlaybackWindow> windows) {
        var metrics = ActorPerformanceMetrics.get();
        boolean measure = metrics.isEnabled();
        var deps = ActorCacheDependencies.of(track);
        var epoch = clipEpoch(deps);
        int key = Float.floatToIntBits(time);
        if (windows.isEmpty() && playback != null && playback.time() == key && playback.epoch().equals(epoch)) {
            if (measure) metrics.clipCacheHits.incrementAndGet();
            return playback.sample() == null ? null : playback.sample().copy();
        }
        if (!emitEvents) {
            if (!epoch.equals(historicalClipEpoch)) {
                if (measure && historicalClipEpoch != null) {
                    metrics.clipCacheInvalidations.incrementAndGet();
                    recordClipInvalidationReason(metrics, historicalClipEpoch, epoch);
                }
                historicalClips.clear();
                historicalClipEpoch = epoch;
            }
            var stored = historicalClips.get(key);
            if (stored != null) {
                if (measure) metrics.clipCacheHits.incrementAndGet();
                return stored.copy();
            }
        }
        if (measure) metrics.clipCacheMisses.incrementAndGet();

        var sampled = !windows.isEmpty() ? sampler.samplePlayback(time, windows)
                : emitEvents ? sampler.sampleAt(time) : sampler.sampleSnapshot(time);
        var stored = sampled == null ? null : sampled.copy();
        if (stored != null) { stored.actionEvents.clear(); stored.actionOccurrences.clear(); }
        if (emitEvents) playback = new PlaybackEntry(key, epoch, stored);
        else if (stored != null) historicalClips.put(key, stored);
        return sampled;
    }

    CommittedPose committedPose(float time, long paths, int appearance, Supplier<CommittedPose> reconstruct) {
        var metrics = ActorPerformanceMetrics.get();
        boolean measure = metrics.isEnabled();
        var deps = ActorCacheDependencies.of(track);
        var epoch = poseEpoch(deps, appearance);
        if (!epoch.equals(historicalPoseEpoch)) {
            if (measure && historicalPoseEpoch != null) {
                metrics.poseCacheInvalidations.incrementAndGet();
                recordPoseInvalidationReason(metrics, historicalPoseEpoch, epoch);
            }
            historicalPoses.clear();
            absentPoses.clear();
            historicalPoseEpoch = epoch;
        }
        int key = Float.floatToIntBits(time);
        if (absentPoses.containsKey(key)) {
            if (measure) metrics.poseCacheHits.incrementAndGet();
            return null;
        }
        var cached = historicalPoses.get(key);
        if (cached != null) {
            if (measure) metrics.poseCacheHits.incrementAndGet();
            return cached;
        }
        if (measure) {
            metrics.poseCacheMisses.incrementAndGet();
            metrics.historicalPoseRebuildCount.incrementAndGet();
        }
        var pose = reconstruct.get();
        if (pose == null) absentPoses.put(key, Boolean.TRUE);
        else historicalPoses.put(key, pose);
        return pose;
    }

    ActorPropTimelineSampler.Snapshot propSnapshot(float time, long paths, int appearance,
                                                   Supplier<ActorPropTimelineSampler.Snapshot> reconstruct) {
        var metrics = ActorPerformanceMetrics.get();
        boolean measure = metrics.isEnabled();
        var deps = ActorCacheDependencies.of(track);
        var epoch = propEpoch(deps, appearance);
        int key = Float.floatToIntBits(time);
        if (props != null && props.time() == key && props.epoch().equals(epoch)) {
            if (measure) metrics.propCacheHits.incrementAndGet();
            return props.snapshot();
        }
        if (measure) {
            metrics.propCacheMisses.incrementAndGet();
            if (props != null && !props.epoch().equals(epoch)) {
                metrics.propSnapshotInvalidations.incrementAndGet();
                if (props.epoch().propSig() != epoch.propSig()) {
                    metrics.invalidationByPropDefChange.incrementAndGet();
                } else {
                    recordPoseInvalidationReason(metrics, props.epoch().pose(), epoch.pose());
                }
            }
        }
        var snapshot = reconstruct.get();
        props = snapshot == null ? null : new PropEntry(key, epoch, snapshot);
        return snapshot;
    }

    private ClipEpoch clipEpoch(ActorCacheDependencies.TrackDeps deps) {
        return new ClipEpoch(
                track.samplingRevision(),
                ActorCacheDependencies.pathSignature(deps),
                ActorCacheDependencies.animationAssetSignature(deps),
                ActorCacheDependencies.builtinAnimationSignature(deps),
                ActorCacheDependencies.customRigSignature(track, actorRegistry),
                com.director.actor.group.ActorGroupClipInheritance.cacheKeyForActor(actorRegistry, track.getActorId()),
                resolveClockStyle());
    }

    private int resolveClockStyle() {
        // Phase 2.8-B-R1 / B-R02: when a registry is explicitly bound it is authoritative —
        // never fall back to the global singleton for a missing same-UUID actor.
        if (actorRegistry != null) {
            return ActorEventSources.clockStyle(track, actorRegistry);
        }
        // Legacy unbound callers (unit helpers without a runtime bind).
        return ActorEventSources.clockStyle(track);
    }

    private PoseEpoch poseEpoch(ActorCacheDependencies.TrackDeps deps, int appearance) {
        return new PoseEpoch(
                clipEpoch(deps),
                ActorCacheDependencies.relatedActorsSignature(track, actorRegistry, relatedTracks, appearanceLookup),
                appearance);
    }

    private PropEpoch propEpoch(ActorCacheDependencies.TrackDeps deps, int appearance) {
        return new PropEpoch(
                poseEpoch(deps, appearance),
                ActorCacheDependencies.propSignature(deps));
    }

    private static void recordClipInvalidationReason(ActorPerformanceMetrics m, ClipEpoch prev, ClipEpoch next) {
        if (prev.trackRevision() != next.trackRevision()) m.invalidationByTrackEdit.incrementAndGet();
        else if (prev.assetSig() != next.assetSig() || prev.builtinSig() != next.builtinSig()) m.invalidationByAssetChange.incrementAndGet();
        else if (prev.pathSig() != next.pathSig()) m.invalidationByPathChange.incrementAndGet();
        else m.invalidationByOther.incrementAndGet();
    }

    private static void recordPoseInvalidationReason(ActorPerformanceMetrics m, PoseEpoch prev, PoseEpoch next) {
        if (!prev.clips().equals(next.clips())) {
            recordClipInvalidationReason(m, prev.clips(), next.clips());
        } else if (prev.relatedSig() != next.relatedSig()) {
            m.invalidationByRelationChange.incrementAndGet();
        } else {
            m.invalidationByOther.incrementAndGet();
        }
    }
}
