package com.director.ui.actor.group;

import com.director.actor.ActorGroup;
import com.director.actor.ActorRegistryManager;
import com.director.actor.action.ActorActionType;
import com.director.actor.group.ActorGroupClipInheritance;
import com.director.actor.group.ActorGroupController;
import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.prop.PropEventParameters;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.*;
import com.director.ui.timeline.commands.TimelineCommand;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

import java.util.*;

/**
 * Group-level sub-clip aggregation and atomic authoring service.
 *
 * <p>Supports two storage modes seamlessly:</p>
 * <ul>
 *   <li><b>Group-owned sub-clips (primary):</b> A single {@link EntityClip} stored on
 *       {@link ActorGroup#getGroupClips()} and inherited at runtime by all group members via
 *       {@link ActorGroupClipInheritance}, with per-channel and per-time-window member override.</li>
 *   <li><b>Legacy batch sub-clips:</b> Member {@link ActorTrack} clips sharing a
 *       {@link EntityClip#getGroupBatchId()} (including {@link GroupRouteMode#LEADER_FOLLOW}
 *       relation chains and projects saved prior to group-owned clips).</li>
 * </ul>
 */
public final class ActorGroupSubClipService {

    public static final float MIN_SUB_CLIP_DURATION = 0.1f;
    private static final ActorGroupController GROUP_CONTROLLER = ActorGroupController.getInstance();

    public enum SubClipKind {
        ROUTE(0xFF42A5F5),
        ACTION(0xFFAB47BC),
        LOOK_AT(0xFF26A69A),
        PROP(0xFFFFB74D),
        RELATION(0xFF7E57C2);

        private final int colorRgba;

        SubClipKind(int colorRgba) {
            this.colorRgba = colorRgba;
        }

        public int colorRgba() {
            return colorRgba;
        }

        /** Mutually exclusive kinds cannot overlap in time on the same group lane. */
        public boolean isExclusive() {
            return this != PROP;
        }
    }

    public enum GroupRouteMode {
        /** Every member gets a formation-offset copy of the chosen path. */
        FORMATION_OFFSET,
        /** Leader (#1) walks the path while members #2..N follow via FOLLOW/RELATIVE_POSITION relations. */
        LEADER_FOLLOW
    }

    public record LinkedClip(TimelineTrack track, ActorTrack actorTrack, EntityClip clip, EntityTimelineClip wrapper) {}

    public record GroupSubClip(
            UUID batchId,
            UUID groupId,
            SubClipKind kind,
            String label,
            float startTime,
            float endTime,
            List<LinkedClip> clips,
            EntityClip groupClip,
            List<TimelineTrack> groupTracks) {

        public boolean isGroupOwned() {
            return groupClip != null;
        }

        public float duration() {
            return Math.max(0f, endTime - startTime);
        }

        public boolean hasLockedTrack() {
            if (isGroupOwned()) {
                for (TimelineTrack t : groupTracks) {
                    if (t != null && t.isLocked()) return true;
                }
                return false;
            }
            for (LinkedClip lc : clips) {
                if (lc.track() != null && lc.track().isLocked()) return true;
            }
            return false;
        }

        public int memberCount() {
            if (isGroupOwned()) {
                return groupTracks.size();
            }
            Set<TimelineTrack> unique = Collections.newSetFromMap(new IdentityHashMap<>());
            for (LinkedClip lc : clips) {
                if (lc.track() != null) unique.add(lc.track());
            }
            return unique.size();
        }
    }

    private ActorGroupSubClipService() {}

    /**
     * Collects all group sub-clips for {@code group} in {@code model}:
     * both group-owned clips from {@link ActorGroup#getGroupClips()} and legacy
     * member clips linked by {@code groupBatchId}.
     */
    public static List<GroupSubClip> collectGroupSubClips(TimelineModel model, ActorGroup group) {
        if (model == null || group == null) return List.of();
        List<TimelineTrack> tracks = ActorGroupTimelineCommandService.getInstance().resolveGroupTracks(model, group);
        List<TimelineTrack> trackSnapshot = List.copyOf(tracks);

        List<GroupSubClip> result = new ArrayList<>();

        // 1. Group-owned sub-clips (single source of truth on ActorGroup)
        for (EntityClip gClip : group.getGroupClips()) {
            if (gClip == null || gClip instanceof EntitySpawnClip) continue;
            float s = gClip.getStartTime();
            float e = gClip.getEndTime();
            if (!Float.isFinite(s) || !Float.isFinite(e) || e < s) continue;
            SubClipKind kind = classifyClip(gClip);
            String label = (gClip.getName() != null && !gClip.getName().isBlank()) ? gClip.getName() : kind.name();
            result.add(new GroupSubClip(gClip.getId(), group.getGroupId(), kind, label,
                    s, e, List.of(), gClip, trackSnapshot));
        }

        // 2. Legacy / leader-follow batch clips on member tracks
        if (!tracks.isEmpty()) {
            Map<UUID, List<LinkedClip>> byBatch = new LinkedHashMap<>();
            for (TimelineTrack track : tracks) {
                ActorTrack payload = track.getActorTrackPayload();
                if (payload == null) continue;
                for (EntityClip clip : payload.getClips()) {
                    if (clip == null || clip instanceof EntitySpawnClip) continue;
                    UUID batchId = clip.getGroupBatchId();
                    if (batchId == null) continue;
                    byBatch.computeIfAbsent(batchId, k -> new ArrayList<>())
                            .add(new LinkedClip(track, payload, clip, clip.getTimelineClip()));
                }
            }
            for (var entry : byBatch.entrySet()) {
                List<LinkedClip> list = entry.getValue();
                float minStart = Float.POSITIVE_INFINITY;
                float maxEnd = Float.NEGATIVE_INFINITY;
                SubClipKind kind = classifyBatch(list);
                String label = resolveBatchLabel(list, kind);
                for (LinkedClip lc : list) {
                    minStart = Math.min(minStart, lc.clip().getStartTime());
                    maxEnd = Math.max(maxEnd, lc.clip().getEndTime());
                }
                if (Float.isFinite(minStart) && Float.isFinite(maxEnd) && maxEnd >= minStart) {
                    result.add(new GroupSubClip(entry.getKey(), group.getGroupId(), kind, label,
                            minStart, maxEnd, List.copyOf(list), null, trackSnapshot));
                }
            }
        }
        result.sort(Comparator.comparingInt((GroupSubClip s) -> s.kind().ordinal())
                .thenComparingDouble(GroupSubClip::startTime));
        return result;
    }

