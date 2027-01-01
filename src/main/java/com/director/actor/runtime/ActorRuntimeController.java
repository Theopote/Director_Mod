package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRef;
import com.director.actor.runtime.ActorTrackSampleCache.CommittedPose;
import com.director.actor.action.ActorActionType;
import com.director.actor.animation.AnimationDataSampler;
import com.director.actor.model.CustomModelPreviewRenderer;
import com.director.actor.preview.ActorPreviewManager;
import com.director.actor.rig.*;
import com.director.timeline.playback.camera.CameraSample;
import net.minecraft.entity.Entity;
import com.director.actor.prop.*;
import com.director.timeline.actor.ActorTimelineSource;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.playback.entity.EntityActionEvent;
import net.minecraft.util.math.Vec3d;
import com.director.timeline.model.camera.path.FollowPathClip.Target;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import com.director.timeline.playback.entity.ActorEventSources.PlaybackWindow;
import java.util.UUID;

/**
 * ActorRuntimeController v2.0
 *
 * <p>核心职责：
 * <ul>
 *   <li>Actor（虚拟） → PreviewActorEntity（客户端投影）</li>
 *   <li>Timeline + Sampler 驱动演员表演</li>
 * </ul>
 *
 * <p>职责边界：
 * <ul>
 *   <li>✅ 遍历 Timeline 中的 ActorTrack</li>
 *   <li>✅ 通过 ActorRef → Actor</li>
 *   <li>✅ 调用 EntityClipSampler 得到 EntitySample</li>
 *   <li>✅ 根据 Sample：Spawn / Despawn PreviewActorEntity</li>
 *   <li>✅ Apply Transform / LookAt / State / Action</li>
 *   <li>❌ 不关心世界实体</li>
 *   <li>❌ 不生成真实 MC Entity</li>
 * </ul>
 *
 * <p>整体链路：
 * <pre>
 * TimelineModel
 *  └─ ActorTrack
 *       └─ ActorRef
 *            ↓
 * ActorRegistry
 *            ↓
 * EntityClipSampler
 *            ↓
 * EntitySample
 *            ↓
 * ActorRuntimeController v2
 *            ↓
 * ActorPreviewManager
 *            ↓
 * PreviewActorEntity
 * </pre>
 *
 * @author Director Team
 * @version 2.0
 */
public final class ActorRuntimeController {
    private static ActorPoseEvaluator.Layer secondaryLayer(EntitySample sample, Actor actor,
                                                            com.director.actor.rig.skeleton.RigDefinition rig) {
        var binding = ActorPresetClock.resolve(sample.secondaryPresetAnimation, sample, actor.getRigProfile());
        if (binding == null || rig == null) return null;
        var pose = binding.sample(rig);
        if (pose != null) pose = promotePose(pose, rig);
        return pose == null ? null : new ActorPoseEvaluator.Layer(pose, binding.settings(), binding.envelope());
    }

    private static com.director.actor.rig.skeleton.RigDefinition playerChassis(
            Actor actor, com.director.actor.rig.skeleton.RigDefinition sampled) {
        if (actor != null) {
            var resolved = com.director.actor.rig.ActorRigCompatibility.resolveRig(actor);
            if (resolved.isPresent()) return resolved.get();
        }
        return sampled;
    }

    /** Pure lower-layer input for authoring; excludes manual keys, contact IK and gaze. */
    public static com.director.actor.rig.skeleton.RigPose authoringInput(Actor actor, ActorTrack track, float time) {
        if (actor == null || track == null || !Float.isFinite(time)) return null;
        var sample = new EntityClipSampler(track).sampleSnapshot(time);
        var rig = com.director.actor.rig.ActorRigCompatibility.resolveRig(actor).orElse(null);
        if (sample == null || rig == null || actor.getRigProfile() == null) return null;
        var definition = playerChassis(actor, rig);
        var base = ActorRouteGait.settle(ActorRouteGait.sample(sample, actor.getRigProfile(), new ActorRuntime()).pose,
                sample, actor.getRigProfile());
        var preset = ActorPresetClock.resolve(sample.presetAnimation, sample, actor.getRigProfile());
        var presetPose = preset == null ? null : promotePose(preset.sample(rig), definition);
        if (sample.animationIsPreset && presetPose == null) {
            preset = ActorPresetClock.resolve(com.director.timeline.playback.entity.ActorAnimationLayerSample.from(sample), sample, actor.getRigProfile());
            presetPose = promotePose(preset.sample(rig), definition);
        }
        return ActorPoseEvaluator.evaluate(actor.getType(), actor.getRigProfile(), definition, base, sample,
                presetPose == null ? null : new ActorPoseEvaluator.Layer(presetPose, preset.settings(), preset.envelope()),
                secondaryLayer(sample, actor, definition), null, actor.getLimbBendMode()).authoringInput();
    }

