package com.director.ui.actor.pose;

import com.director.actor.Actor;
import com.director.actor.ActorRegistryManager;
import com.director.actor.animation.AnimationDataSampler;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.rig.skeleton.PoseBlendSettings;
import com.director.actor.rig.skeleton.RigDefinition;
import com.director.actor.rig.skeleton.RigPose;
import com.director.actor.rig.skeleton.RigPoseComposer;
import com.director.actor.runtime.ActorAnimationDraftView;
import com.director.actor.runtime.ActorRuntimeController;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.playback.TimelineSamplingContext;

import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Non-destructive, editor-only animation try-on session (Phase 2.8-F.2 / F.2-R).
 *
 * <p>Reuses {@link AnimationAsset#sampleScaled}, {@link AnimationDataSampler#sampleRig}, and
 * {@link RigPoseComposer#promoteByBoneId} (bone-ID mapping) via
 * {@link com.director.actor.runtime.ActorEditorOverrides}. Validates actor, skeleton, animation
 * existence, and playback compatibility up front in {@link #start}, and actively terminates
 * (never silently hides and resurrects) whenever playback, scrubbing, export, deletion, or
 * rig-incompatibility occurs.</p>
 */
public final class ActorAnimationTryOnSession {

    private static final ActorAnimationTryOnSession INSTANCE = new ActorAnimationTryOnSession(System::nanoTime);

    public static ActorAnimationTryOnSession getInstance() {
        return INSTANCE;
    }

    /** Creates an isolated session with a controllable clock (for unit tests). */
    public static ActorAnimationTryOnSession withClock(LongSupplier nanoClock) {
        return new ActorAnimationTryOnSession(Objects.requireNonNull(nanoClock, "nanoClock"));
    }

    private final LongSupplier nanoClock;
    private TimelineModel ownerModel;
    private long startContextRevision = -1L;
    private float startTimelineTime = Float.NaN;
    private UUID actorId;
    private String animationId;
    private long startedAtNanos;
    private double offset;
    private float speed=1;
    private boolean paused;
    private boolean holdingSeek;

    /** Explicit scrubbing includes the end pose. Ordinary playback wraps at the boundary. */
    public synchronized float cursor(float duration) {
        if (!(duration>0 && Float.isFinite(duration))) return 0;
        float time=seconds();
        return holdingSeek ? Math.min(time,duration) : time%duration;
    }

    public synchronized boolean paused() { return paused; }

    private double elapsed(long now) {
        return offset+(paused ? 0 : Math.max(0L,now-startedAtNanos)*1e-9*speed);
    }

    public synchronized float seconds() {
        return animationId==null ? 0 : (float)elapsed(nanoClock.getAsLong());
    }

    public synchronized void transport(float rate,boolean pause) {
        if (animationId==null || !(rate>=.01f && rate<=4)) return;
        long now=nanoClock.getAsLong();
        offset=elapsed(now);
        startedAtNanos=now;
        paused=pause;
        if (!pause) holdingSeek=false;
        speed=rate;
    }

    public synchronized void seek(float seconds) {
        if (animationId==null || !Float.isFinite(seconds)) return;
        offset=Math.max(0,seconds);
        paused=true;
        holdingSeek=true;
        startedAtNanos=nanoClock.getAsLong();
    }

    private ActorAnimationTryOnSession(LongSupplier nanoClock) {
        this.nanoClock = nanoClock;
    }

    /**
     * Validates actor existence, resolvable rig, animation existence, playback compatibility,
     * and non-playing/non-exporting state before starting try-on. Returns {@code false} and
     * leaves no active session on any failure.
     */
    public synchronized boolean start(TimelineModel model, UUID actorId, String animationId) {
        if (actorId == null || animationId == null || animationId.isBlank()) {
            stop();
            return false;
        }
        if (!TimelineSamplingContext.current().isPreview()
                || ActorRuntimeController.getInstance().isExportSessionActive()) {
            stop();
            return false;
        }
        if (model != null && (model.isPlaying() || model.isScrubbing())) {
            stop();
            return false;
        }
        Actor actor = ActorRegistryManager.getInstance().getActor(actorId).orElse(null);
        if (actor == null || !ActorRigCompatibility.acceptsAnimationForPlayback(actor, animationId)) {
            stop();
            return false;
        }
        this.ownerModel = model;
        this.startContextRevision = model == null ? -1L : model.getActorEditContextRevision();
        this.startTimelineTime = model == null ? Float.NaN : model.getCurrentTime();
        this.actorId = actorId;
        this.animationId = animationId;
        offset=0;
        paused=false;
        holdingSeek=false;
        speed=1;
        this.startedAtNanos = nanoClock.getAsLong();
        return true;
    }

    public synchronized void stop() {
        this.ownerModel = null;
        this.startContextRevision = -1L;
        this.startTimelineTime = Float.NaN;
        this.actorId = null;
        this.animationId = null;
        this.startedAtNanos = 0L;
        paused=false;
        holdingSeek=false;
        offset=0;
        speed=1;
    }

    /** Clears try-on if the active model or selected actor changed. */
    public synchronized void onContextChanged(TimelineModel currentModel, UUID currentActorId) {
        if (this.animationId == null) return;
        if (this.ownerModel != currentModel || !Objects.equals(this.actorId, currentActorId)) {
            stop();
        }
    }

    public synchronized boolean isActive() {
        return validateOrStop() != null;
    }

    public synchronized boolean isTrying(UUID candidateActorId, String candidateAnimationId) {
        if (candidateActorId == null || candidateAnimationId == null) return false;
        if (!candidateActorId.equals(actorId) || !candidateAnimationId.equals(animationId)) return false;
        return validateOrStop() != null;
    }

    public synchronized UUID activeActorId() {
        return validateOrStop() != null ? actorId : null;
    }

    public synchronized String activeAnimationId() {
        return validateOrStop() != null ? animationId : null;
    }

    /**
     * Produces a transient {@link ActorAnimationDraftView} for {@code targetActorId} using the
     * shared bone-ID mapping ({@link RigPoseComposer#promoteByBoneId}). Actively terminates the
     * session if playback, scrubbing, export, deletion, or rig-incompatibility occurred so try-on
     * never resurrects unexpectedly.
     */
    public synchronized ActorAnimationDraftView previewDraft(UUID targetActorId) {
        if (actorId == null || animationId == null || !actorId.equals(targetActorId)) {
            return null;
        }
        Actor actor = validateOrStop();
        if (actor == null) {
            return null;
        }
        RigDefinition targetRig = ActorRigCompatibility.resolveRig(actor).orElse(null);
        if (targetRig == null) {
            stop();
            return null;
        }
        float elapsedSeconds = seconds();
        AnimationAsset asset = AnimationAssetLibrary.getInstance().find(animationId).orElse(null);
        if (asset != null) {
            RigPose sampled = asset.sampleScaled(elapsedSeconds, 1.0f, holdingSeek ? AnimationLoopMode.ONCE : AnimationLoopMode.LOOP);
            RigPose mapped = RigPoseComposer.promoteByBoneId(sampled, targetRig);
            return new TryOnDraftView(asset.id(), targetRig, mapped);
        }
        RigPose builtinPose = AnimationDataSampler.sampleRig(animationId, targetRig, elapsedSeconds, !holdingSeek, 1.0f);
        if (builtinPose == null) {
            stop();
            return null;
        }
        RigPose mapped = RigPoseComposer.promoteByBoneId(builtinPose, targetRig);
        return new TryOnDraftView(animationId, targetRig, mapped);
    }

    /**
     * Validates that the currently active try-on session is still legal. If playback/scrubbing
     * started (including a play→pause cycle that bumped {@code actorEditContextRevision}), export
     * started, the actor or animation was deleted, or the actor's rig became incompatible, stops
     * the session immediately and returns {@code null}.
     */
    private Actor validateOrStop() {
        if (actorId == null || animationId == null) {
            return null;
        }
        if (!TimelineSamplingContext.current().isPreview()
                || ActorRuntimeController.getInstance().isExportSessionActive()) {
            stop();
            return null;
        }
        if (ownerModel != null && (ownerModel.isPlaying() || ownerModel.isScrubbing()
                || ownerModel.getActorEditContextRevision() != startContextRevision
                || (Float.isFinite(startTimelineTime)
                    && Math.abs(ownerModel.getCurrentTime() - startTimelineTime) > 1e-4f))) {
            stop();
            return null;
        }
        Actor actor = ActorRegistryManager.getInstance().getActor(actorId).orElse(null);
        if (actor == null || !ActorRigCompatibility.acceptsAnimationForPlayback(actor, animationId)) {
            stop();
            return null;
        }
        return actor;
    }

    private record TryOnDraftView(String animationId, RigDefinition rig, RigPose authoredPose)
            implements ActorAnimationDraftView {
        @Override public PoseBlendSettings settings() { return PoseBlendSettings.DEFAULT; }
        @Override public float envelope() { return 1.0f; }
    }
}
