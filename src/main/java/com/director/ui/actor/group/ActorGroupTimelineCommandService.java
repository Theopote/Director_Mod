package com.director.ui.actor.group;

import com.director.actor.animation.AnimationData;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.core.DirectorServices;
import com.director.actor.Actor;
import com.director.actor.ActorGroup;
import com.director.actor.ActorRegistryManager;
import com.director.actor.action.ActorActionType;
import com.director.actor.group.ActorGroupController;
import com.director.ui.timeline.interaction.ActionClipIntervalResolver;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.ActorActionClip;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.entity.EntityTimelineClip;
import com.director.timeline.model.entity.EntityTransformClip;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityAnimationClip;
import com.director.timeline.model.entity.EntityDespawnClip;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.ui.actor.pose.ActorPresetValidation;
import com.director.timeline.playback.camera.CameraAccessor;
import com.director.timeline.playback.camera.CameraSample;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Creates timeline clips from project-level ActorGroup commands.
 *
 * <p>Group commands intentionally decompose into actor-level clips. Runtime
 * sampling stays deterministic and existing ActorTrack persistence remains the
 * source of truth.</p>
 */
public final class ActorGroupTimelineCommandService {
    private static final float DEFAULT_SPAWN_CLIP_DURATION = 5.0f;

    private static final ActorGroupTimelineCommandService INSTANCE = new ActorGroupTimelineCommandService();
    private static final ActorGroupController GROUP_CONTROLLER = ActorGroupController.getInstance();

    private ActorGroupTimelineCommandService() {
    }

    public static ActorGroupTimelineCommandService getInstance() {
        return INSTANCE;
    }

    public enum SkipReason { MISSING_ACTOR, NO_TRACK, LOCKED, UNSUPPORTED_ACTION, SOURCE_ACTOR, ROUTE_CONFLICT,
        PLACEMENT_CONTROLLED, MUTED, AMBIGUOUS_TRACK, NO_PRESET_SPAWN, PRESET_CONFLICT, INCOMPATIBLE_PRESET, NO_ACTION_SPAWN }
    public record SkippedMember(UUID actorId, SkipReason reason) {}
    public record Preview(List<UUID> eligible, List<SkippedMember> skipped, String problem, int overwrittenMembers) {
        public Preview { eligible = List.copyOf(eligible); skipped = List.copyOf(skipped); }
        public boolean canExecute() { return problem == null && !eligible.isEmpty(); }
    }

    private record PresetPlacement(TimelineTrack track, float start, float end) {}
    private record PresetPlan(Preview preview, List<PresetPlacement> placements) {}

    public Preview previewPresets(TimelineModel model, ActorGroup group, String animationId, float duration) {
        return planPresets(model, group, animationId, duration).preview();
    }

    public int createPresetClips(TimelineModel model, ActorGroup group, String animationId, float duration, boolean loop) {
        var plan = planPresets(model, group, animationId, duration);
        if (!plan.preview().canExecute()) return 0;
        var asset = AnimationAssetLibrary.getInstance().find(animationId);
        String name = asset.map(AnimationAsset::name).orElseGet(() -> com.director.actor.animation.AnimationLibrary.getInstance()
                .get(animationId).map(AnimationData::getName).orElse(animationId));
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        List<TimelineTrack> touchedTracks = new ArrayList<>();
        UUID batchId = UUID.randomUUID();
        for (var placement : plan.placements()) {
            var clip = new EntityAnimationClip(name, placement.start(), placement.end());
            clip.setGroupBatchId(batchId);
            clip.setAnimationId(animationId);
            clip.setSource(asset.isPresent() ? EntityAnimationClip.AnimationSource.CUSTOM : EntityAnimationClip.AnimationSource.BUILT_IN);
            clip.setLoop(loop);
            var track = placement.track();
            touchedTracks.add(track);
            var wrapper = prepareWrapper(clip, track.getActorTrackPayload().getColorRgba());
            changes.add(addClipChange(track, clip, wrapper));
        }
        ActorGroupEditCommand.execute(model, "Schedule group animation presets", touchedTracks, changes);
        return changes.size();
    }

    private PresetPlan planPresets(TimelineModel model, ActorGroup group, String animationId, float duration) {
        Preview members = previewMembers(model, group, null, null);
        if (members.problem() != null) return new PresetPlan(members, List.of());
        if (animationId == null || animationId.isBlank() || !Float.isFinite(duration) || duration < .05f)
            return new PresetPlan(new Preview(List.of(), members.skipped(), "invalid_preset", 0), List.of());

        List<UUID> eligible = new ArrayList<>();
        List<SkippedMember> skipped = new ArrayList<>(members.skipped());
        List<PresetPlacement> placements = new ArrayList<>();
        var library = AnimationAssetLibrary.getInstance();
        var registry = ActorRegistryManager.getInstance();
        var triggers = GROUP_CONTROLLER.applyDelayPolicy(group, ActorActionType.IDLE, model.getCurrentTime());
        for (var trigger : triggers) {
            UUID id = trigger.actorId();
            if (!members.eligible().contains(id)) continue;
            var track = resolveTrack(model, id);
            float start = trigger.triggerTime();
            float end = start + duration;
            if (!Float.isFinite(end) || start < 0 || end <= start)
                return new PresetPlan(new Preview(List.of(), skipped, "invalid_parameters", 0), List.of());
            List<EntityClip> clips = null;
            if (track != null) {
                clips = track.getActorTrackPayload().getClips().stream()
                        .filter(clip -> !clip.isMuted() && clip.getStartTime() < end && clip.getEndTime() > start).toList();
            }
            List<EntitySpawnClip> spawns = null;
            if (clips != null) {
                spawns = clips.stream().filter(EntitySpawnClip.class::isInstance).map(EntitySpawnClip.class::cast).toList();
            }
            // A separate animation clip plays under manual bone corrections. Existing spawn presets
            // have higher priority, so overlapping preset or animation clips are reported as conflicts.
            if (clips != null && (clips.stream().anyMatch(clip -> clip instanceof EntityAnimationClip animation && animation.hasAnimation())
                    || spawns.stream().anyMatch(spawn -> spawn.getPreset() != null || spawn.getSecondaryPreset() != null))) {
                skipped.add(new SkippedMember(id, SkipReason.PRESET_CONFLICT));
                continue;
            }
            if (spawns != null && (spawns.size() != 1 || !spawns.getFirst().isVisibleOnSpawn()
                    || spawns.getFirst().getStartTime() > start || spawns.getFirst().getEndTime() < end
                    || clips.stream().anyMatch(EntityDespawnClip.class::isInstance))) {
                skipped.add(new SkippedMember(id, SkipReason.NO_PRESET_SPAWN));
                continue;
            }
            try {
                if (spawns != null) {
                    ActorPresetValidation.require(registry.getActor(id).orElse(null), spawns.getFirst(), library, animationId);
                }
            } catch (IllegalArgumentException incompatible) {
                skipped.add(new SkippedMember(id, SkipReason.INCOMPATIBLE_PRESET));
                continue;
            }
            eligible.add(id);
            placements.add(new PresetPlacement(track, start, end));
        }
        return new PresetPlan(new Preview(eligible, skipped, null, 0), List.copyOf(placements));
    }

    private record ActionPlacement(TimelineTrack track, EntitySpawnClip spawn, float start, float end) {}
    private record ActionPlan(Preview preview, List<ActionPlacement> placements) {}

    public Preview previewActions(TimelineModel model, ActorGroup group, ActorActionType action, float duration) {
        return planActions(model, group, action, duration).preview();
    }

    private ActionPlan planActions(TimelineModel model, ActorGroup group, ActorActionType action, float duration) {
        Preview members = previewMembers(model, group, action, null);
        if (action == null || !Float.isFinite(duration) || duration <= 0)
            return new ActionPlan(new Preview(List.of(), members.skipped(), "invalid_action", 0), List.of());
        if (members.problem() != null) return new ActionPlan(members, List.of());

        int overwritten = 0;
        List<UUID> eligible = new ArrayList<>();
        List<SkippedMember> skipped = new ArrayList<>(members.skipped());
        List<ActionPlacement> placements = new ArrayList<>();
        float baseStart = model.getCurrentTime();
        var triggers = GROUP_CONTROLLER.applyDelayPolicy(group, action, baseStart);
        for (UUID id : members.eligible()) {
            var track = Objects.requireNonNull(resolveTrack(model, id));
            var payload = track.getActorTrackPayload();
            float start = resolveTriggerTime(triggers, id, baseStart);
            float requestedEnd = start + Math.max(.05f, duration);
            if (!Float.isFinite(start) || !Float.isFinite(requestedEnd)) {
                skipped.add(new SkippedMember(id, SkipReason.NO_ACTION_SPAWN));
                continue;
            }
            var spawn = payload.findSpawnClipAt(start);
            if (spawn == null || !payload.isPresentAt(start) || spawn.getTimelineClip() == null
                    || !track.getClips().contains(spawn.getTimelineClip())) {
                skipped.add(new SkippedMember(id, SkipReason.NO_ACTION_SPAWN));
                continue;
            }
            float end = Math.min(requestedEnd, spawn.getEndTime());
            if (end - start < .05f - 1e-5f) {
                skipped.add(new SkippedMember(id, SkipReason.NO_ACTION_SPAWN));
                continue;
            }
            if (spawn.getActionIntervals().stream().anyMatch(clip -> overlapsAction(clip, start, end))) overwritten++;
            placements.add(new ActionPlacement(track, spawn, start, end));
            eligible.add(id);
        }
        return new ActionPlan(new Preview(eligible, skipped, null, overwritten), List.copyOf(placements));
    }

    private static boolean overlapsAction(ActorActionClip clip, float start, float end) {
        return !clip.isMuted() && clip.getStartTime() < end && clip.getEndTime() > start;
    }

    public Preview previewRoutes(TimelineModel model, ActorGroup group, UUID sourceActorId) {
        return previewRoutes(model, group, sourceActorId, null);
    }

