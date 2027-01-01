package com.director.actor.animation.asset;

import com.director.actor.rig.skeleton.RigDefinition;
import com.director.actor.rig.skeleton.RigPose;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Reusable sparse bone animation authored for one rig definition. */
public final class AnimationAsset {
    public static final int CURRENT_SCHEMA_VERSION = 1;

    private final String id;
    private String name;
    private final RigDefinition rig;
    private float duration;
    private AnimationLoopMode loopMode;
    private com.director.actor.animation.AnimationData.Purpose purpose = com.director.actor.animation.AnimationData.Purpose.PERFORMANCE;
    private String category = "";
    private String author = "";
    private String description = "";
    private final List<String> tags = new ArrayList<>();
    private final Runnable trackChanged = this::metadataChanged;
    private final Map<String, BoneTrack> boneTracks = new LinkedHashMap<>();
    private final List<AnimationMarker> markers = new ArrayList<>();
    private final java.util.Set<Runnable> metadataListeners = new java.util.HashSet<>();
    /** Project overlay / persistence hooks (C.2.4): fires on name, purpose, duration, tracks. */
    public void addMetadataListener(Runnable listener) { metadataListeners.add(listener); }
    public void removeMetadataListener(Runnable listener) { metadataListeners.remove(listener); }
    private transient long revision;
    public long revision() { return revision; }
    private void metadataChanged() {
        revision++;
        metadataListeners.forEach(Runnable::run);
    }

