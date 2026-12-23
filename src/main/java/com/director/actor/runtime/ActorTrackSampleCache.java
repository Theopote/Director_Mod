package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.prop.ActorPropTimelineSampler;
import com.director.actor.rig.skeleton.RigPose;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import com.director.timeline.playback.entity.ActorEventSources;
import java.util.List;

import java.util.function.Supplier;

/** Per-track caches for playback, historical poses, and prop reconstruction. */
final class ActorTrackSampleCache {
    private static final int HISTORY_CAPACITY = 64;

    record CommittedPose(Actor actor, EntitySample sample, RigPose pose) {}

    private record ClipEpoch(long trackRevision, long pathRevision, long assetRevision, long builtinRevision, long rigRevision, int clockStyle) {}
    private record PoseEpoch(ClipEpoch clips, long globalRevision, long assetRevision, int appearance) {}
    private record PlaybackEntry(int time, ClipEpoch epoch, EntitySample sample) {}
    private record PropEntry(int time, PoseEpoch epoch, ActorPropTimelineSampler.Snapshot snapshot) {}

    private final ActorTrack track;
    private final EntityClipSampler sampler;
    /** Runtime-bound registry used for clockStyle (B07); may be null for legacy callers. */
    private final ActorRegistry actorRegistry;
    private final BoundedTimeCache<EntitySample> historicalClips = new BoundedTimeCache<>(HISTORY_CAPACITY);
    private final BoundedTimeCache<CommittedPose> historicalPoses = new BoundedTimeCache<>(HISTORY_CAPACITY);
    private final BoundedTimeCache<Boolean> absentPoses = new BoundedTimeCache<>(HISTORY_CAPACITY);
    private PlaybackEntry playback;
    private ClipEpoch historicalClipEpoch;
    private PoseEpoch historicalPoseEpoch;
    private PropEntry props;

    ActorTrackSampleCache(ActorTrack track, EntityClipSampler sampler) {
        this(track, sampler, null);
    }

    ActorTrackSampleCache(ActorTrack track, EntityClipSampler sampler, ActorRegistry actorRegistry) {
        this.track = track;
        this.sampler = sampler;
        this.actorRegistry = actorRegistry;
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
        var epoch = clipEpoch(paths);
        int key = Float.floatToIntBits(time);
        if (windows.isEmpty() && playback != null && playback.time() == key && playback.epoch().equals(epoch)) {
            return playback.sample() == null ? null : playback.sample().copy();
        }
        if (!emitEvents) {
            if (!epoch.equals(historicalClipEpoch)) {
                historicalClips.clear();
                historicalClipEpoch = epoch;
            }
            var stored = historicalClips.get(key);
            if (stored != null) return stored.copy();
        }

        var sampled = !windows.isEmpty() ? sampler.samplePlayback(time, windows)
                : emitEvents ? sampler.sampleAt(time) : sampler.sampleSnapshot(time);
        var stored = sampled == null ? null : sampled.copy();
        if (stored != null) { stored.actionEvents.clear(); stored.actionOccurrences.clear(); }
        if (emitEvents) playback = new PlaybackEntry(key, epoch, stored);
        else if (stored != null) historicalClips.put(key, stored);
        return sampled;
    }

    CommittedPose committedPose(float time, long paths, int appearance, Supplier<CommittedPose> reconstruct) {
        var epoch = poseEpoch(paths, appearance);
        if (!epoch.equals(historicalPoseEpoch)) {
            historicalPoses.clear();
            absentPoses.clear();
            historicalPoseEpoch = epoch;
        }
        int key = Float.floatToIntBits(time);
        if (absentPoses.containsKey(key)) return null;
        var cached = historicalPoses.get(key);
        if (cached != null) return cached;
        var pose = reconstruct.get();
        if (pose == null) absentPoses.put(key, Boolean.TRUE);
        else historicalPoses.put(key, pose);
        return pose;
    }

    ActorPropTimelineSampler.Snapshot propSnapshot(float time, long paths, int appearance,
                                                   Supplier<ActorPropTimelineSampler.Snapshot> reconstruct) {
        var epoch = poseEpoch(paths, appearance);
        int key = Float.floatToIntBits(time);
        if (props != null && props.time() == key && props.epoch().equals(epoch)) return props.snapshot();
        var snapshot = reconstruct.get();
        props = snapshot == null ? null : new PropEntry(key, epoch, snapshot);
        return snapshot;
    }

    private ClipEpoch clipEpoch(long paths) {
        return new ClipEpoch(track.samplingRevision(), paths, AnimationAssetLibrary.getInstance().revision(),
                com.director.actor.animation.AnimationLibrary.getInstance().revision(),
                com.director.actor.rig.skeleton.CustomRigLibrary.getInstance().revision(),
                resolveClockStyle());
    }

    private int resolveClockStyle() {
        // Phase 2.8-B / B07: prefer the runtime-bound registry over the global singleton.
        if (actorRegistry != null && track.getActorRef() != null) {
            Actor bound = actorRegistry.getActor(track.getActorRef().getActorId()).orElse(null);
            if (bound != null) {
                return ActorEventSources.clockStyle(bound);
            }
        }
        return ActorEventSources.clockStyle(track);
    }

    private PoseEpoch poseEpoch(long paths, int appearance) {
        return new PoseEpoch(clipEpoch(paths), ActorTrack.globalSamplingRevision(),
                AnimationAssetLibrary.getInstance().revision(), appearance);
    }
}
