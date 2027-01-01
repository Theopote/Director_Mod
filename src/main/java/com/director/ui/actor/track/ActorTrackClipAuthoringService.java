package com.director.ui.actor.track;

import com.director.core.DirectorServices;
import com.director.actor.action.ActorActionType;
import com.director.actor.prop.PropEventParameters;
import com.director.i18n.DirectorLang;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorActionClip;
import com.director.timeline.model.entity.ActorPoseClip;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.model.entity.EntityLookAtClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.entity.EntityDialogueClip;
import com.director.timeline.model.entity.EntityStateClip;
import com.director.ui.timeline.commands.AddEntityClipCommand;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.timeline.model.entity.EntityTimelineClip;
import com.director.timeline.model.entity.ActorTrack;

public final class ActorTrackClipAuthoringService {
    private static final ActorTrackClipAuthoringService INSTANCE = new ActorTrackClipAuthoringService();

    private static final float DEFAULT_DURATION_SECONDS = 2.0f;
    private static final float DEFAULT_STATE_DURATION_SECONDS = 3.0f;
    private static final float DEFAULT_PROP_EVENT_DURATION_SECONDS = 0.5f;
    private static final float MIN_PROP_EVENT_DURATION_SECONDS = 0.05f;
    private static final String REFUSE_NO_PROJECT = "gui.director.actor.track.create_no_project";
    private static final String REFUSE_BUSY = "gui.director.actor.track.create_busy";
    private static final String REFUSE_NO_TRACK = "gui.director.actor.track.create_no_track";
    private static final String REFUSE_LOCKED = "gui.director.actor.track.create_locked";
    private static final String REFUSE_MUTED = "gui.director.actor.track.create_muted";
    private static final String REFUSE_UNSUPPORTED_ACTION = "gui.director.actor.track.create_unsupported_action";
    private static final String REFUSE_POSE = "gui.director.actor.track.create_pose_unsupported";
    private static final String REFUSE_BAD_TIME = "gui.director.actor.track.create_bad_time";
    private static final String REFUSE_OVERLAP = "gui.director.actor.track.create_action_overlap";
    private static final String REFUSE_REJECTED = "gui.director.actor.track.create_rejected";
    private static final String REFUSE_BAD_VALUES = "gui.director.actor.track.create_bad_values";
    private static final String REFUSE_BEHAVIOR_REQUIRES_SPAWN = "gui.director.actor.track.behavior_requires_spawn";
    private static final String REFUSE_PROP_REQUIRES_SPAWN = "gui.director.actor.track.prop_requires_spawn";
    private static final String NAME_LOOK_AT = "gui.director.properties.adapter.timeline.track.actor_clip_look_at";
    private static final String NAME_POSE = "gui.director.properties.adapter.timeline.track.actor_clip_pose";
    private static final String NAME_STATE = "gui.director.properties.adapter.timeline.track.actor_clip_state";

    private String lastRefusal;
    private EntityClip lastCreatedInterval;

    private ActorTrackClipAuthoringService() {
    }

    /** Translation key for the latest refusal, or an empty string after a successful create. */
    public String lastRefusal() {
        return lastRefusal == null ? "" : lastRefusal;
    }

    /** The interval created by the latest successful call, or null after a refusal. */
    public EntityClip lastCreatedInterval() {
        return lastCreatedInterval;
    }

    public static ActorTrackClipAuthoringService getInstance() {
        return INSTANCE;
    }

    public EntityTimelineClip createClip(TimelineTrack timelineTrack, ActorTrackClipKind kind, ActorActionType actionType) {
        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        return createClip(model, timelineTrack, kind, actionType);
    }