    private static com.director.actor.rig.skeleton.RigPose promotePose(
            com.director.actor.rig.skeleton.RigPose pose, com.director.actor.rig.skeleton.RigDefinition chassis) {
        if (pose == null || chassis == null) return pose;
        return com.director.actor.rig.skeleton.RigPoseComposer.promoteByBoneId(pose, chassis);
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(ActorRuntimeController.class);
    private static final ActorRuntimeController INSTANCE = new ActorRuntimeController();

    static boolean previewActive(EntitySample sample) { return sample!=null && sample.enabled && sample.active; }

    private static long pathGeometryRevision() {
        return com.director.actor.path.ActorPathLibraryManager.getInstance().geometryRevision();
    }

    static int appearanceStamp(Actor actor) {
        // Phase 2.8-B / B08: include playerModel, skin, instance identity, and rig style so paused
        // appearance edits and same-UUID Actor replacements invalidate pose/preview caches.
        var style = actor.getRigProfile() != null ? actor.getRigProfile().getStyle() : null;
        return java.util.Objects.hash(
                actor.getType(),
                actor.getCustomRigId(),
                actor.getCustomModelId(),
                actor.getLimbBendMode(),
                actor.getPlayerModel(),
                actor.getSkinFileName(),
                System.identityHashCode(actor),
                style == null ? 0 : java.util.Objects.hash(
                        style.motionScale, style.tempo, style.leanBias,
                        style.armExpressiveness, style.legExpressiveness),
                com.director.actor.model.CustomModelLibrary.getInstance().revision(),
                com.director.actor.animation.AnimationLibrary.getInstance().revision(),
                com.director.actor.rig.skeleton.CustomRigLibrary.getInstance().revision());
    }

    public static ActorRuntimeController getInstance() {
        return INSTANCE;
    }

    private ActorTimelineSource timelineSource;
    private ActorRegistry actorRegistry;
    private ActorTimelineSource.TrackStructureListener trackStructureListener;

    /**
     * Phase 2.8-B-R1 ownership: editor session wants the runtime enabled independently of
     * {@link net.minecraft.client.MinecraftClient#currentScreen} (dialogs / overlays must not
     * be confused with session lifetime).
     */
    private boolean editorSessionActive;
    /** Export session retain — keeps runtime enabled after the editor exits mid-export. */
    private boolean exportSessionActive;
    private ActorRehearsalFrame rehearsal;
    private boolean previouslyRehearsing;

    private float actorSceneTime() {
        return rehearsal==null?timelineSource.getCurrentTime():rehearsal.time();
    }

    /** 每条 ActorTrack 一个 Sampler Runtime（LinkedHashMap：与轨道列表一致的确定性顺序） */
    private final Map<TimelineTrack, TrackRuntime> runtimes = new LinkedHashMap<>();

    /** 每个 Actor 一个 PropRuntime */
    private final ActorPreviewResources previewResources = new ActorPreviewResources();

    /** 上一帧时间（用于计算 deltaTime） */
    private float lastUpdateTime = 0f;
    private int lastUpdateTimeBits;
    private long lastEventSeekRevision = Long.MIN_VALUE;
    /** Phase 2.8-G.3.3: per-frame O(1) lookup caches populated during {@link #update(List)} and cleared in finally. */
    private Map<UUID, TimelineTrack> currentFrameOwners;
    private int currentFrameOwnersTimeBits;
    private Map<UUID, List<ActorTrack>> currentFrameActiveTracksByActor;
    /** Phase 2.10-G.2 (G0-P2-02): O(1) owner cache for external poseFeedback() queries (e.g. attached lights). */
    private Map<UUID, TimelineTrack> cachedOwnerByActor;
    private ActorTimelineSource cachedOwnerSource;
    private int cachedOwnerTimeBits;
    private long cachedOwnerEditRevision = Long.MIN_VALUE;
    private long cachedOwnerSamplingRevision = Long.MIN_VALUE;
    private long lastUpdateEditRevision = Long.MIN_VALUE;
    private long lastUpdateSamplingRevision = Long.MIN_VALUE;
    private long lastUpdatePathRevision = Long.MIN_VALUE;
    private long lastUpdateAssetRevision = Long.MIN_VALUE;
    private long lastUpdateGroupClipsRevision = Long.MIN_VALUE;
    private int lastUpdateAppearanceStamp;
    private boolean hasUpdateSnapshot;
    private long previewWorldRevision=-1;

    private boolean synchronizePreviewWorld() {
        var previews=ActorPreviewManager.getInstance();previews.syncWorld();
        if(previewWorldRevision==previews.worldRevision()) return false;
        releaseWorldResources();previewWorldRevision=previews.worldRevision();return true;
    }
    /** Runs even when the timeline is paused or the Director screen is closed. */
    public void tickWorld() {
        boolean changed = synchronizePreviewWorld();
        var previews = ActorPreviewManager.getInstance();
        previews.pruneDiscarded();
        if (changed && previews.hasWorld()) update();
    }
    public void clearWorldPreviews() {
        var previews=ActorPreviewManager.getInstance();previews.disconnectWorld();
        releaseWorldResources();previewWorldRevision=previews.worldRevision();
    }
    private void releaseWorldResources() {
        ActorAnimationEventEffects.getInstance().reset();
        if(timelineSource!=null) timelineSource.invalidateActorEditContext();
        diagnostics.clear();
        previewResources.releaseWorld();
        for(var runtime:runtimes.values()) runtime.resetWorldResources();
        lastUpdateTime=timelineSource==null?0:timelineSource.getCurrentTime();
        hasUpdateSnapshot=false;
        invalidateOwnerLookupCache();
    }

    private void invalidateOwnerLookupCache() {
        cachedOwnerByActor = null;
        cachedOwnerSource = null;
        cachedOwnerEditRevision = Long.MIN_VALUE;
        cachedOwnerSamplingRevision = Long.MIN_VALUE;
    }

    private TimelineTrack resolveOwnerTrackCached(ActorTimelineSource source, UUID actorId) {
        float time = source.getCurrentTime();
        int timeBits = Float.floatToIntBits(time);
        long editRev = source.getActorEditContextRevision();
        long samplingRev = com.director.timeline.model.entity.ActorTrack.globalSamplingRevision();
        Map<UUID, TimelineTrack> owners = cachedOwnerByActor;
        if (owners == null || cachedOwnerSource != source
                || cachedOwnerTimeBits != timeBits
                || cachedOwnerEditRevision != editRev
                || cachedOwnerSamplingRevision != samplingRev) {
            owners = com.director.timeline.actor.ActorTrackOwnership.resolveOwnersAt(source.getTracks(), time);
            cachedOwnerByActor = owners;
            cachedOwnerSource = source;
            cachedOwnerTimeBits = timeBits;
            cachedOwnerEditRevision = editRev;
            cachedOwnerSamplingRevision = samplingRev;
        }
        return owners.get(actorId);
    }


    /** 总开关 */
    private boolean enabled = true;
    private final ActorRuntimeDiagnostics diagnostics = new ActorRuntimeDiagnostics();
    public ActorRuntimeDiagnostics diagnostics() { return diagnostics; }

    /** Read only; never samples animations, creates previews or resolves targets. */
    public ActorPoseFeedback poseFeedback(ActorTimelineSource source,UUID actorId) {
        if(!enabled || source==null || source!=timelineSource || actorId==null) return null;
        TimelineTrack owner = resolveOwnerTrackCached(source, actorId);
        if (owner == null) return null;
        var runtime = runtimes.get(owner);
        if (runtime == null || runtime.actor == null || !actorId.equals(runtime.actor.getActorId())) return null;
        var feedback = runtime.poseFeedback;
        if (!runtime.spawned || owner.isMuted() || !source.getTracks().contains(owner)
                || owner.getActorTrackPayload() != runtime.actorTrack || runtime.actorTrack.getActorRef() == null
                || !actorId.equals(runtime.actorTrack.getActorRef().getActorId())
                || actorRegistry == null || actorRegistry.getActor(actorId).orElse(null) != runtime.actor
                || runtime.lastSample == null || !previewActive(runtime.lastSample) || runtime.lastSample.visibility <= .01f
                || feedback == null || !feedback.matches(source.getCurrentTime(), source.getActorEditContextRevision())) return null;
        return feedback;
    }

    /** Read the final visible pose only when it belongs to the current timeline sample. */
    public com.director.actor.rig.skeleton.RigPose visiblePose(ActorTimelineSource source, UUID actorId) {
        if (poseFeedback(source, actorId) == null) return null;
        var entity = ActorPreviewManager.getInstance().getPreview(actorId);
        if (!(entity instanceof com.director.actor.preview.ActorPosePreview preview)
                || entity.isRemoved() || entity.isInvisible()) return null;
        return preview.getFinalRigPose();
    }

    /** Re-evaluate pose/constraints with a pure animation snapshot; never consume or dispatch events. */
    public boolean refreshPosePreview(UUID actorId) {
        synchronizePreviewWorld();
        if (!ActorPreviewManager.getInstance().hasWorld()) return false;
        var editor=ActorEditorOverrides.get();
        if (!enabled || timelineSource==null || actorId==null
                || editor.isDraggingActor(actorId)) return false;
        var boneDraft=editor.isDraggingBone(actorId)?editor.boneDraft(actorId,timelineSource.getCurrentTime()):null;
        if(editor.isDraggingBone(actorId) && boneDraft==null) return false;
        TimelineTrack owner = com.director.timeline.actor.ActorTrackOwnership.resolveOwnerTrack(
                timelineSource.getTracks(), actorId, timelineSource.getCurrentTime());
        TrackRuntime target = owner == null ? null : runtimes.get(owner);
        if (target != null && (target.actor == null || !actorId.equals(target.actor.getActorId()))) {
            target = null;
        }
        if(target==null || target.lastSample==null || target.lastTime!=timelineSource.getCurrentTime()
                || !target.lastSample.enabled || !target.lastSample.active || target.lastSample.visibility<=.01f) return false;
        var entity=ActorPreviewManager.getInstance().getPreview(actorId);
        if(entity==null) return false;
        var sample=target.lastSample.copy();
        var animation=target.sampler.sampleSnapshot(timelineSource.getCurrentTime());
        sample.animationId=animation.animationId;sample.animationIsPreset=animation.animationIsPreset;sample.animationSource=animation.animationSource;
        sample.animationLocalTime=animation.animationLocalTime;sample.animationLoop=animation.animationLoop;
        sample.animationSpeed=animation.animationSpeed;sample.animationBlendSettings=animation.animationBlendSettings;
        sample.animationBlendEnvelope=animation.animationBlendEnvelope;
        sample.presetAnimation=animation.presetAnimation;
        sample.secondaryPresetAnimation = animation.secondaryPresetAnimation;
        // Root offsets must always start at the sampled world position, never the prior preview offset.
        entity.setBodyYaw(sample.rotation.x);
        entity.setHeadYaw(sample.rotation.x);
        entity.refreshPositionAndAngles(sample.position.x,sample.position.y,sample.position.z,sample.rotation.x,sample.rotation.y);
        entity.lastYaw = entity.getYaw();
        TrackRuntime.syncGazeAngles(entity);
        target.applyRigProfile(sample,0,boneDraft);
        target.nativeGazeApplied = false;
        target.gazeFrame.capture(entity instanceof com.director.actor.preview.ActorPosePreview preview
                ? preview.getFinalRigPose() : null);
        ActorPosePass.run(runtimes.values());
        return true;
    }

    /**
     * Immediately re-sync attached props and custom model visuals for {@code actorId}
     * against the current preview entity transform (e.g. while dragging the actor Gizmo
     * or inspector transform sliders before mouse release).
     */
    public void refreshAttachedVisuals(UUID actorId) {
        if (actorId == null || !ActorPreviewManager.getInstance().hasWorld()) return;
        syncSingleActorVisuals(actorId);
        if (timelineSource != null) {
            refreshDependentRelations(actorId, timelineSource.getCurrentTime(), new java.util.HashSet<>());
        }
    }

    private void syncSingleActorVisuals(UUID actorId) {
        Entity entity = ActorPreviewManager.getInstance().getPreview(actorId);
        if (entity == null || entity.isRemoved()) return;
        Actor actor = actorRegistry == null ? null : actorRegistry.getActor(actorId).orElse(null);
        if (actor != null) {
            CustomModelPreviewRenderer.getInstance().syncActor(actor, entity, !entity.isInvisible());
        }
        ActorPropRuntime propRuntime = previewResources.propsFor(actorId);
        propRuntime.setActorEntity(entity);
        propRuntime.update();
    }

    /**
     * Re-evaluates active relation followers in real time when their target actor is being
     * dragged via Gizmo or numeric sliders (before mouse release commits the timeline edit).
     */
    private void refreshDependentRelations(UUID movedTargetId, float time, java.util.Set<UUID> visited) {
        if (movedTargetId == null || !visited.add(movedTargetId) || visited.size() > 64) return;
        for (TrackRuntime rt : runtimes.values()) {
            if (rt.actor == null || !rt.spawned || rt.lastSample == null) continue;
            if (!rt.lastSample.relationEnabled || !movedTargetId.equals(rt.lastSample.relationTargetActorId)) continue;
            UUID dependentId = rt.actor.getActorId();
            if (dependentId == null || dependentId.equals(movedTargetId)) continue;
            Entity depEntity = ActorPreviewManager.getInstance().getPreview(dependentId);
            if (depEntity == null || depEntity.isRemoved()) continue;

            EntitySample liveSample = rt.lastSample.copy();
            ActorRelationTimeResolver.resolveInto(dependentId, liveSample, time,
                    (id, t) -> sampleLiveOrCommittedRelationTarget(rt, id, t),
                    rt::constrainRelationPlacement);
            if (!liveSample.position.isFinite() || !liveSample.rotation.isFinite()) continue;

            ActorPreviewManager.getInstance().setRootRotation(depEntity, liveSample.rotation);
            depEntity.setBodyYaw(liveSample.rotation.x);
            depEntity.setHeadYaw(liveSample.rotation.x);
            depEntity.refreshPositionAndAngles(
                    liveSample.position.x, liveSample.position.y, liveSample.position.z,
                    liveSample.rotation.x, liveSample.rotation.y);
            depEntity.lastYaw = depEntity.getYaw();
            depEntity.lastPitch = depEntity.getPitch();
            if (depEntity instanceof net.minecraft.entity.LivingEntity living) {
                living.lastBodyYaw = living.bodyYaw;
                living.lastHeadYaw = living.headYaw;
            }
            if (liveSample.lookAtEnabled && "WORLD_POINT".equals(liveSample.lookAtMode)) {
                rt.applyLookAt(depEntity, liveSample, new Vec3d(
                        liveSample.lookAtPoint.x, liveSample.lookAtPoint.y, liveSample.lookAtPoint.z));
                TrackRuntime.syncGazeAngles(depEntity);
            }
            syncSingleActorVisuals(dependentId);
            refreshDependentRelations(dependentId, time, visited);
        }
    }

    private EntitySample sampleLiveOrCommittedRelationTarget(TrackRuntime caller, UUID targetId, float time) {
        EntitySample committed = caller.sampleRelationTarget(targetId, time);
        Entity liveEntity = ActorPreviewManager.getInstance().getPreview(targetId);
        if (liveEntity == null || liveEntity.isRemoved()) return committed;
        EntitySample live = committed != null ? committed.copy() : new EntitySample();
        live.active = !liveEntity.isInvisible();
        live.visibility = liveEntity.isInvisible() ? 0f : 1f;
        live.position.set((float) liveEntity.getX(), (float) liveEntity.getY(), (float) liveEntity.getZ());
        var rootRot = ActorPreviewManager.getInstance().rootRotation(liveEntity);
        live.rotation.set(liveEntity.getYaw(), rootRot.y, rootRot.z);
        return live;
    }

    private ActorRuntimeController() {
    }

    // =========================================================
    // 绑定 Model / Registry
    // =========================================================

    /**
     * 绑定时间线源和 ActorRegistry
     *
     * @param source 演员轨道视图（通常为 {@link com.director.timeline.model.TimelineModel}）
     * @param registry ActorRegistry
     */
    public void bind(ActorTimelineSource source, ActorRegistry registry) {
        if (this.timelineSource != null && trackStructureListener != null) {
            this.timelineSource.removeTrackStructureListener(trackStructureListener);
        }
        if (this.timelineSource != source || this.actorRegistry != registry) {
            ActorEditorOverrides.get().clearTransientPreviews();
            lastEventSeekRevision = Long.MIN_VALUE;
            runtimes.clear();
            // Phase 2.8-B / B03: binding a different model/registry must drop UUID-keyed preview
            // entities so same-UUID Actor replacements cannot reuse a stale PreviewPlayerActorEntity.
            previewResources.clearProps();
            previewResources.clearEntitiesAndModels();
        }
        this.timelineSource = source;
        this.actorRegistry = registry;
        invalidateOwnerLookupCache();
        ActorAnimationEventEffects.getInstance().bind(enabled?source:null);
        if (this.timelineSource != null) {
            trackStructureListener = this::rebuildRuntimes;
            this.timelineSource.addTrackStructureListener(trackStructureListener);
        } else {
            trackStructureListener = null;
        }
        rebuildRuntimes();
        LOGGER.info("[ActorRuntime] 绑定 ActorTimelineSource 和 ActorRegistry，runtimes={}", runtimes.size());
    }

    /**
     * PRE-02 / C.2.3: when {@link com.director.actor.ActorRegistryManager} swaps the live registry
     * instance, keep this controller on the new identity if it still held the previous one.
     * Avoids {@link com.director.timeline.playback.entity.ActorEventSources#resolveActorForSampling}
     * resolving against a detached registry (distance clock / preview ownership).
     */
    public void replaceBoundRegistry(ActorRegistry previous, ActorRegistry next) {
        if (actorRegistry != previous) {
            return;
        }
        if (next == null) {
            bind(null, null);
        } else {
            bind(timelineSource, next);
        }
    }

    /**
     * 设置是否启用
     *
     * @param enabled 是否启用
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        ActorAnimationEventEffects.getInstance().bind(enabled?timelineSource:null);
        hasUpdateSnapshot = false;
        if (!enabled) {
            ActorAnimationEventEffects.getInstance().reset();
            diagnostics.clear();
            previewResources.clearEntitiesAndModels();
            previewResources.clearProps();
            ActorPropTimelineSampler.clearThreadCache();
            LOGGER.info("[ActorRuntime] 已禁用，清空所有预览实体和道具");
        } else {
            LOGGER.info("[ActorRuntime] 已启用");
        }
    }

    /*
      检查是否启用

      @return 如果启用则返回 true
     */
    /** Release only prop visual resources when leaving a client world. */
    public void clearPropPreviews() {
        diagnostics.clear();
        previewResources.clearProps();
        ActorPropTimelineSampler.clearThreadCache();
    }

    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Phase 2.8-B / B02 policy: closing the editor must not disable the shared actor runtime
     * while a background export still samples preview entities.
     */
    public static boolean shouldDisableOnEditorExit(boolean exportInProgress) {
        return !exportInProgress;
    }

    /**
     * Director editor session ownership (enter/exit Director mode).
     * Does not inspect {@code currentScreen}.
     */
    public void setEditorSessionActive(boolean active) {
        this.editorSessionActive = active;
        if (!active) {
            ActorEditorOverrides.get().clearTransientPreviews();
        }
        reconcileEnableFromOwnership();
    }

    public boolean isEditorSessionActive() {
        return editorSessionActive;
    }

    /**
     * Video-export ownership retain. Idempotent begin/end; ending never disables a runtime
     * still owned by the editor or by a later binding this export no longer controls.
     *
     * @param mayDisableWhenIdle when false, only clears the export flag (another session owns
     *                           the binding — do not call {@link #setEnabled(false)}).
     */
    public void setExportSessionActive(boolean active, boolean mayDisableWhenIdle) {
        this.exportSessionActive = active;
        if (active) {
            ActorEditorOverrides.get().clearTransientPreviews();
            setEnabled(true);
        } else if (mayDisableWhenIdle) {
            reconcileEnableFromOwnership();
        }
    }

    public boolean isExportSessionActive() {
        return exportSessionActive;
    }

    private void reconcileEnableFromOwnership() {
        if (editorSessionActive || exportSessionActive) {
            if (!enabled) {
                setEnabled(true);
            }
        } else if (enabled) {
            setEnabled(false);
        }
    }

    /**
     * Currently bound registry, or {@code null} when unbound.
     * Callers that need authoritative lookups must not fall back to the global singleton
     * when this returns non-null (Phase 2.8-B-R1 / B-R02).
     */
    public ActorRegistry getBoundRegistry() {
        return actorRegistry;
    }

    /** Package-visible for Phase 2.8-B lifecycle tests. */
    ActorRegistry boundRegistry() {
        return actorRegistry;
    }

    /** Package-visible for Phase 2.8-B lifecycle tests. */
    ActorTimelineSource boundTimelineSource() {
        return timelineSource;
    }

    /** Package-visible for Phase 2.8-B lifecycle tests. */
    int trackRuntimeCount() {
        return runtimes.size();
    }

    /** Package-visible for Phase 2.8-B mute hot-path tests. */
    boolean gazeHotPathActive() {
        return needsGazeHotPath();
    }

    /** Package-visible for Phase 2.8-B mute tests without a ClientWorld. */
    boolean trackNeedsLiveGaze(TimelineTrack track) {
        TrackRuntime runtime = runtimes.get(track);
        return runtime != null && runtime.needsLiveGazeRefresh();
    }

    /** Package-visible for Phase 2.8-B mute cleanup tests without a ClientWorld. */
    void releaseMutedTracksForTest(float time) {
        for (TrackRuntime runtime : runtimes.values()) {
            if (runtime.ownerTrack.isMuted()) {
                runtime.releaseMutedOwnership(time);
            }
        }
    }

    /**
     * Package-visible for Phase 2.8-B mute/gaze tests: seed spawned + CAMERA look-at state
     * without requiring a ClientWorld preview entity.
     */
    void seedLiveCameraGazeForTest(TimelineTrack track, Actor actor) {
        TrackRuntime runtime = runtimes.get(track);
        if (runtime == null) {
            return;
        }
        runtime.actor = actor;
        runtime.spawned = true;
        EntitySample sample = new EntitySample();
        sample.enabled = true;
        sample.active = true;
        sample.lookAtEnabled = true;
        sample.lookAtMode = "CAMERA";
        runtime.lastSample = sample;
    }

    /** Package-visible: whether a track runtime still reports spawned after mute cleanup. */
    boolean trackSpawnedForTest(TimelineTrack track) {
        TrackRuntime runtime = runtimes.get(track);
        return runtime != null && runtime.spawned;
    }

    // =========================================================
    // Update Loop（每帧 / 每 tick）
    // =========================================================

    /**
     * 每帧更新（由 TimelinePanel 调用）
     */
    public void update() {
        update(java.util.List.of());
    }

    public void update(List<PlaybackWindow> windows) {
        synchronizePreviewWorld();
        if (!ActorPreviewManager.getInstance().hasWorld()) return;
        if (!enabled || timelineSource == null || actorRegistry == null) {
            diagnostics.clear(); return;
        }

        var staged=!exportSessionActive && windows.isEmpty()
                && com.director.timeline.playback.TimelineSamplingContext.current().isPreview()
                ? ActorEditorOverrides.get().rehearsal(timelineSource) : null;
        if (staged==null) preparePlaybackEvents(windows);
        float time = staged==null?timelineSource.getCurrentTime():staged.time();
        int timeBits = Float.floatToIntBits(time);
        long editRevision = timelineSource.getActorEditContextRevision();
        long samplingRevision = com.director.timeline.model.entity.ActorTrack.globalSamplingRevision();
        long pathRevision = pathGeometryRevision();
        long assetRevision = com.director.actor.animation.asset.AnimationAssetLibrary.getInstance().revision();
        long groupClipsRevision = com.director.actor.ActorGroup.globalGroupClipsRevision();
        int appearance = appearanceFingerprint();
        boolean frameDirty = staged!=null || previouslyRehearsing || !windows.isEmpty() || !hasUpdateSnapshot
                || lastUpdateTimeBits != timeBits
                || lastUpdateEditRevision != editRevision
                || lastUpdateSamplingRevision != samplingRevision
                || lastUpdatePathRevision != pathRevision
                || lastUpdateAssetRevision != assetRevision
                || lastUpdateGroupClipsRevision != groupClipsRevision
                || lastUpdateAppearanceStamp != appearance;
        boolean gazeHot = needsGazeHotPath();
        if (!frameDirty && !gazeHot) return;
        var perf = ActorPerformanceMetrics.get();
        long frameT0 = perf.isEnabled() ? System.nanoTime() : 0L;
        if (!frameDirty) {
            ActorPosePass.run(runtimes.values());
            if (frameT0 != 0L) perf.recordFrameNanos(System.nanoTime() - frameT0);
            return;
        }
        lastUpdateTimeBits = timeBits;
        lastUpdateEditRevision = editRevision;
        lastUpdateSamplingRevision = samplingRevision;
        lastUpdatePathRevision = pathRevision;
        lastUpdateAssetRevision = assetRevision;
        lastUpdateGroupClipsRevision = groupClipsRevision;
        lastUpdateAppearanceStamp = appearance;
        hasUpdateSnapshot = true;
        diagnostics.begin(time);
        if (!Float.isFinite(time) || time < 0) {
            previewResources.clearProps();
            return;
        }
        float deltaTime = time - lastUpdateTime;
        if (deltaTime < 0f) {
            deltaTime = 0f;
        }
        lastUpdateTime = time;

        pruneDeadTracks(time);

        // ① Sample + root placement for every track (single winning owner per actorId at this time).
        var owners = com.director.timeline.actor.ActorTrackOwnership.resolveOwnersAt(timelineSource.getTracks(), time);
        Map<UUID, List<ActorTrack>> activeByActor = new java.util.HashMap<>(runtimes.size() * 2);
        for (TrackRuntime rt : runtimes.values()) {
            if (rt.ownerTrack.isMuted() || !rt.actorTrack.isEnabled()) continue;
            UUID bound = rt.actorTrack.getActorId();
            if (bound != null) {
                activeByActor.computeIfAbsent(bound, k -> new java.util.ArrayList<>(1)).add(rt.actorTrack);
            }
        }
        currentFrameOwners = owners;
        currentFrameOwnersTimeBits = timeBits;
        currentFrameActiveTracksByActor = activeByActor;
        cachedOwnerByActor = owners;
        cachedOwnerSource = timelineSource;
        cachedOwnerTimeBits = timeBits;
        cachedOwnerEditRevision = editRevision;
        cachedOwnerSamplingRevision = samplingRevision;
        rehearsal=staged;
        previouslyRehearsing=staged!=null;
        try {
            var activePassRuntimes = new java.util.ArrayList<TrackRuntime>(runtimes.size());
            for (TrackRuntime rt : runtimes.values()) {
                UUID actorId = com.director.timeline.actor.ActorTrackOwnership.unmutedActorId(rt.ownerTrack);
                if (actorId != null && owners.get(actorId) != rt.ownerTrack) {
                    rt.yieldOwnership();
                    continue;
                }
                rt.update(time, windows);
                activePassRuntimes.add(rt);
            }
            ActorPosePass.run(activePassRuntimes);
            if (frameT0 != 0L) {
                int activeCount = 0;
                for (TrackRuntime rt : activePassRuntimes) {
                    if (rt.spawned) activeCount++;
                }
                perf.activeActorCount.set(activeCount);
                perf.actorTrackCount.set(runtimes.size());
                perf.activePropCount.set(previewResources.activePropCount());
                perf.recordFrameNanos(System.nanoTime() - frameT0);
            }
        } finally {
            rehearsal=null;
            currentFrameOwners = null;
            currentFrameActiveTracksByActor = null;
        }
    }

    void preparePlaybackEvents(List<PlaybackWindow> windows) {
        if (timelineSource == null || windows.isEmpty()) return;
        long seekRevision = timelineSource.getEventSeekRevision();
        if (seekRevision == lastEventSeekRevision) return;
        for (TrackRuntime runtime : runtimes.values()) {
            runtime.sampler.clearAllCaches();
            runtime.sampleCache.clear();
        }
        lastEventSeekRevision = seekRevision;
    }

    private int appearanceFingerprint() {
        int hash = 1;
        for (TrackRuntime rt : runtimes.values()) {
            hash = 31 * hash + Boolean.hashCode(rt.ownerTrack.isMuted());
            Actor a = rt.boundActor();
            if (a != null) hash = 31 * hash + appearanceStamp(a);
        }
        return hash;
    }

    /** Phase 2.8-G.2.2 / G.3.3: active (non-muted, enabled) ActorTracks bound to {@code actorId}. */
    private List<ActorTrack> activeTracksForActor(UUID actorId) {
        if (actorId == null || runtimes.isEmpty()) return List.of();
        Map<UUID, List<ActorTrack>> frameMap = currentFrameActiveTracksByActor;
        if (frameMap != null) {
            List<ActorTrack> cached = frameMap.get(actorId);
            return cached == null ? List.of() : cached;
        }
        List<ActorTrack> result = null;
        for (TrackRuntime rt : runtimes.values()) {
            if (rt.ownerTrack.isMuted() || !rt.actorTrack.isEnabled()) continue;
            UUID bound = rt.actorTrack.getActorId();
            if (actorId.equals(bound)) {
                if (result == null) result = new java.util.ArrayList<>(2);
                result.add(rt.actorTrack);
            }
        }
        return result == null ? List.of() : result;
    }

    /** Phase 2.8-G.2.2: appearance stamp for a related actor during cross-actor dependency hashing. */
    private int appearanceStampForActor(UUID actorId) {
        if (actorId == null || actorRegistry == null) return 0;
        Actor actor = actorRegistry.getActor(actorId).orElse(null);
        return actor == null ? 0 : appearanceStamp(actor);
    }

    private boolean needsGazeHotPath() {
        if (ActorEditorOverrides.get().isMarkerDragging()) return true;
        for (TrackRuntime rt : runtimes.values()) {
            if (rt.needsLiveGazeRefresh()) return true;
        }
        return false;
    }

    // =========================================================
    // Runtime 管理
    // =========================================================

    Vec3d sampleActorEyeAtCurrentTime(UUID id) {
        return timelineSource == null ? null : sampleHistoricalActorEye(id, timelineSource.getCurrentTime());
    }

    /** Committed same-time eye anchor without spawning previews or resolving target gaze. */
    public Vec3d sampleHistoricalActorEye(UUID id,float time) {
        var target = sampleCameraTarget(id, time, false, true);
        return target == null ? null : target.eyes();
    }

    public Target sampleCameraTarget(UUID id, float time) {
        return sampleCameraTarget(id, time, true, false);
    }

    private Target sampleCameraTarget(UUID id, float time, boolean includeBones, boolean boneEyeAnchor) {
        if(timelineSource==null || actorRegistry==null || id==null || !Float.isFinite(time) || time<0 || actorRegistry.getActor(id).isEmpty()) return null;
        TimelineTrack track = com.director.timeline.actor.ActorTrackOwnership.resolveOwnerTrack(timelineSource.getTracks(), id, time);
        if (track == null) return null;
        var runtime=runtimes.get(track);
        if(runtime==null) runtime=new TrackRuntime(track);
        var sampled=runtime.sampleCommittedPose(time);
        if(sampled==null) return null;
        boolean player=sampled.actor().getType()==com.director.actor.ActorType.PLAYER;
        var value=sampled.sample();
        var feet = new Vec3d(value.position.x, value.position.y, value.position.z);
        var family=com.director.actor.rig.ActorRigCompatibility.family(sampled.actor().getType());
        if(!boneEyeAnchor
                || family==com.director.actor.rig.ActorRigCompatibility.Family.VILLAGER
                || family==com.director.actor.rig.ActorRigCompatibility.Family.QUADRUPED) {
            float eye=com.director.actor.ActorEyeHeight.scaled(sampled.actor().getType(),value.scale.y);
            var anchor=ActorRootTransform.basis(value.position,value.rotation.x,value.rotation.y,value.rotation.z)
                    .transformPosition(new org.joml.Vector3f(0,eye,0));
            return new Target(feet, new Vec3d(anchor.x,anchor.y,anchor.z), value.rotation.x,
                    includeBones ? ActorWorldPoseEvaluator.resolve(sampled.pose(), value.position, value.rotation, value.scale, player) : null, null);
        }
        var world=ActorWorldPoseEvaluator.resolve(sampled.pose(),value.position,value.rotation,value.scale,player);
        var eye=ActorWorldPoseEvaluator.eyePosition(sampled.pose(),world,player);
        return eye==null?null:new Target(feet, new Vec3d(eye.x,eye.y,eye.z), value.rotation.x, includeBones ? world : null, null);
    }

    private void rebuildRuntimes() {
        hasUpdateSnapshot = false;
        invalidateOwnerLookupCache();
        diagnostics.clear();
        runtimes.entrySet().removeIf(entry -> !isActorTrack(entry.getKey())
                || entry.getKey().getActorTrackPayload() != entry.getValue().actorTrack);
        pruneDeadTracks();

        if (timelineSource == null) {
            return;
        }

        for (TimelineTrack track : timelineSource.getTracks()) {
            if (isActorTrack(track)) {
                // 检查是否有 ActorTrack payload
                ActorTrack actorTrack = track.getActorTrackPayload();
                if (actorTrack != null) {
                    try {
                        runtimes.computeIfAbsent(track, TrackRuntime::new);
                    } catch (IllegalArgumentException e) {
                        // 如果轨道没有有效的 ActorTrack payload，跳过它
                        LOGGER.warn("[ActorRuntime] 跳过无效的演员轨道: {} - {}", track.getName(), e.getMessage());
                    }
                } else {
                    LOGGER.warn("[ActorRuntime] 跳过没有 ActorTrack payload 的轨道: {}", track.getName());
                }
            }
        }
    }

    /**
     * 清理已删除的轨道
     */
    private void pruneDeadTracks() {
        pruneDeadTracks(timelineSource==null?0:timelineSource.getCurrentTime());
    }

    private void pruneDeadTracks(float sceneTime) {
        if (timelineSource == null) {
            previewResources.clearEntitiesAndModels();
            return;
        }
        var tracks=java.util.List.copyOf(timelineSource.getTracks());
        var trackSet=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<TimelineTrack,Boolean>());
        trackSet.addAll(tracks);
        runtimes.keySet().removeIf(t -> !trackSet.contains(t));
        var liveActors = new java.util.HashSet<UUID>();
        for (var track : tracks) {
            var payload = track.getActorTrackPayload();
            if (isActorTrack(track) && !track.isMuted() && payload != null && payload.getActorRef() != null
                    && actorRegistry != null && actorRegistry.resolve(payload.getActorRef()).isPresent()
                    && payload.isPresentAt(sceneTime))
                liveActors.add(payload.getActorRef().getActorId());
        }
        previewResources.retainActors(liveActors);
    }