    /**
     * Counts how many members of {@code group} currently have their own track clip
     * overriding {@code sub} (on the same channel and overlapping time window).
     */
    public static int countOverriddenMembers(TimelineModel model, ActorGroup group, GroupSubClip sub) {
        if (model == null || group == null || sub == null || !sub.isGroupOwned()) return 0;
        int overridden = 0;
        for (TimelineTrack track : sub.groupTracks()) {
            ActorTrack payload = track != null ? track.getActorTrackPayload() : null;
            if (payload != null && ActorGroupClipInheritance.isOverriddenByMember(payload, sub.groupClip())) {
                overridden++;
            }
        }
        return overridden;
    }

    public static Optional<GroupSubClip> findSubClip(TimelineModel model, ActorGroup group, UUID batchId) {
        if (batchId == null) return Optional.empty();
        for (GroupSubClip sub : collectGroupSubClips(model, group)) {
            if (batchId.equals(sub.batchId())) return Optional.of(sub);
        }
        return Optional.empty();
    }

    /** Returns {@code true} if {@code [start, end]} overlaps any other sub-clip of the same exclusive kind. */
    public static boolean overlapsSameKind(
            TimelineModel model, ActorGroup group, SubClipKind kind,
            float start, float end, UUID ignoreBatchId) {
        if (kind == null || !kind.isExclusive()) return false;
        for (GroupSubClip other : collectGroupSubClips(model, group)) {
            if (other.kind() != kind) continue;
            if (ignoreBatchId != null && ignoreBatchId.equals(other.batchId())) continue;
            if (start < other.endTime() - 1e-4f && end > other.startTime() + 1e-4f) {
                return true;
            }
        }
        return false;
    }

    /**
     * Resolves a non-overlapping {@code [start, end]} window for a new exclusive sub-clip:
     * if {@code start} falls inside an existing same-kind sub-clip, advances {@code start} to that
     * sub-clip's end; if a later sub-clip starts before {@code start + duration}, trims {@code end}.
     * Returns {@code null} if no valid slot {@code >= MIN_SUB_CLIP_DURATION} is available.
     */
    public static float[] resolveNonOverlappingRange(
            TimelineModel model, ActorGroup group, SubClipKind kind, float start, float duration) {
        float s = Math.max(0f, start);
        float d = Math.max(MIN_SUB_CLIP_DURATION, duration);
        if (kind == null || !kind.isExclusive()) {
            return new float[]{s, s + d};
        }
        List<GroupSubClip> sameKind = collectGroupSubClips(model, group).stream()
                .filter(c -> c.kind() == kind)
                .sorted(Comparator.comparingDouble(GroupSubClip::startTime))
                .toList();
        for (GroupSubClip other : sameKind) {
            if (s >= other.startTime() - 1e-4f && s < other.endTime() - 1e-4f) {
                s = other.endTime();
            }
        }
        float e = s + d;
        for (GroupSubClip other : sameKind) {
            if (other.startTime() >= s - 1e-4f && other.startTime() < e - 1e-4f) {
                e = other.startTime();
                break;
            }
        }
        if (e - s < MIN_SUB_CLIP_DURATION - 1e-4f) {
            return null;
        }
        return new float[]{s, e};
    }

    /**
     * Computes the merged {@code [minSpawnStart, maxSpawnEnd]} across all {@link EntitySpawnClip}s
     * of {@code group}'s member tracks, or {@code null} if no spawn clips exist.
     */
    public static float[] computeGroupSpawnBounds(TimelineModel model, ActorGroup group) {
        if (model == null || group == null) return null;
        float minS = Float.POSITIVE_INFINITY;
        float maxE = Float.NEGATIVE_INFINITY;
        for (TimelineTrack track : ActorGroupTimelineCommandService.getInstance().resolveGroupTracks(model, group)) {
            ActorTrack payload = track.getActorTrackPayload();
            if (payload == null) continue;
            for (EntityClip clip : payload.getClips()) {
                if (clip instanceof EntitySpawnClip) {
                    if (Float.isFinite(clip.getStartTime())) minS = Math.min(minS, clip.getStartTime());
                    if (Float.isFinite(clip.getEndTime())) maxE = Math.max(maxE, clip.getEndTime());
                }
            }
        }
        return (Float.isFinite(minS) && Float.isFinite(maxE) && maxE > minS) ? new float[]{minS, maxE} : null;
    }

    /** Returns the distinct present {@link SubClipKind}s for {@code group} in canonical display order. */
    public static Map<SubClipKind, List<GroupSubClip>> groupSubClipsByKind(TimelineModel model, ActorGroup group) {
        Map<SubClipKind, List<GroupSubClip>> grouped = new EnumMap<>(SubClipKind.class);
        for (GroupSubClip sub : collectGroupSubClips(model, group)) {
            grouped.computeIfAbsent(sub.kind(), k -> new ArrayList<>()).add(sub);
        }
        return grouped;
    }