    public Preview previewRoutes(TimelineModel model, ActorGroup group, UUID sourceActorId, UUID routeId) {
        return previewRoutes(model, group, sourceActorId, routeId, false);
    }

    public Preview previewRoutes(TimelineModel model, ActorGroup group, UUID sourceActorId, UUID routeId, boolean atPlayhead) {
        Preview members = previewMembers(model, group, null, sourceActorId);
        if (members.problem() != null) return members;
        ActorRouteClip source = resolveRoute(model, sourceActorId, routeId);
        if (source == null || source.getWaypoints().size() < 2 || source.isMuted()
                || ActorRegistryManager.getInstance().getActor(sourceActorId).isEmpty())
            return new Preview(List.of(), members.skipped(), "no_route", 0);
        float shift = atPlayhead ? model.getCurrentTime() - source.getStartTime() : 0;
        var triggers = GROUP_CONTROLLER.applyDelayPolicy(group, ActorActionType.IDLE, 0);
        List<UUID> eligible = new ArrayList<>();
        List<SkippedMember> skipped = new ArrayList<>(members.skipped());
        for (UUID id : members.eligible()) {
            float delay = Math.max(0, resolveTriggerTime(triggers, id, 0)) + followDelay(group, source, sourceActorId, id);
            boolean conflict = Objects.requireNonNull(resolveTrack(model, id)).getActorTrackPayload().getClips().stream()
                    .anyMatch(c -> !c.isMuted() && (c instanceof ActorRouteClip || c instanceof EntityTransformClip)
                            && c.getStartTime() < source.getEndTime() + shift + delay && c.getEndTime() > source.getStartTime() + shift + delay);
            if (conflict) skipped.add(new SkippedMember(id, SkipReason.ROUTE_CONFLICT));
            else eligible.add(id);
        }
        return new Preview(eligible, skipped, null, 0);
    }

    public Preview previewPlacement(TimelineModel model, ActorGroup group) {
        Preview members = previewMembers(model, group, null, null);
        if (members.problem() != null) return members;
        List<UUID> eligible = new ArrayList<>();
        List<SkippedMember> skipped = new ArrayList<>(members.skipped());
        for (UUID id : members.eligible()) {
            var payload = Objects.requireNonNull(resolveTrack(model, id)).getActorTrackPayload();
            float time = model.getCurrentTime();
            var spawn = payload.findSpawnClipAt(time);
            if (spawn == null) {
                skipped.add(new SkippedMember(id, SkipReason.NO_ACTION_SPAWN));
                continue;
            }
            var sample = new com.director.timeline.playback.entity.EntityClipSampler(payload).sampleSnapshot(time);
            boolean controlled = sample.relationEnabled || sample.routeClip != null || !spawn.getKeyframes().isEmpty()
                    || payload.findClipsAt(time).stream()
                            .anyMatch(c -> !c.isMuted() && c instanceof EntityTransformClip);
            if (controlled) skipped.add(new SkippedMember(id, SkipReason.PLACEMENT_CONTROLLED));
            else eligible.add(id);
        }
        return new Preview(eligible, skipped, null, 0);
    }

    private static TimelineTrack resolveTrack(TimelineModel model, UUID actorId) {
        try {
            return com.director.ui.actor.pose.ActorAnimationAssetEditing.resolveActorTrack(model, actorId);
        } catch (IllegalArgumentException unavailable) {
            return null;
        }
    }

    private Preview previewMembers(TimelineModel model, ActorGroup group, ActorActionType action, UUID source) {
        if (model == null || group == null || group.size() == 0)
            return new Preview(List.of(), List.of(), "no_members", 0);
        if (model.isPlaying() || model.isScrubbing())
            return new Preview(List.of(), List.of(), "pause_required", 0);
        if (model.getCurrentTime() < 0 || !Float.isFinite(model.getCurrentTime()) || !Float.isFinite(group.getDelayStepSeconds())
                || !Float.isFinite(group.getFormationSpacing()))
            return new Preview(List.of(), List.of(), "invalid_parameters", 0);
        List<UUID> eligible = new ArrayList<>();
        List<SkippedMember> skipped = new ArrayList<>();
        var registry = ActorRegistryManager.getInstance();
        for (UUID id : group.getActorIds()) {
            var actor = registry.getActor(id).orElse(null);
            var track = resolveTrack(model, id);
            SkipReason reason = actor == null ? SkipReason.MISSING_ACTOR
                    : track == null ? (model.getAllTracks().stream().filter(t -> t.getActorTrackPayload() != null
                            && t.getActorTrackPayload().getActorRef() != null
                            && id.equals(t.getActorTrackPayload().getActorRef().getActorId())).count() > 1
                            ? SkipReason.AMBIGUOUS_TRACK : SkipReason.NO_TRACK)
                    : track.getActorTrackPayload() == null ? SkipReason.NO_TRACK
                    : track.isLocked() ? SkipReason.LOCKED
                    : track.isMuted() ? SkipReason.MUTED
                    : id.equals(source) ? SkipReason.SOURCE_ACTOR
                    : action != null && !com.director.actor.ActorCapabilities.of(actor).supports(action)
                            ? SkipReason.UNSUPPORTED_ACTION : null;
            if (reason == null) eligible.add(id); else skipped.add(new SkippedMember(id, reason));
        }
        return new Preview(eligible, skipped, null, 0);
    }

    public int createActionClips(ActorGroup group, ActorActionType actionType, float durationSeconds,
                                 float intensity, boolean loop) {
        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        return createActionClips(model, group, actionType, durationSeconds, intensity, loop);
    }

    int createActionClips(TimelineModel model,
                          ActorGroup group,
                          ActorActionType actionType,
                          float durationSeconds,
                          float intensity,
                          boolean loop) {
        var plan = planActions(model, group, actionType, durationSeconds);
        if (!plan.preview().canExecute() || !Float.isFinite(intensity)) return 0;
        float clampedIntensity = Math.clamp(intensity, 0, 1);
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        List<TimelineTrack> touchedTracks = new ArrayList<>();
        for (var placement : plan.placements()) {
            touchedTracks.add(placement.track());
            var spawn = placement.spawn();
            var before = spawn.getActionIntervals();
            var after = ActionClipIntervalResolver.resolve(before, placement.start(), placement.end(),
                    actionType, clampedIntensity, loop);
            changes.add(new ActorGroupEditCommand.Change(
                    () -> spawn.replaceActionIntervals(after, before),
                    () -> spawn.replaceActionIntervals(before, after)));
        }
        ActorGroupEditCommand.execute(model, "Group actor actions", touchedTracks, changes);
        return plan.placements().size();
    }

    int copyLatestRouteFromActor(TimelineModel model, ActorGroup group, UUID sourceActorId) {
        return copyRouteFromActor(model, group, sourceActorId, null);
    }

    public int copyRouteFromActor(TimelineModel model, ActorGroup group, UUID sourceActorId, UUID routeId) {
        return copyRouteFromActor(model, group, sourceActorId, routeId, false);
    }

    public int copyRouteFromActor(TimelineModel model, ActorGroup group, UUID sourceActorId, UUID routeId, boolean atPlayhead) {
        Preview preview = previewRoutes(model, group, sourceActorId, routeId, atPlayhead);
        if (!preview.canExecute()) return 0;
        var source = resolveRoute(model, sourceActorId, routeId);
        var ids = group.getActorIds();
        var triggers = GROUP_CONTROLLER.applyDelayPolicy(group, ActorActionType.IDLE, 0);
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        List<TimelineTrack> touchedTracks = new ArrayList<>();
        UUID batchId = UUID.randomUUID();
        for (UUID id : preview.eligible()) {
            var track = resolveTrack(model, id);
            touchedTracks.add(track);
            float delay = Math.max(0, resolveTriggerTime(triggers, id, 0)) + followDelay(group, source, sourceActorId, id);
            ActorRouteClip copy = null;
            if (source != null) {
                Vector3f offset = computeFormationOffset(group, source, ids.indexOf(id), ids.size());
                if (group.getFormationType() == ActorGroup.FormationType.FREE) {
                    var sourceTrack = resolveTrack(model, sourceActorId);
                    var sourceSpawn = sourceTrack == null ? null : findReferenceSpawnClip(
                            sourceTrack.getActorTrackPayload(), model.getCurrentTime(), source.getStartTime());
                    EntitySpawnClip memberSpawn = track == null ? null : findReferenceSpawnClip(
                            track.getActorTrackPayload(), model.getCurrentTime(), source.getStartTime());
                    if (sourceSpawn != null && memberSpawn != null)
                        offset = new Vector3f(memberSpawn.getPosition()).sub(sourceSpawn.getPosition());
                }
                if (group.getFormationType() == ActorGroup.FormationType.FOLLOW_LEADER) offset = new Vector3f();
                copy = copyRouteClip(source, delay, offset);
                copy.setGroupBatchId(batchId);
                if (atPlayhead) copy.setTimeRange(model.getCurrentTime() + delay,
                        model.getCurrentTime() + delay + source.getEndTime() - source.getStartTime());
            }
            EntityTimelineClip wrapper = null;
            if (copy != null) {
                if (track != null) {
                    wrapper = prepareWrapper(copy, track.getActorTrackPayload().getColorRgba());
                }
            }
            changes.add(addClipChange(track, copy, wrapper));
        }
        ActorGroupEditCommand.execute(model, "Group actor routes", touchedTracks, changes);
        return changes.size();
    }

    private static final double CAMERA_FORWARD_PLACE_DISTANCE = 4.0;

    /**
     * Group "add appearance" at camera — projects 4 blocks ahead of the camera and snaps
     * each member individually to the ground surface so formations never float in midair.
     */
    public int placeGroupAtCamera(ActorGroup group) {
        MinecraftClient client = MinecraftClient.getInstance();
        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (client == null || client.world == null || model == null) return 0;
        CameraSample camera = CameraAccessor.sampleFromGameCamera(client);
        if (camera == null) return 0;
        Vec3d anchor = projectCameraForward(camera);
        return placeGroupAppearances(model, group, anchor, camera.yaw(), client.world);
    }