    /**
     * 检查是否为演员轨道
     *
     * @param track TimelineTrack
     * @return 如果是演员轨道则返回 true
     */
    private boolean isActorTrack(TimelineTrack track) {
        return track != null
                && track.getType() != null
                && track.getType() == com.director.timeline.model.TrackType.ACTOR;
    }

    // =========================================================
    // TrackRuntime（一条演员轨道的运行时）
    // =========================================================

    /**
     * 一条演员轨道的运行时
     */
    private final class TrackRuntime implements ActorPosePass {

        private final ActorTrack actorTrack;
        private final TimelineTrack ownerTrack;
        private final EntityClipSampler sampler;

        /** 当前绑定的 Actor */
        private Actor actor;

        /** 是否已生成 PreviewEntity */
        private boolean spawned = false;

        /** 上一帧 Sample（用于 Action edge trigger） */
        private EntitySample lastSample;
        private ActorPoseFeedback poseFeedback;
        private final ActorGazeFrame gazeFrame = new ActorGazeFrame();
        private Vec3d resolvedGaze;
        private boolean nativeGazeApplied;

        /** 上一帧时间（用于计算 deltaTime） */
        private float lastTime = -1f;

        /** ActorRuntime（身体控制参数） */
        private final ActorRuntime actorRuntime = new ActorRuntime();
        private com.director.actor.path.GroundRoute groundRoute;
        private com.director.timeline.model.entity.ActorRouteClip groundClip;
        private long groundRevision = -1;
        private net.minecraft.world.World groundWorld;
        private com.director.actor.path.ActorCollisionDimensions groundDimensions;
        private final ActorTrackSampleCache sampleCache;

