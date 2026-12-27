# Phase 2.8-G.3.2 — Actor Real Rendering vs Editor Chrome Boundary Report

## 1. Baseline Commit
- **Repository**: `Theopote/Director_Mod`
- **Baseline Commit**: `893efeed18cb8b206376cb973b705f90aaad8d36`

## 2. Stage Freeze Record (G.3.1 Frozen)
- `Phase 2.8-G.1`: **PASS / FROZEN**
- `Phase 2.8-G.2.1`: **PASS / FROZEN**
- `Phase 2.8-G.2.2`: **PASS / FROZEN**
- `Phase 2.8-G.2.3`: **PASS / FROZEN** (17/17 in-game verified)
- `Phase 2.8-G.3.1`: **PASS / FROZEN** (15/15 in-game verified; actor group deletion, lock protection, shortcut scope, and Undo/Redo closure frozen)
- `Phase 2.8-G.3.2`: **Completed (awaiting review & in-game verification)**

---

## 3. Real Actor Scene Rendering Call Chain

```text
TimelineModel / ActorTrack
  └─ ActorRuntimeController.update()
       ├─ TrackRuntime.update(time, windows)
       │    ├─ ActorTrackSampleCache.sampleClips() -> EntityClipSampler
       │    ├─ ActorRelationTimeResolver.resolveInto() [constrainRelationPlacement]
       │    ├─ ActorPreviewManager (PreviewPlayerActorEntity / Native Mob / ArmorStand)
       │    └─ applyRigProfile() -> FinalRigPose (HumanoidRig / ArticulatedPlayerRig / Custom)
       └─ ActorPosePass.run()
            ├─ restoreAnimation() -> resolveGaze() -> updateGaze()
            └─ syncVisualsAfterGaze()
                 ├─ ActorHandGripConstraint (both-hands IK grip)
                 ├─ CustomModelPreviewRenderer.syncActor() (DisplayEntity cuboids)
                 └─ ActorPropRuntime.sync() -> RuntimeProp.syncVisual() -> ActorPropPreviewVisual (DisplayEntity)
                      ↓
Minecraft WorldRenderer / EntityRenderDispatcher (Preview & Video Export identical)
  ├─ PlayerActorModelMixin -> PlayerJointModel.apply() -> PlayerJointSeam.update()
  ├─ PlayerJointConnectorMixin -> PlayerJointSeam.render() [Real bent limb mesh]
  ├─ NativeVillagerPoseMixin / NativeQuadrupedPoseMixin / ArmorStandArmorModelMixin
  └─ PlayerActorRendererMixin [Honors user-authored Actor.isShowNameTag()]
```

## 4. Editor Chrome / Helper Rendering Call Chain

```text
DirectorRendererRegistry (WorldRenderEvents.END_MAIN / AFTER_ENTITIES)
  ├─ isExportRenderPass() == true -> shouldSkipInExport(rendererName) skips ALL chrome:
  │    ├─ Gizmo (GizmoRenderer + ActorGroupGizmoController.renderGroundPreview)
  │    ├─ SelectionOutline / SelectionPreviewOutline / SelectionFill / SelectionOverlay
  │    ├─ InteractionHints / HoverHighlight / ContainerBounds / ContainerHighlight
  │    ├─ ActorPath / ActorLookAtVisualizer / ActorBoneOverlay
  │    ├─ CameraPath / ToolPreview / PointLights / BlockVisualOverlay
  └─ Entity Outline Pass:
       └─ ActorSelectionOutline.capture() / render() -> gated by VideoExportManager.isExporting()
```

---

## 5. Rendering Entry Classification Table

| Entry | Category | Invocation Timing | Render Target | Runs in Export? | Depends on Selection? | Depends on Director UI? | Global Leak / Duplicate Risk |
|---|---|---|---|---|---|---|---|
| `PreviewPlayerActorEntity` / Native / ArmorStand | **Real Scene** | Entity render pass | `MAIN_TARGET` / Iris G-Buffer | **Yes** | No | No (`shouldDisableOnEditorExit` keeps active during export) | None |
| `PlayerJointModel` + `PlayerJointSeam.render()` | **Real Scene** (bent limb skin mesh) | `ModelPart.render` (`PlayerJointConnectorMixin`) | Entity buffer (`MAIN_TARGET` / Iris) | **Yes** (fixed in `17a8c2d8`) | No (selection cap only when `halfMask == 1 \| 2`) | No | None; `OWNER` ThreadLocal cleared in `endOwner()` |
| `ActorPropPreviewVisual` (`DisplayEntity`) | **Real Scene** | Entity render pass | `MAIN_TARGET` / Iris G-Buffer | **Yes** | No | No | None (G.2.3 frozen) |
| `CustomModelPreviewRenderer` (`DisplayEntity`) | **Real Scene** | Entity render pass | `MAIN_TARGET` / Iris G-Buffer | **Yes** | No | No | None |
| `PlayerActorRendererMixin` (`Actor.isShowNameTag()`) | **User-Authored Scene Content** | Player label pass | Entity label pass | **Yes** (if `showNameTag == true`) | No | No | None; respects user toggle |
| `ActorSelectionOutline` | **Editor Chrome** | Entity outline pass | Outline buffer | **No** (`isExporting()` early return) | Yes (`ActorSelectionHub` / `ActorBoneSelectionController`) | Yes (`isDirectorModeActive()`) | None; `MASK` ThreadLocal restored in `finally` |
| `GizmoRenderer` + `ActorGroupGizmoController.renderGroundPreview()` | **Editor Chrome** | `END_MAIN` (`GIZMO` stage) | `MAIN_TARGET` (via `RenderLayers`) | **No** (`shouldSkipInExport("Gizmo")`) | Yes | Yes | None |
| `InteractionHintRenderer` (6 face cubes + drag arrows) | **Editor Chrome** | `END_MAIN` (`INTERACTION_HINT`) | `MAIN_TARGET` (via `RenderLayers`) | **No** (`shouldSkipInExport("InteractionHints")`) | Yes | Yes | None |
| `ActorPathRenderer` / `ActorLookAtVisualizer` / `ActorBoneOverlay` | **Editor Chrome** | `END_MAIN` (`INTERACTION_HINT`) | `MAIN_TARGET` | **No** (`shouldSkipInExport` + `isExporting()`) | Yes | Yes | None |