    /**
     * Applies a path directly from {@link ActorPathLibraryManager} to the whole group in one atomic command.
     *
     * @return the new {@code groupBatchId}, or {@code null} if nothing could be created
     */
    public static UUID applyGroupPath(
            TimelineModel model,
            ActorGroup group,
            UUID pathId,
            float startTime,
            float duration,
            GroupRouteMode mode) {
        if (model == null || group == null || pathId == null
                || model.isPlaying() || model.isScrubbing()
                || !Float.isFinite(startTime) || startTime < 0f
                || !Float.isFinite(duration) || duration < MIN_SUB_CLIP_DURATION) {
            return null;
        }
        float[] spawnBounds = computeGroupSpawnBounds(model, group);
        if (spawnBounds != null) {
            startTime = Math.clamp(startTime, spawnBounds[0], Math.max(spawnBounds[0], spawnBounds[1] - MIN_SUB_CLIP_DURATION));
            duration = Math.min(duration, spawnBounds[1] - startTime);
            if (duration < MIN_SUB_CLIP_DURATION - 1e-4f) return null;
        }
        float[] slot = resolveNonOverlappingRange(model, group, SubClipKind.ROUTE, startTime, duration);
        if (slot == null) return null;
        if (spawnBounds != null && slot[1] > spawnBounds[1]) {
            slot[1] = spawnBounds[1];
            if (slot[1] - slot[0] < MIN_SUB_CLIP_DURATION - 1e-4f) return null;
        }
        startTime = slot[0];
        duration = slot[1] - slot[0];
        ActorPathDefinition path = ActorPathLibraryManager.getInstance().getAll().stream()
                .filter(p -> pathId.equals(p.getId())).findFirst().orElse(null);
        if (path == null || path.getWaypoints().size() < 2) return null;

        var service = ActorGroupTimelineCommandService.getInstance();
        List<TimelineTrack> tracks = service.resolveGroupTracks(model, group);
        List<TimelineTrack> eligible = new ArrayList<>();
        for (TimelineTrack t : tracks) {
            if (!t.isLocked() && !t.isMuted() && t.getActorTrackPayload() != null) {
                eligible.add(t);
            }
        }
        if (eligible.isEmpty()) return null;

        UUID batchId = UUID.randomUUID();
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        List<TimelineTrack> touched = new ArrayList<>();
        List<Vector3f> baseWaypoints = path.getWaypoints();
        float headingYaw = computeHeadingYaw(baseWaypoints);
        Vector3f firstPt = baseWaypoints.getFirst();
        var formations = GROUP_CONTROLLER.calculateFormation(
                group, new Vec3d(firstPt.x, firstPt.y, firstPt.z), headingYaw);
        var triggers = GROUP_CONTROLLER.applyDelayPolicy(group, ActorActionType.WALK, startTime);

        if (mode == GroupRouteMode.LEADER_FOLLOW) {
            TimelineTrack leaderTrack = eligible.getFirst();
            UUID leaderId = leaderTrack.getActorTrackPayload().getActorId();
            ActorRouteClip leaderRoute = new ActorRouteClip(path.getName(), startTime, startTime + duration);
            leaderRoute.setSourcePathId(path.getId());
            leaderRoute.setWaypoints(copyPoints(baseWaypoints, new Vector3f()));
            leaderRoute.setInterpolationMode(path.getInterpolationMode());
            leaderRoute.setGroupBatchId(batchId);
            touched.add(leaderTrack);
            changes.add(addClipChange(leaderTrack, leaderRoute));

            float spacing = Math.max(ActorRelationClip.MIN_DISTANCE, group.getFormationSpacing());
            UUID prevFollower = leaderId;
            Vec3d leaderFormPos = formationPosFor(formations, leaderId, new Vec3d(firstPt.x, firstPt.y, firstPt.z));
            for (int i = 1; i < eligible.size(); i++) {
                TimelineTrack memberTrack = eligible.get(i);
                UUID memberId = memberTrack.getActorTrackPayload().getActorId();
                ActorRelationClip rel = new ActorRelationClip(path.getName(), startTime, startTime + duration);
                rel.setGroupBatchId(batchId);
                if (group.getFormationType() == ActorGroup.FormationType.FOLLOW_LEADER) {
                    rel.setRelationType(ActorRelationClip.RelationType.FOLLOW);
                    rel.setTargetActorId(prevFollower);
                    rel.setDistance(Math.min(ActorRelationClip.MAX_DISTANCE, spacing));
                    rel.setMaintainLookAt(true);
                    prevFollower = memberId;
                } else {
                    Vec3d mPos = formationPosFor(formations, memberId, leaderFormPos);
                    double dx = mPos.x - leaderFormPos.x;
                    double dz = mPos.z - leaderFormPos.z;
                    float dist = (float) Math.hypot(dx, dz);
                    if (dist < ActorRelationClip.MIN_DISTANCE) {
                        dist = Math.min(ActorRelationClip.MAX_DISTANCE, spacing * i);
                        dx = dist;
                        dz = 0;
                    }
                    float angleDeg = (float) Math.toDegrees(Math.atan2(-dx, dz));
                    rel.setRelationType(ActorRelationClip.RelationType.RELATIVE_POSITION);
                    rel.setTargetActorId(leaderId);
                    rel.setDistance(Math.clamp(dist, ActorRelationClip.MIN_DISTANCE, ActorRelationClip.MAX_DISTANCE));
                    rel.setAngle(angleDeg);
                    rel.setMaintainLookAt(false);
                }
                touched.add(memberTrack);
                changes.add(addClipChange(memberTrack, rel));
            }
        } else {
            // Group-owned route: 1 single ActorRouteClip stored on ActorGroup;
            // each member inherits it at runtime with its own formation offset (unless overridden).
            ActorRouteClip route = new ActorRouteClip(path.getName(), startTime, startTime + duration);
            route.setSourcePathId(path.getId());
            route.setWaypoints(copyPoints(baseWaypoints, new Vector3f()));
            route.setInterpolationMode(path.getInterpolationMode());
            changes.add(addGroupOwnedClipChange(group, route));
            touched.addAll(eligible);
            var res = ActorGroupEditCommand.execute(model, "Apply group path: " + path.getName(), touched, changes);
            return res == TimelineCommand.Result.APPLIED ? route.getId() : null;
        }

        if (changes.isEmpty()) return null;
        var res = ActorGroupEditCommand.execute(model, "Apply group path: " + path.getName(), touched, changes);
        return res == TimelineCommand.Result.APPLIED ? batchId : null;
    }