        /**
         * 构造函数
         *
         * @param track TimelineTrack
         * @throws IllegalArgumentException 如果轨道没有 ActorTrack payload
         */
        TrackRuntime(TimelineTrack track) {
            this.ownerTrack = track;
            this.actorTrack = track.getActorTrackPayload();
            if (this.actorTrack == null) {
                throw new IllegalArgumentException("Track does not have ActorTrack payload");
            }
            this.sampler = new EntityClipSampler(actorTrack);
            this.sampleCache = new ActorTrackSampleCache(
                    actorTrack, sampler, actorRegistry,
                    ActorRuntimeController.this::activeTracksForActor,
                    ActorRuntimeController.this::appearanceStampForActor);
        }

        /**
         * 更新运行时（每帧调用）
         *
         */
        private void resetWorldResources() {
            nativeGazeApplied=false;resolvedGaze=null;
            spawned=false;lastSample=null;lastTime=-1;poseFeedback=null;gazeFrame.capture(null);
            groundRoute=null;groundClip=null;groundWorld=null;groundDimensions=null;groundRevision=-1;
            sampleCache.clear();
            // Keep sampler event caches: loading a new world is not rewinding or replaying events.
        }

        private EntitySample sampleClips(float time, boolean emitEvents) {
            if (!emitEvents && rehearsal != null)
                return rehearsal.sample(ownerTrack, sampler, time);
            return sampleCache.sampleClips(time, pathGeometryRevision(), emitEvents);
        }

        /** Non-winning duplicate track yields without disturbing the winning owner's PreviewEntity or props. */
        void yieldOwnership() {
            spawned = false;
            lastSample = null;
            lastTime = -1f;
            poseFeedback = null;
            resolvedGaze = null;
            nativeGazeApplied = false;
        }