    /** Group "adjust position" at camera — rewrite current spawn under playhead with ground snapping. */
    public int relocateGroupAtCamera(ActorGroup group) {
        MinecraftClient client = MinecraftClient.getInstance();
        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (client == null || client.world == null || model == null) return 0;
        CameraSample camera = CameraAccessor.sampleFromGameCamera(client);
        if (camera == null) return 0;
        Vec3d anchor = projectCameraForward(camera);
        return relocateGroup(model, group, anchor, camera.yaw(), client.world);
    }

    private static Vec3d projectCameraForward(CameraSample camera) {
        double yawRad = Math.toRadians(camera.yaw());
        double fx = -Math.sin(yawRad);
        double fz = Math.cos(yawRad);
        return new Vec3d(
                camera.position().x + fx * CAMERA_FORWARD_PLACE_DISTANCE,
                camera.position().y,
                camera.position().z + fz * CAMERA_FORWARD_PLACE_DISTANCE);
    }

    static Vec3d snapPositionToGround(net.minecraft.client.world.ClientWorld world, Vec3d pos) {
        if (world == null || pos == null) return pos;
        double surfaceY = com.director.actor.path.ActorSurfaceFollowEvaluator.evaluateSurfaceY(
                pos.x, pos.z, pos.y,
                com.director.actor.path.ActorSurfaceFollowEvaluator.DEFAULT_MAX_STEP_UP,
                32.0,
                com.director.actor.path.ActorSurfaceFollowEvaluator.worldQuery(world));
        return Double.isFinite(surfaceY) ? new Vec3d(pos.x, surfaceY, pos.z) : pos;
    }

    private static UUID lastGroupFeedbackActor;
    private static String lastGroupFeedback = "";
    private static float lastGroupStart = Float.NaN;

    public static String lastGroupAppearanceFeedback() { return lastGroupFeedback; }
    public static float lastGroupAppearanceStart() { return lastGroupStart; }

    /** Clear group appearance notices when project/world context changes. */
    public static void clearLastFeedback() {
        lastGroupFeedback = "";
        lastGroupFeedbackActor = null;
        lastGroupStart = Float.NaN;
    }

    /**
     * Group add-appearance: PREPARE → VALIDATE → atomic COMMIT → single FEEDBACK.
     * All participating members share one start time; no per-member seek/select during commit.
     */
    public int placeGroupAppearances(TimelineModel model, ActorGroup group, Vec3d base, float yaw) {
        return placeGroupAppearances(model, group, base, yaw, null);
    }

    public int placeGroupAppearances(TimelineModel model, ActorGroup group, Vec3d base, float yaw,
                                     net.minecraft.client.world.ClientWorld groundWorld) {
        lastGroupFeedback = "";
        lastGroupFeedbackActor = null;
        lastGroupStart = Float.NaN;
        Preview preview = previewAddAppearance(model, group);
        if (!preview.canExecute() || base == null || !Double.isFinite(base.x) || !Double.isFinite(base.y)
                || !Double.isFinite(base.z) || !Float.isFinite(yaw)) return 0;
        if (model.isPlaying() || model.isScrubbing()) return 0;

        // PREPARE
        float requestedPlayhead = model.getCurrentTime();
        float duration = DEFAULT_SPAWN_CLIP_DURATION;
        var registry = ActorRegistryManager.getInstance();
        var positions = placementPositions(model, group, preview.eligible(), base, yaw);
        var triggers = GROUP_CONTROLLER.applyDelayPolicy(group, ActorActionType.IDLE, 0f);
        record MemberPlan(UUID id, Actor actor, TimelineTrack track, boolean newTrack,
                          ActorGroupController.FormationPosition formation,
                          float delay,
                          EntitySpawnClip spawn, EntityTimelineClip wrapper) {}
        List<MemberPlan> plans = new ArrayList<>();
        for (UUID id : preview.eligible()) {
            var actor = registry.getActor(id).orElse(null);
            if (actor == null) return 0;
            var formation = positions.stream().filter(p -> p.actorId().equals(id)).findFirst().orElse(null);
            if (formation == null) return 0;
            float memberDelay = Math.max(0f, resolveTriggerTime(triggers, id, 0f));
            if (!Float.isFinite(memberDelay)) return 0;
            TimelineTrack track = resolveTrack(model, id);
            boolean newTrack = track == null;
            ActorTrack payload;
            if (newTrack) {
                track = new TimelineTrack(actor.getName(), com.director.timeline.model.TrackType.ACTOR);
                payload = new ActorTrack();
                payload.setActorRef(new com.director.actor.ActorRef(id));
                payload.setDisplayName(actor.getName());
                track.setActorTrackPayload(payload);
            } else {
                if (track.isLocked() || track.isMuted()) return 0;
                payload = track.getActorTrackPayload();
                if (payload == null) return 0;
            }
            plans.add(new MemberPlan(id, actor, track, newTrack, formation, memberDelay, null, null));
        }

        // VALIDATE — common free base start honoring each member's delay offset (muted spawns still occupy)
        float commonStart = Math.max(0f, requestedPlayhead);
        boolean adjusted = true;
        int guard = 0;
        while (adjusted && guard++ < 1024) {
            adjusted = false;
            for (MemberPlan plan : plans) {
                ActorTrack payload = plan.track().getActorTrackPayload();
                if (payload == null) continue;
                float start = commonStart + plan.delay();
                float end = start + duration;
                if (!Float.isFinite(start) || !Float.isFinite(end)) return 0;
                for (EntityClip clip : payload.getClips()) {
                    if (!(clip instanceof EntitySpawnClip existing)) continue;
                    if (existing.getStartTime() < end && existing.getEndTime() > start) {
                        float neededBase = existing.getEndTime() - plan.delay();
                        if (neededBase > commonStart) {
                            commonStart = neededBase;
                            adjusted = true;
                        }
                    }
                }
            }
        }
        for (MemberPlan plan : plans) {
            ActorTrack payload = plan.track().getActorTrackPayload();
            float start = commonStart + plan.delay();
            float end = start + duration;
            if (!Float.isFinite(start) || !Float.isFinite(end)
                    || (payload != null && com.director.ui.actor.placement.ActorPlacementEditing
                            .spawnRangeOverlaps(payload, start, end, null))) {
                return 0;
            }
        }

        // Build spawn plans at commonStart + memberDelay
        List<MemberPlan> staged = new ArrayList<>();
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        List<TimelineTrack> touchedTracks = new ArrayList<>();
        for (MemberPlan plan : plans) {
            var pos = snapPositionToGround(groundWorld, plan.formation().position());
            float memberStart = commonStart + plan.delay();
            var spawn = new EntitySpawnClip("Spawn", memberStart, memberStart + duration);
            spawn.setPosition((float) pos.x, (float) pos.y, (float) pos.z);
            spawn.setYawDeg(plan.formation().yaw());
            spawn.setPitchDeg(0f);
            spawn.setRollDeg(0f);
            var payload = plan.track().getActorTrackPayload();
            var previousWrapper = spawn.getTimelineClip();
            var wrapper = new EntityTimelineClip(spawn, payload.getColorRgba());
            spawn.setTimelineClip(previousWrapper);
            TimelineTrack track = plan.track();
            touchedTracks.add(track);
            boolean newTrack = plan.newTrack();
            changes.add(new ActorGroupEditCommand.Change(() -> {
                payload.removeClip(spawn.getId());
                track.removeClip(wrapper);
                spawn.setTimelineClip(null);
                if (newTrack && model.getAllTracks().contains(track)) model.removeTrack(track);
            }, () -> {
                if (newTrack && !model.getAllTracks().contains(track)) model.addTrack(track);
                if (track.isLocked() || track.isMuted()) throw new IllegalArgumentException("演员轨道不可编辑");
                if (com.director.ui.actor.placement.ActorPlacementEditing
                        .spawnRangeOverlaps(payload, spawn.getStartTime(), spawn.getEndTime(), spawn))
                    throw new IllegalArgumentException("无法在重叠时间创建出场片段");
                spawn.setTimelineClip(wrapper);
                if (!payload.getClips().contains(spawn)) payload.addClip(spawn);
                if (!track.getClips().contains(wrapper)) track.addClip(wrapper);
            }));
            staged.add(new MemberPlan(plan.id(), plan.actor(), track, newTrack, plan.formation(), plan.delay(), spawn, wrapper));
        }

        // COMMIT — one group command; mid-failure rolls back via ActorGroupEditCommand
        var commit = ActorGroupEditCommand.execute(model, "Group add appearance", touchedTracks, changes);
        if (commit != com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED) {
            return 0;
        }

        // FEEDBACK once — only after whole-group commit succeeds
        lastGroupStart = commonStart;
        lastGroupFeedbackActor = staged.isEmpty() ? null : staged.getFirst().id();
        int totalSec = Math.max(0, (int) Math.floor(commonStart));
        String timeStr = String.format("%02d:%02d", totalSec / 60, totalSec % 60);
        String msg = Math.abs(commonStart - requestedPlayhead) > 1e-3f
                ? com.director.i18n.ActorPropertyAdapterI18n.tr(
                        "gui.director.actor.group.place_feedback_shifted", timeStr, staged.size())
                : com.director.i18n.ActorPropertyAdapterI18n.tr(
                        "gui.director.actor.group.place_feedback", timeStr, staged.size());
        if (!preview.skipped().isEmpty()) {
            msg = msg + com.director.i18n.ActorPropertyAdapterI18n.tr(
                    "gui.director.actor.group.place_feedback_skipped", preview.skipped().size());
        }
        lastGroupFeedback = msg;
        model.setCurrentTime(commonStart);
        var first = staged.getFirst();
        if (first.wrapper() != null && first.track().getClips().contains(first.wrapper())) {
            model.selectItem(first.wrapper(), false);
        }
        if (lastGroupFeedbackActor != null) {
            com.director.ui.actor.placement.ActorPlacementEditing.reportSuccess(lastGroupFeedbackActor, msg);
        }
        return staged.size();
    }

