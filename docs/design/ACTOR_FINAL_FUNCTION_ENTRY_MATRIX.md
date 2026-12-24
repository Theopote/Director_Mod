# Actor Final Function Entry Matrix (Phase 2.8-UX.5)

Baseline: `c733aa9f` + UX.5 consolidation. Disposition codes: KEEP / MERGE / MOVE / ADVANCED / HIDE / REMOVE_UI / REMOVE_CODE / REPAIR / MANUAL_REQUIRED.

| Function | Primary entry | Shortcut | Data owner | Command | Selection target | Undo | Save | Preview | Export | Maturity | Disposition |
|---|---|---|---|---|---|---|---|---|---|---|---|
| Create actor identity | Actors list / place tool | — | ActorRegistry | createIdentity / place create | new Actor | yes | yes | scene | snapshot | stable | KEEP |
| First place / appearance | Place tool | list place | EntitySpawnClip | ActorPlacementEditing.place | Spawn wrapper | yes | yes | scene | yes | stable | KEEP |
| Adjust position (no new Spawn) | Transform / relocate | — | Spawn transform | ActorPlacementEditing.relocate | current Spawn | yes | yes | scene | yes | stable | KEEP |
| Clone actor | Actors list | — | Registry + track | clone commands | new Actor | yes | yes | — | yes | stable | KEEP |
| Delete actor | list / hub | Del | Registry + tracks | DeleteActorCommand | cleared | yes | yes | — | yes | stable | KEEP |
| Actor groups | Actors list | — | ActorGroup | group commands | group / multi | yes | yes | — | yes | stable | KEEP |
| Identity properties | Properties (inspect) | list Edit | Actor | property adapters | Actor / Group | yes | yes | — | — | stable | KEEP |
| Animation asset library | Actors → Animation tab | Pose「打开素材库」 | AnimationAssetLibrary | asset editing | selected actor track | yes | world/project | pose | export snapshot | stable | KEEP / MERGE (single library) |
| Apply shared preset | Animation tab | — | Spawn preset | applyPreset | Spawn | yes | yes | runtime | yes | stable | KEEP |
| Attach independent animation clip | Animation / menu | — | EntityAnimationClip | attach | new wrapper (focused) | yes | yes | yes | yes | stable | KEEP / REPAIR (focus) |
| Make Unique | Bone props / Spawn preset | — | new asset UUID | makeIndependent / makePresetIndependent | rebound clip | yes | yes | yes | yes | stable | KEEP / REPAIR (context refresh) |
| Pose gallery presets | Pose tool | — | asset / keys | ActorPoseGalleryEditing | current edit context | yes | yes | yes | yes | stable | KEEP |
| Bone keyframes | Pose tool + bone props | timeline bone rows | AnimationAsset | keyPose | bone selection | yes | yes | draft preview | yes | stable | KEEP |
| Root keyframes | Timeline root rows | — | transform keys | ActorRootKeyframeEditing | root selection | yes | yes | yes | yes | stable | KEEP |
| Path create / assign | Path tool + Path tab | — | ActorRouteClip / path lib | path editing | route | yes | yes | scene | yes | stable | KEEP |
| Look-at (spawn interval) | Timeline menu「出场内嵌注视」 | Look tool | EntityLookAtClip under Spawn | ActorTrackClipAuthoringService | Spawn | yes | yes | gizmo | yes | stable | KEEP |
| Look-at (track-level) | reserved / not primary | — | EntityLookAtClip | addEntityClip (legacy) | track clip | yes | yes | — | yes | partial | ADVANCED / HIDE primary |
| Action / Pose / State intervals | Timeline Performance | brushes | Spawn-owned | ActorTrackClipAuthoringService | Spawn | yes | yes | yes | yes | stable | KEEP |
| Relation (supported) | Timeline menu | — | ActorRelationClip | create + adapter | relation clip | yes | yes | runtime | yes | stable | KEEP |
| Relation MIRROR / PASS_OBJECT | combo (disabled) | — | enum retained | commit rejected | — | — | persist type | — | — | stub | HIDE (disabled + label) |
| ActorSelectorPanel | fallback if project adapter missing | — | — | render | — | — | — | — | — | fallback | KEEP (fallback only; not primary) |
| Dual diagnostics | Actors Diagnostics tab | RuntimeDiagnosticsUI | diagnostics | scan | — | — | — | — | — | usable | KEEP / MOVE later |
| Transform inspector open | Timeline「变换」 | Transform tool | Spawn | openTransformInspector | Spawn | n/a | n/a | yes | — | stable | KEEP |
| Tool modes Select/Place/Transform/Pose/Path | Toolbar | hotkeys | ToolRegistry | tool switch | tool context | n/a | session | — | — | stable | KEEP |
| Property arbitration | PropertiesPanel | — | PCS + key selection | ActorPropertyPanelArbitration | page enum | n/a | n/a | — | — | stable | REPAIR (unified) |
| Clip semantics helpers | authoring + docs | — | — | ActorClipCreationSemantics | — | — | — | — | — | thin | KEEP (single); REMOVE_CODE ActorClipCreationKind |

## Panel final responsibilities

| Region | Owns | Must not own |
|---|---|---|
| Actor list | identity, groups, select, clone, delete | full animation editing |
| Animation library | assets reuse / apply | actor spatial transform |
| Path library | movement paths | bone editing |
| Toolbar | scene operation modes | large persistent params |
| Properties | current target edit | second full asset library |
| Timeline | performance arrangement | duplicate identity management |
| Minecraft scene | preview + direct manip | silent unrelated edits |

## Cleanup evidence (this phase)

| Item | Action | Evidence |
|---|---|---|
| ActorClipCreationKind | REMOVE_CODE | zero production callers; deleted |
| ActorClipCreationSemantics.matrix/Entry | MOVE to design doc | `ACTOR_CLIP_CREATION_SEMANTICS_MATRIX.md`; Java keeps kind helpers consumed by authoring |
| Second pose-tool library | already MERGED UX.4 | jump via `ActorsPanel.requestAnimationTab` (+ show panel) |
| Property arbitration mirror | REPAIR | `PropertiesPanel` switches on `resolvePage()` |
| Make Unique stale context | REPAIR | cancel draft + early return after success |
| Unimplemented Relation | HIDE | disabled +「未实现」label; persist enum kept |
| ActorSelectorPanel | KEEP fallback | still used when project adapter absent; not deleted |