    /** All menu/property entry points use the same validation and one undo transaction. */
    public EntityTimelineClip createClip(TimelineModel model, TimelineTrack timelineTrack,
                                         ActorTrackClipKind kind, ActorActionType actionType) {
        return createConfiguredClip(model,timelineTrack,kind,actionType,null,1,true,null);
    }
    public EntityTimelineClip createAction(TimelineModel model,TimelineTrack track,ActorActionType action,float duration,float intensity,boolean loop) {
        if(!Float.isFinite(duration)||duration<.1f||!Float.isFinite(intensity)||intensity<0||intensity>1) return refuse(REFUSE_BAD_VALUES);
        return createConfiguredClip(model,track,ActorTrackClipKind.ACTION,action,duration,intensity,loop,null);
    }
    public EntityTimelineClip createPose(TimelineModel model,TimelineTrack track,float duration,java.util.function.Consumer<ActorPoseClip> configure) {
        if(!Float.isFinite(duration)||duration<.1f) return refuse(REFUSE_BAD_VALUES);
        return createConfiguredClip(model,track,ActorTrackClipKind.POSE,null,duration,1,false,c->{configure.accept((ActorPoseClip)c);c.setTimeRange(c.getStartTime(),c.getStartTime()+duration);});
    }
    /**
     * 当前能否在这条轨道上创建片段。返回 null 表示可以；否则返回说明原因的翻译键。
     * 界面用它在按钮被禁用时直接显示原因，而不必等用户点击失败后才看到。
     */
    public String creationBlockReason(TimelineModel model, TimelineTrack timelineTrack) {
        if (model == null) return REFUSE_NO_PROJECT;
        if (model.isPlaying() || model.isScrubbing()) return REFUSE_BUSY;
        if (timelineTrack == null || timelineTrack.getType() != TrackType.ACTOR
                || !model.getAllTracks().contains(timelineTrack)) return REFUSE_NO_TRACK;
        if (timelineTrack.isLocked()) return REFUSE_LOCKED;
        if (timelineTrack.isMuted()) return REFUSE_MUTED;
        return null;
    }

    /**
     * Prop events only make sense while the actor is present: playhead must sit inside an active Spawn.
     * Returns null when creation is allowed; otherwise a translation key.
     */
    public String propEventBlockReason(TimelineModel model, TimelineTrack timelineTrack) {
        String blocked = creationBlockReason(model, timelineTrack);
        if (blocked != null) return blocked;
        if (activeSpawnAtPlayhead(model, timelineTrack) == null) return REFUSE_PROP_REQUIRES_SPAWN;
        return null;
    }

    /**
     * Creates a track-level prop event clipped to the active Spawn under the playhead.
     * Outside that range the event would not affect the current appearance (sampler scopes by Spawn).
     */
    public EntityTimelineClip createPropEvent(TimelineModel model, TimelineTrack timelineTrack,
                                              EntityActionClip.ActionType type) {
        String blocked = propEventBlockReason(model, timelineTrack);
        if (blocked != null) return refuse(blocked);
        if (!PropEventParameters.supports(type)) return refuse(REFUSE_REJECTED);
        EntitySpawnClip spawn = activeSpawnAtPlayhead(model, timelineTrack);
        if (spawn == null) return refuse(REFUSE_PROP_REQUIRES_SPAWN);
        float start = Math.max(0.0f, model.getCurrentTime());
        // Match ActorTrack.findSpawnClipAt: presence includes the Spawn end instant.
        if (!(start >= spawn.getStartTime() && start <= spawn.getEndTime())) return refuse(REFUSE_PROP_REQUIRES_SPAWN);
        float end = Math.min(start + DEFAULT_PROP_EVENT_DURATION_SECONDS, spawn.getEndTime());
        if (end - start < MIN_PROP_EVENT_DURATION_SECONDS - 1e-5f) return refuse(REFUSE_BAD_TIME);
        EntityActionClip clip = new EntityActionClip(propEventClipName(type), start, end);
        clip.setActionType(type);
        clip.setParams(PropEventParameters.authoringDefaults(type));
        TimelineCommandBridge.execute(new AddEntityClipCommand(model, timelineTrack, clip));
        var wrapper = clip.getTimelineClip();
        if (wrapper == null || !timelineTrack.getClips().contains(wrapper)) return refuse(REFUSE_REJECTED);
        model.selectItem(wrapper, false);
        lastCreatedInterval = clip;
        lastRefusal = null;
        return wrapper;
    }

    /** Focus a newly created track-level prop event in the property panel. */
    public void focusCreatedPropEvent(TimelineModel model, EntityTimelineClip wrapper) {
        if (!DirectorServices.isInitialized() || model == null || wrapper == null
                || !(wrapper.getEntityClip() instanceof EntityActionClip action)
                || !PropEventParameters.supports(action.getActionType())) return;
        model.selectItem(wrapper, false);
        DirectorServices.get().uiSelection().selectClip(action);
        var context = com.director.ui.properties.PropertyContextService.get();
        context.onTimelineSelectionChanged(wrapper);
        context.clearActorInterval();
    }