    /** Group adjust-position: rewrite current spawn under playhead only; never creates Spawn. */
    public int relocateGroup(TimelineModel model, ActorGroup group, Vec3d base, float yaw) {
        return relocateGroup(model, group, base, yaw, null);
    }

    public int relocateGroup(TimelineModel model, ActorGroup group, Vec3d base, float yaw,
                             net.minecraft.client.world.ClientWorld groundWorld) {
        Preview preview = previewPlacement(model, group);
        if (!preview.canExecute() || base == null || !Double.isFinite(base.x) || !Double.isFinite(base.y)
                || !Double.isFinite(base.z) || !Float.isFinite(yaw)) return 0;
        final float uprightPitch = 0f;
        var positions = placementPositions(model, group, preview.eligible(), base, yaw);
        float time = model.getCurrentTime();
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        List<TimelineTrack> touchedTracks = new ArrayList<>();
        for (UUID id : preview.eligible()) {
            var track = resolveTrack(model, id);
            if (track == null) continue;
            var payload = track.getActorTrackPayload();
            var formation = positions.stream().filter(p -> p.actorId().equals(id)).findFirst().orElseThrow();
            var position = snapPositionToGround(groundWorld, formation.position());
            EntitySpawnClip existing = findSpawnClipAt(payload, time);
            if (existing == null) continue; // relocate never creates
            touchedTracks.add(track);
            EntitySpawnClip clip = existing;
            Vector3f beforePosition = new Vector3f(clip.getPosition());
            float beforeYaw = clip.getYawDeg(), beforePitch = clip.getPitchDeg();
            changes.add(new ActorGroupEditCommand.Change(() -> {
                clip.setPosition(beforePosition.x, beforePosition.y, beforePosition.z);
                clip.setYawDeg(beforeYaw); clip.setPitchDeg(beforePitch);
            }, () -> {
                clip.setPosition((float) position.x, (float) position.y, (float) position.z);
                clip.setYawDeg(formation.yaw()); clip.setPitchDeg(uprightPitch);
            }));
        }
        if (changes.isEmpty()) return 0;
        var commit = ActorGroupEditCommand.execute(model, "Relocate actor group", touchedTracks, changes);
        if (commit != com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED) return 0;
        return changes.size();
    }

    /** Preview one-click leader relation binding (members 2..N follow member 1 by current formation). */
    public Preview previewLeaderRelations(TimelineModel model, ActorGroup group) {
        if (group == null || group.size() < 2) {
            return new Preview(List.of(), List.of(), "no_members", 0);
        }
        UUID leaderId = group.getActorIds().getFirst();
        Preview members = previewMembers(model, group, null, leaderId);
        if (members.problem() != null) return members;
        float time = model.getCurrentTime();
        List<UUID> eligible = new ArrayList<>();
        List<SkippedMember> skipped = new ArrayList<>(members.skipped());
        for (UUID id : members.eligible()) {
            var track = resolveTrack(model, id);
            var spawn = track == null || track.getActorTrackPayload() == null
                    ? null : track.getActorTrackPayload().findSpawnClipAt(time);
            if (spawn == null || spawn.getEndTime() - time < 0.1f - 1e-5f) {
                skipped.add(new SkippedMember(id, SkipReason.NO_ACTION_SPAWN));
            } else {
                eligible.add(id);
            }
        }
        return new Preview(eligible, skipped, null, 0);
    }

    /**
     * Binds all eligible non-leader group members to follow the group's leader (member #1)
     * according to the current {@link ActorGroup.FormationType} and spacing in one undoable command.
     */
    public int bindLeaderRelations(TimelineModel model, ActorGroup group) {
        Preview preview = previewLeaderRelations(model, group);
        if (!preview.canExecute()) return 0;
        var ids = group.getActorIds();
        UUID leaderId = ids.getFirst();
        float start = Math.max(0f, model.getCurrentTime());
        float spacing = Math.max(com.director.timeline.model.entity.ActorRelationClip.MIN_DISTANCE,
                group.getFormationSpacing());
        var formationPositions = GROUP_CONTROLLER.calculateFormation(group, Vec3d.ZERO, 0f);
        Vec3d leaderPos = formationPositions.isEmpty() ? Vec3d.ZERO : formationPositions.getFirst().position();

        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        List<TimelineTrack> touchedTracks = new ArrayList<>();
        UUID batchId = UUID.randomUUID();
        String relationName = com.director.i18n.TimelinePropertyAdapterI18n.tr(
                com.director.i18n.DirectorLang.Timeline.DefaultNames.ACTOR_RELATION);
        UUID previousChainedFollower = leaderId;

        for (int i = 1; i < ids.size(); i++) {
            UUID id = ids.get(i);
            if (!preview.eligible().contains(id)) continue;
            var track = resolveTrack(model, id);
            if (track == null || track.getActorTrackPayload() == null) continue;
            var spawn = track.getActorTrackPayload().findSpawnClipAt(start);
            if (spawn == null) continue;
            float end = spawn.getEndTime();
            if (end - start < 0.1f - 1e-5f) continue;

            var rel = new com.director.timeline.model.entity.ActorRelationClip(relationName, start, end);
            rel.setGroupBatchId(batchId);
            if (group.getFormationType() == ActorGroup.FormationType.FOLLOW_LEADER) {
                // Chain each follower to the previous actor so the column bends smoothly around corners.
                rel.setRelationType(com.director.timeline.model.entity.ActorRelationClip.RelationType.FOLLOW);
                rel.setTargetActorId(previousChainedFollower);
                rel.setDistance(Math.min(com.director.timeline.model.entity.ActorRelationClip.MAX_DISTANCE, spacing));
                rel.setMaintainLookAt(true);
                previousChainedFollower = id;
            } else {
                Vec3d memberPos = i < formationPositions.size() ? formationPositions.get(i).position() : Vec3d.ZERO;
                double dx = memberPos.x - leaderPos.x;
                double dz = memberPos.z - leaderPos.z;
                float dist = (float) Math.hypot(dx, dz);
                if (dist < com.director.timeline.model.entity.ActorRelationClip.MIN_DISTANCE) {
                    dist = Math.min(com.director.timeline.model.entity.ActorRelationClip.MAX_DISTANCE, spacing * i);
                    dx = dist;
                    dz = 0;
                }
                // Match ActorRelationTimeResolver: x = -sin(angle)*d, z = cos(angle)*d -> angle = atan2(-dx, dz)
                float angleDeg = (float) Math.toDegrees(Math.atan2(-dx, dz));
                rel.setRelationType(com.director.timeline.model.entity.ActorRelationClip.RelationType.RELATIVE_POSITION);
                rel.setTargetActorId(leaderId);
                rel.setDistance(Math.clamp(dist,
                        com.director.timeline.model.entity.ActorRelationClip.MIN_DISTANCE,
                        com.director.timeline.model.entity.ActorRelationClip.MAX_DISTANCE));
                rel.setAngle(angleDeg);
                rel.setMaintainLookAt(false);
            }
            touchedTracks.add(track);
            var wrapper = prepareWrapper(rel, track.getActorTrackPayload().getColorRgba());
            changes.add(addClipChange(track, rel, wrapper));
        }
        if (changes.isEmpty()) return 0;
        var result = ActorGroupEditCommand.execute(model, "Bind group leader relations", touchedTracks, changes);
        return result == com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED ? changes.size() : 0;
    }

    /** Preview batch prop equip across eligible group members using the group's delay policy. */
    public Preview previewGroupPropEvents(TimelineModel model, ActorGroup group, String propId,
                                          com.director.actor.prop.ActorPropSlot slot) {
        Preview members = previewMembers(model, group, null, null);
        if (members.problem() != null) return members;
        if (propId == null || propId.isBlank() || slot == null) {
            return new Preview(List.of(), members.skipped(), "invalid_parameters", 0);
        }
        float baseStart = Math.max(0f, model.getCurrentTime());
        var triggers = GROUP_CONTROLLER.applyDelayPolicy(group, ActorActionType.IDLE, baseStart);
        List<UUID> eligible = new ArrayList<>();
        List<SkippedMember> skipped = new ArrayList<>(members.skipped());
        for (UUID id : members.eligible()) {
            var track = resolveTrack(model, id);
            float start = resolveTriggerTime(triggers, id, baseStart);
            var spawn = track == null || track.getActorTrackPayload() == null
                    ? null : track.getActorTrackPayload().findSpawnClipAt(start);
            if (spawn == null || spawn.getEndTime() - start < 0.05f - 1e-5f) {
                skipped.add(new SkippedMember(id, SkipReason.NO_ACTION_SPAWN));
            } else {
                eligible.add(id);
            }
        }
        return new Preview(eligible, skipped, null, 0);
    }

