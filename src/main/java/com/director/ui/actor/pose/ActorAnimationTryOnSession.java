package com.director.ui.actor.pose;

import com.director.actor.Actor;
import com.director.actor.ActorRegistryManager;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.animation.AnimationDataSampler;
import com.director.actor.rig.skeleton.PoseBlendSettings;
import com.director.actor.rig.skeleton.RigDefinition;
import com.director.actor.rig.skeleton.RigPose;
import com.director.actor.runtime.ActorAnimationDraftView;
import com.director.actor.runtime.ActorRuntimeController;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.playback.TimelineSamplingContext;

import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Non-destructive, editor-only animation try-on session (Phase 2.8-F.2 / F2-01).
 *
 * <p>Reuses existing {@link AnimationAsset#sampleScaled} / {@link AnimationDataSampler#sampleRig}
 * and feeds {@link ActorAnimationDraftView} through {@link com.director.actor.runtime.ActorEditorOverrides}.
 * Never mutates {@link TimelineModel}, never creates clips, never marks projects dirty, never pushes
 * undo records, and is unconditionally suppressed during formal playback and video export.</p>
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
    private UUID actorId;
    private String animationId;
    private long startedAtNanos;

    private ActorAnimationTryOnSession(LongSupplier nanoClock) {
        this.nanoClock = nanoClock;
    }

    /** Starts (or switches) a non-destructive try-on preview for {@code actorId}. */
    public synchronized boolean start(TimelineModel model, UUID actorId, String animationId) {
        if (actorId == null || animationId == null || animationId.isBlank()) {
            stop();
            return false;
        }
        if (ActorRuntimeController.getInstance().isExportSessionActive()) {
            stop();
            return false;
        }
        if (model != null && (model.isPlaying() || model.isScrubbing())) {
            stop();
            return false;
        }
        this.ownerModel = model;
        this.actorId = actorId;
        this.animationId = animationId;
        this.startedAtNanos = nanoClock.getAsLong();
        return true;
    }

    public synchronized void stop() {
        this.ownerModel = null;
        this.actorId = null;
        this.animationId = null;
        this.startedAtNanos = 0L;
    }

    /** Clears try-on if the active model or selected actor changed. */
    public synchronized void onContextChanged(TimelineModel currentModel, UUID currentActorId) {
        if (this.animationId == null) return;
        if (this.ownerModel != currentModel || !Objects.equals(this.actorId, currentActorId)) {
            stop();
        }
    }

    public synchronized boolean isActive() {
        return actorId != null && animationId != null;
    }

    public synchronized boolean isTrying(UUID candidateActorId, String candidateAnimationId) {
        return actorId != null && animationId != null
                && actorId.equals(candidateActorId)
                && animationId.equals(candidateAnimationId);
    }

    public synchronized UUID activeActorId() {
        return actorId;
    }

    public synchronized String activeAnimationId() {
        return animationId;
    }

    /**
     * Produces a transient {@link ActorAnimationDraftView} for {@code targetActorId} using the
     * existing rig animation samplers. Returns {@code null} during export, formal playback,
     * scrubbing, or when the animation is incompatible with the actor's rig.
     */
    public synchronized ActorAnimationDraftView previewDraft(UUID targetActorId) {
        if (actorId == null || animationId == null || !actorId.equals(targetActorId)) {
            return null;
        }
        if (!TimelineSamplingContext.current().isPreview()
                || ActorRuntimeController.getInstance().isExportSessionActive()) {
            return null;
        }
        if (ownerModel != null && (ownerModel.isPlaying() || ownerModel.isScrubbing())) {
            return null;
        }
        Actor actor = ActorRegistryManager.getInstance().getActor(targetActorId).orElse(null);
        if (actor == null) {
            stop();
            return null;
        }
        float elapsedSeconds = Math.max(0f, (nanoClock.getAsLong() - startedAtNanos) / 1_000_000_000.0f);
        AnimationAsset asset = AnimationAssetLibrary.getInstance().find(animationId).orElse(null);
        if (asset != null) {
            if (!ActorRigCompatibility.acceptsForPlayback(actor, asset.rig())) {
                return null;
            }
            RigPose sampled = asset.sampleScaled(elapsedSeconds, 1.0f, AnimationLoopMode.LOOP);
            RigDefinition targetRig = ActorRigCompatibility.resolveRig(actor).orElse(asset.rig());
            RigPose promoted = targetRig.id().equals(asset.rig().id())
                    ? sampled
                    : com.director.actor.rig.skeleton.RigPoseComposer.promoteByBoneId(sampled, targetRig);
            return new TryOnDraftView(asset.id(), targetRig, promoted);
        }
        RigDefinition rig = ActorRigCompatibility.resolveRig(actor).orElse(null);
        if (rig == null) {
            return null;
        }
        RigPose builtinPose = AnimationDataSampler.sampleRig(animationId, rig, elapsedSeconds, true, 1.0f);
        if (builtinPose == null) {
            return null;
        }
        return new TryOnDraftView(animationId, rig, builtinPose);
    }

    private record TryOnDraftView(String animationId, RigDefinition rig, RigPose authoredPose)
            implements ActorAnimationDraftView {
        @Override public PoseBlendSettings settings() { return PoseBlendSettings.DEFAULT; }
        @Override public float envelope() { return 1.0f; }
    }
}