    /**
     * Creates an independent timeline-level {@link EntityActionClip.ActionType#PLAY_SOUND} event
     * inside the active Spawn under the playhead — no bone animation required.
     */
    public EntityTimelineClip createSoundEvent(TimelineModel model, TimelineTrack timelineTrack) {
        return createSoundEvent(model, timelineTrack, "minecraft:block.stone.break", 0.8f, 1.0f);
    }

    public EntityTimelineClip createSoundEvent(TimelineModel model, TimelineTrack timelineTrack,
                                               String soundId, float volume, float pitch) {
        String blocked = propEventBlockReason(model, timelineTrack);
        if (blocked != null) return refuse(blocked);
        EntitySpawnClip spawn = activeSpawnAtPlayhead(model, timelineTrack);
        if (spawn == null) return refuse(REFUSE_PROP_REQUIRES_SPAWN);
        float start = Math.max(0.0f, model.getCurrentTime());
        if (!(start >= spawn.getStartTime() && start <= spawn.getEndTime())) return refuse(REFUSE_PROP_REQUIRES_SPAWN);
        float end = Math.min(start + DEFAULT_PROP_EVENT_DURATION_SECONDS, spawn.getEndTime());
        if (end - start < MIN_PROP_EVENT_DURATION_SECONDS - 1e-5f) {
            start = Math.max(spawn.getStartTime(), spawn.getEndTime() - MIN_PROP_EVENT_DURATION_SECONDS);
            end = spawn.getEndTime();
            if (end - start < MIN_PROP_EVENT_DURATION_SECONDS - 1e-5f) return refuse(REFUSE_BAD_TIME);
        }
        var params = new java.util.LinkedHashMap<String, Object>();
        params.put("soundId", (soundId == null || soundId.isBlank()) ? "minecraft:block.stone.break" : soundId.trim());
        params.put("volume", Float.isFinite(volume) ? Math.clamp(volume, 0f, 4f) : 0.8f);
        params.put("pitch", Float.isFinite(pitch) ? Math.clamp(pitch, 0.1f, 4f) : 1.0f);
        try {
            com.director.actor.prop.AnimationEventParameters.validateActor(null, EntityActionClip.ActionType.PLAY_SOUND, params);
        } catch (IllegalArgumentException invalid) {
            return refuse(REFUSE_BAD_VALUES);
        }
        String label = com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.prop_event.type_PLAY_SOUND");
        EntityActionClip clip = new EntityActionClip(label, start, end);
        clip.setActionType(EntityActionClip.ActionType.PLAY_SOUND);
        clip.setParams(params);
        TimelineCommandBridge.execute(new AddEntityClipCommand(model, timelineTrack, clip));
        var wrapper = clip.getTimelineClip();
        if (wrapper == null || !timelineTrack.getClips().contains(wrapper)) return refuse(REFUSE_REJECTED);
        model.selectItem(wrapper, false);
        lastCreatedInterval = clip;
        lastRefusal = null;
        return wrapper;
    }

    /** Focus a newly created track-level sound event in the property panel. */
    public void focusCreatedSoundEvent(TimelineModel model, EntityTimelineClip wrapper) {
        if (!DirectorServices.isInitialized() || model == null || wrapper == null
                || !(wrapper.getEntityClip() instanceof EntityActionClip action)
                || action.getActionType() != EntityActionClip.ActionType.PLAY_SOUND) return;
        model.selectItem(wrapper, false);
        DirectorServices.get().uiSelection().selectClip(action);
        var context = com.director.ui.properties.PropertyContextService.get();
        context.onTimelineSelectionChanged(wrapper);
        context.clearActorInterval();
    }