    /**
     * Batch-attaches a calibrated prop to all eligible group members at playhead + delay policy
     * in a single undoable command (e.g. wave-drawing swords or equipping shields across a squad).
     */
    public int createGroupPropEvents(TimelineModel model, ActorGroup group, String propId,
                                     com.director.actor.prop.ActorPropSlot slot) {
        Preview preview = previewGroupPropEvents(model, group, propId, slot);
        if (!preview.canExecute()) return 0;
        float baseStart = Math.max(0f, model.getCurrentTime());
        var triggers = GROUP_CONTROLLER.applyDelayPolicy(group, ActorActionType.IDLE, baseStart);
        var descriptor = com.director.actor.prop.PropRegistry.getInstance().get(propId).orElse(null);
        String label = descriptor != null ? descriptor.getDisplayName() : propId;

        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        List<TimelineTrack> touchedTracks = new ArrayList<>();
        UUID batchId = UUID.randomUUID();
        for (UUID id : preview.eligible()) {
            var track = resolveTrack(model, id);
            if (track == null || track.getActorTrackPayload() == null) continue;
            float start = resolveTriggerTime(triggers, id, baseStart);
            var spawn = track.getActorTrackPayload().findSpawnClipAt(start);
            if (spawn == null) continue;
            float end = Math.min(start + 0.5f, spawn.getEndTime());
            if (end - start < 0.05f - 1e-5f) continue;

            var clip = new com.director.timeline.model.entity.EntityActionClip(label, start, end);
            clip.setGroupBatchId(batchId);
            clip.setActionType(com.director.timeline.model.entity.EntityActionClip.ActionType.ATTACH_PROP);
            var params = new java.util.LinkedHashMap<String, Object>();
            params.put("slot", slot.name());
            params.put("propId", propId);
            com.director.actor.prop.PropHoldDefaults.applyForced(params, slot, descriptor);
            clip.setParams(params);

            touchedTracks.add(track);
            var wrapper = prepareWrapper(clip, track.getActorTrackPayload().getColorRgba());
            changes.add(addClipChange(track, clip, wrapper));
        }
        if (changes.isEmpty()) return 0;
        var result = ActorGroupEditCommand.execute(model, "Batch attach group props", touchedTracks, changes);
        return result == com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED ? changes.size() : 0;
    }

    /** Delegates to {@link #placeGroupAppearances} (production add-appearance entry). */
    @Deprecated
    int placeGroup(TimelineModel model, ActorGroup group, Vec3d base, float yaw, float pitch) {
        return placeGroupAppearances(model, group, base, yaw);
    }

    /** Members that can receive a new appearance (track optional — place attaches). */
    public Preview previewAddAppearance(TimelineModel model, ActorGroup group) {
        if (model == null || group == null || group.size() == 0)
            return new Preview(List.of(), List.of(), "no_members", 0);
        if (model.isPlaying() || model.isScrubbing())
            return new Preview(List.of(), List.of(), "pause_required", 0);
        List<UUID> eligible = new ArrayList<>();
        List<SkippedMember> skipped = new ArrayList<>();
        var registry = ActorRegistryManager.getInstance();
        for (UUID id : group.getActorIds()) {
            var actor = registry.getActor(id).orElse(null);
            if (actor == null) {
                skipped.add(new SkippedMember(id, SkipReason.MISSING_ACTOR));
                continue;
            }
            long trackCount = model.getAllTracks().stream().filter(t -> t.getActorTrackPayload() != null
                    && t.getActorTrackPayload().getActorRef() != null
                    && id.equals(t.getActorTrackPayload().getActorRef().getActorId())).count();
            if (trackCount > 1) {
                skipped.add(new SkippedMember(id, SkipReason.AMBIGUOUS_TRACK));
                continue;
            }
            var track = resolveTrack(model, id);
            if (track != null && (track.isLocked() || track.isMuted())) {
                skipped.add(new SkippedMember(id, track.isLocked() ? SkipReason.LOCKED : SkipReason.MUTED));
                continue;
            }
            eligible.add(id);
        }
        return new Preview(eligible, skipped, null, 0);
    }

    private List<ActorGroupController.FormationPosition> placementPositions(TimelineModel model, ActorGroup group,
            List<UUID> members, Vec3d base, float yaw) {
        if (group.getFormationType() != ActorGroup.FormationType.FREE)
            return GROUP_CONTROLLER.calculateFormation(group, base, yaw);
        // Keep existing offsets relative to the first placed, eligible member.
        var spawns = new java.util.LinkedHashMap<UUID, EntitySpawnClip>();
        for (UUID id : members) {
            var track = resolveTrack(model, id);
            if (track == null || track.getActorTrackPayload() == null) continue;
            var spawn = findSpawnClipAt(track.getActorTrackPayload(), model.getCurrentTime());
            if (spawn != null) spawns.put(id, spawn);
        }
        Vector3f anchor = spawns.isEmpty() ? new Vector3f() : new Vector3f(spawns.values().iterator().next().getPosition());
        List<ActorGroupController.FormationPosition> result = new ArrayList<>();
        int unplaced = 0;
        for (UUID id : members) {
            var spawn = spawns.get(id);
            Vec3d position;
            if (spawn != null) {
                var offset = new Vector3f(spawn.getPosition()).sub(anchor);
                position = base.add(offset.x, offset.y, offset.z);
            } else {
                // Append new members beyond the existing formation's world-X extent.
                double edge = spawns.values().stream().mapToDouble(p -> p.getPosition().x - anchor.x).max().orElse(-group.getFormationSpacing());
                position = base.add(edge + (++unplaced) * group.getFormationSpacing(), 0, 0);
            }
            result.add(new ActorGroupController.FormationPosition(id, position, yaw));
        }
        return result;
    }

    private static EntityTimelineClip prepareWrapper(EntityClip clip, int color) {
        // The wrapper constructor binds itself; staging must not mutate existing clips.
        var previous = clip.getTimelineClip();
        var wrapper = new EntityTimelineClip(clip, color);
        clip.setTimelineClip(previous);
        return wrapper;
    }

    private static ActorGroupEditCommand.Change addClipChange(TimelineTrack track, EntityClip clip, EntityTimelineClip wrapper) {
        var payload = track.getActorTrackPayload();
        return new ActorGroupEditCommand.Change(() -> {
            payload.removeClip(clip.getId()); track.removeClip(wrapper); clip.setTimelineClip(null);
        }, () -> {
            clip.setTimelineClip(wrapper);
            if (!payload.getClips().contains(clip)) payload.addClip(clip);
            if (!track.getClips().contains(wrapper)) track.addClip(wrapper);
        });
    }

    public List<ActorRouteClip> availableRoutes(TimelineModel model, UUID actorId) {
        if (model == null || actorId == null) return List.of();
        var track = resolveTrack(model, actorId);
        if (track == null || track.isMuted()) return List.of();
        return track.getActorTrackPayload().getClips().stream()
                .filter(c -> c instanceof ActorRouteClip && !c.isMuted()).map(c -> (ActorRouteClip)c)
                .sorted(java.util.Comparator.comparing(ActorRouteClip::getStartTime)).toList();
    }

    private ActorRouteClip resolveRoute(TimelineModel model, UUID actorId, UUID routeId) {
        if (routeId == null) return findLatestRouteClip(model, actorId);
        return availableRoutes(model, actorId).stream().filter(c -> c.getId().equals(routeId)).findFirst().orElse(null);
    }

    public ActorRouteClip findLatestRouteClip(TimelineModel model, UUID actorId) {
        if (model == null || actorId == null) return null;
        TimelineTrack timelineTrack = resolveTrack(model, actorId);
        if (timelineTrack == null || timelineTrack.getActorTrackPayload() == null) {
            return null;
        }

        float currentTime = model.getCurrentTime();
        ActorRouteClip latestBeforeOrAtPlayhead = null;
        ActorRouteClip earliestFuture = null;
        for (EntityClip clip : timelineTrack.getActorTrackPayload().getClips()) {
            if (!(clip instanceof ActorRouteClip routeClip) || routeClip.isMuted()) {
                continue;
            }
            if (routeClip.getStartTime() > currentTime && (earliestFuture == null || routeClip.getStartTime() < earliestFuture.getStartTime())) {
                earliestFuture = routeClip;
            }
            if (routeClip.getStartTime() <= currentTime
                    && (latestBeforeOrAtPlayhead == null
                    || routeClip.getStartTime() > latestBeforeOrAtPlayhead.getStartTime())) {
                latestBeforeOrAtPlayhead = routeClip;
            }
        }
        return latestBeforeOrAtPlayhead != null ? latestBeforeOrAtPlayhead : earliestFuture;
    }

    private static float followDelay(ActorGroup group, ActorRouteClip source, UUID sourceActorId, UUID memberId) {
        if (group.getFormationType() != ActorGroup.FormationType.FOLLOW_LEADER) return 0;
        int rank = group.getActorIds().indexOf(memberId);
        int sourceRank = group.getActorIds().indexOf(sourceActorId);
        // When the source is a member, reserve the first interval behind that leader.
        if (sourceRank < 0) rank = Math.max(0, rank);
        else rank = (int) group.getActorIds().stream().filter(id -> !id.equals(sourceActorId))
                .takeWhile(id -> !id.equals(memberId)).count() + 1;
        float speed = source.getSpeed();
        if (source.getLoopMode() == ActorRouteClip.LoopMode.ONCE) {
            float length = com.director.timeline.playback.entity.ActorRouteSampler.computeCurveLength(source.getWaypoints(), source.getInterpolationMode());
            speed = length / Math.max(.0001f, source.getLength());
        }
        return rank * group.getFormationSpacing() / Math.max(.05f, speed);
    }

    private ActorRouteClip copyRouteClip(ActorRouteClip source, float startDelaySeconds, Vector3f offset) {
        float start = source.getStartTime() + Math.max(0.0f, startDelaySeconds);
        float end = source.getEndTime() + Math.max(0.0f, startDelaySeconds);
        ActorRouteClip copy = new ActorRouteClip(source.getName(), start, end);
        copy.setSpeed(source.getSpeed());
        copy.setInterpolationMode(source.getInterpolationMode());
        copy.setLoopMode(source.getLoopMode());
        copy.setSmoothTravel(source.isSmoothTravel());
        copy.setEndpointTurnDuration(source.getEndpointTurnDuration());
        copy.setEntryTurn(source.getEntryYaw(),source.getEntryTurnSeconds());
        copy.setAlignRotationToRoute(source.isAlignRotationToRoute());
        copy.setJumpStart(source.getJumpStart());
        copy.setJumpDuration(source.getJumpDuration());
        copy.setJumpHeight(source.getJumpHeight());

        List<Vector3f> points = new ArrayList<>();
        Vector3f safeOffset = offset != null ? offset : new Vector3f();
        for (Vector3f point : source.getWaypoints()) {
            points.add(new Vector3f(point).add(safeOffset));
        }
        copy.setWaypoints(points);
        return copy;
    }

