package com.director.ui.actor.selection;

/**
 * Product-semantic edit targets for UX.3 contextual properties.
 * Not a new persistence type — maps onto existing model objects.
 */
public enum ActorEditTargetKind {
    ACTOR_IDENTITY,
    ACTOR_TRACK,
    SPAWN_CLIP,
    ANIMATION_CLIP,
    PRESET_ACTION,
    ROUTE_CLIP,
    RELATION_OR_INTERACTION,
    BONE_OR_KEYFRAME,
    REUSABLE_ASSET,
    UNKNOWN
}