        void update(float time, List<PlaybackWindow> windows) {
            // Phase 2.8-B / B05: muted tracks must release local spawn/gaze state and yield the
            // preview when no other unmuted track still owns the same actor.
            if (ownerTrack.isMuted()) {
                releaseMutedOwnership(time);
                return;
            }
            // 1️⃣ 解析 Actor
            ActorRef ref = actorTrack.getActorRef();
            if (ref == null) {
                // 没有 ActorRef，无法继续
                if (spawned) {
                    // 如果之前已生成，现在移除
                    ActorPreviewManager.getInstance().removePreview(actor != null ? actor.getActorId() : null);
                    spawned = false;
                    actor = null;
                }
                return;
            }

            // 从 ActorRegistry 解析 Actor
            actorRegistry.resolve(ref).ifPresentOrElse(
                    a -> this.actor = a,
                    () -> handleMissingActor(ref)
            );

            if (actor == null) {
                diagnostics.report(ref.getActorId(),ownerTrack,time,"binding",true,"轨道绑定的演员不存在，请重新绑定演员");
                return;
            }

            // 2️⃣ 采样
            EntitySample sample = rehearsal==null ? sampleCache.sampleClips(time,pathGeometryRevision(),true,windows)
                    : rehearsal.sample(ownerTrack, sampler, time);
            if (sample == null) {
                handleSpawnLifecycle(EntitySample.disabled());
                previewResources.removeProps(actor.getActorId());
                lastSample = null;
                return;
            }

            // 3️⃣ Spawn / Despawn
            handleSpawnLifecycle(sample);

            // 4️⃣ Apply Sample
            if (spawned) {
                Entity entity =
                        ActorPreviewManager.getInstance().getPreview(actor.getActorId());
                if (entity != null) {
                    // 计算 deltaTime
                    float deltaTime;
                    if (lastTime < 0f) {
                        // 第一帧
                        deltaTime = 1f / 20f; // 默认 20 TPS
                    } else {
                        deltaTime = time - lastTime;
                        if (deltaTime <= 0f || deltaTime > 1f) {
                            deltaTime = 1f / 20f; // 限制在合理范围内
                        }
                    }

                    applyGroundRoute(actor.getActorId(), sample, time);
                    ActorRelationTimeResolver.resolveInto(actor.getActorId(),sample,time,this::sampleRelationTarget,this::constrainRelationPlacement,
                            (id,message)->reportPlacement(id,time,"relation",false,message));
                    restoreRelationJump(sample,time);
                    applySample(entity, sample, lastSample, deltaTime);

                    if (entity instanceof com.director.actor.preview.ActorPosePreview previewEntity) {
                        previewEntity.setActorRuntime(actorRuntime);
                    }
                    // Prop + custom model sync runs in syncVisualsAfterGaze() after updateGaze().
                }
            }

            if (!spawned) {
                previewResources.removeProps(actor.getActorId());
            }
            if (rehearsal==null) applyActionEvents(sample, !windows.isEmpty());
            else if (spawned && !rehearsal.cues().isEmpty()) {
                var preview=ActorPreviewManager.getInstance().getPreview(actor.getActorId());
                if (preview!=null) for (var cue:rehearsal.cues()) {
                    if (cue.track()==ownerTrack) ActorAnimationEventEffects.getInstance()
                            .dispatch(preview,cue.action(),cue.time(),actor.getActorId());
                }
            }
            lastSample = sample;
            lastTime = time;
        }

        private void reportPlacement(UUID id,float time,String stage,boolean hidden,String message) {
            for(var track:timelineSource.getTracks()) {
                var payload=track.getActorTrackPayload();
                if(!track.isMuted() && payload!=null && payload.getActorRef()!=null && id.equals(payload.getActorRef().getActorId())) {
                    diagnostics.report(id,track,time,stage,hidden,message); return;
                }
            }
        }

        private org.joml.Vector3f constrainRelationPlacement(UUID id,float time,EntitySample sample,org.joml.Vector3f requested) {
            if (requested == null || !requested.isFinite()) return null;
            // Respect the actor track's surfaceFollow choice instead of ray-marching from the old
            // pre-relation spawn position (which caused followers to get stuck behind raised blocks
            // whenever the group Gizmo or leader moved past terrain obstacles).
            if (actorTrack != null && actorTrack.isSurfaceFollow()) {
                var client = net.minecraft.client.MinecraftClient.getInstance();
                if (client != null && client.world != null) {
                    double groundY = com.director.actor.path.ActorSurfaceFollowEvaluator.evaluateSurfaceY(
                            requested.x, requested.z, requested.y,
                            com.director.actor.path.ActorSurfaceFollowEvaluator.worldQuery(client.world));
                    if (Double.isFinite(groundY)) {
                        return new org.joml.Vector3f(requested.x, (float) groundY, requested.z);
                    }
                }
            }
            return new org.joml.Vector3f(requested);
        }

        private EntitySample sampleRelationTarget(UUID id, Float time) {
            if (actorRegistry.getActor(id).isEmpty()) return null;
            Map<UUID, TimelineTrack> owners = currentFrameOwners;
            TimelineTrack track = (owners != null && time != null
                    && Float.floatToIntBits(time) == currentFrameOwnersTimeBits)
                    ? owners.get(id)
                    : com.director.timeline.actor.ActorTrackOwnership.resolveOwnerTrack(
                            timelineSource.getTracks(), id, time);
            if (track == null) return null;
            var payload = track.getActorTrackPayload();
            var runtime = runtimes.get(track);
            var target = runtime != null ? runtime.sampleClips(time, false) : new EntityClipSampler(payload).sampleSnapshot(time);
            if (target != null) {
                var definition = actorRegistry.getActor(id).orElse(null);
                target.standingEyeHeight = com.director.actor.ActorEyeHeight.standing(definition == null ? null : definition.getType());
                if (runtime != null) runtime.applyGroundRoute(id, target, time);
            }
            return target;
        }

        private ActorPropTimelineSampler.Preview previewProps() {
            return rehearsal==null ? null : rehearsal.props().get(ownerTrack);
        }

        private CommittedPose sampleCommittedPose(float time) {
            var sourceActor=actorRegistry.resolve(actorTrack.getActorRef()).orElse(null);
            if(sourceActor==null || ownerTrack.isMuted()) return null;
            if (rehearsal!=null) return reconstructCommittedPose(sourceActor,time);
            return sampleCache.committedPose(time, pathGeometryRevision(), appearanceStamp(sourceActor),
                    () -> reconstructCommittedPose(sourceActor, time));
        }

        private CommittedPose reconstructCommittedPose(Actor sourceActor, float time) {
            var at = sampleClips(time, false);
            if (at == null) return null;
            applyGroundRoute(sourceActor.getActorId(),at,time);
            ActorRelationTimeResolver.resolveInto(sourceActor.getActorId(),at,time,this::sampleRelationTarget,this::constrainRelationPlacement,
                            (id,message)->reportPlacement(id,time,"relation",false,message));
            restoreRelationJump(at,time);
            if (!previewActive(at) || at.visibility<=.01f || sourceActor.getRigProfile()==null) {
                return null;
            }
            var rig = com.director.actor.rig.ActorRigCompatibility.resolveRig(sourceActor).orElse(null);
            var base = ActorRouteGait.sample(at,sourceActor.getRigProfile(),new ActorRuntime()).pose;
            base=ActorRouteGait.settle(base,at,sourceActor.getRigProfile());
            com.director.actor.rig.skeleton.RigPose pose;
            if(rig==null) pose=com.director.actor.rig.skeleton.LegacyHumanoidPoseAdapter.convert(base);
            else {
                var asset = com.director.actor.animation.asset.AnimationAssetLibrary.getInstance().find(at.animationId)
                        .filter(value -> com.director.actor.rig.ActorRigCompatibility.acceptsForPlayback(sourceActor, value.rig()));
                var layer=rehearsal==null?null:rehearsal.layerAt(ownerTrack,time);
                var draft=layer==null?null:layer.pose();
                var sampledDefinition=draft!=null?draft.rig():asset.isPresent()?asset.get().rig():rig;
                var definition=playerChassis(sourceActor,sampledDefinition);
                var primaryClock=ActorPresetClock.resolve(com.director.timeline.playback.entity.ActorAnimationLayerSample.from(at),at,sourceActor.getRigProfile());
                var authored=draft!=null?draft.authoredPose():asset.isPresent()?asset.get().sampleScaled(primaryClock.localTime(),primaryClock.speed(),
                        primaryClock.loop()?asset.get().loopMode():com.director.actor.animation.asset.AnimationLoopMode.ONCE)
                        :AnimationDataSampler.sampleRig(primaryClock.id(),sampledDefinition,primaryClock.localTime(),primaryClock.loop(),primaryClock.speed());
                authored=promotePose(authored,definition);
                var preset=ActorPresetClock.resolve(at.presetAnimation,at,sourceActor.getRigProfile());
                var presetPose=preset==null?null:promotePose(preset.sample(sampledDefinition),definition);
                var evaluated=ActorPoseEvaluator.evaluate(sourceActor.getType(),sourceActor.getRigProfile(),definition,base,at,
                        presetPose==null?null:new ActorPoseEvaluator.Layer(presetPose,preset.settings(),preset.envelope()),
                        secondaryLayer(at, sourceActor, definition),
                        authored==null?null:new ActorPoseEvaluator.Layer(authored,draft!=null?draft.settings():at.animationBlendSettings,draft!=null?draft.envelope():primaryClock.envelope()),sourceActor.getLimbBendMode());
                // Historical reconstruction must not pollute the current-frame diagnostic budget.
                pose=evaluated.pose();
            }
            var placed=resolveRootPlacement(sourceActor.getActorId(),pose,new Vec3d(at.position.x,at.position.y,at.position.z),at.rotation.x,at,time);
            if (placed.position() == null) return null;
            var feet=placed.position();at.position.set((float)feet.x,(float)feet.y,(float)feet.z);
            pose=placed.pose();
            return new CommittedPose(sourceActor, at, pose);
        }

        private org.joml.Matrix4f samplePropLaunchTransform(Entity entity,float time,ActorPropSlot slot,
                com.director.actor.prop.ActorPropTimelineSampler.Attachment attachment) {
            var sampled=sampleCommittedPose(time);
            if(sampled==null) return null;
            var at=sampled.sample();var pose=sampled.pose();
            boolean player=sampled.actor().getType()==com.director.actor.ActorType.PLAYER;
            // No current-camera/current-entity fallback for a past-time query.
            var target=at.lookAtEnabled?ActorLookAtTargetResolver.resolve(at.lookAtMode,at.lookAtPoint,
                    at.lookAtEntityUuid,sampled.actor().getActorId(),
                    ()->com.director.timeline.playback.camera.TimelineCameraController.getInstance().sampleSnapshot(time).map(CameraSample::position).orElse(null),
                    id->sampleHistoricalActorEye(id,time)):null;
            if(at.lookAtEnabled && at.lookAtStrength>0 && target==null) reportPlacement(sampled.actor().getActorId(),time,"gaze-history",false,
                    "历史注视目标无法在该时刻解析，已保留头部动画。");
            var placed=ActorWorldPoseEvaluator.evaluate(pose,at.position,at.rotation,at.scale,player,
                    ActorWorldPoseEvaluator.usesLivingGazeAxes(sampled.actor()),
                    target==null?null:new org.joml.Vector3f((float)target.x,(float)target.y,(float)target.z),at.lookAtStrength,at.gazeSettings);
            var launchPose=placed.pose();
            var held=ActorPropTimelineSampler.heldAt(actorTrack,Math.nextDown(time),true,previewProps()).get(ActorPropSlot.BOTH_HANDS);
            if(held!=null && held.grip().enabled()) launchPose=ActorHandGripConstraint.apply(launchPose,at.position,at.rotation,at.scale,player,held);
            var launchWorld=ActorWorldPoseEvaluator.resolve(launchPose,at.position,at.rotation,at.scale,player);
            var socket=slot==ActorPropSlot.BOTH_HANDS && attachment.grip().enabled()
                    ?com.director.actor.prop.ActorPropSocketResolver.gripSocket(launchWorld,player,
                        new org.joml.Vector3f(attachment.x(),attachment.y(),attachment.z()),new org.joml.Vector3f(attachment.rx(),attachment.ry(),attachment.rz()))
                    :com.director.actor.prop.ActorPropSocketResolver.resolve(launchWorld,player,slot,
                    new org.joml.Vector3f(attachment.x(),attachment.y(),attachment.z()),
                    new org.joml.Vector3f(attachment.rx(),attachment.ry(),attachment.rz()));
            return socket.orElse(null);
        }