    private Vector3f computeFormationOffset(ActorGroup group, ActorRouteClip source, int index, int count) {
        if (group == null || source == null || count <= 1) {
            return new Vector3f();
        }
        List<UUID> actorIds = group.getActorIds();
        if (index < 0 || index >= actorIds.size()) {
            return new Vector3f();
        }

        List<Vector3f> points = source.getWaypoints();
        if (points.isEmpty()) {
            return new Vector3f();
        }
        Vector3f centerPoint = points.getFirst();
        float yaw = routeHeadingYaw(source);
        List<ActorGroupController.FormationPosition> formations = GROUP_CONTROLLER.calculateFormation(
                group,
                new Vec3d(centerPoint.x, centerPoint.y, centerPoint.z),
                yaw
        );
        UUID actorId = actorIds.get(index);
        Vec3d resolved = resolveFormationPosition(
                formations,
                actorId,
                new Vec3d(centerPoint.x, centerPoint.y, centerPoint.z)
        );
        return new Vector3f(
                (float) (resolved.x - centerPoint.x),
                (float) (resolved.y - centerPoint.y),
                (float) (resolved.z - centerPoint.z)
        );
    }

    private float routeHeadingYaw(ActorRouteClip source) {
        Vector3f forward = new Vector3f(0.0f, 0.0f, 1.0f);
        List<Vector3f> points = source.getWaypoints();
        if (points.size() >= 2) {
            Vector3f first = points.getFirst();
            for (int i = 1; i < points.size(); i++) {
                Vector3f candidate = new Vector3f(points.get(i)).sub(first);
                candidate.y = 0.0f;
                if (candidate.lengthSquared() > 0.0001f) {
                    forward = candidate.normalize();
                    break;
                }
            }
        }
        // Minecraft yaw convention: forward = (-sin(yaw), cos(yaw)), so yaw = atan2(-forward.x, forward.z).
        return (float) Math.toDegrees(Math.atan2(-forward.x, forward.z));
    }

    private EntitySpawnClip findReferenceSpawnClip(ActorTrack actorTrack, float preferredTime, float fallbackTime) {
        if (actorTrack == null) return null;
        EntitySpawnClip spawn = actorTrack.findSpawnClipAt(preferredTime);
        if (spawn != null) return spawn;
        spawn = actorTrack.findSpawnClipAt(fallbackTime);
        if (spawn != null) return spawn;
        for (EntityClip clip : actorTrack.getClips()) {
            if (clip instanceof EntitySpawnClip candidate && !clip.isMuted()) {
                return candidate;
            }
        }
        return null;
    }

    private EntitySpawnClip findSpawnClipAt(ActorTrack actorTrack, float timeSeconds) {
        return actorTrack == null ? null : actorTrack.findSpawnClipAt(timeSeconds);
    }

    private float resolveTriggerTime(List<ActorGroupController.ActionTrigger> triggers, UUID actorId, float fallback) {
        if (triggers == null || actorId == null) {
            return fallback;
        }
        for (ActorGroupController.ActionTrigger trigger : triggers) {
            if (trigger.actorId().equals(actorId)) {
                return trigger.triggerTime();
            }
        }
        return fallback;
    }

    private Vec3d resolveFormationPosition(List<ActorGroupController.FormationPosition> positions,
                                           UUID actorId,
                                           Vec3d fallback) {
        if (positions == null || actorId == null) {
            return fallback;
        }
        for (ActorGroupController.FormationPosition position : positions) {
            if (position.actorId().equals(actorId)) {
                return position.position();
            }
        }
        return fallback;
    }

    // ==================== Whole-Group Timeline Operations (Step 1) ====================

    /** Merged time span across all clips belonging to member tracks of an ActorGroup. */
    public record GroupTimeRange(float startTime, float endTime, int clipCount, int memberTrackCount) {
        public static final GroupTimeRange EMPTY = new GroupTimeRange(0f, 0f, 0, 0);
        public boolean isEmpty() { return clipCount <= 0 || endTime <= startTime; }
        public float duration() { return isEmpty() ? 0f : endTime - startTime; }
    }

    /** Returns member tracks of {@code group} that currently exist in {@code model}, in group member order. */
    public List<TimelineTrack> resolveGroupTracks(TimelineModel model, ActorGroup group) {
        if (model == null || group == null || group.size() == 0) return List.of();
        List<TimelineTrack> tracks = new ArrayList<>();
        for (UUID id : group.getActorIds()) {
            TimelineTrack track = resolveTrack(model, id);
            if (track != null && !tracks.contains(track)) {
                tracks.add(track);
            }
        }
        return List.copyOf(tracks);
    }

    /**
     * Computes the merged [minStart, maxEnd] span across member tracks in {@code group}.
     * Prioritizes {@link EntitySpawnClip}s so sub-clips never stretch the group's main bar;
     * falls back to all clips only if no spawn clips exist.
     */
    public GroupTimeRange computeGroupTimeRange(TimelineModel model, ActorGroup group) {
        List<TimelineTrack> tracks = resolveGroupTracks(model, group);
        if (tracks.isEmpty()) return GroupTimeRange.EMPTY;
        float spawnMin = Float.POSITIVE_INFINITY;
        float spawnMax = Float.NEGATIVE_INFINITY;
        int spawnCount = 0;
        float allMin = Float.POSITIVE_INFINITY;
        float allMax = Float.NEGATIVE_INFINITY;
        int allCount = 0;
        for (TimelineTrack track : tracks) {
            var payload = track.getActorTrackPayload();
            if (payload == null) continue;
            for (EntityClip clip : payload.getClips()) {
                float s = clip.getStartTime();
                float e = clip.getEndTime();
                if (!Float.isFinite(s) || !Float.isFinite(e)) continue;
                if (s < allMin) allMin = s;
                if (e > allMax) allMax = e;
                allCount++;
                if (clip instanceof EntitySpawnClip) {
                    if (s < spawnMin) spawnMin = s;
                    if (e > spawnMax) spawnMax = e;
                    spawnCount++;
                }
            }
        }
        if (spawnCount > 0 && Float.isFinite(spawnMin) && Float.isFinite(spawnMax)) {
            return new GroupTimeRange(spawnMin, Math.max(spawnMin, spawnMax), allCount, tracks.size());
        }
        if (allCount == 0 || !Float.isFinite(allMin) || !Float.isFinite(allMax)) {
            return new GroupTimeRange(0f, 0f, 0, tracks.size());
        }
        return new GroupTimeRange(allMin, Math.max(allMin, allMax), allCount, tracks.size());
    }

    /**
     * Shifts every clip across all unlocked member tracks of {@code group} by {@code deltaSeconds}
     * in a single undoable command, preserving all per-member delay offsets and clamping at t = 0.
     *
     * @return number of shifted clips
     */
    public int shiftGroupTime(TimelineModel model, ActorGroup group, float deltaSeconds) {
        if (model == null || group == null || !Float.isFinite(deltaSeconds) || Math.abs(deltaSeconds) < 1e-4f) {
            return 0;
        }
        if (model.isPlaying() || model.isScrubbing()) return 0;
        List<TimelineTrack> tracks = resolveGroupTracks(model, group);
        if (tracks.isEmpty()) return 0;

        float minStart = Float.POSITIVE_INFINITY;
        List<TimelineTrack> unlocked = new ArrayList<>();
        for (TimelineTrack track : tracks) {
            if (track.isLocked() || track.getActorTrackPayload() == null) continue;
            List<EntityClip> clips = track.getActorTrackPayload().getClips();
            if (clips.isEmpty()) continue;
            unlocked.add(track);
            for (EntityClip clip : clips) {
                if (Float.isFinite(clip.getStartTime()) && clip.getStartTime() < minStart) {
                    minStart = clip.getStartTime();
                }
            }
        }
        if (unlocked.isEmpty() || !Float.isFinite(minStart)) return 0;

        float effectiveDelta = Math.max(deltaSeconds, -minStart);
        if (Math.abs(effectiveDelta) < 1e-4f) return 0;

        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        for (TimelineTrack track : unlocked) {
            for (EntityClip clip : track.getActorTrackPayload().getClips()) {
                float oldStart = clip.getStartTime();
                float oldEnd = clip.getEndTime();
                float newStart = Math.max(0f, oldStart + effectiveDelta);
                float newEnd = Math.max(newStart + 0.05f, oldEnd + effectiveDelta);
                changes.add(new ActorGroupEditCommand.Change(
                        () -> clip.setTimeRange(oldStart, oldEnd),
                        () -> clip.setTimeRange(newStart, newEnd)));
            }
        }
        // Also shift group-owned sub-clips together with the group's main span.
        if (!group.getGroupClips().isEmpty()) {
            for (EntityClip gClip : group.getGroupClips()) {
                float oldStart = gClip.getStartTime();
                float oldEnd = gClip.getEndTime();
                float newStart = Math.max(0f, oldStart + effectiveDelta);
                float newEnd = Math.max(newStart + 0.05f, oldEnd + effectiveDelta);
                changes.add(new ActorGroupEditCommand.Change(
                        () -> {
                            gClip.setTimeRange(oldStart, oldEnd);
                            group.bumpGroupClipsRevision();
                            ActorRegistryManager.scheduleSave();
                        },
                        () -> {
                            gClip.setTimeRange(newStart, newEnd);
                            group.bumpGroupClipsRevision();
                            ActorRegistryManager.scheduleSave();
                        }));
            }
        }
        if (changes.isEmpty()) return 0;
        ActorGroupEditCommand.execute(model, "Shift actor group time", unlocked, changes);
        return changes.size();
    }