    /**
     * Creates a track-level {@link com.director.timeline.model.entity.ActorRelationClip} at the
     * playhead (auto-selecting another actor in the scene as default target when available).
     */
    public EntityTimelineClip createRelation(TimelineModel model, TimelineTrack timelineTrack) {
        String blocked = creationBlockReason(model, timelineTrack);
        if (blocked != null) return refuse(blocked);
        if (!Float.isFinite(model.getCurrentTime())) return refuse(REFUSE_BAD_TIME);
        EntitySpawnClip spawn = activeSpawnAtPlayhead(model, timelineTrack);
        if (spawn == null) return refuse(REFUSE_BEHAVIOR_REQUIRES_SPAWN);
        float start = Math.max(0.0f, model.getCurrentTime());
        float end = Math.min(start + DEFAULT_DURATION_SECONDS, spawn.getEndTime());
        if (end - start < 0.1f - 1e-5f) return refuse(REFUSE_BAD_TIME);
        var clip = new com.director.timeline.model.entity.ActorRelationClip(
                com.director.i18n.TimelinePropertyAdapterI18n.tr(DirectorLang.Timeline.DefaultNames.ACTOR_RELATION),
                start, end);
        ActorTrack payload = timelineTrack.getActorTrackPayload();
        java.util.UUID selfId = payload == null || payload.getActorRef() == null ? null : payload.getActorRef().getActorId();
        for (var candidate : com.director.actor.ActorRegistryManager.getInstance().getAllActors()) {
            if (selfId == null || !selfId.equals(candidate.getActorId())) {
                clip.setTargetActorId(candidate.getActorId());
                break;
            }
        }
        TimelineCommandBridge.execute(new AddEntityClipCommand(model, timelineTrack, clip));
        var wrapper = clip.getTimelineClip();
        if (wrapper == null || !timelineTrack.getClips().contains(wrapper)) return refuse(REFUSE_REJECTED);
        model.selectItem(wrapper, false);
        lastCreatedInterval = clip;
        lastRefusal = null;
        return wrapper;
    }

