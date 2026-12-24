package com.director.ui.actor.pose;

/**
 * Distinguishes timeline-level actor clips from Spawn-owned intervals (UX4-07).
 * Product semantics only — does not change runtime sampling.
 */
public enum ActorClipCreationKind {
    /** New {@link com.director.timeline.model.entity.EntitySpawnClip} on the actor track. */
    INDEPENDENT_SPAWN,
    /** Track-level {@link com.director.timeline.model.entity.EntityAnimationClip}. */
    INDEPENDENT_ANIMATION,
    /** Track-level {@link com.director.timeline.model.entity.EntityActionClip} / relation / look-at / despawn. */
    INDEPENDENT_TRACK_CLIP,
    /** Interval owned by a Spawn (action / pose / state / look-at under playhead). */
    EMBEDDED_SPAWN_INTERVAL,
    /** Shared project {@link com.director.actor.animation.asset.AnimationAsset} applied to a target. */
    SHARED_ASSET_APPLY,
    /** Make Unique / duplicate — new asset no longer shared. */
    INDEPENDENT_ASSET_COPY
}