    /**
     * Uniformly extends or trims the end time of the primary/last {@link EntitySpawnClip}
     * on each unlocked member track by {@code deltaEndSeconds} in one undoable command.
     *
     * @return number of adjusted spawn clips
     */
    public int adjustGroupSpawnEnd(TimelineModel model, ActorGroup group, float deltaEndSeconds) {
        if (model == null || group == null || !Float.isFinite(deltaEndSeconds) || Math.abs(deltaEndSeconds) < 1e-4f) {
            return 0;
        }
        if (model.isPlaying() || model.isScrubbing()) return 0;
        List<TimelineTrack> tracks = resolveGroupTracks(model, group);
        if (tracks.isEmpty()) return 0;

        List<TimelineTrack> touched = new ArrayList<>();
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        float newMaxSpawnEnd = Float.NEGATIVE_INFINITY;
        float newMinSpawnStart = Float.POSITIVE_INFINITY;
        for (TimelineTrack track : tracks) {
            if (track.isLocked() || track.getActorTrackPayload() == null) continue;
            EntitySpawnClip target = findLastSpawnClip(track.getActorTrackPayload());
            if (target == null) continue;
            float oldStart = target.getStartTime();
            float oldEnd = target.getEndTime();
            float newEnd = Math.max(oldStart + 0.1f, oldEnd + deltaEndSeconds);
            newMinSpawnStart = Math.min(newMinSpawnStart, oldStart);
            newMaxSpawnEnd = Math.max(newMaxSpawnEnd, newEnd);
            if (Math.abs(newEnd - oldEnd) < 1e-4f) continue;
            touched.add(track);
            changes.add(new ActorGroupEditCommand.Change(
                    () -> target.setTimeRange(oldStart, oldEnd),
                    () -> target.setTimeRange(oldStart, newEnd)));
        }
        if (changes.isEmpty()) return 0;
        if (Float.isFinite(newMaxSpawnEnd) && Float.isFinite(newMinSpawnStart)) {
            appendGroupClipTrimChanges(group, newMinSpawnStart, newMaxSpawnEnd, changes);
        }
        ActorGroupEditCommand.execute(model, "Adjust actor group duration", touched, changes);
        return touched.size();
    }

    /**
     * Uniformly sets the duration of the active (or first) {@link EntitySpawnClip} on each
     * unlocked member track to {@code targetDurationSeconds} in one undoable command.
     *
     * @return number of updated spawn clips
     */
    public int setGroupSpawnDuration(TimelineModel model, ActorGroup group, float targetDurationSeconds) {
        if (model == null || group == null || !Float.isFinite(targetDurationSeconds) || targetDurationSeconds < 0.1f) {
            return 0;
        }
        if (model.isPlaying() || model.isScrubbing()) return 0;
        List<TimelineTrack> tracks = resolveGroupTracks(model, group);
        if (tracks.isEmpty()) return 0;

        float playhead = model.getCurrentTime();
        List<TimelineTrack> touched = new ArrayList<>();
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        float newMaxSpawnEnd = Float.NEGATIVE_INFINITY;
        float newMinSpawnStart = Float.POSITIVE_INFINITY;
        for (TimelineTrack track : tracks) {
            if (track.isLocked() || track.getActorTrackPayload() == null) continue;
            ActorTrack payload = track.getActorTrackPayload();
            EntitySpawnClip target = findReferenceSpawnClip(payload, playhead, 0f);
            if (target == null) continue;
            float oldStart = target.getStartTime();
            float oldEnd = target.getEndTime();
            float newEnd = oldStart + targetDurationSeconds;
            // Clamp before next spawn clip on the same track if any.
            for (EntityClip other : payload.getClips()) {
                if (other instanceof EntitySpawnClip otherSpawn && otherSpawn != target
                        && otherSpawn.getStartTime() >= oldEnd - 1e-4f) {
                    newEnd = Math.min(newEnd, otherSpawn.getStartTime());
                }
            }
            newEnd = Math.max(oldStart + 0.1f, newEnd);
            newMinSpawnStart = Math.min(newMinSpawnStart, oldStart);
            newMaxSpawnEnd = Math.max(newMaxSpawnEnd, newEnd);
            if (Math.abs(newEnd - oldEnd) < 1e-4f) continue;
            final float committedEnd = newEnd;
            touched.add(track);
            changes.add(new ActorGroupEditCommand.Change(
                    () -> target.setTimeRange(oldStart, oldEnd),
                    () -> target.setTimeRange(oldStart, committedEnd)));
        }
        if (changes.isEmpty()) return 0;
        if (Float.isFinite(newMaxSpawnEnd) && Float.isFinite(newMinSpawnStart)) {
            appendGroupClipTrimChanges(group, newMinSpawnStart, newMaxSpawnEnd, changes);
        }
        ActorGroupEditCommand.execute(model, "Set actor group spawn duration", touched, changes);
        return touched.size();
    }

    /** Trims any group-owned sub-clips so they never extend past the shortened group spawn span. */
    private static void appendGroupClipTrimChanges(
            ActorGroup group, float minSpawnStart, float maxSpawnEnd,
            List<ActorGroupEditCommand.Change> changes) {
        for (EntityClip gClip : group.getGroupClips()) {
            float oldS = gClip.getStartTime();
            float oldE = gClip.getEndTime();
            if (oldE <= maxSpawnEnd + 1e-4f && oldS >= minSpawnStart - 1e-4f) continue;
            float newE = Math.clamp(oldE, minSpawnStart + 0.1f, Math.max(minSpawnStart + 0.1f, maxSpawnEnd));
            float newS = Math.clamp(oldS, minSpawnStart, Math.max(minSpawnStart, newE - 0.1f));
            if (Math.abs(newS - oldS) < 1e-4f && Math.abs(newE - oldE) < 1e-4f) continue;
            changes.add(new ActorGroupEditCommand.Change(
                    () -> {
                        gClip.setTimeRange(oldS, oldE);
                        group.bumpGroupClipsRevision();
                        ActorRegistryManager.scheduleSave();
                    },
                    () -> {
                        gClip.setTimeRange(newS, newE);
                        group.bumpGroupClipsRevision();
                        ActorRegistryManager.scheduleSave();
                    }));
        }
    }

    /** Toggles mute state for all member tracks in {@code group} in a single undoable command. */
    public int setGroupTracksMuted(TimelineModel model, ActorGroup group, boolean muted) {
        if (model == null || group == null || model.isPlaying() || model.isScrubbing()) return 0;
        List<TimelineTrack> tracks = resolveGroupTracks(model, group);
        List<TimelineTrack> touched = new ArrayList<>();
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        for (TimelineTrack track : tracks) {
            boolean before = track.isMuted();
            if (before == muted) continue;
            touched.add(track);
            changes.add(new ActorGroupEditCommand.Change(
                    () -> track.setMuted(before),
                    () -> track.setMuted(muted)));
        }
        if (changes.isEmpty()) return 0;
        ActorGroupEditCommand.execute(model, muted ? "Mute actor group" : "Unmute actor group", touched, changes);
        return changes.size();
    }

    /** Toggles lock state for all member tracks in {@code group} in a single undoable command. */
    public int setGroupTracksLocked(TimelineModel model, ActorGroup group, boolean locked) {
        if (model == null || group == null || model.isPlaying() || model.isScrubbing()) return 0;
        List<TimelineTrack> tracks = resolveGroupTracks(model, group);
        List<TimelineTrack> touched = new ArrayList<>();
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        for (TimelineTrack track : tracks) {
            boolean before = track.isLocked();
            if (before == locked) continue;
            touched.add(track);
            changes.add(new ActorGroupEditCommand.Change(
                    () -> track.setLocked(before),
                    () -> track.setLocked(locked)));
        }
        if (changes.isEmpty()) return 0;
        ActorGroupEditCommand.execute(model, locked ? "Lock actor group" : "Unlock actor group", touched, changes);
        return changes.size();
    }

    /** Toggles solid-surface terrain following for all member tracks in {@code group} in one undoable command. */
    public int setGroupSurfaceFollow(TimelineModel model, ActorGroup group, boolean surfaceFollow) {
        if (model == null || group == null || model.isPlaying() || model.isScrubbing()) return 0;
        List<TimelineTrack> tracks = resolveGroupTracks(model, group);
        List<TimelineTrack> touched = new ArrayList<>();
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        for (TimelineTrack track : tracks) {
            var payload = track.getActorTrackPayload();
            if (payload == null) continue;
            boolean before = payload.isSurfaceFollow();
            if (before == surfaceFollow) continue;
            touched.add(track);
            changes.add(new ActorGroupEditCommand.Change(
                    () -> payload.setSurfaceFollow(before),
                    () -> payload.setSurfaceFollow(surfaceFollow)));
        }
        if (changes.isEmpty()) return 0;
        ActorGroupEditCommand.execute(model,
                surfaceFollow ? "Enable group surface follow" : "Disable group surface follow",
                touched, changes);
        return changes.size();
    }

    /** Selects all timeline clips across every member track of {@code group}. */
    public int selectAllGroupClips(TimelineModel model, ActorGroup group) {
        if (model == null || group == null) return 0;
        List<TimelineTrack> tracks = resolveGroupTracks(model, group);
        List<Object> clips = new ArrayList<>();
        for (TimelineTrack track : tracks) {
            clips.addAll(track.getClips());
        }
        if (clips.isEmpty()) return 0;
        model.addItemsToSelection(clips, true);
        return clips.size();
    }

    private static EntitySpawnClip findLastSpawnClip(ActorTrack payload) {
        EntitySpawnClip last = null;
        for (EntityClip clip : payload.getClips()) {
            if (clip instanceof EntitySpawnClip spawn) {
                if (last == null || spawn.getEndTime() > last.getEndTime()) {
                    last = spawn;
                }
            }
        }
        return last;
    }

    // ==================== Unified Group Keyframes ====================

    public static final float GROUP_KEYFRAME_EPSILON = 0.02f;