    /**
     * Applies a group-owned LookAt clip to {@code group} in one atomic command.
     * Every member inherits it at runtime unless that member has its own LookAt clip
     * covering the same time window.
     *
     * @return the new group clip ID, or {@code null} if nothing could be created
     */
    public static UUID applyGroupLookAt(
            TimelineModel model,
            ActorGroup group,
            EntityLookAtClip.TargetMode targetMode,
            Vector3f worldPoint,
            UUID targetActorId,
            float startTime,
            float duration) {
        if (model == null || group == null || targetMode == null
                || model.isPlaying() || model.isScrubbing()
                || !Float.isFinite(startTime) || startTime < 0f
                || !Float.isFinite(duration) || duration < MIN_SUB_CLIP_DURATION) {
            return null;
        }
        float[] slot = clampAndResolveSlot(model, group, SubClipKind.LOOK_AT, startTime, duration);
        if (slot == null) return null;
        var service = ActorGroupTimelineCommandService.getInstance();
        List<TimelineTrack> tracks = service.resolveGroupTracks(model, group);
        for (TimelineTrack t : tracks) {
            if (t.isLocked()) return null;
        }
        String label = switch (targetMode) {
            case CAMERA -> "LookAt: Camera";
            case WORLD_POINT -> "LookAt: Point";
            case ENTITY_UUID -> "LookAt: Actor";
        };
        EntityLookAtClip look = EntityLookAtClip.authored(label, slot[0], slot[1]);
        look.setMode(targetMode);
        if (targetMode == EntityLookAtClip.TargetMode.WORLD_POINT && worldPoint != null) {
            look.setWorldPoint(worldPoint.x, worldPoint.y, worldPoint.z);
        } else if (targetMode == EntityLookAtClip.TargetMode.ENTITY_UUID) {
            look.setTargetEntityUuid(targetActorId);
        }
        List<ActorGroupEditCommand.Change> changes = List.of(addGroupOwnedClipChange(group, look));
        var res = ActorGroupEditCommand.execute(model, "Apply group LookAt", tracks, changes);
        return res == TimelineCommand.Result.APPLIED ? look.getId() : null;
    }

    /**
     * Applies a group-owned skeletal animation clip to {@code group} in one atomic command.
     */
    public static UUID applyGroupAnimation(
            TimelineModel model,
            ActorGroup group,
            String animationId,
            String displayName,
            EntityAnimationClip.AnimationSource source,
            float startTime,
            float duration,
            boolean loop) {
        if (model == null || group == null || animationId == null || animationId.isBlank()
                || model.isPlaying() || model.isScrubbing()
                || !Float.isFinite(startTime) || startTime < 0f
                || !Float.isFinite(duration) || duration < MIN_SUB_CLIP_DURATION) {
            return null;
        }
        float[] slot = clampAndResolveSlot(model, group, SubClipKind.ACTION, startTime, duration);
        if (slot == null) return null;
        List<TimelineTrack> tracks = ActorGroupTimelineCommandService.getInstance().resolveGroupTracks(model, group);
        for (TimelineTrack t : tracks) {
            if (t.isLocked()) return null;
        }
        String label = (displayName != null && !displayName.isBlank()) ? displayName : animationId;
        EntityAnimationClip anim = new EntityAnimationClip(label, slot[0], slot[1]);
        anim.setAnimationId(animationId);
        anim.setSource(source != null ? source : EntityAnimationClip.AnimationSource.BUILT_IN);
        anim.setLoop(loop);
        var res = ActorGroupEditCommand.execute(model, "Apply group animation: " + label,
                tracks, List.of(addGroupOwnedClipChange(group, anim)));
        return res == TimelineCommand.Result.APPLIED ? anim.getId() : null;
    }

    /**
     * Applies a group-owned prop attachment clip to {@code group} in one atomic command.
     */
    public static UUID applyGroupProp(
            TimelineModel model,
            ActorGroup group,
            String propId,
            String displayName,
            String slotName,
            float startTime,
            float duration) {
        if (model == null || group == null || propId == null || propId.isBlank()
                || model.isPlaying() || model.isScrubbing()
                || !Float.isFinite(startTime) || startTime < 0f
                || !Float.isFinite(duration) || duration < MIN_SUB_CLIP_DURATION) {
            return null;
        }
        float[] slot = clampAndResolveSlot(model, group, SubClipKind.PROP, startTime, duration);
        if (slot == null) return null;
        List<TimelineTrack> tracks = ActorGroupTimelineCommandService.getInstance().resolveGroupTracks(model, group);
        for (TimelineTrack t : tracks) {
            if (t.isLocked()) return null;
        }
        String label = (displayName != null && !displayName.isBlank()) ? displayName : propId;
        String resolvedSlot = (slotName != null && !slotName.isBlank()) ? slotName : "MAIN_HAND";
        EntityActionClip propClip = new EntityActionClip(label, slot[0], slot[1]);
        propClip.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("propId", propId);
        params.put("slot", resolvedSlot);
        propClip.setParams(params);
        var res = ActorGroupEditCommand.execute(model, "Apply group prop: " + label,
                tracks, List.of(addGroupOwnedClipChange(group, propClip)));
        return res == TimelineCommand.Result.APPLIED ? propClip.getId() : null;
    }

    private static float[] clampAndResolveSlot(
            TimelineModel model, ActorGroup group, SubClipKind kind, float startTime, float duration) {
        float[] spawnBounds = computeGroupSpawnBounds(model, group);
        if (spawnBounds != null) {
            startTime = Math.clamp(startTime, spawnBounds[0], Math.max(spawnBounds[0], spawnBounds[1] - MIN_SUB_CLIP_DURATION));
            duration = Math.min(duration, spawnBounds[1] - startTime);
            if (duration < MIN_SUB_CLIP_DURATION - 1e-4f) return null;
        }
        float[] slot = resolveNonOverlappingRange(model, group, kind, startTime, duration);
        if (slot == null) return null;
        if (spawnBounds != null && slot[1] > spawnBounds[1]) {
            slot[1] = spawnBounds[1];
            if (slot[1] - slot[0] < MIN_SUB_CLIP_DURATION - 1e-4f) return null;
        }
        return slot;
    }

