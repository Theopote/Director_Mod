package com.director.ui.actor.pose;

import com.director.ui.actor.track.ActorTrackClipKind;

/**
 * Distinguishes independent timeline clips from Spawn-owned intervals.
 * Consumed by menu labeling and authoring checks — not a second creation API.
 * Full product matrix lives in {@code docs/design/ACTOR_CLIP_CREATION_SEMANTICS_MATRIX.md}.
 */
public final class ActorClipCreationSemantics {
    public enum Kind {
        /** Timeline-level clip (own wrapper on the actor track). */
        INDEPENDENT_TIMELINE_CLIP,
        /** Interval stored inside EntitySpawnClip (action / pose / look / state). */
        SPAWN_OWNED_INTERVAL
    }

    private ActorClipCreationSemantics() {}

    /** Kind for authored track-menu intervals (Performance / Interaction under Spawn). */
    public static Kind kindOfTrackMenu(ActorTrackClipKind kind) {
        if (kind == null) throw new IllegalArgumentException("clip kind required");
        return Kind.SPAWN_OWNED_INTERVAL;
    }

    /**
     * Kind for a known product type name. Unknown names are rejected — never silently
     * classified as independent clips.
     */
    public static Kind kindOfTypeName(String typeName) {
        if (typeName == null || typeName.isBlank())
            throw new IllegalArgumentException("type name required");
        return switch (typeName) {
            case "EntitySpawnClip", "EntityAnimationClip", "EntityTransformClip",
                 "ActorRouteClip", "ActorRelationClip", "EntityLookAtClip (track)",
                 "EntityDespawnClip" -> Kind.INDEPENDENT_TIMELINE_CLIP;
            case "ActorActionClip", "ActorPoseClip", "EntityStateClip", "EntityDialogueClip",
                 "EntityLookAtClip (spawn)", "Spawn bone animation / preset" -> Kind.SPAWN_OWNED_INTERVAL;
            default -> throw new IllegalArgumentException("unknown actor clip type: " + typeName);
        };
    }

    public static boolean requiresSpawnUnderPlayhead(Kind kind) {
        return kind == Kind.SPAWN_OWNED_INTERVAL;
    }
}