---

## 6. Iris Pipeline Mapping & Fallback Audit (`G.3.2-D`, Commit `44da71c`)

- **Pipelines audited**: `RenderLayers.GIZMO_FILL_VISIBLE`, `GIZMO_FILL_OCCLUDED`, `GIZMO_LINES_VISIBLE`, `GIZMO_LINES_OCCLUDED` mapped via `IrisTerrainCompat.mapPipeline(vanillaSource, custom)` against `RenderPipelines.DEBUG_QUADS` (fill) and `RenderPipelines.LINES` (lines), rendering to default `MAIN_TARGET` (removed `ITEM_ENTITY_TARGET`).
- **Normal Iris-present path**: `IrisPipelines.copyPipeline(vanillaSource, custom)` copies the Iris shader program mapping while **preserving** Director's custom `DepthTestFunction` (`LEQUAL` / `GREATER`), `depthWrite = false`, `cull = false`, and `TRANSLUCENT` blend.
- **Iris-absent path**: returns `custom` untouched (verified in `T09`).
- **Fallback path when Iris bridge is unavailable or throws**:
  - Falling back to `vanillaSource` (`DEBUG_QUADS` / `LINES`) **does** degrade custom `GREATER_DEPTH_TEST` / `depthWrite=false` X-ray semantics so overlays remain visible rather than vanishing under an unmapped Iris shader.
  - Added explicit degraded-semantics warning log (`depthTest`, `depthWrite`, `cull`) and package/public testable seam `IrisTerrainCompat.mapPipeline(vanillaSource, custom, bridge)` so `T10` verifies exact fallback & `pipelineMappingFailures` telemetry without modifying frozen B.3 terrain pipelines or adding BSL-specific hardcoding.

---

## 7. Confirmed Issues & Priorities

| Priority | Item | Status | Action Taken |
|---|---|---|---|
| **P1** | `G.3.2-F.2`: `ActorGroupGizmoController.commitGroupKeyframeTransforms()` hardcoded `roll = 0f` when seeding start anchor keyframes | **Confirmed Bug** | Fixed: now reads `spawn.getRollDeg()` and writes `anchor.setRotation(baseYaw, basePitch, baseRoll)`. Verified by `T13`/`T14`/`T16`. |
| **P1** | `G.3.2-F.3`: `ActorGroupGizmoController.refreshLiveRuntime()` hardcoded `pitch = 0f` in `preview.refreshPositionAndAngles(..., m.currentYaw, 0f)` | **Confirmed Bug** | Fixed: now passes `m.basePitch` so tilted actors keep their Pitch during live group drag preview. |
| **P1** | `G.3.2-D`: `IrisTerrainCompat.mapPipeline()` fallback did not log degraded depth/cull semantics or expose a deterministic test seam | **Confirmed Gap** | Added explicit degraded-semantics `WARN` logging and testable `mapPipeline(vanillaSource, custom, bridge)` overload (`T09`/`T10`). |
| **P0** | `G.3.2-B`: `PlayerJointSeam` real bent limb geometry vs selection cap separation | **Already Satisfied** | Audited `17a8c2d8` + `ActorSelectionOutline`: real mesh renders whenever bent (`halfMask == 3`, 0 caps emitted); selection cap only emits when `halfMask == 1 \| 2` inside editor selection pass. Added `T01`–`T04` regression coverage for Classic & Slim models. |
| **P0** | `G.3.2-C`: Export filtering & `showNameTag` distinction | **Already Satisfied** | Audited `DirectorRendererRegistry.shouldSkipInExport` + `ActorSelectionOutline` + `PlayerActorRendererMixin`: all editor chrome is excluded during export while real actors, bent joints, props, and user-authored `showNameTag` remain intact. |