    /** Shifts every linked clip in {@code sub} (or the single group-owned clip) by {@code deltaTime}. */
    public static boolean shiftGroupSubClip(TimelineModel model, GroupSubClip sub, float deltaTime) {
        if (model == null || sub == null || (!sub.isGroupOwned() && sub.clips().isEmpty())
                || model.isPlaying() || model.isScrubbing()
                || !Float.isFinite(deltaTime) || Math.abs(deltaTime) < 1e-4f) {
            return false;
        }
        if (sub.hasLockedTrack()) return false;
        ActorGroup group = ActorRegistryManager.getInstance().getGroup(sub.groupId()).orElse(null);
        float[] spawnBounds = computeGroupSpawnBounds(model, group);
        float minDelta = spawnBounds != null ? (spawnBounds[0] - sub.startTime()) : -sub.startTime();
        float maxDelta = spawnBounds != null ? (spawnBounds[1] - sub.endTime()) : Float.POSITIVE_INFINITY;
        if (minDelta > maxDelta) return false;
        float clampedDelta = Math.clamp(deltaTime, minDelta, maxDelta);
        if (Math.abs(clampedDelta) < 1e-4f) return false;
        if (group != null && overlapsSameKind(model, group, sub.kind(),
                sub.startTime() + clampedDelta, sub.endTime() + clampedDelta, sub.batchId())) {
            return false;
        }

        if (sub.isGroupOwned()) {
            if (group == null) return false;
            EntityClip clip = sub.groupClip();
            float oldS = clip.getStartTime();
            float oldE = clip.getEndTime();
            float newS = Math.max(0f, oldS + clampedDelta);
            float newE = Math.max(newS + MIN_SUB_CLIP_DURATION, oldE + clampedDelta);
            var change = new ActorGroupEditCommand.Change(
                    () -> {
                        clip.setTimeRange(oldS, oldE);
                        group.bumpGroupClipsRevision();
                        ActorRegistryManager.scheduleSave();
                    },
                    () -> {
                        clip.setTimeRange(newS, newE);
                        group.bumpGroupClipsRevision();
                        ActorRegistryManager.scheduleSave();
                    });
            var res = ActorGroupEditCommand.execute(model, "Shift group sub-clip", sub.groupTracks(), List.of(change));
            return res == TimelineCommand.Result.APPLIED;
        }

        List<ActorGroupEditCommand.Change> changes = new ArrayList<>(sub.clips().size());
        List<TimelineTrack> touched = new ArrayList<>(sub.clips().size());
        for (LinkedClip lc : sub.clips()) {
            EntityClip clip = lc.clip();
            float oldS = clip.getStartTime();
            float oldE = clip.getEndTime();
            float newS = Math.max(0f, oldS + clampedDelta);
            float newE = Math.max(newS + MIN_SUB_CLIP_DURATION, oldE + clampedDelta);
            touched.add(lc.track());
            changes.add(new ActorGroupEditCommand.Change(
                    () -> clip.setTimeRange(oldS, oldE),
                    () -> clip.setTimeRange(newS, newE)));
        }
        var res = ActorGroupEditCommand.execute(model, "Shift group sub-clip", touched, changes);
        return res == TimelineCommand.Result.APPLIED;
    }

    /** Resizes start/end of {@code sub} in one atomic undoable command. */
    public static boolean resizeGroupSubClip(TimelineModel model, GroupSubClip sub, float deltaStart, float deltaEnd) {
        if (model == null || sub == null || (!sub.isGroupOwned() && sub.clips().isEmpty())
                || model.isPlaying() || model.isScrubbing()
                || !Float.isFinite(deltaStart) || !Float.isFinite(deltaEnd)
                || (Math.abs(deltaStart) < 1e-4f && Math.abs(deltaEnd) < 1e-4f)) {
            return false;
        }
        if (sub.hasLockedTrack()) return false;
        ActorGroup group = ActorRegistryManager.getInstance().getGroup(sub.groupId()).orElse(null);
        float[] spawnBounds = computeGroupSpawnBounds(model, group);
        float minStartBound = spawnBounds != null ? spawnBounds[0] : 0f;
        float maxEndBound = spawnBounds != null ? spawnBounds[1] : Float.POSITIVE_INFINITY;
        float effectiveDeltaStart = Math.max(minStartBound - sub.startTime(), deltaStart);
        float effectiveDeltaEnd = Math.min(maxEndBound - sub.endTime(), deltaEnd);
        float candidateStart = Math.max(minStartBound, sub.startTime() + effectiveDeltaStart);
        float candidateEnd = Math.min(maxEndBound, Math.max(candidateStart + MIN_SUB_CLIP_DURATION, sub.endTime() + effectiveDeltaEnd));
        if (candidateEnd - candidateStart < MIN_SUB_CLIP_DURATION - 1e-4f) return false;
        if (group != null && overlapsSameKind(model, group, sub.kind(), candidateStart, candidateEnd, sub.batchId())) {
            return false;
        }

        if (sub.isGroupOwned()) {
            if (group == null) return false;
            EntityClip clip = sub.groupClip();
            float oldS = clip.getStartTime();
            float oldE = clip.getEndTime();
            if (Math.abs(candidateStart - oldS) < 1e-4f && Math.abs(candidateEnd - oldE) < 1e-4f) return false;
            var change = new ActorGroupEditCommand.Change(
                    () -> {
                        clip.setTimeRange(oldS, oldE);
                        group.bumpGroupClipsRevision();
                        ActorRegistryManager.scheduleSave();
                    },
                    () -> {
                        clip.setTimeRange(candidateStart, candidateEnd);
                        group.bumpGroupClipsRevision();
                        ActorRegistryManager.scheduleSave();
                    });
            var res = ActorGroupEditCommand.execute(model, "Resize group sub-clip", sub.groupTracks(), List.of(change));
            return res == TimelineCommand.Result.APPLIED;
        }

        List<ActorGroupEditCommand.Change> changes = new ArrayList<>(sub.clips().size());
        List<TimelineTrack> touched = new ArrayList<>(sub.clips().size());
        for (LinkedClip lc : sub.clips()) {
            EntityClip clip = lc.clip();
            float oldS = clip.getStartTime();
            float oldE = clip.getEndTime();
            float maxS = Math.max(minStartBound, maxEndBound - MIN_SUB_CLIP_DURATION);
            float newS = Math.clamp(oldS + effectiveDeltaStart, minStartBound, maxS);
            float minE = Math.min(maxEndBound, newS + MIN_SUB_CLIP_DURATION);
            float newE = Math.clamp(oldE + effectiveDeltaEnd, minE, maxEndBound);
            if (Math.abs(newS - oldS) < 1e-4f && Math.abs(newE - oldE) < 1e-4f) continue;
            touched.add(lc.track());
            changes.add(new ActorGroupEditCommand.Change(
                    () -> clip.setTimeRange(oldS, oldE),
                    () -> clip.setTimeRange(newS, newE)));
        }
        if (changes.isEmpty()) return false;
        var res = ActorGroupEditCommand.execute(model, "Resize group sub-clip", touched, changes);
        return res == TimelineCommand.Result.APPLIED;
    }