    /**
     * Generates a synchronized pair of {@code DETACH_PROP} + {@code ATTACH_PROP} events at the
     * midpoint of a {@code PASS_OBJECT} relation clip in a single undoable transaction.
     *
     * @param targetToSelf true: target actor hands prop to this clip's owner; false: owner hands prop to target actor
     * @return true if both tracks were found and the handoff events were created
     */
    public boolean createPassObjectHandoff(TimelineModel model,
                                           com.director.timeline.model.entity.ActorRelationClip relation,
                                           String propId,
                                           com.director.actor.prop.ActorPropSlot slot,
                                           boolean targetToSelf) {
        if (model == null || relation == null || relation.getTargetActorId() == null
                || propId == null || propId.isBlank() || slot == null) {
            refuse(REFUSE_BAD_VALUES);
            return false;
        }
        var wrapper = relation.getTimelineClip();
        TimelineTrack selfTrack = wrapper == null ? null : wrapper.getParentTrack();
        if (selfTrack == null || !model.getAllTracks().contains(selfTrack)) {
            refuse(REFUSE_NO_TRACK);
            return false;
        }
        float handoffTime = (relation.getStartTime() + relation.getEndTime()) * 0.5f;
        TimelineTrack targetTrack = com.director.timeline.actor.ActorTrackOwnership.resolveOwnerTrack(
                model.getAllTracks(), relation.getTargetActorId(), handoffTime);
        if (targetTrack == null) {
            for (TimelineTrack candidate : model.getAllTracks()) {
                if (candidate.getType() == TrackType.ACTOR && candidate.getActorTrackPayload() != null
                        && candidate.getActorTrackPayload().getActorRef() != null
                        && relation.getTargetActorId().equals(candidate.getActorTrackPayload().getActorRef().getActorId())) {
                    targetTrack = candidate;
                    break;
                }
            }
        }
        if (targetTrack == null || targetTrack == selfTrack || selfTrack.isLocked() || targetTrack.isLocked()) {
            refuse(REFUSE_NO_TRACK);
            return false;
        }
        TimelineTrack giverTrack = targetToSelf ? targetTrack : selfTrack;
        TimelineTrack receiverTrack = targetToSelf ? selfTrack : targetTrack;
        ActorTrack giverPayload = giverTrack.getActorTrackPayload();
        ActorTrack receiverPayload = receiverTrack.getActorTrackPayload();
        if (giverPayload == null || receiverPayload == null) {
            refuse(REFUSE_NO_TRACK);
            return false;
        }

        float eventEnd = Math.max(handoffTime + MIN_PROP_EVENT_DURATION_SECONDS,
                Math.min(handoffTime + 0.25f, relation.getEndTime()));
        EntityActionClip detach = new EntityActionClip(propEventClipName(EntityActionClip.ActionType.DETACH_PROP),
                handoffTime, eventEnd);
        detach.setActionType(EntityActionClip.ActionType.DETACH_PROP);
        detach.setParams(java.util.Map.of("slot", slot.name()));

        EntityActionClip attach = new EntityActionClip(propEventClipName(EntityActionClip.ActionType.ATTACH_PROP),
                handoffTime, eventEnd);
        attach.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
        var attachParams = new java.util.LinkedHashMap<String, Object>();
        attachParams.put("slot", slot.name());
        attachParams.put("propId", propId);
        var descriptor = com.director.actor.prop.PropRegistry.getInstance().get(propId).orElse(null);
        com.director.actor.prop.PropHoldDefaults.applyForced(attachParams, slot, descriptor);
        attach.setParams(attachParams);

        EntityTimelineClip detachWrapper = new EntityTimelineClip(detach, giverPayload.getColorRgba());
        EntityTimelineClip attachWrapper = new EntityTimelineClip(attach, receiverPayload.getColorRgba());
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Generate PASS_OBJECT prop handoff",
                () -> {
                    giverTrack.removeClip(detachWrapper);
                    giverPayload.removeClip(detach.getId());
                    receiverTrack.removeClip(attachWrapper);
                    receiverPayload.removeClip(attach.getId());
                },
                () -> {
                    giverPayload.addClip(detach);
                    giverTrack.addClip(detachWrapper);
                    receiverPayload.addClip(attach);
                    receiverTrack.addClip(attachWrapper);
                }));
        lastRefusal = null;
        return true;
    }

    private EntityTimelineClip refuse(String key) {
        lastRefusal = key;
        lastCreatedInterval = null;
        return null;
    }
    private EntityTimelineClip createConfiguredClip(TimelineModel model,TimelineTrack timelineTrack,
            ActorTrackClipKind kind,ActorActionType actionType,Float duration,float intensity,boolean loop,java.util.function.Consumer<EntityClip> configure) {
        String blocked = creationBlockReason(model, timelineTrack);
        if (blocked != null) return refuse(blocked);
        if (kind == null) return refuse(REFUSE_NO_TRACK);
        ActorTrack actorTrack = timelineTrack.getActorTrackPayload();
        if (actorTrack == null || actorTrack.getActorRef() == null) return refuse("gui.director.actor.track.unbound");
        var actor = com.director.actor.ActorRegistryManager.getInstance()
                .getActor(actorTrack.getActorRef().getActorId()).orElse(null);
        if (actor == null) return refuse("gui.director.actor.track.missing_actor");
        ActorActionType action = actionType == null ? ActorActionType.IDLE : actionType;
        if (kind == ActorTrackClipKind.ACTION
                && !com.director.actor.ActorCapabilities.of(actor).supports(action)) return refuse(REFUSE_UNSUPPORTED_ACTION);
        if (kind == ActorTrackClipKind.POSE
                && !com.director.actor.ActorCapabilities.of(actor).humanoidPose()) return refuse(REFUSE_POSE);
        if (!Float.isFinite(model.getCurrentTime())) return refuse(REFUSE_BAD_TIME);
        // Track-menu kinds are always Spawn-owned intervals (UX5 PRE-05 / UX5-05).
        if (com.director.ui.actor.pose.ActorClipCreationSemantics.kindOfTrackMenu(kind)
                != com.director.ui.actor.pose.ActorClipCreationSemantics.Kind.SPAWN_OWNED_INTERVAL)
            return refuse(REFUSE_REJECTED);
        float start = Math.max(0.0f, model.getCurrentTime());
        EntityClip clip = switch (kind) {
            case LOOK_AT_CAMERA -> createLookAtCameraClip(start);
            case ACTION -> createActionClip(start, actionType);
            case POSE -> createPoseClip(start);
            case STATE -> createStateClip(start);
            case DIALOGUE -> createDialogueClip(start);
        };

        if(configure!=null) configure.accept(clip);
        if(!Float.isFinite(clip.getEndTime())) return refuse(REFUSE_REJECTED);
        if(clip instanceof ActorActionClip configured && duration!=null) {
            configured.setTimeRange(start,start+duration);configured.setIntensity(intensity);configured.setLoop(loop);
            if(!Float.isFinite(configured.getEndTime())) return refuse(REFUSE_BAD_VALUES);
        }
        var spawn = actorTrack.findSpawnClipAt(start);
        if (spawn == null || !actorTrack.isPresentAt(start) || spawn.getEndTime() <= start
                || spawn.getTimelineClip() == null || !timelineTrack.getClips().contains(spawn.getTimelineClip()))
            return refuse(REFUSE_BEHAVIOR_REQUIRES_SPAWN);
        float end = Math.min(clip.getEndTime(), spawn.getEndTime());
        if (clip instanceof ActorActionClip && (end - start < .1f - 1e-5f
                || actorTrack.hasActionOverlap(spawn, null, start, end)))
            return refuse(end - start < .1f - 1e-5f ? REFUSE_BAD_TIME : REFUSE_OVERLAP);
        clip.setTimeRange(start, end);
        Runnable add;
        Runnable remove;
        switch (clip) {
            case ActorActionClip actionClip -> {
                add = () -> spawn.addActionInterval(actionClip);
                remove = () -> spawn.removeActionInterval(actionClip);
            }
            case ActorPoseClip pose -> {
                add = () -> spawn.addPoseInterval(pose);
                remove = () -> spawn.removePoseInterval(pose);
            }
            case EntityStateClip state -> {
                add = () -> spawn.addStateInterval(state);
                remove = () -> spawn.removeStateInterval(state);
            }
            case EntityDialogueClip dialogue -> {
                add = () -> spawn.addDialogueInterval(dialogue);
                remove = () -> spawn.removeDialogueInterval(dialogue);
            }
            case EntityLookAtClip look -> {
                add = () -> spawn.addLookTarget(look);
                remove = () -> spawn.removeLookTarget(look);
            }
            default -> throw new IllegalStateException("Unsupported actor interval " + kind);
        }
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Create actor " + kind + " interval", remove, add));
        model.selectItem(spawn.getTimelineClip(), false);
        lastCreatedInterval = clip;
        lastRefusal = null;
        return spawn.getTimelineClip();
    }

    /**
     * Selects the spawn that owns the interval just created and opens that interval in the property panel.
     * No-op when services are not initialized, so headless authoring tests stay unchanged.
     */
    public void focusCreatedInterval(TimelineModel model, EntityTimelineClip wrapper) {
        if (!com.director.core.DirectorServices.isInitialized() || model == null || wrapper == null
                || !(wrapper.getEntityClip() instanceof com.director.timeline.model.entity.EntitySpawnClip spawn)) return;
        var interval = lastCreatedInterval;
        model.selectItem(wrapper, false);
        com.director.core.DirectorServices.get().uiSelection().selectClip(spawn);
        var context = com.director.ui.properties.PropertyContextService.get();
        context.onTimelineSelectionChanged(spawn);
        if (interval != null && com.director.ui.actor.edit.ActorOwnedIntervalEditing.contains(spawn, interval))
            context.inspectActorInterval(spawn, interval);
        else context.clearActorInterval();
    }

    public EntityTimelineClip selectTransformTarget(TimelineModel model, TimelineTrack track) {
        String blocked = creationBlockReason(model, track);
        if (blocked != null) return refuse(blocked);
        var wrapper = transformTarget(model, track);
        if (wrapper == null) return refuse("gui.director.actor.transform_edit.require_spawn");
        model.selectItem(wrapper, false);
        lastRefusal = null;
        return wrapper;
    }

    public boolean canOpenTransformInspector(TimelineModel model, TimelineTrack track) {
        return creationBlockReason(model, track) == null && transformTarget(model, track) != null;
    }

    private static EntityTimelineClip transformTarget(TimelineModel model, TimelineTrack track) {
        var spawn = activeSpawnAtPlayhead(model, track);
        return spawn != null ? spawn.getTimelineClip() : null;
    }

    private static EntitySpawnClip activeSpawnAtPlayhead(TimelineModel model, TimelineTrack track) {
        if (model == null || track == null) return null;
        var payload = track.getActorTrackPayload();
        float time = model.getCurrentTime();
        if (payload == null || !Float.isFinite(time) || !payload.isPresentAt(time)) return null;
        var spawn = payload.findSpawnClipAt(time);
        if (spawn == null) return null;
        var wrapper = spawn.getTimelineClip();
        if (wrapper == null || !track.getClips().contains(wrapper)) return null;
        if (!(time >= spawn.getStartTime() && time <= spawn.getEndTime())) return null;
        return spawn;
    }

    private static String propEventClipName(EntityActionClip.ActionType type) {
        String key = switch (type) {
            case ATTACH_PROP -> DirectorLang.Timeline.DefaultNames.PROP_ATTACH;
            case DETACH_PROP -> DirectorLang.Timeline.DefaultNames.PROP_DETACH;
            case SWITCH_PROP -> DirectorLang.Timeline.DefaultNames.PROP_SWITCH;
            case THROW_PROP -> DirectorLang.Timeline.DefaultNames.PROP_THROW;
            default -> DirectorLang.Timeline.DefaultNames.ENTITY_ACTION;
        };
        String fallback = switch (type) {
            case ATTACH_PROP -> "Attach Prop";
            case DETACH_PROP -> "Detach Prop";
            case SWITCH_PROP -> "Switch Prop";
            case THROW_PROP -> "Throw Prop";
            default -> "Action";
        };
        return clipName(key, fallback);
    }

    public boolean openTransformInspector(TimelineModel model, TimelineTrack track) {
        var wrapper = selectTransformTarget(model, track);
        if (wrapper == null) return false;
        DirectorServices.get().uiSelection().selectClip(wrapper.getEntityClip());
        var context = com.director.ui.properties.PropertyContextService.get();
        context.onTimelineSelectionChanged(wrapper);
        context.clearActorInterval();
        return true;
    }

    private EntityLookAtClip createLookAtCameraClip(float start) {
        EntityLookAtClip clip = EntityLookAtClip.authored(clipName(NAME_LOOK_AT, "Look At Camera"), start, start + DEFAULT_DURATION_SECONDS);
        clip.setMode(EntityLookAtClip.TargetMode.CAMERA);
        clip.setStrength(1.0f);
        return clip;
    }

    private ActorActionClip createActionClip(float start, ActorActionType actionType) {
        ActorActionType safeAction = actionType != null ? actionType : ActorActionType.IDLE;
        ActorActionClip clip = new ActorActionClip(actionClipName(safeAction), start, start + DEFAULT_DURATION_SECONDS);
        clip.setActionType(safeAction);
        clip.setIntensity(1.0f);
        clip.setLoop(true);
        return clip;
    }

    private ActorPoseClip createPoseClip(float start) {
        ActorPoseClip clip = new ActorPoseClip(clipName(NAME_POSE, "Pose"), start, start + DEFAULT_DURATION_SECONDS);
        clip.setOverrideHead(true);
        clip.setOverrideBody(false);
        clip.setOverrideArms(false);
        clip.setOverrideLegs(false);
        return clip;
    }

    private EntityStateClip createStateClip(float start) {
        return new EntityStateClip(clipName(NAME_STATE, "State"), start, start + DEFAULT_STATE_DURATION_SECONDS);
    }

    private EntityDialogueClip createDialogueClip(float start) {
        return new EntityDialogueClip("你好！", start, start + 3.0f);
    }

    /** English fallback keeps unit tests independent of Minecraft language loading. */
    private static String clipName(String key, String fallback) {
        try {
            String value = net.minecraft.util.Language.getInstance().get(key, fallback);
            if (value == null || value.isBlank() || value.equals(key)) return fallback;
            return value;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String actionClipName(ActorActionType action) {
        String key = switch (action) {
            case IDLE -> DirectorLang.Properties.AdapterActor.Semantic.IDLE;
            case WALK -> DirectorLang.Properties.AdapterActor.Semantic.WALK;
            case RUN -> DirectorLang.Properties.AdapterActor.Semantic.RUN;
            case DANCE -> DirectorLang.Properties.AdapterActor.Semantic.DANCE;
            case CELEBRATE -> DirectorLang.Properties.AdapterActor.Semantic.CELEBRATE;
            case SIT -> DirectorLang.Properties.AdapterActor.Semantic.SIT;
            case MEDITATE -> DirectorLang.Properties.AdapterActor.Semantic.MEDITATE;
            case CARRY -> DirectorLang.Properties.AdapterActor.Semantic.CARRY;
            case THROW_PREPARE -> DirectorLang.Properties.AdapterActor.Semantic.THROW_PREPARE;
            case ATTACK -> DirectorLang.Properties.AdapterActor.Semantic.ATTACK;
            case GRAZE -> DirectorLang.Properties.AdapterActor.Semantic.GRAZE;
            case ROAR -> DirectorLang.Properties.AdapterActor.Semantic.ROAR;
            case CUSTOM -> DirectorLang.Properties.AdapterActor.Semantic.CUSTOM;
        };
        return clipName(key, action.name());
    }

}
