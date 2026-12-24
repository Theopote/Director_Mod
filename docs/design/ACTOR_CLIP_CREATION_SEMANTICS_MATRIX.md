# Actor Clip Creation Semantics Matrix

Product documentation for independent timeline clips vs Spawn-owned intervals.
Runtime sampling is unchanged. Java consumers use `ActorClipCreationSemantics`
(kind helpers only — no duplicate enum matrix classes).

| Type name | Kind | Requires Spawn under playhead | Primary create entry | Notes |
|---|---|---|---|---|
| EntitySpawnClip | INDEPENDENT_TIMELINE_CLIP | no | place / create / context menu Spawn | Presence band |
| EntityAnimationClip | INDEPENDENT_TIMELINE_CLIP | no | asset attach / context menu Animation | Standalone performance clip |
| EntityTransformClip | INDEPENDENT_TIMELINE_CLIP | no | legacy / transform authoring | Root motion keyframe host |
| ActorRouteClip | INDEPENDENT_TIMELINE_CLIP | no | path movement UI | Path-driven locomotion |
| ActorRelationClip | INDEPENDENT_TIMELINE_CLIP | no | relation tools | Actor-to-actor constraint |
| EntityLookAtClip (track) | INDEPENDENT_TIMELINE_CLIP | no | (reserved / not primary menu) | Track-level look |
| EntityDespawnClip | INDEPENDENT_TIMELINE_CLIP | no | context menu Despawn | Exit marker |
| ActorActionClip | SPAWN_OWNED_INTERVAL | yes | track Performance → Action | Must sit under current Spawn |
| ActorPoseClip | SPAWN_OWNED_INTERVAL | yes | track Performance → Pose | Local pose interval under Spawn |
| EntityStateClip | SPAWN_OWNED_INTERVAL | yes | track Performance → State | State interval under Spawn |
| EntityLookAtClip (spawn) | SPAWN_OWNED_INTERVAL | yes | track menu「出场内嵌注视」 | Spawn-owned look interval |
| Spawn bone animation / preset | SPAWN_OWNED_INTERVAL | yes | Spawn appearance / Make Unique | Lower layer on Spawn |

Unknown type names must not auto-classify as independent clips (`kindOfTypeName` throws).