    /** Deletes {@code sub} in one atomic undoable command. */
    public static boolean deleteGroupSubClip(TimelineModel model, GroupSubClip sub) {
        if (model == null || sub == null || (!sub.isGroupOwned() && sub.clips().isEmpty())
                || model.isPlaying() || model.isScrubbing()) {
            return false;
        }
        if (sub.hasLockedTrack()) return false;

        if (sub.isGroupOwned()) {
            ActorGroup group = ActorRegistryManager.getInstance().getGroup(sub.groupId()).orElse(null);
            if (group == null) return false;
            EntityClip clip = sub.groupClip();
            var change = new ActorGroupEditCommand.Change(
                    () -> {
                        if (group.findGroupClip(clip.getId()) == null) group.addGroupClip(clip);
                        ActorRegistryManager.scheduleSave();
                    },
                    () -> {
                        group.removeGroupClip(clip.getId());
                        ActorRegistryManager.scheduleSave();
                    });
            var res = ActorGroupEditCommand.execute(model, "Delete group sub-clip", sub.groupTracks(), List.of(change));
            return res == TimelineCommand.Result.APPLIED;
        }

        List<ActorGroupEditCommand.Change> changes = new ArrayList<>(sub.clips().size());
        List<TimelineTrack> touched = new ArrayList<>(sub.clips().size());
        for (LinkedClip lc : sub.clips()) {
            TimelineTrack track = lc.track();
            ActorTrack payload = lc.actorTrack();
            EntityClip clip = lc.clip();
            EntityTimelineClip wrapper = lc.wrapper() != null ? lc.wrapper()
                    : prepareWrapper(clip, payload.getColorRgba());
            touched.add(track);
            changes.add(new ActorGroupEditCommand.Change(
                    () -> {
                        clip.setTimelineClip(wrapper);
                        if (!payload.getClips().contains(clip)) payload.addClip(clip);
                        if (!track.getClips().contains(wrapper)) track.addClip(wrapper);
                    },
                    () -> {
                        payload.removeClip(clip.getId());
                        track.removeClip(wrapper);
                        clip.setTimelineClip(null);
                    }));
        }
        var res = ActorGroupEditCommand.execute(model, "Delete group sub-clip", touched, changes);
        return res == TimelineCommand.Result.APPLIED;
    }

    /** Updates the LookAt target on {@code sub} atomically. */
    public static boolean updateGroupLookAtTarget(
            TimelineModel model,
            GroupSubClip sub,
            EntityLookAtClip.TargetMode newMode,
            Vector3f newWorldPoint,
            UUID newTargetActorId) {
        if (model == null || sub == null || newMode == null
                || model.isPlaying() || model.isScrubbing() || sub.hasLockedTrack()) {
            return false;
        }
        Vector3f targetPtCopy = newWorldPoint != null ? new Vector3f(newWorldPoint) : new Vector3f();
        if (sub.isGroupOwned() && sub.groupClip() instanceof EntityLookAtClip look) {
            ActorGroup group = ActorRegistryManager.getInstance().getGroup(sub.groupId()).orElse(null);
            if (group == null) return false;
            var oldMode = look.getMode();
            var oldPt = new Vector3f(look.getWorldPoint());
            var oldTarget = look.getTargetEntityUuid();
            var change = new ActorGroupEditCommand.Change(
                    () -> {
                        look.setMode(oldMode);
                        look.setWorldPoint(oldPt.x, oldPt.y, oldPt.z);
                        look.setTargetEntityUuid(oldTarget);
                        group.bumpGroupClipsRevision();
                        ActorRegistryManager.scheduleSave();
                    },
                    () -> {
                        look.setMode(newMode);
                        if (newMode == EntityLookAtClip.TargetMode.WORLD_POINT) {
                            look.setWorldPoint(targetPtCopy.x, targetPtCopy.y, targetPtCopy.z);
                        } else if (newMode == EntityLookAtClip.TargetMode.ENTITY_UUID) {
                            look.setTargetEntityUuid(newTargetActorId);
                        }
                        group.bumpGroupClipsRevision();
                        ActorRegistryManager.scheduleSave();
                    });
            var res = ActorGroupEditCommand.execute(model, "Edit group LookAt target", sub.groupTracks(), List.of(change));
            return res == TimelineCommand.Result.APPLIED;
        }

        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        List<TimelineTrack> touched = new ArrayList<>();
        for (LinkedClip lc : sub.clips()) {
            if (!(lc.clip() instanceof EntityLookAtClip look)) continue;
            var oldMode = look.getMode();
            var oldPt = new Vector3f(look.getWorldPoint());
            var oldTarget = look.getTargetEntityUuid();
            touched.add(lc.track());
            changes.add(new ActorGroupEditCommand.Change(
                    () -> {
                        look.setMode(oldMode);
                        look.setWorldPoint(oldPt.x, oldPt.y, oldPt.z);
                        look.setTargetEntityUuid(oldTarget);
                    },
                    () -> {
                        look.setMode(newMode);
                        if (newMode == EntityLookAtClip.TargetMode.WORLD_POINT) {
                            look.setWorldPoint(targetPtCopy.x, targetPtCopy.y, targetPtCopy.z);
                        } else if (newMode == EntityLookAtClip.TargetMode.ENTITY_UUID) {
                            look.setTargetEntityUuid(newTargetActorId);
                        }
                    }));
        }
        if (changes.isEmpty()) return false;
        var res = ActorGroupEditCommand.execute(model, "Edit group LookAt target", touched, changes);
        return res == TimelineCommand.Result.APPLIED;
    }