        private com.director.actor.path.ActorGroundTerrain terrainFor(UUID id,EntitySample sample) {
            var client=net.minecraft.client.MinecraftClient.getInstance();
            var definition=actorRegistry.getActor(id).orElse(null);
            if(client==null || client.world==null || definition==null) return null;
            try {
                return new com.director.actor.path.ActorGroundTerrain(client.world,
                        com.director.actor.path.ActorCollisionDimensions.forActor(definition,sample.scale));
            } catch(IllegalArgumentException invalid) { return null; }
        }

        private void applyGroundRoute(UUID id, EntitySample sample, float time) {
            if (sample.routeClip != null) sample.routeClip.setTerrainWarning("");
            if (actorTrack == null || sample == null || sample.visibility <= 0.01f
                    || (!actorTrack.isSurfaceFollow() && !sample.segmentGroundFollow)) {
                return;
            }
            var client = net.minecraft.client.MinecraftClient.getInstance();
            if (client == null || client.world == null) return;
            double jumpOffset = com.director.actor.path.ActorSurfaceFollowEvaluator
                    .sampleRouteJumpOffset(sample.routeClip, time);
            double refGroundY = sample.position.y - jumpOffset;
            double resolvedGroundY = com.director.actor.path.ActorSurfaceFollowEvaluator.evaluateSurfaceY(
                    sample.position.x,
                    sample.position.z,
                    refGroundY,
                    com.director.actor.path.ActorSurfaceFollowEvaluator.worldQuery(client.world));
            sample.position.y = (float) (resolvedGroundY + jumpOffset);
        }

        /**
         * 处理缺失的 Actor
         *
         * @param ref ActorRef
         */
        private void handleMissingActor(ActorRef ref) {
            if (ref != null) {
                UUID actorId = ref.getActorId();
                previewResources.removeEntityAndModel(actorId);
                previewResources.removeProps(actorId);
            }
            spawned = false;
            actor = null;
        }

        // =====================================================
        // Spawn / Despawn（由 Sample 决定）
        // =====================================================

        /**
         * 处理 Spawn/Despawn 生命周期
         *
         * @param sample EntitySample
         */
        private void handleSpawnLifecycle(EntitySample sample) {
            if (sample == null) {
                return;
            }

            if (previewActive(sample) && (!spawned || !ActorPreviewManager.getInstance().hasPreview(actor.getActorId()))) {
                // 需要生成预览实体
                Entity entity = ActorPreviewManager.getInstance().ensurePreview(actor);
                if (entity != null) {
                    spawned = true;
                    LOGGER.debug("[ActorRuntime] Spawn 预览实体: {}", actor.getName());
                } else {
                    diagnostics.report(actor.getActorId(),ownerTrack,timelineSource.getCurrentTime(),"preview",true,"预览实体无法创建，请检查世界加载状态和演员类型");
                }
            }

            if (!previewActive(sample) && (spawned || ActorPreviewManager.getInstance().hasPreview(actor.getActorId()))) {
                // 需要移除预览实体
                previewResources.removeEntityAndModel(actor.getActorId());
                spawned = false;
                LOGGER.debug("[ActorRuntime] Despawn 预览实体: {}", actor.getName());
            }
        }

        // =====================================================
        // Apply Sample → PreviewActorEntity
        // =====================================================

        /**
         * 应用 Sample 到 PreviewActorEntity
         *
         * @param entity PreviewActorEntity
         * @param s 当前 Sample
         * @param prev whether events came from actual playback intervals
         * @param deltaTime 时间增量（秒）
         */
        private void applySample(
                Entity entity,
                EntitySample s,
                EntitySample prev,
                float deltaTime
        ) {
            // Gizmo 拖动期间跳过 Transform 写回，避免与 applyLivePreview 打架
            UUID actorId = actor != null ? actor.getActorId() : null;
            var editor = ActorEditorOverrides.get();
            boolean gizmoDragging = actorId != null && editor.isDraggingActor(actorId);
            var liveScale=editor.previewScale(actorId);
            ActorPreviewManager.getInstance().setRootScale(entity,liveScale==null ? s.scale : liveScale);
            if (!gizmoDragging) ActorPreviewManager.getInstance().setRootRotation(entity,s.rotation);
            if (entity instanceof com.director.actor.preview.ActorPosePreview previewEntity) {
                var scaleDraft = editor.previewScale(actorId);
                previewEntity.setActorTransformScale(scaleDraft == null ? s.scale : scaleDraft);
            }

            // === Visibility ===
            entity.setInvisible(s.visibility <= 0.01f);

            // === Transform ===
            if (!gizmoDragging) {
                entity.setBodyYaw(s.rotation.x);
                entity.setHeadYaw(s.rotation.x);
                entity.refreshPositionAndAngles(
                        s.position.x,
                        s.position.y,
                        s.position.z,
                        s.rotation.x,
                        s.rotation.y
                );
            }

            // Runtime samples already interpolate in scene time. Vanilla tick interpolation
            // must not blend against stale previous angles on client-only actors.
            entity.lastYaw=entity.getYaw(); entity.lastPitch=entity.getPitch();
            if(entity instanceof net.minecraft.entity.LivingEntity living) {
                living.lastBodyYaw=living.bodyYaw; living.lastHeadYaw=living.headYaw;
            }
            // === State ===
            applyState(entity, s);

            // === RigProfile：应用动作语义到 Runtime 表现 ===
            applyRigProfile(s, deltaTime);
            nativeGazeApplied = false;
            gazeFrame.capture(entity instanceof com.director.actor.preview.ActorPosePreview preview
                    ? preview.getFinalRigPose() : null);
            entity.lastYaw=entity.getYaw(); entity.lastPitch=entity.getPitch();
            if(entity instanceof net.minecraft.entity.LivingEntity living) {
                living.lastBodyYaw=living.bodyYaw; living.lastHeadYaw=living.headYaw;
            }


        }

        Actor boundActor() { return actor; }

        boolean needsLiveGazeRefresh() {
            // Phase 2.8-B / B05: muted tracks must not keep the gaze hot-path alive.
            if (ownerTrack.isMuted() || !spawned || actor == null || lastSample == null || !lastSample.lookAtEnabled) {
                return false;
            }
            String mode = lastSample.lookAtMode;
            return "CAMERA".equals(mode) || "ENTITY_UUID".equals(mode);
        }

        /** Drop muted-track spawn/gaze state without destroying previews still owned elsewhere. */
        private void releaseMutedOwnership(float time) {
            if (!spawned && lastSample == null) {
                return;
            }
            UUID actorId = actor != null
                    ? actor.getActorId()
                    : (actorTrack.getActorRef() != null ? actorTrack.getActorRef().getActorId() : null);
            if (actorId != null) {
                TimelineTrack liveOwner = com.director.timeline.actor.ActorTrackOwnership.resolveOwnerTrack(
                        timelineSource.getTracks(), actorId, time);
                if (liveOwner != null && liveOwner != ownerTrack) {
                    yieldOwnership();
                    return;
                }
                previewResources.removeEntityAndModel(actorId);
                previewResources.removeProps(actorId);
            }
            spawned = false;
            lastSample = null;
            lastTime = -1f;
            poseFeedback = null;
            resolvedGaze = null;
            nativeGazeApplied = false;
            gazeFrame.capture(null);
        }

        /** Phase ③: custom model + props after gaze has updated FinalRigPose. */
        @Override public void syncVisualsAfterGaze() {
            if (!spawned || actor == null || lastSample == null || ownerTrack.isMuted()) return;
            Entity entity = ActorPreviewManager.getInstance().getPreview(actor.getActorId());
            if (entity == null) return;
            if (lastSample.relationEnabled && "MIRROR".equals(lastSample.relationType)
                    && lastSample.relationTargetActorId != null
                    && entity instanceof com.director.actor.preview.ActorPosePreview selfPreview
                    && selfPreview.getFinalRigPose() != null) {
                Entity targetEntity = ActorPreviewManager.getInstance().getPreview(lastSample.relationTargetActorId);
                if (targetEntity instanceof com.director.actor.preview.ActorPosePreview targetPreview
                        && targetPreview.getFinalRigPose() != null) {
                    var mirrored = ActorRelationPoseMirror.mirrorPose(
                            targetPreview.getFinalRigPose(), selfPreview.getFinalRigPose().rig());
                    if (mirrored != null) {
                        selfPreview.setFinalRigPose(mirrored);
                    }
                }
            }
            if(entity instanceof com.director.actor.preview.ActorPosePreview preview && preview.getFinalRigPose()!=null) {
                var held=ActorPropTimelineSampler.heldAt(actorTrack,actorSceneTime(),false,previewProps());
                var grip=held.get(ActorPropSlot.BOTH_HANDS);
                if(grip!=null && grip.grip().enabled() && grip.grip().weight() > 0f) {
                    gazeFrame.markProcessed();
                    var gripResult = ActorHandGripConstraint.applyWithStatus(preview.getFinalRigPose(),
                        new org.joml.Vector3f((float)entity.getX(),(float)entity.getY(),(float)entity.getZ()),
                        preview.getActorRootRotation(),preview.getActorTransformScale(),
                        entity instanceof com.director.actor.preview.PreviewPlayerActorEntity, grip);
                    preview.setFinalRigPose(gripResult.pose());
                    if (poseFeedback != null) {
                        poseFeedback = poseFeedback.withGrip(gripFeedbackMessage(gripResult),
                                gripResult.applied(), gripResult.weight());
                    }
                } else if (poseFeedback != null && poseFeedback.gripApplied()) {
                    poseFeedback = poseFeedback.withGrip(
                            com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.grip.feedback.disabled"),
                            false, 0f);
                }
            }
            CustomModelPreviewRenderer.getInstance().syncActor(actor, entity, lastSample.visibility > 0.01f);
            float time = actorSceneTime();
            ActorPropRuntime propRuntime = previewResources.propsFor(actor.getActorId());
            propRuntime.setActorEntity(entity);
            java.util.function.Supplier<ActorPropTimelineSampler.Snapshot> sampleProps =
                    () -> ActorPropTimelineSampler.sampleTransforms(actorTrack, time,
                            (eventTime, slot, attachment) -> samplePropLaunchTransform(entity, eventTime, slot, attachment),
                            (eventTime, reason) -> reportPlacement(actor.getActorId(), eventTime, "prop", true, reason.legacyMessage()),previewProps());
            var propState = rehearsal!=null ? sampleProps.get() :
                    sampleCache.propSnapshot(time, pathGeometryRevision(), appearanceStamp(actor),sampleProps);
            propRuntime.sync(propState);
            propRuntime.setHeldVisible(lastSample.visibility > .01f);
            propRuntime.update(reason -> reportPlacement(actor.getActorId(), time, "prop", true, reason.legacyMessage()));
        }