    public AnimationAsset(String id, String name, RigDefinition rig, float duration, AnimationLoopMode loopMode) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("Animation asset id must not be blank");
        if (!Float.isFinite(duration) || duration < 0f) throw new IllegalArgumentException("Duration must be finite and non-negative");
        this.id = id;
        this.name = name == null || name.isBlank() ? id : name;
        this.rig = Objects.requireNonNull(rig, "rig");
        this.duration = duration;
        this.loopMode = loopMode == null ? AnimationLoopMode.ONCE : loopMode;
    }

    public BoneTrack getOrCreateBoneTrack(String boneId) {
        rig.requireBoneIndex(boneId);
        BoneTrack track = boneTracks.get(boneId);
        if (track == null) {
            track = new BoneTrack();
            boneTracks.put(boneId, track);
            track.addOwner(trackChanged);
        }
        return track;
    }

    public Optional<BoneTrack> findBoneTrack(String boneId) { return Optional.ofNullable(boneTracks.get(boneId)); }

    /** Attach a detached authoring draft only when its transaction is committed. */
    public void attachBoneTrack(String boneId, BoneTrack track) {
        rig.requireBoneIndex(boneId);
        BoneTrack next = Objects.requireNonNull(track, "track");
        BoneTrack previous = boneTracks.put(boneId, next);
        if (previous != null && !boneTracks.containsValue(previous)) previous.removeOwner(trackChanged);
        next.addOwner(trackChanged);
        metadataChanged();
    }

    public boolean removeBoneTrack(String boneId) {
        BoneTrack removed = boneTracks.remove(boneId);
        if (removed == null) return false;
        if (!boneTracks.containsValue(removed)) removed.removeOwner(trackChanged);
        metadataChanged();
        return true;
    }

    public RigPose sample(float timelineTime) {
        return sample(timelineTime, loopMode);
    }

    public RigPose sample(float timelineTime, AnimationLoopMode playbackMode) {
        float localTime = normalizeTime(timelineTime, playbackMode);
        RigPose result = new RigPose(rig);
        for (Map.Entry<String, BoneTrack> entry : boneTracks.entrySet()) {
            if (entry.getValue().isEmpty()) continue;
            int boneIndex = rig.requireBoneIndex(entry.getKey());
            BoneTrack track = entry.getValue();
            result.applySample(boneIndex, track.translation().sampleIfKeyed(localTime),
                    track.rotation().sampleIfKeyed(localTime), track.scale().sampleIfKeyed(localTime));
        }
        return result;
    }

    public float normalizeTime(float time) {
        return normalizeTime(time, loopMode);
    }

    public float normalizeScaledTime(float time, float speed, AnimationLoopMode playbackMode) {
        if (!Float.isFinite(time) || !Float.isFinite(speed)) throw new IllegalArgumentException("Animation clock must be finite");
        return normalizeTime((double)time * Math.max(.01d,speed),playbackMode);
    }

    public RigPose sampleScaled(float time, float speed, AnimationLoopMode playbackMode) {
        return sample(normalizeScaledTime(time,speed,playbackMode),AnimationLoopMode.ONCE);
    }

    public float normalizeTime(float time, AnimationLoopMode playbackMode) {
        return normalizeTime((double)time,playbackMode);
    }

    private float normalizeTime(double time, AnimationLoopMode playbackMode) {
        if (!Double.isFinite(time))
            throw new IllegalArgumentException("Animation time must be finite: " + time);
        double safe = Math.max(0d, time);
        if (duration <= 0f) return 0f;
        AnimationLoopMode mode = playbackMode == null ? loopMode : playbackMode;
        return switch (mode) {
            case ONCE -> (float)Math.min(safe, duration);
            case LOOP -> (float)(safe % duration);
            case PING_PONG -> {
                double cycle = safe % ((double)duration * 2);
                yield (float)(cycle <= duration ? cycle : (double)duration * 2 - cycle);
            }
        };
    }

    public void addMarker(AnimationMarker marker) {
        Objects.requireNonNull(marker, "marker");
        if (marker.time() > duration) throw new IllegalArgumentException("Marker lies beyond animation duration");
        if (marker.eventId()!=null && markers.stream().anyMatch(m->marker.eventId().equals(m.eventId())))
            throw new IllegalArgumentException("重复的动作事件标识");
        markers.add(marker);
        markers.sort(java.util.Comparator.comparingDouble(AnimationMarker::time));
        metadataChanged();
    }

    public void setMarkers(List<AnimationMarker> next) {
        var ordered = new ArrayList<>(List.copyOf(next));
        if (ordered.stream().anyMatch(marker -> marker.time() > duration))
            throw new IllegalArgumentException("Marker lies beyond animation duration");
        var ids=new java.util.HashSet<java.util.UUID>();
        for (var marker:ordered) if (marker.eventId()!=null && !ids.add(marker.eventId()))
            throw new IllegalArgumentException("重复的动作事件标识");
        ordered.sort(java.util.Comparator.comparingDouble(AnimationMarker::time));
        markers.clear();
        markers.addAll(ordered);
        metadataChanged();
    }

    public int schemaVersion() { return CURRENT_SCHEMA_VERSION; }
    public String id() { return id; }
    public com.director.actor.animation.AnimationData.Purpose purpose() { return purpose; }
    public void setPurpose(com.director.actor.animation.AnimationData.Purpose purpose) {
        Objects.requireNonNull(purpose);
        if (this.purpose != purpose) { this.purpose=purpose; metadataChanged(); }
    }
    public String name() { return name; }
    public void setName(String name) {
        String next = name == null || name.isBlank() ? id : name;
        if (!this.name.equals(next)) { this.name=next; metadataChanged(); }
    }
    public RigDefinition rig() { return rig; }
    public String rigId() { return rig.id(); }
    public float duration() { return duration; }

    /** Latest keyframe or marker time; {@code 0} when the asset has no authored timing content. */
    public float latestAuthoredTime() {
        float latest = 0f;
        for (BoneTrack track : boneTracks.values()) {
            latest = Math.max(latest, latestKeyTime(track.translation()));
            latest = Math.max(latest, latestKeyTime(track.rotation()));
            latest = Math.max(latest, latestKeyTime(track.scale()));
        }
        for (AnimationMarker marker : markers) latest = Math.max(latest, marker.time());
        return latest;
    }

    /**
     * Rejects a duration shorter than any keyframe or marker so persistence round-trips stay valid.
     * Use an explicit truncate/scale API if authored content must be rewritten.
     */
    public void setDuration(float duration) {
        if (!Float.isFinite(duration) || duration < 0f) throw new IllegalArgumentException("Duration must be finite and non-negative");
        if (Float.compare(this.duration, duration) == 0) return;
        float latest = latestAuthoredTime();
        if (duration < latest) throw new IllegalArgumentException(
                "Duration " + duration + " is shorter than authored content at " + latest);
        this.duration = duration;
        metadataChanged();
    }

    private static float latestKeyTime(KeyframeTrack<?> track) {
        float latest = 0f;
        for (ChannelKeyframe<?> frame : track.keyframes()) latest = Math.max(latest, frame.time());
        return latest;
    }
    public AnimationLoopMode loopMode() { return loopMode; }
    public void setLoopMode(AnimationLoopMode loopMode) {
        AnimationLoopMode next = Objects.requireNonNull(loopMode, "loopMode");
        if (this.loopMode == next) return;
        this.loopMode = next;
        metadataChanged();
    }
    public Map<String, BoneTrack> boneTracks() { return Collections.unmodifiableMap(boneTracks); }
    public List<AnimationMarker> markers() { return Collections.unmodifiableList(markers); }

    private com.director.actor.animation.pack.EnsembleTemplate.Link ensembleLink;
    public com.director.actor.animation.pack.EnsembleTemplate.Link ensembleLink() { return ensembleLink; }
    public void setEnsembleLink(com.director.actor.animation.pack.EnsembleTemplate.Link value) { ensembleLink=value; }

    private com.director.actor.animation.ActorPerformance.Recipe recipe;
    public com.director.actor.animation.ActorPerformance.Recipe recipe() { return recipe; }
    public void setRecipe(com.director.actor.animation.ActorPerformance.Recipe value) {
        recipe=value;
        metadataChanged();
    }

    public String category() { return category; }
    public void setCategory(String category) {
        String next = category == null ? "" : category.trim();
        if (!this.category.equals(next)) { this.category = next; metadataChanged(); }
    }

    public String author() { return author; }
    public void setAuthor(String author) {
        String next = author == null ? "" : author.trim();
        if (!this.author.equals(next)) { this.author = next; metadataChanged(); }
    }

    public String description() { return description; }
    public void setDescription(String description) {
        String next = description == null ? "" : description.trim();
        if (!this.description.equals(next)) { this.description = next; metadataChanged(); }
    }

    public List<String> tags() { return Collections.unmodifiableList(tags); }
    public void setTags(List<String> next) {
        List<String> normalized = new ArrayList<>();
        if (next != null) {
            for (String tag : next) {
                if (tag != null && !tag.isBlank()) {
                    String trimmed = tag.trim();
                    if (!normalized.contains(trimmed)) normalized.add(trimmed);
                }
            }
        }
        if (!this.tags.equals(normalized)) {
            this.tags.clear();
            this.tags.addAll(normalized);
            metadataChanged();
        }
    }
}