    /** Updates route playback settings on {@code sub} atomically. */
    public static boolean updateGroupRouteSettings(
            TimelineModel model,
            GroupSubClip sub,
            float speed,
            ActorRouteClip.LoopMode loopMode,
            boolean alignRotation) {
        if (model == null || sub == null || loopMode == null
                || !Float.isFinite(speed) || speed < 0.05f
                || model.isPlaying() || model.isScrubbing() || sub.hasLockedTrack()) {
            return false;
        }
        float clampedSpeed = Math.clamp(speed, 0.05f, 20.0f);
        if (sub.isGroupOwned() && sub.groupClip() instanceof ActorRouteClip route) {
            ActorGroup group = ActorRegistryManager.getInstance().getGroup(sub.groupId()).orElse(null);
            if (group == null) return false;
            float oldSpeed = route.getSpeed();
            var oldLoop = route.getLoopMode();
            boolean oldAlign = route.isAlignRotationToRoute();
            var change = new ActorGroupEditCommand.Change(
                    () -> {
                        route.setSpeed(oldSpeed);
                        route.setLoopMode(oldLoop);
                        route.setAlignRotationToRoute(oldAlign);
                        group.bumpGroupClipsRevision();
                        ActorRegistryManager.scheduleSave();
                    },
                    () -> {
                        route.setSpeed(clampedSpeed);
                        route.setLoopMode(loopMode);
                        route.setAlignRotationToRoute(alignRotation);
                        group.bumpGroupClipsRevision();
                        ActorRegistryManager.scheduleSave();
                    });
            var res = ActorGroupEditCommand.execute(model, "Edit group route settings", sub.groupTracks(), List.of(change));
            return res == TimelineCommand.Result.APPLIED;
        }
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        List<TimelineTrack> touched = new ArrayList<>();
        for (LinkedClip lc : sub.clips()) {
            if (!(lc.clip() instanceof ActorRouteClip route)) continue;
            float oldSpeed = route.getSpeed();
            var oldLoop = route.getLoopMode();
            boolean oldAlign = route.isAlignRotationToRoute();
            touched.add(lc.track());
            changes.add(new ActorGroupEditCommand.Change(
                    () -> {
                        route.setSpeed(oldSpeed);
                        route.setLoopMode(oldLoop);
                        route.setAlignRotationToRoute(oldAlign);
                    },
                    () -> {
                        route.setSpeed(clampedSpeed);
                        route.setLoopMode(loopMode);
                        route.setAlignRotationToRoute(alignRotation);
                    }));
        }
        if (changes.isEmpty()) return false;
        var res = ActorGroupEditCommand.execute(model, "Edit group route settings", touched, changes);
        return res == TimelineCommand.Result.APPLIED;
    }

    /** Updates loop flag on a group animation sub-clip atomically. */
    public static boolean updateGroupAnimationSettings(TimelineModel model, GroupSubClip sub, boolean loop) {
        if (model == null || sub == null || model.isPlaying() || model.isScrubbing() || sub.hasLockedTrack()) {
            return false;
        }
        if (sub.isGroupOwned() && sub.groupClip() instanceof EntityAnimationClip anim) {
            ActorGroup group = ActorRegistryManager.getInstance().getGroup(sub.groupId()).orElse(null);
            if (group == null) return false;
            boolean oldLoop = anim.isLoop();
            var change = new ActorGroupEditCommand.Change(
                    () -> {
                        anim.setLoop(oldLoop);
                        group.bumpGroupClipsRevision();
                        ActorRegistryManager.scheduleSave();
                    },
                    () -> {
                        anim.setLoop(loop);
                        group.bumpGroupClipsRevision();
                        ActorRegistryManager.scheduleSave();
                    });
            var res = ActorGroupEditCommand.execute(model, "Edit group animation settings", sub.groupTracks(), List.of(change));
            return res == TimelineCommand.Result.APPLIED;
        }
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        List<TimelineTrack> touched = new ArrayList<>();
        for (LinkedClip lc : sub.clips()) {
            if (!(lc.clip() instanceof EntityAnimationClip anim)) continue;
            boolean oldLoop = anim.isLoop();
            touched.add(lc.track());
            changes.add(new ActorGroupEditCommand.Change(
                    () -> anim.setLoop(oldLoop),
                    () -> anim.setLoop(loop)));
        }
        if (changes.isEmpty()) return false;
        var res = ActorGroupEditCommand.execute(model, "Edit group animation settings", touched, changes);
        return res == TimelineCommand.Result.APPLIED;
    }

