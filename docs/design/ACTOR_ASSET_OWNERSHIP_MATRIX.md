# Actor Asset Ownership Matrix

**Phase**: 2.8-C.2.0  
**Baseline**: `253d5cc2d6eac4fc947ee8c2094519c05cef1e42`  
**Nature**: Design inventory (no production changes)

---

## Legend

| Owner | Meaning |
|---|---|
| **Project** | Bound to a `.director` archive / active workspace instance |
| **World library** | `saves/<world>/director/*.json` shared across projects in that world |
| **Clip** | Owned by a timeline clip instance |
| **Mod builtin** | Shipped with the mod; not user-persisted |
| **Hybrid** | World file today; project snapshot partially introduced |

---

## Matrix

| Resource | Current owner | Persistence file | ID scope | Referenced by | Create / delete | Save mechanism | Dirty / revision | New project | Project switch | Save As | World switch | Export snapshot | Missing ref | **Recommended final owner** |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Actor instance | World library | `director/actor_registry.json` | UUID / world | `ActorTrack.actorRef` | UI create/delete → `ActorRegistryManager` | `scheduleSave` / `saveImmediately` | command → timeline `editRevision`; registry itself no archive dirty | stays | stays (not replaced) | UUID only in archive | reload world file | registry deep copy in export session | dangling UUID → diagnose / empty sample | **Project private instance** (+ optional reusable appearance template later) |
| Actor group | World library | same registry file | UUID / world | registry grouping | registry UI | with registry | same | stays | stays | not in archive | reload | via registry copy | orphan group | **Project** |
| Actor path library | **Hybrid → projectizing** | world `actor_paths.json` + optional archive `actor_paths.json` | UUID / world file (IDs collide across projects) | `ActorRouteClip.sourcePathId` | path panel / draw / import | `ActorPathLibraryManager.save` + archive when non-empty | library edits via commands bump timeline revision; world file also dirty | `clearForProjectReset()` clears+flush | `replaceAllInMemory` + coordinated disk write | packages non-empty only | `reloadForCurrentWorld` | **not** in export resource freeze | missing → bound geometry / motion fallback | **Project private** (world coords); path *templates* later as reusable |
| Independent route geometry | Clip | timeline JSON / archive timeline | clip-local waypoints | sampler when `sourcePathId==null` | Make Independent / local edit | timeline save | timeline dirty | cleared with timeline | replaced with timeline | in timeline entry | with timeline | sampled from clip | N/A | **Clip / project** |
| Shared path last geometry mirror | Clip local store + library | timeline + path library | mirrors library UUID | `ActorPathBoundGeometry` | library edit/delete | timeline + path save | timeline dirty on mirror | cleared | `replaceAll` may remirror | timeline | reload | not frozen | delete keeps last bake (7ce469e9) | keep; project-scoped with path library |
| Animation asset (shared) | World library | `animation_assets.json` | string id / world | spawn bone anim / clips | asset editor | `AnimationAssetPersistence.saveToWorld` | library `revision`; timeline dirty only if command-wrapped on timeline | **not** cleared | **not** replaced | id string only | reload | referenced closure copy | diagnose / export fail | **Reusable library** + **project snapshot of closure** |
| Embedded bone animation | Clip | timeline | nested clip id | spawn clip | create on spawn | timeline | timeline dirty | cleared | replaced | in timeline | with timeline | via timeline | N/A | **Clip / project** |
| Built-in animation presets | Mod builtin | none | string id | clips | N/A | N/A | N/A | N/A | N/A | id only | N/A | by id | fallback | **Reusable builtin** |
| Custom rig | World library | `custom_rigs.json` | string id / world | Actor / assets | rig editor | `CustomRigPersistence.saveToWorld` | edit writes world; timeline dirty if actor appearance command | stays | stays | id only | reload | CUSTOM closure | compatibility reject / diagnose | **Reusable** + project snapshot |
| Custom model | World library | `custom_models.json` | string id / world | Actor | model import/editor | `CustomModelPersistence.saveToWorld` | same | stays | stays | id only | reload | CUSTOM closure | diagnose | **Reusable** + project snapshot |
| Skin files | World files | `director/<skinFileName>` | path string + actor UUID cache | Actor.skinFileName | appearance UI / file pick | file write + registry | appearance command → timeline dirty | stays | stays | path string only | invalidate cache | **not** embedded today | default skin / negative cache | **Project-owned file copy in snapshot** (or hash-addressed reusable) |
| Model textures | World / beside model | resolved by `CustomModelTexturePaths` | path string | custom model | import | with model | with model | stays | stays | indirect | reload | partial | missing texture fallback | with model snapshot |
| Imported BBModel sources | World products | after import → model/texture libs | varies | import pipeline | import UI | model persistence | with model | stays | stays | not source file | reload | not original BB | N/A | keep import→library; snapshot library entries |
| Props | No library | event params on clips | clip-local | action events | clip editing | timeline | timeline dirty | cleared | replaced | in timeline | with timeline | via timeline | ignore / diagnose | **Clip / project** |
| Timeline | Project + world live | archive + `timeline_model.json` | project | UI / playback | project cmds | archive tx + world file | `editRevision` / autosave | reset | transactional replace | full entry | recover/reload | export sampling | schema fail | **Project** |
| Containers | Project + world live | archive + `containers.dat` | project | timeline clips | container tools | archive tx + world file | with project | reset+world restore | transactional replace | optional entry | world restore journal | N/A | binding validate | **Project** |

---

## Ownership tension (C2-F04)

After `389ae703`, **paths** are the only actor library partially moved into archive + project-switch commit. Actors, animations, rigs, models, skins remain world-global. That mix is the core C.2 design debt: opening Project B can still mutate shared animations that Project A depends on by ID.

---

## Dirty semantics (target)

| Change type | Should mark project Dirty? | Should write world reusable library? |
|---|---|---|
| Edit project-private instance (actor in project, project path, clip params) | Yes | Only if also a world cache of the project snapshot |
| Edit reusable library asset **not** snapshotted into active project | No (library dirty only) | Yes |
| Edit reusable asset that **is** in active project dependency closure | Yes (project snapshot stale / dirty) | Yes, plus snapshot update policy TBD in C.2.3 |
| Make Independent / Make Unique | Yes | may create new reusable or detach |

Today: most actor asset edits go through `TimelineCommandBridge` and bump timeline `editRevision` even when the asset is world-global — conflating library dirty with project dirty.