---

## 8. Regression Audit of Commit `893efee` (`G.3.2-F`)

1. **`F.1` (`ActorRuntimeController.constrainRelationPlacement`)**:
   - Confirmed intentional product semantics: Director does not have an auto-pathfinding system; previously `GroundRoute.compile(oldSpawnPos -> requested)` blocked FOLLOW actors behind any raised block between old and new positions.
   - Current behavior cleanly honors `ActorTrack.isSurfaceFollow()`: when `surfaceFollow == false`, relation actors move freely without terrain blocking; when `surfaceFollow == true`, target `(x, z)` snaps deterministically via `ActorSurfaceFollowEvaluator.evaluateSurfaceY(...)` (identical across preview, scrub, playback, and export), and safely falls back to `requested` when world/terrain is unavailable (`T15`).
2. **`F.2` (Auto-seeded start anchor keyframe)**: Confirmed & fixed `baseRoll` preservation (`spawn.getRollDeg()`) alongside `baseYaw`, `basePitch`, and `baseScale` (`T14`, `T16`).
3. **`F.3` (Group Gizmo live preview pitch)**: Confirmed & fixed `m.basePitch` preservation in `refreshLiveRuntime()` (`T13`).

---

## 9. Modified & Added Files

| File | Change | Reason |
|---|---|---|
| `src/main/java/com/director/ui/actor/group/ActorGroupGizmoController.java` | Modified | Preserve `spawn.getRollDeg()` on auto-seeded anchor keyframes (`F.2`) and `m.basePitch` during live drag preview (`F.3`). |
| `src/main/java/com/director/core/animation/IrisTerrainCompat.java` | Modified | Log explicit degraded depth/cull semantics on overlay pipeline fallback and expose testable `mapPipeline(..., bridge)` overload (`G.3.2-D`). |
| `src/test/java/com/director/actor/preview/Phase28G32ActorRenderingBoundaryTest.java` | Added | Pure-Java regression tests covering `T01`–`T17` (joint geometry Classic/Slim, selection masks, export idle/nameTag, Iris fallback, helper cleanup, tilted group Pitch/Roll/Scale anchor & Undo/Redo, Surface Follow, non-mutating sampling). |
| `docs/reviews/phase-2.8-g.3.2-actor-rendering-boundary.md` | Added | This G.3.2 audit & delivery report. |

---

## 10. Automated Test Results

- **New G.3.2 Suite (`Phase28G32ActorRenderingBoundaryTest`)**: **6/6 test methods PASS** covering `T01`–`T17` (real production code paths; GPU/Iris/video pixel verification explicitly marked `MANUAL_REQUIRED` below).
- **Existing Export Filter & Iris Suites**: `DirectorRendererRegistryExportFilterTest` & `IrisTerrainCompat*` all **PASS**.

## 11. Full Build Results

- Command: `.\gradlew.bat --no-daemon test build --rerun-tasks`
- Result: **`BUILD SUCCESSFUL in 2m 38s`**
- JUnit XML Tally: **`suites=569, total=3,901, passed=3,897, failures=0, errors=0, skipped=4`** (`+6` new test methods vs G.3.1's `3,895`; 4 pre-existing skipped external/FFmpeg tests).

---

## 12. Open / Unresolved Risks
- **GPU / Iris / BSL visual verification**: Headless JUnit cannot execute OpenGL draw calls, Iris shader compilation, or FFmpeg pixel inspection; real-world visual parity under Vanilla, Sodium, Sodium+Iris, and Sodium+Iris+BSL requires the manual pass below.
- **Shader reload (`F3+R` / switching shader packs)**: `RenderLayers` pipelines are built once statically; Iris re-applies `IrisPipelines` mappings on shader reload, which should be confirmed during in-game testing.

---

## 13. `MANUAL_REQUIRED` — In-Game Verification Checklist
- [ ] **Real bent limbs in export**: Export a video of walking/bending Classic & Slim actors (both selected and unselected) → legs and arms render continuously with zero alternating disappearance or joint gaps.
- [ ] **Zero editor chrome in export**: Exported video contains no Gizmo, selection outline, actor path, look-at line, bone overlay, or group ground rings; real actors, props, and user-enabled `showNameTag` remain visible.
- [ ] **Export recovery**: After export completes or is cancelled, Gizmo and selection outlines restore normally without modifying project dirty state or Undo history.
- [ ] **Iris + BSL + shader toggle/reload**: Gizmo axes/planes, selection face center cubes, and drag arrows remain visible with correct occluded X-ray transparency under Vanilla, Sodium, Sodium+Iris, and Sodium+Iris+BSL (including toggling shaders on/off).
- [ ] **Tilted actor group drag**: Drag a group containing actors with non-zero Pitch/Roll → live preview stays tilted (does not snap upright), auto-seeded start keyframe preserves Pitch/Roll/Scale, and `Ctrl+Z` restores cleanly.