    /** Updates attachment slot on a group prop sub-clip atomically. */
    public static boolean updateGroupPropSlot(TimelineModel model, GroupSubClip sub, String newSlot) {
        if (model == null || sub == null || newSlot == null || newSlot.isBlank()
                || model.isPlaying() || model.isScrubbing() || sub.hasLockedTrack()) {
            return false;
        }
        if (sub.isGroupOwned() && sub.groupClip() instanceof EntityActionClip propClip) {
            ActorGroup group = ActorRegistryManager.getInstance().getGroup(sub.groupId()).orElse(null);
            if (group == null) return false;
            Map<String, Object> oldParams = new LinkedHashMap<>(propClip.getParams());
            Map<String, Object> nextParams = new LinkedHashMap<>(oldParams);
            nextParams.put("slot", newSlot);
            var change = new ActorGroupEditCommand.Change(
                    () -> {
                        propClip.setParams(oldParams);
                        group.bumpGroupClipsRevision();
                        ActorRegistryManager.scheduleSave();
                    },
                    () -> {
                        propClip.setParams(nextParams);
                        group.bumpGroupClipsRevision();
                        ActorRegistryManager.scheduleSave();
                    });
            var res = ActorGroupEditCommand.execute(model, "Edit group prop slot", sub.groupTracks(), List.of(change));
            return res == TimelineCommand.Result.APPLIED;
        }
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        List<TimelineTrack> touched = new ArrayList<>();
        for (LinkedClip lc : sub.clips()) {
            if (!(lc.clip() instanceof EntityActionClip propClip)) continue;
            Map<String, Object> oldParams = new LinkedHashMap<>(propClip.getParams());
            Map<String, Object> nextParams = new LinkedHashMap<>(oldParams);
            nextParams.put("slot", newSlot);
            touched.add(lc.track());
            changes.add(new ActorGroupEditCommand.Change(
                    () -> propClip.setParams(oldParams),
                    () -> propClip.setParams(nextParams)));
        }
        if (changes.isEmpty()) return false;
        var res = ActorGroupEditCommand.execute(model, "Edit group prop slot", touched, changes);
        return res == TimelineCommand.Result.APPLIED;
    }

    // ==================== Helpers ====================

    private static ActorGroupEditCommand.Change addGroupOwnedClipChange(ActorGroup group, EntityClip clip) {
        return new ActorGroupEditCommand.Change(
                () -> {
                    group.removeGroupClip(clip.getId());
                    ActorRegistryManager.scheduleSave();
                },
                () -> {
                    if (group.findGroupClip(clip.getId()) == null) group.addGroupClip(clip);
                    ActorRegistryManager.scheduleSave();
                });
    }

    private static SubClipKind classifyClip(EntityClip c) {
        if (c instanceof ActorRouteClip) return SubClipKind.ROUTE;
        if (c instanceof EntityAnimationClip || c instanceof ActorActionClip || c instanceof ActorPoseClip) return SubClipKind.ACTION;
        if (c instanceof EntityLookAtClip) return SubClipKind.LOOK_AT;
        if (c instanceof EntityActionClip) return SubClipKind.PROP;
        return SubClipKind.RELATION;
    }

    private static SubClipKind classifyBatch(List<LinkedClip> list) {
        boolean hasRoute = false, hasAction = false, hasLook = false, hasProp = false;
        for (LinkedClip lc : list) {
            EntityClip c = lc.clip();
            if (c instanceof ActorRouteClip) hasRoute = true;
            else if (c instanceof EntityAnimationClip || c instanceof ActorActionClip || c instanceof ActorPoseClip) hasAction = true;
            else if (c instanceof EntityLookAtClip) hasLook = true;
            else if (c instanceof EntityActionClip) hasProp = true;
        }
        if (hasRoute) return SubClipKind.ROUTE;
        if (hasAction) return SubClipKind.ACTION;
        if (hasLook) return SubClipKind.LOOK_AT;
        if (hasProp) return SubClipKind.PROP;
        return SubClipKind.RELATION;
    }

    private static String resolveBatchLabel(List<LinkedClip> list, SubClipKind kind) {
        for (LinkedClip lc : list) {
            String n = lc.clip().getName();
            if (n != null && !n.isBlank()) return n;
        }
        return kind.name();
    }

    private static EntityTimelineClip prepareWrapper(EntityClip clip, int color) {
        var previous = clip.getTimelineClip();
        var wrapper = new EntityTimelineClip(clip, color);
        clip.setTimelineClip(previous);
        return wrapper;
    }

    private static ActorGroupEditCommand.Change addClipChange(TimelineTrack track, EntityClip clip) {
        ActorTrack payload = track.getActorTrackPayload();
        EntityTimelineClip wrapper = prepareWrapper(clip, payload.getColorRgba());
        return new ActorGroupEditCommand.Change(
                () -> {
                    payload.removeClip(clip.getId());
                    track.removeClip(wrapper);
                    clip.setTimelineClip(null);
                },
                () -> {
                    clip.setTimelineClip(wrapper);
                    if (!payload.getClips().contains(clip)) payload.addClip(clip);
                    if (!track.getClips().contains(wrapper)) track.addClip(wrapper);
                });
    }

    private static List<Vector3f> copyPoints(List<Vector3f> src, Vector3f offset) {
        List<Vector3f> out = new ArrayList<>(src.size());
        for (Vector3f p : src) {
            out.add(new Vector3f(p).add(offset));
        }
        return out;
    }

    private static float computeHeadingYaw(List<Vector3f> pts) {
        if (pts.size() >= 2) {
            Vector3f first = pts.getFirst();
            for (int i = 1; i < pts.size(); i++) {
                Vector3f d = new Vector3f(pts.get(i)).sub(first);
                d.y = 0f;
                if (d.lengthSquared() > 1e-4f) {
                    d.normalize();
                    return (float) Math.toDegrees(Math.atan2(-d.x, d.z));
                }
            }
        }
        return 0f;
    }

    private static Vec3d formationPosFor(List<ActorGroupController.FormationPosition> list, UUID actorId, Vec3d fallback) {
        for (var fp : list) {
            if (fp.actorId().equals(actorId)) return fp.position();
        }
        return fallback;
    }

    private static float triggerTimeFor(List<ActorGroupController.ActionTrigger> triggers, UUID actorId, float fallback) {
        for (var t : triggers) {
            if (t.actorId().equals(actorId)) return t.triggerTime();
        }
        return fallback;
    }
}