        /**
         * 应用 RigProfile（动作语义 → Runtime 表现）。
         *
         * <p>这是整个"多物种统一导演系统"的核心。
         *
         * <p>现在支持 Animation ↔ RigProfile 混合：
         * <ul>
         *   <li>有 Animation → 使用 Animation 的姿态（按部位）</li>
         *   <li>无 Animation → 使用 RigProfile 的姿态</li>
         *   <li>两者可混合 → Animation 覆盖它控制的部位</li>
         * </ul>
         *
         * @param s 当前 Sample
         * @param deltaTime 时间增量（秒）
         */
        private void applyRigProfile(EntitySample s, float deltaTime) {
            if(actor==null) return;
            var draft=rehearsal==null ? ActorEditorOverrides.get().boneDraft(actor.getActorId(),timelineSource.getCurrentTime())
                    : rehearsal.pose(ownerTrack);
            applyRigProfile(s,deltaTime,draft);
        }
        private void applyRigProfile(EntitySample s,float deltaTime,ActorAnimationDraftView boneDraft) {
            poseFeedback=null;
            if (actor == null) {
                return;
            }

            ActorRigProfile rig = actor.getRigProfile();
            if (rig == null) {
                return;
            }
            var perf = ActorPerformanceMetrics.get();
            long poseT0 = perf.isEnabled() ? System.nanoTime() : 0L;
            try {
                applyRigProfileBody(s, deltaTime, boneDraft, rig);
            } finally {
                if (poseT0 != 0L) {
                    perf.poseEvalCount.incrementAndGet();
                    perf.poseEvalNanos.addAndGet(System.nanoTime() - poseT0);
                }
            }
        }

        private void applyRigProfileBody(EntitySample s,float deltaTime,ActorAnimationDraftView boneDraft,ActorRigProfile rig) {

            ActorActionType action = s.action;
            if (action == null) {
                action = ActorActionType.IDLE;
            }

            // Sampling is a pure function of the timeline phase, including paused/rewound frames.
            Pose base = new Pose();
            RigPoseResult sampledRig = ActorRouteGait.sample(s,rig,actorRuntime);
            RigPoseResult rigPose = new RigPoseResult(ActorRouteGait.settle(sampledRig.pose,s,rig),sampledRig.mask);

            if(boneDraft!=null && !com.director.actor.rig.ActorRigCompatibility.accepts(actor,boneDraft.rig().id())) boneDraft=null;
            var presetInput=s.presetAnimation;
            ActorAnimationDraftView presetDraft=null;
            if (boneDraft!=null && boneDraft.animationId()!=null) {
                if (presetInput!=null && boneDraft.animationId().equals(presetInput.id())) {
                    presetDraft=boneDraft; boneDraft=null;
                } else if(presetInput==null && s.animationId!=null && !boneDraft.animationId().equals(s.animationId)) {
                    presetInput=com.director.timeline.playback.entity.ActorAnimationLayerSample.from(s);
                }
            }
            var presetRaw=presetInput;
            presetInput=ActorPresetClock.resolve(presetInput,s,rig);
            var primaryRaw=com.director.timeline.playback.entity.ActorAnimationLayerSample.from(s);
            var primaryClock=ActorPresetClock.resolve(primaryRaw,s,rig);
            var rigAsset = com.director.actor.animation.asset.AnimationAssetLibrary.getInstance()
                    .find(s.animationId)
                    .filter(asset -> com.director.actor.rig.ActorRigCompatibility.acceptsForPlayback(actor, asset.rig()));
            var legacyRig = com.director.actor.rig.ActorRigCompatibility.resolveRig(actor).orElse(null);
            var legacyPose = rigAsset.isEmpty() && boneDraft == null
                    ? AnimationDataSampler.sampleRig(primaryClock.id(), legacyRig, primaryClock.localTime(),
                            primaryClock.loop(), primaryClock.speed()) : null;
            // Any bound skeleton (including idle native mobs) uses the modern evaluator; only
            // unbound CUSTOM actors fall through to the legacy Pose path.
            if (rigAsset.isPresent() || boneDraft!=null || legacyRig!=null) {
                var sampledDefinition=boneDraft!=null?boneDraft.rig():rigAsset.isPresent()?rigAsset.get().rig():legacyRig;
                // PLAYER chassis stays ArticulatedPlayerRig even when playing director:humanoid assets.
                var definition=playerChassis(actor,sampledDefinition);
                var blend=boneDraft!=null?boneDraft.settings():s.animationBlendSettings;
                float envelope=boneDraft!=null?boneDraft.envelope():primaryClock.envelope();
                com.director.actor.rig.skeleton.RigPose authoredPose;
                if(boneDraft!=null) authoredPose=promotePose(boneDraft.authoredPose(),definition);
                else if(legacyPose!=null) authoredPose=promotePose(legacyPose,definition);
                else if(rigAsset.isEmpty()) authoredPose=new com.director.actor.rig.skeleton.RigPose(definition);
                else {
                    var asset=rigAsset.orElseThrow();
                    var mode=primaryClock.loop()?asset.loopMode():com.director.actor.animation.asset.AnimationLoopMode.ONCE;
                    authoredPose=promotePose(ActorEditorOverrides.get().previewAuthoredPose(
                            actor.getActorId(),asset.id(),asset.sampleScaled(primaryClock.localTime(),primaryClock.speed(),mode)),definition);
                }
                String presetId=presetInput==null?null:presetInput.id();
                var presetPose=presetInput==null?null:presetDraft!=null?presetDraft.authoredPose():presetInput.sample(sampledDefinition);
                if(presetPose!=null && presetDraft==null) presetPose=ActorEditorOverrides.get().previewAuthoredPose(actor.getActorId(),presetId,presetPose);
                if(presetPose!=null) presetPose=promotePose(presetPose,definition);
                var secondary = secondaryLayer(s, actor, definition);
                var evaluated=ActorPoseEvaluator.evaluate(actor.getType(),rig,definition,rigPose.pose,s,
                        presetPose==null?null:new ActorPoseEvaluator.Layer(presetPose,presetInput.settings(),presetInput.envelope()),
                        secondary,
                        (boneDraft!=null || primaryClock.id()!=null)?new ActorPoseEvaluator.Layer(authoredPose,blend,envelope):null,actor.getLimbBendMode());
                for(var diagnostic:evaluated.diagnostics()) reportPlacement(actor.getActorId(),timelineSource.getCurrentTime(),
                        diagnostic.stage(),false,diagnostic.detail().reason());
                var finalRigPose=evaluated.pose();
                applyPoseToRuntime(rigPose.pose);
                Entity preview = ActorPreviewManager.getInstance().getPreview(actor.getActorId());
                if (preview instanceof com.director.actor.preview.ActorPosePreview previewEntity) {
                    boolean boneDragging = ActorEditorOverrides.get().isDraggingBone(actor.getActorId());
                    if (!boneDragging || boneDraft!=null) {
                        finalRigPose=applyRootPlacement((Entity)previewEntity,finalRigPose,s);
                        previewEntity.setFinalRigPose(finalRigPose);
                        var issues=new java.util.ArrayList<>(evaluated.diagnostics().stream().map(d->d.stage()+": "+d.detail().reason()).toList());
                        if(presetInput!=null && presetPose==null) issues.add("动作预设不存在或无法适配当前骨架");
                        if(s.secondaryPresetAnimation != null && secondary == null) issues.add("第二动作预设不存在或无法适配当前骨架");
                        if(primaryClock.id()!=null && !primaryClock.id().isBlank() && rigAsset.isEmpty() && legacyPose==null && boneDraft==null)
                            issues.add("手工动画引用不存在或无法适配当前骨架");
                        poseFeedback=new ActorPoseFeedback(actorSceneTime(),timelineSource.getActorEditContextRevision(),
                                evaluated.sources(),issues,
                                s.lookAtEnabled?"注视等待求解":"注视未启用",false,0,
                                new ActorCoordinationFeedback(ActorCoordinationFeedback.Motion.capture(s),s.animationIsPreset?primaryClock.id():presetId,
                                        s.animationIsPreset?primaryClock!=primaryRaw:presetInput!=presetRaw,evaluated.stages()));
                    }
                }
                return;
            }

            // 3️⃣ Animation pose（明确动画，可能为 null）
            AnimationPoseResult animPose = getAnimationPose(s);

            // 4️⃣ Blend（混合）
            Pose finalPose;
            if (animPose != null) {
                // 有动画时，按部位混合
                finalPose = PoseBlender.blend(base, rigPose, animPose);
            } else {
                // 无动画时，直接使用 Rig
                finalPose = rigPose.pose;
            }

            applyPoseOverrides(finalPose, s);

            // 5️⃣ 将最终姿态应用到 ActorRuntime（向后兼容）
            applyPoseToRuntime(finalPose);

            // 6️⃣ 将最终姿态传递给 PreviewEntity（供 Renderer 使用）
            Entity entity = ActorPreviewManager.getInstance().getPreview(actor.getActorId());
            if (entity instanceof com.director.actor.preview.ActorPosePreview previewEntity) {
                boolean boneDragging = ActorEditorOverrides.get().isDraggingBone(actor.getActorId());
                if (!boneDragging) previewEntity.setFinalPose(finalPose);
            }
        }

        private void applyPoseOverrides(Pose pose, EntitySample s) {
            if (pose == null || s == null || !s.poseOverrideEnabled
                    || !com.director.actor.ActorBehaviorCapabilities.supportsLegacyPose(actor)) {
                return;
            }
            if (s.poseOverrideBody) {
                pose.bodyPitch = s.poseBodyPitch;
                pose.bodyYaw = s.poseBodyYaw;
                pose.bodyRoll = s.poseBodyRoll;
            }
            if (s.poseOverrideHead) {
                pose.headPitch = s.poseHeadPitch;
                pose.headYaw = s.poseHeadYaw;
            }
            if (s.poseOverrideArms) {
                pose.leftArmPitch = s.poseLeftArmPitch;
                pose.leftArmYaw = s.poseLeftArmYaw;
                pose.leftArmRoll = s.poseLeftArmRoll;
                pose.rightArmPitch = s.poseRightArmPitch;
                pose.rightArmYaw = s.poseRightArmYaw;
                pose.rightArmRoll = s.poseRightArmRoll;
            }
            if (s.poseOverrideLegs) {
                pose.leftLegPitch = s.poseLeftLegPitch;
                pose.rightLegPitch = s.poseRightLegPitch;
            }
        }

        private void restoreRelationJump(EntitySample sample,float time) {
            // Route height is authored on the curve; legacy procedural hops are not applied.
        }

        private ActorRootPlacementEvaluator.Result resolveRootPlacement(UUID actorId,com.director.actor.rig.skeleton.RigPose pose,
                Vec3d base,float yaw,EntitySample sample,float time) {
            var mode=sample.routeClip!=null?ActorRootPlacementEvaluator.Mode.EXACT_ROUTE:ActorRootPlacementEvaluator.Mode.GROUND_CONSTRAINED;
            var terrain=ActorRootPlacementEvaluator.needsTerrain(pose,mode)?terrainFor(actorId,sample):null;
            var result=ActorRootPlacementEvaluator.evaluate(pose,base,sample.rotation,sample.scale,mode,terrain);
            reportPlacement(actorId,time,"root",result.position()==null,result.warning());
            return result;
        }
        private com.director.actor.rig.skeleton.RigPose applyRootPlacement(Entity entity,com.director.actor.rig.skeleton.RigPose pose,EntitySample sample) {
            if(entity==null || pose==null) return pose;
            if(ActorEditorOverrides.get().isDraggingActor(actor.getActorId())) return pose;
            // The sampled base never contains the prior frame's bone root offset.
            var result=resolveRootPlacement(actor.getActorId(),pose,new Vec3d(sample.position.x,sample.position.y,sample.position.z),
                    sample.rotation.x,sample,actorSceneTime());
            if(!result.warning().isEmpty() && sample.routeClip!=null) sample.routeClip.setTerrainWarning(result.warning());
            if(result.position()==null) {sample.visibility=0;sample.speed=0;entity.setInvisible(true);return result.pose();}
            var feet=result.position();entity.refreshPositionAndAngles(feet.x,feet.y,feet.z,entity.getYaw(),entity.getPitch());
            return result.pose();
        }

