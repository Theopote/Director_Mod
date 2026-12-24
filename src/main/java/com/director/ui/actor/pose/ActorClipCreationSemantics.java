package com.director.ui.actor.pose;

/**
 * Product semantics for independent timeline clips vs spawn-owned intervals (UX4-07).
 * Documentation + tests only — does not change sampling.
 */
public final class ActorClipCreationSemantics {
    public enum Kind {
        /** Timeline-level clip (own wrapper on the actor track). */
        INDEPENDENT_TIMELINE_CLIP,
        /** Interval stored inside EntitySpawnClip (action / pose / look / state). */
        SPAWN_OWNED_INTERVAL
    }

    public record Entry(String typeName, Kind kind, boolean requiresSpawnUnderPlayhead,
                        String primaryCreateEntry, String notes) {}

    private ActorClipCreationSemantics() {}

    public static java.util.List<Entry> matrix() {
        return java.util.List.of(
                new Entry("EntitySpawnClip", Kind.INDEPENDENT_TIMELINE_CLIP, false,
                        "place / create / context menu Spawn", "Presence band"),
                new Entry("EntityAnimationClip", Kind.INDEPENDENT_TIMELINE_CLIP, false,
                        "asset attach / context menu Animation", "Standalone performance clip"),
                new Entry("EntityTransformClip", Kind.INDEPENDENT_TIMELINE_CLIP, false,
                        "legacy / transform authoring", "Root motion keyframe host"),
                new Entry("ActorRouteClip", Kind.INDEPENDENT_TIMELINE_CLIP, false,
                        "path movement UI", "Path-driven locomotion"),
                new Entry("ActorRelationClip", Kind.INDEPENDENT_TIMELINE_CLIP, false,
                        "relation tools", "Actor-to-actor constraint"),
                new Entry("EntityLookAtClip (track)", Kind.INDEPENDENT_TIMELINE_CLIP, false,
                        "timeline context menu LookAt", "Track-level look; not spawn interval"),
                new Entry("ActorActionClip", Kind.SPAWN_OWNED_INTERVAL, true,
                        "track Performance → Action / brush", "Must sit under current Spawn"),
                new Entry("ActorPoseClip", Kind.SPAWN_OWNED_INTERVAL, true,
                        "track Performance → Pose", "Local pose interval under Spawn"),
                new Entry("EntityStateClip", Kind.SPAWN_OWNED_INTERVAL, true,
                        "track Performance → State", "State interval under Spawn"),
                new Entry("EntityLookAtClip (spawn)", Kind.SPAWN_OWNED_INTERVAL, true,
                        "track Interaction → Look at camera", "Spawn-owned look interval"),
                new Entry("Spawn bone animation / preset", Kind.SPAWN_OWNED_INTERVAL, true,
                        "Spawn appearance animation / Make Unique", "Lower layer on Spawn")
        );
    }

    public static Kind kindOfTypeName(String typeName) {
        return matrix().stream().filter(e -> e.typeName().equals(typeName)).findFirst()
                .map(Entry::kind).orElse(Kind.INDEPENDENT_TIMELINE_CLIP);
    }
}