    /** Aggregated keyframe marker shown on a compound ActorGroup row on the Main Timeline. */
    public record GroupKeyframeMarker(
            float time,
            int memberCount,
            com.director.timeline.model.TimelineInterpolation interpolation
    ) {}

    /** Collects merged group keyframe timestamps across all member tracks' spawn clips. */
    public List<GroupKeyframeMarker> collectGroupKeyframes(TimelineModel model, ActorGroup group) {
        List<TimelineTrack> tracks = resolveGroupTracks(model, group);
        if (tracks.isEmpty()) return List.of();
        List<float[]> rawTimes = new ArrayList<>();
        List<com.director.timeline.model.TimelineInterpolation> rawInterps = new ArrayList<>();
        for (TimelineTrack track : tracks) {
            var payload = track.getActorTrackPayload();
            if (payload == null) continue;
            for (EntityClip clip : payload.getClips()) {
                if (!(clip instanceof EntitySpawnClip spawn)) continue;
                for (var kf : spawn.getKeyframes()) {
                    float t = kf.getTime();
                    if (!Float.isFinite(t)) continue;
                    rawTimes.add(new float[]{t});
                    rawInterps.add(kf.getInterpolation() != null
                            ? kf.getInterpolation()
                            : com.director.timeline.model.TimelineInterpolation.LINEAR);
                }
            }
        }
        if (rawTimes.isEmpty()) return List.of();

        // Sort indices by time and cluster within GROUP_KEYFRAME_EPSILON
        List<Integer> order = new ArrayList<>(rawTimes.size());
        for (int i = 0; i < rawTimes.size(); i++) order.add(i);
        order.sort(java.util.Comparator.comparingDouble(i -> rawTimes.get(i)[0]));

        List<GroupKeyframeMarker> markers = new ArrayList<>();
        float bucketTime = rawTimes.get(order.getFirst())[0];
        int bucketCount = 1;
        var bucketInterp = rawInterps.get(order.getFirst());
        for (int idx = 1; idx < order.size(); idx++) {
            int i = order.get(idx);
            float t = rawTimes.get(i)[0];
            if (Math.abs(t - bucketTime) <= GROUP_KEYFRAME_EPSILON) {
                bucketCount++;
            } else {
                markers.add(new GroupKeyframeMarker(bucketTime, bucketCount, bucketInterp));
                bucketTime = t;
                bucketCount = 1;
                bucketInterp = rawInterps.get(i);
            }
        }
        markers.add(new GroupKeyframeMarker(bucketTime, bucketCount, bucketInterp));
        return List.copyOf(markers);
    }

    /** Returns {@code true} if any member of {@code group} has at least one spawn transform keyframe. */
    public boolean hasGroupKeyframes(TimelineModel model, ActorGroup group) {
        for (TimelineTrack track : resolveGroupTracks(model, group)) {
            var payload = track.getActorTrackPayload();
            if (payload == null) continue;
            for (EntityClip clip : payload.getClips()) {
                if (clip instanceof EntitySpawnClip spawn && !spawn.getKeyframes().isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Records (or updates) a transform keyframe at {@code model.getCurrentTime()} for every eligible
     * member of {@code group} that has an active {@link EntitySpawnClip} at the playhead.
     *
     * @return number of members keyed
     */
    public int recordGroupKeyframeAtPlayhead(TimelineModel model, ActorGroup group) {
        if (model == null || group == null || model.isPlaying() || model.isScrubbing()) return 0;
        float t = model.getCurrentTime();
        if (!Float.isFinite(t) || t < 0f) return 0;

        List<TimelineTrack> tracks = resolveGroupTracks(model, group);
        List<TimelineTrack> touched = new ArrayList<>();
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();

        for (TimelineTrack track : tracks) {
            if (track.isLocked() || track.isMuted() || track.getActorTrackPayload() == null) continue;
            ActorTrack payload = track.getActorTrackPayload();
            EntitySpawnClip spawn = payload.findSpawnClipAt(t);
            if (spawn == null) continue;

            var sample = new com.director.timeline.playback.entity.EntityClipSampler(payload).sampleSnapshot(t);
            Vector3f pos = new Vector3f(sample.position);
            Vector3f rot = new Vector3f(sample.rotation);
            Vector3f scale = new Vector3f(sample.scale);
            var existing = spawn.findKeyframeAt(t, GROUP_KEYFRAME_EPSILON);

            touched.add(track);
            if (existing != null) {
                Vector3f oldPos = existing.getPosition();
                Vector3f oldRot = existing.getRotation();
                Vector3f oldScale = existing.getScale();
                int oldChannels = existing.getChannels();
                changes.add(new ActorGroupEditCommand.Change(
                        () -> {
                            existing.setPosition(oldPos.x, oldPos.y, oldPos.z);
                            existing.setRotation(oldRot.x, oldRot.y, oldRot.z);
                            existing.setScale(oldScale.x, oldScale.y, oldScale.z);
                            existing.setChannels(oldChannels);
                        },
                        () -> {
                            existing.setPosition(pos.x, pos.y, pos.z);
                            existing.setRotation(rot.x, rot.y, rot.z);
                            existing.setScale(scale.x, scale.y, scale.z);
                            existing.setChannels(com.director.timeline.model.entity.EntityClipKeyframe.ALL);
                        }));
            } else {
                var kf = new com.director.timeline.model.entity.EntityClipKeyframe(t);
                kf.setPosition(pos.x, pos.y, pos.z);
                kf.setRotation(rot.x, rot.y, rot.z);
                kf.setScale(scale.x, scale.y, scale.z);
                kf.setChannels(com.director.timeline.model.entity.EntityClipKeyframe.ALL);
                changes.add(new ActorGroupEditCommand.Change(
                        () -> spawn.removeKeyframe(kf.getId()),
                        () -> spawn.restoreKeyframe(kf)));
            }
        }
        if (changes.isEmpty()) return 0;
        ActorGroupEditCommand.execute(model, "Record actor group keyframe", touched, changes);
        return changes.size();
    }

    /** Moves all member keyframes matching {@code oldTime} to {@code newTime} in one undoable command. */
    public int moveGroupKeyframe(TimelineModel model, ActorGroup group, float oldTime, float newTime) {
        if (model == null || group == null || model.isPlaying() || model.isScrubbing()) return 0;
        if (!Float.isFinite(oldTime) || !Float.isFinite(newTime) || Math.abs(newTime - oldTime) < 1e-4f) return 0;

        List<TimelineTrack> touched = new ArrayList<>();
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        for (TimelineTrack track : resolveGroupTracks(model, group)) {
            if (track.isLocked() || track.getActorTrackPayload() == null) continue;
            for (EntityClip clip : track.getActorTrackPayload().getClips()) {
                if (!(clip instanceof EntitySpawnClip spawn)) continue;
                var kf = spawn.findKeyframeAt(oldTime, GROUP_KEYFRAME_EPSILON);
                if (kf == null) continue;
                float beforeTime = kf.getTime();
                float clamped = Math.clamp(newTime, spawn.getStartTime(), spawn.getEndTime());
                if (Math.abs(clamped - beforeTime) < 1e-4f) continue;
                touched.add(track);
                changes.add(new ActorGroupEditCommand.Change(
                        () -> kf.setTime(beforeTime),
                        () -> kf.setTime(clamped)));
            }
        }
        if (changes.isEmpty()) return 0;
        ActorGroupEditCommand.execute(model, "Move actor group keyframe", touched, changes);
        return changes.size();
    }

    /** Deletes all member keyframes matching {@code time} in one undoable command. */
    public int deleteGroupKeyframe(TimelineModel model, ActorGroup group, float time) {
        if (model == null || group == null || model.isPlaying() || model.isScrubbing() || !Float.isFinite(time)) return 0;
        List<TimelineTrack> touched = new ArrayList<>();
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        for (TimelineTrack track : resolveGroupTracks(model, group)) {
            if (track.isLocked() || track.getActorTrackPayload() == null) continue;
            for (EntityClip clip : track.getActorTrackPayload().getClips()) {
                if (!(clip instanceof EntitySpawnClip spawn)) continue;
                var kf = spawn.findKeyframeAt(time, GROUP_KEYFRAME_EPSILON);
                if (kf == null) continue;
                touched.add(track);
                changes.add(new ActorGroupEditCommand.Change(
                        () -> spawn.restoreKeyframe(kf),
                        () -> spawn.removeKeyframe(kf.getId())));
            }
        }
        if (changes.isEmpty()) return 0;
        ActorGroupEditCommand.execute(model, "Delete actor group keyframe", touched, changes);
        return changes.size();
    }

    /** Updates interpolation curve for all member keyframes matching {@code time} in one undoable command. */
    public int setGroupKeyframeInterpolation(TimelineModel model, ActorGroup group, float time,
                                             com.director.timeline.model.TimelineInterpolation interpolation) {
        if (model == null || group == null || interpolation == null
                || model.isPlaying() || model.isScrubbing() || !Float.isFinite(time)) return 0;
        List<TimelineTrack> touched = new ArrayList<>();
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>();
        for (TimelineTrack track : resolveGroupTracks(model, group)) {
            if (track.isLocked() || track.getActorTrackPayload() == null) continue;
            for (EntityClip clip : track.getActorTrackPayload().getClips()) {
                if (!(clip instanceof EntitySpawnClip spawn)) continue;
                var kf = spawn.findKeyframeAt(time, GROUP_KEYFRAME_EPSILON);
                if (kf == null || kf.getInterpolation() == interpolation) continue;
                var before = kf.getInterpolation();
                touched.add(track);
                changes.add(new ActorGroupEditCommand.Change(
                        () -> kf.setInterpolation(before),
                        () -> kf.setInterpolation(interpolation)));
            }
        }
        if (changes.isEmpty()) return 0;
        ActorGroupEditCommand.execute(model, "Set actor group keyframe interpolation", touched, changes);
        return changes.size();
    }
}