        /**
         * 获取当前动画姿态结果。
         *
         * <p>直接根据片段参数和绝对本地时间采样，不保留播放器状态。
         *
         * @param s 当前 Sample
         * @return AnimationPoseResult，如果没有动画则返回 null
         */
        private AnimationPoseResult getAnimationPose(EntitySample s) {
            if (actor == null || s == null) return null;
            var clock=ActorPresetClock.resolve(com.director.timeline.playback.entity.ActorAnimationLayerSample.from(s),s,actor.getRigProfile());
            return AnimationDataSampler.sample(clock.id(),clock.localTime(),clock.loop(),clock.speed());
        }

        /**
         * 将 Pose 应用到 ActorRuntime（向后兼容）。
         *
         * <p>注意：这是临时方案，用于保持向后兼容。
         * 未来可以直接将 Pose 传递给 PreviewEntity，由 Renderer 直接读取。
         *
         * @param pose 最终姿态
         */
        private void applyPoseToRuntime(Pose pose) {
            if (pose == null) {
                return;
            }

            // 将 Pose 映射到 ActorRuntime 的字段（用于向后兼容）
            actorRuntime.setBodyLean(pose.bodyPitch);
            actorRuntime.setBodyTwist(pose.bodyYaw);
            actorRuntime.setHeadPitch(pose.headPitch);
            actorRuntime.setHeadYaw(pose.headYaw);

            // 手臂和腿的摆动幅度（简化处理）
            float armSwing = Math.max(Math.abs(pose.leftArmPitch), Math.abs(pose.rightArmPitch));
            float legSwing = Math.max(Math.abs(pose.leftLegPitch), Math.abs(pose.rightLegPitch));
            actorRuntime.setArmSwing(armSwing);
            actorRuntime.setLegSwing(legSwing);
        }

        @Override public void restoreAnimation() {
            resolvedGaze = null;
            if (!spawned || actor == null || lastSample == null || ownerTrack.isMuted()) return;
            if (!gazeFrame.needsRestore() && !nativeGazeApplied) return;
            var entity = ActorPreviewManager.getInstance().getPreview(actor.getActorId());
            if (entity == null) return;
            if (entity instanceof com.director.actor.preview.ActorPosePreview preview && gazeFrame.needsRestore())
                preview.setFinalRigPose(gazeFrame.restore());
            if (nativeGazeApplied && !ActorEditorOverrides.get().isDraggingActor(actor.getActorId())) {
                entity.setBodyYaw(lastSample.rotation.x);
                entity.setHeadYaw(lastSample.rotation.x);
                entity.setPitch(lastSample.rotation.y);
                syncGazeAngles(entity);
                nativeGazeApplied = false;
            }
        }

        @Override public void resolveGaze() {
            if (ownerTrack.isMuted() || actor == null || !spawned || lastSample == null
                    || !lastSample.lookAtEnabled || lastSample.visibility <= .01f) return;
            if (ActorEditorOverrides.get().isDraggingActor(actor.getActorId())) {
                gazeFeedback("整体操作期间暂停注视",false,0); return;
            }
            if (!Float.isFinite(lastSample.lookAtStrength) || lastSample.lookAtStrength <= 0) {
                gazeFeedback("注视未生效：权重为零或无效", false, 0); return;
            }
            var draft = ActorEditorOverrides.get().previewLookAtPoint(actor.getActorId());
            var point = draft == null ? lastSample.lookAtPoint
                    : new org.joml.Vector3f((float)draft.x, (float)draft.y, (float)draft.z);
            float gazeTime = actorSceneTime();
            resolvedGaze = ActorLookAtTargetResolver.resolveClient(lastSample.lookAtMode, point,
                    lastSample.lookAtEntityUuid, actor.getActorId(), gazeTime);
            if (resolvedGaze == null) {
                String miss = "CAMERA".equals(lastSample.lookAtMode)
                        ? com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.feedback.no_camera")
                        : com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.feedback.no_target");
                gazeFeedback(miss, false, 0);
            }
        }

        @Override public void updateGaze() {
            if (resolvedGaze == null) return;
            var entity = ActorPreviewManager.getInstance().getPreview(actor.getActorId());
            if (entity == null) return;
            applyLookAt(entity, lastSample, resolvedGaze);
            syncGazeAngles(entity);
        }

        private static void syncGazeAngles(Entity entity) {
            entity.lastPitch = entity.getPitch();
            if (entity instanceof net.minecraft.entity.LivingEntity living) {
                living.lastHeadYaw = living.headYaw;
                living.lastBodyYaw = living.bodyYaw;
            }
        }

        private void gazeFeedback(String message,boolean applied,float weight) {
            if(poseFeedback!=null) poseFeedback=poseFeedback.withGaze(message,applied,weight);
        }

        private void applyLookAt(Entity entity, EntitySample s, Vec3d target) {
            float strength = Math.clamp(s.lookAtStrength, 0, 1);
            if(entity instanceof com.director.actor.preview.ActorPosePreview preview) {
                var pose=preview.getFinalRigPose();
                if (!gazeFrame.hasPose()) gazeFrame.capture(pose);
                if(pose!=null && pose.rig().findBoneIndex(com.director.actor.rig.skeleton.HumanoidRig.HEAD)>=0) {
                    boolean playerRender=entity instanceof com.director.actor.preview.PreviewPlayerActorEntity;
                    boolean gazeAxes=ActorWorldPoseEvaluator.usesLivingGazeAxes(actor,entity);
                    var position=new org.joml.Vector3f((float)entity.getX(),(float)entity.getY(),(float)entity.getZ());
                    var placed=gazeFrame.solve(position,preview.getActorRootRotation(),preview.getActorTransformScale(),
                            playerRender,gazeAxes,
                            new org.joml.Vector3f((float)target.x,(float)target.y,(float)target.z),strength,s.gazeSettings);
                    if (placed == null) {
                        gazeFeedback("注视未生效：缺少可用姿态", false, 0);
                        return;
                    }
                    gazeFrame.markProcessed();
                    preview.setFinalRigPose(placed.pose());
                    String gazeMsg = gazeResultMessage(placed);
                    // Head or body contribution counts as applied for attribution.
                    boolean applied = placed.gazeApplied() || placed.bodyApplied();
                    gazeFeedback(gazeMsg, applied, strength);
                    return;
                }
            }
            // Native mobs have no editable pose: blend their current world head angles.
            var direction=target.subtract(entity.getEyePos());
            if(direction.lengthSquared()<1e-4) return;
            direction=direction.normalize();
            float yaw=(float)(Math.atan2(direction.z,direction.x)*180/Math.PI)-90;
            float pitch=(float)(-Math.asin(direction.y)*180/Math.PI);
            if(!Float.isFinite(yaw) || !Float.isFinite(pitch)) return;
            float relativeYaw=net.minecraft.util.math.MathHelper.wrapDegrees(yaw-s.rotation.x);
            float bodyYaw=s.rotation.x+Math.clamp(relativeYaw*s.gazeSettings.bodyShare(),-45f,45f)*strength;
            if(s.gazeSettings.bodyShare()>0) entity.setBodyYaw(bodyYaw);
            relativeYaw=net.minecraft.util.math.MathHelper.wrapDegrees(yaw-bodyYaw);
            if(s.gazeSettings.limited()) {
                relativeYaw=Math.clamp(relativeYaw,-s.gazeSettings.maxYaw(),s.gazeSettings.maxYaw());
                pitch=Math.clamp(pitch,-s.gazeSettings.maxPitch(),s.gazeSettings.maxPitch());
            }
            nativeGazeApplied = true;
            entity.setHeadYaw(bodyYaw+relativeYaw*strength);
            entity.setPitch(s.rotation.y+(pitch-s.rotation.y)*strength);
        }

        /**
         * 应用 State
         *
         * @param entity PreviewActorEntity
         * @param s EntitySample
         */
        private void applyState(Entity entity, EntitySample s) {
            // 发光
            entity.setGlowing(s.glowing);

            // 其他状态（sneaking、sprinting 等）需要 LivingEntity
            // 这里暂时只处理通用的状态
        }

        /**
         * 应用 Action 事件（一次性触发）
         *
         * @param s 当前 Sample
         * @param traversedPlayback whether events came from actual playback intervals
         */
        private void applyActionEvents(EntitySample s, boolean traversedPlayback) {
            if (s.actionOccurrences.isEmpty()) return;

            Entity entity = ActorPreviewManager.getInstance().getPreview(actor.getActorId());
            for (var occurrence : s.actionOccurrences) {
                EntityActionEvent e = occurrence.action();
                // Particles need a live entity; sound / shake / visibility do not.
                if (entity == null && e.type() == EntityActionClip.ActionType.SPAWN_PARTICLE) {
                    continue;
                }
                LOGGER.debug("[ActorRuntime] Actor {} 触发 Action: {}", actor.getName(), e.type());
                float eventTime = occurrence.time();
                // Live one-shots do not catch up ancient audio/particles after a seek or late bind.
                if (!traversedPlayback && (e.type()==EntityActionClip.ActionType.PLAY_SOUND || e.type()==EntityActionClip.ActionType.SPAWN_PARTICLE)
                        && timelineSource.getCurrentTime()-eventTime > .1f) continue;
                ActorAnimationEventEffects.getInstance().dispatch(entity, e, eventTime,
                        actor.getActorId());
            }
        }


    }

    // =========================================================
    // Utils
    // =========================================================

    /**
     * 线性插值
     *
     * @param a 起始值
     * @param b 结束值
     * @param t 插值系数 [0-1]
     * @return 插值结果
     */
    private static float lerp(float a, float b, float t) {
        return a + (b - a) * Math.clamp(t, 0f, 1f);
    }

    static String gazeResultMessage(ActorWorldPoseEvaluator.Result placed) {
        if (placed == null)
            return com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.feedback.no_pose");
        if (placed.gazeApplied() && placed.bodyApplied())
            return com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.feedback.head_and_body");
        if (placed.gazeApplied())
            return com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.feedback.head");
        if (placed.bodyApplied())
            return com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.feedback.body_only");
        return com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.feedback.no_effect");
    }

    /** Maps grip solve outcome to feedback copy — request ≠ applied. */
    static String gripFeedbackMessage(ActorHandGripConstraint.ApplyResult result) {
        if (result == null)
            return com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.grip.feedback.disabled");
        return switch (result.reason()) {
            case "applied" -> com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.grip.feedback.applied");
            case "partial", "partial_right", "partial_left" ->
                    com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.grip.feedback.partial");
            case "already_satisfied" ->
                    com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.grip.feedback.satisfied");
            case "unsupported_rig" ->
                    com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.grip.feedback.unsupported");
            case "invalid_target" ->
                    com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.grip.feedback.invalid_target");
            case "solve_no_improve" ->
                    com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.grip.feedback.no_improve");
            case "disabled", "missing_input" ->
                    com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.grip.feedback.disabled");
            default -> result.applied()
                    ? com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.grip.feedback.applied")
                    : com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.grip.feedback.inactive");
        };
    }
}

