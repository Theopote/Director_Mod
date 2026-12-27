package com.director.actor;

import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.model.entity.EntitySpawnClip;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Project-level actor group / troupe.
 *
 * <p>ActorGroup stores membership, group-level staging policy, and optional group-level
 * behavior sub-clips ({@link #getGroupClips()}) that members inherit by default unless
 * overridden by a member's own clip on the same channel and time window.</p>
 */
public final class ActorGroup {
    private static final AtomicLong GLOBAL_GROUP_CLIPS_REVISION = new AtomicLong();

    public static long globalGroupClipsRevision() {
        return GLOBAL_GROUP_CLIPS_REVISION.get();
    }
    public enum FormationType {
        FREE,
        LINE,
        CIRCLE,
        GRID,
        FOLLOW_LEADER
    }

    public enum DelayPolicy {
        NONE,
        SEQUENTIAL,
        WAVE,
        RANDOM
    }

    private Long randomSeed;
    public long getRandomSeed() { return randomSeed == null ? groupId.getMostSignificantBits() ^ groupId.getLeastSignificantBits() : randomSeed; }
    public void setRandomSeed(long value) { randomSeed = value; }
    private final UUID groupId;
    private String name;
    private final Set<UUID> actorIds = new LinkedHashSet<>();
    private FormationType formationType = FormationType.FREE;
    private DelayPolicy delayPolicy = DelayPolicy.NONE;
    private float delayStepSeconds = 0.1f;
    private float formationSpacing = 2.0f;
    private final List<EntityClip> groupClips = new ArrayList<>();
    private long groupClipsRevision;

    public ActorGroup(String name) {
        this(UUID.randomUUID(), name);
    }

    public ActorGroup(UUID groupId, String name) {
        this.groupId = Objects.requireNonNull(groupId, "groupId");
        this.name = (name == null || name.isBlank()) ? "Actor Group" : name.trim();
    }

    public UUID getGroupId() {
        return groupId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        if (name != null && !name.isBlank()) {
            this.name = name.trim();
        }
    }

    public List<UUID> getActorIds() {
        return List.copyOf(actorIds);
    }

    public boolean addActor(UUID actorId) {
        boolean added = actorId != null && actorIds.add(actorId);
        if (added) bumpGroupClipsRevision();
        return added;
    }

    public boolean removeActor(UUID actorId) {
        boolean removed = actorId != null && actorIds.remove(actorId);
        if (removed) bumpGroupClipsRevision();
        return removed;
    }

    public boolean containsActor(UUID actorId) {
        return actorId != null && actorIds.contains(actorId);
    }

    public void clearActors() {
        if (!actorIds.isEmpty()) {
            actorIds.clear();
            bumpGroupClipsRevision();
        }
    }

    public int size() {
        return actorIds.size();
    }

    public FormationType getFormationType() {
        return formationType;
    }

    public void setFormationType(FormationType formationType) {
        FormationType next = formationType != null ? formationType : FormationType.FREE;
        if (this.formationType != next) {
            this.formationType = next;
            bumpGroupClipsRevision();
        }
    }

    public DelayPolicy getDelayPolicy() {
        return delayPolicy;
    }

    public void setDelayPolicy(DelayPolicy delayPolicy) {
        this.delayPolicy = delayPolicy != null ? delayPolicy : DelayPolicy.NONE;
    }

    public float getDelayStepSeconds() {
        return delayStepSeconds;
    }

    public void setDelayStepSeconds(float delayStepSeconds) {
        if (Float.isFinite(delayStepSeconds)) this.delayStepSeconds = Math.max(0.0f, delayStepSeconds);
    }

    public float getFormationSpacing() {
        return formationSpacing;
    }

    public void setFormationSpacing(float formationSpacing) {
        if (Float.isFinite(formationSpacing)) {
            this.formationSpacing = Math.max(0.1f, formationSpacing);
            bumpGroupClipsRevision();
        }
    }

    // ==================== Group-Level Inherited Sub-Clips ====================

    public long groupClipsRevision() {
        return groupClipsRevision;
    }

    public void bumpGroupClipsRevision() {
        groupClipsRevision++;
        GLOBAL_GROUP_CLIPS_REVISION.incrementAndGet();
    }

    public List<EntityClip> getGroupClips() {
        return List.copyOf(groupClips);
    }

    public boolean addGroupClip(EntityClip clip) {
        if (clip == null || clip instanceof EntitySpawnClip) return false;
        for (EntityClip existing : groupClips) {
            if (existing == clip || existing.getId().equals(clip.getId())) return false;
        }
        groupClips.add(clip);
        bumpGroupClipsRevision();
        return true;
    }

    public boolean removeGroupClip(UUID clipId) {
        if (clipId == null) return false;
        boolean removed = groupClips.removeIf(c -> clipId.equals(c.getId()));
        if (removed) bumpGroupClipsRevision();
        return removed;
    }

    public EntityClip findGroupClip(UUID clipId) {
        if (clipId == null) return null;
        for (EntityClip c : groupClips) {
            if (clipId.equals(c.getId())) return c;
        }
        return null;
    }

    public void clearGroupClips() {
        if (!groupClips.isEmpty()) {
            groupClips.clear();
            bumpGroupClipsRevision();
        }
    }
}
