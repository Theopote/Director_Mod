# Phase 2.8-G.2.2 — Actor Cache Dependencies & Precise Invalidation Report

- **Repository**: `Theopote/Director_Mod`
- **Baseline Commit**: `ede62f9dfe4bc0fce37d3cb490ab66fbd86fa47d` (Phase 2.8-G.2.1 + hardening)
- **Scope**: G.2.1 wrap-up verification (`G21-R01`–`G21-R04`), monotonic asset-level revisions across all 5 actor asset registries, per-track dependency signatures (`ActorCacheDependencies`), cycle-safe cross-actor transitive invalidation, complete `ActorPerformanceMetrics` runtime hooks (`poseEvalCount`, `pathSampleCount`, `relationEvalCount`, invalidation reason breakdown), and full regression + benchmark verification.
- **Frozen / Untouched Subsystems**: Evaluator interpolation/blending semantics, project persistence schema, timeline architecture, async evaluation threads, `DisplayEntity` pooling (deferred to G.2.3), UI layout, container build/teardown, season/weather/video-export pipelines.

---

## 1. G.2.1 Wrap-Up Results (`G21-R01` – `G21-R04`)

| ID | Check | Result & Action |
|---|---|---|
| **G21-R01** | `ActorEventSources.collect` 5s incremental spliceability | **Verified**: `g21R01_segmented5sIncrementalCompilationMatchesSinglePassAtExactAndFloatBoundaries` confirms exact ID, timestamp, and order equivalence between single-pass `[0, 15]` and segmented `[0, 5] + (5, 10] + (10, 15]` across exact `5.0s`/`10.0s` looping markers, `2.5/3s` float-boundary markers, and simultaneous direct prop actions. |
| **G21-R02** | `10,000` / `20,000` prop event stress (beyond 8,192 checkpoint span) | **Measured**: 10k events → `fwdAvg=0.0634ms (exec=2)`, `revAvg=0.2112ms (exec=4,810, cpHit=20)`, `rndAvg=0.7442ms`; 20k events → `fwdAvg=0.1146ms (exec=4)`, `revAvg=1.3454ms (exec=131,145, cpHit=20)`, `rndAvg=0.7794ms`. Forward playback remains sub-millisecond; reverse scrub beyond 8,192 events degrades gracefully without correctness errors. |
| **G21-R03** | Checkpoint `issues` memory wording correction | **Corrected**: While checkpoint *count* per Spawn is capped at `MAX_CHECKPOINTS_PER_SPAWN = 256`, each checkpoint stores a copy of cumulative `issues` and `SpawnTimeline.events` grows with timeline length. Memory is therefore **bounded in checkpoint count**, not strictly `O(1)` when large numbers of malformed events exist (full memory governance deferred to G.3). |
| **G21-R04** | `WeakHashMap` key retention & `clearThreadCache` hygiene | **Bug Found & Fixed**: `CompiledPropTimeline.bySpawn` previously used `IdentityHashMap<EntitySpawnClip, SpawnTimeline>`, and `EntityClip.owningTracks` holds a strong reference back to `ActorTrack` — preventing `WeakHashMap<ActorTrack, CompiledPropTimeline>` from GC-collecting discarded tracks. Changed `bySpawn` to `HashMap<UUID, SpawnTimeline>` (keyed by `spawn.getId()`). Verified by `g21R04_compiledCacheDoesNotStronglyRetainUnreferencedActorTrack` (`WeakReference<ActorTrack>` clears cleanly after GC). `clearThreadCache()` clears both `ActorPropTimelineSampler.CACHE` and `ActorCacheDependencies.CACHE`. |

---

## 2. Modified & Added Files

| File | Change | Role |
|---|---|---|
| `src/main/java/com/director/actor/runtime/ActorCacheDependencies.java` | Added | Per-track cached `TrackDeps` (IDs only, zero strong refs to `ActorTrack`/`EntityClip`), asset-level signature hashing, cycle-safe cross-actor transitive DFS (`FOLLOW`/`MIRROR`/`LOOK_AT`/`PASS_OBJECT`). |
| `src/main/java/com/director/actor/animation/asset/AnimationAssetLibrary.java` | Modified | Added monotonic `ENTRY_SEQUENCE`, per-asset `entryRevisions`, `clearEpoch`, and `revisionOf(String id)` (ID-reuse & clear/reload safe). |
| `src/main/java/com/director/actor/animation/AnimationLibrary.java` | Modified | Added monotonic `ENTRY_SEQUENCE`, `entryRevisions`, `clearEpoch`, and `revisionOf(String id)`. |
| `src/main/java/com/director/actor/path/ActorPathLibrary.java` & `ActorPathDefinition.java` | Modified | Added per-path `geometryRevisionOf(UUID id)` and routed `ActorPathDefinition.geometryChanged()` to `library.noteGeometry(this.id)`. |
| `src/main/java/com/director/actor/prop/PropRegistry.java` | Modified | Added monotonic `revisionOf(String propId)` with `stone` ↔ `minecraft:stone` normalization. |
| `src/main/java/com/director/actor/rig/skeleton/CustomRigLibrary.java` | Modified | Added monotonic `ENTRY_SEQUENCE`, `entryRevisions`, `clearEpoch`, and `revisionOf(String id)`. |
| `src/main/java/com/director/actor/prop/ActorPropTimelineSampler.java` | Modified | Switched `bySpawn` to `Map<UUID, SpawnTimeline>` (fixes G21-R04 `WeakHashMap` retention); switched `CompiledPropTimeline.Epoch` to precise `ActorCacheDependencies` signatures. |
| `src/main/java/com/director/actor/runtime/ActorTrackSampleCache.java` | Modified | Replaced global library & `ActorTrack.globalSamplingRevision()` in `ClipEpoch`, `PoseEpoch`, and `PropEpoch` with precise `ActorCacheDependencies` signatures + invalidation reason counters. |
| `src/main/java/com/director/actor/runtime/ActorRuntimeController.java` | Modified | Wired live `activeTracksForActor` & `appearanceStampForActor` into `ActorTrackSampleCache`; hooked `poseEvalCount`/`poseEvalNanos` in `applyRigProfile()`. |
| `src/main/java/com/director/timeline/playback/entity/EntityClipSampler.java` | Modified | Hooked `pathSampleCount`/`pathSampleNanos` in `applyActorRoute()`. |
| `src/main/java/com/director/actor/runtime/ActorRelationTimeResolver.java` | Modified | Hooked `relationEvalCount`/`relationEvalNanos` in `resolveInto()`. |
| `src/main/java/com/director/actor/runtime/ActorPerformanceMetrics.java` | Modified | Added `propSnapshotInvalidations` and invalidation reason counters (`invalidationByTrackEdit`, `invalidationByAssetChange`, `invalidationByPathChange`, `invalidationByRelationChange`, `invalidationByPropDefChange`, `invalidationByOther`). |
| `src/test/java/com/director/actor/runtime/Phase28G22ActorCacheDependencyTest.java` | Added | G.2.1 wrap-up tests (`G21-R01`/`R02`/`R04`) + all 20 G.2.2 scenarios + 100-actor isolation & metrics hook verification. |
| `src/test/java/com/director/actor/runtime/Phase28G1ActorPerformanceAuditBenchmarkTest.java` | Modified | Updated blast-radius assertions to verify G.2.2 precise invalidation (`0/5` on unrelated asset registration; independent actors no longer invalidate on Actor 0 edit). |

---

## 3. Before / After Cache Dependency Matrix

| Cache Layer | G.1 / G.2.1 (Before) | G.2.2 (After) | Blast Radius on Unrelated Edit |
|---|---|---|---|
| **Clip / Event** (`ActorTrackSampleCache.ClipEpoch`) | `track.samplingRevision()`, global `paths`, global `AnimationAssetLibrary.revision()`, global `AnimationLibrary.revision()`, global `CustomRigLibrary.revision()`, `clockStyle` | `track.samplingRevision()`, `pathSignature(deps)`, `animationAssetSignature(deps)`, `builtinAnimationSignature(deps)`, `customRigSignature(track)`, `clockStyle` | **0%** (was 100% on any asset/path/rig edit) |
| **Pose** (`ActorTrackSampleCache.PoseEpoch`) | `ClipEpoch`, **`ActorTrack.globalSamplingRevision()`**, global `AnimationAssetLibrary.revision()`, `appearance` | `ClipEpoch`, **`relatedActorsSignature(track, ...)`** (`0L` in O(1) if no relations; cycle-safe transitive DFS otherwise), `appearance` | **0%** for independent actors (was 100% on any actor edit) |
| **Prop Snapshot** (`ActorTrackSampleCache.PropEpoch`) | `PoseEpoch` (global) | `PoseEpoch` (precise) + `propSignature(deps)` | **0%** for unrelated actors/props (was 100%) |
| **Prop History** (`ActorPropTimelineSampler.Epoch`) | `track.samplingRevision()`, global assets, global builtins, global props, global paths, `clockStyle` | `track.samplingRevision()`, `animationAssetSignature(deps)`, `builtinAnimationSignature(deps)`, `propSignature(deps)`, `pathSignature(deps)`, `clockStyle` | **0%** on unrelated asset/path/prop edits (was 100%) |

---

## 4. Revision & Cross-Actor Invalidation Mechanism

1. **Monotonic Asset-Level Revisions**: Each of the 5 registries maintains a `static final AtomicLong` sequence (`ENTRY_SEQUENCE` / `GLOBAL_GEOMETRY_REVISION`) + per-ID `entryRevisions` map + `clearEpoch`. Deleting an asset and re-creating a new asset with the **exact same ID** strictly increments the monotonic sequence, preventing any stale cache hit or revision reset collision across project reloads, Undo/Redo, or export snapshots.
2. **Per-Track `TrackDeps` Extraction**: Cached per `ActorTrack` in a bounded `ThreadLocal<WeakHashMap<ActorTrack, TrackDeps>>` and refreshed **only** when `track.samplingRevision()` changes. Stores only primitive IDs (`String`/`UUID`) so `WeakHashMap` never retains tracks.
3. **Cycle-Safe Cross-Actor Transitive DFS**: `ActorCacheDependencies.relatedActorsSignature(...)` returns `0L` in O(1) when `targetActorIds.isEmpty()`. When a track has `FOLLOW`, `MIRROR`, `LOOK_AT(ENTITY_UUID)`, or `PASS_OBJECT` targets, it traverses active (non-muted, enabled) tracks of target actors with a `visited` set seeded by `selfActorId`, safely breaking cycles (`A ↔ B`, `A → B → C → A`) while propagating multi-hop changes (`A ← C ← D`) and gracefully degrading for missing targets via a deterministic sentinel.

### Safe Global Fallbacks Retained (and Why)
- **Legacy non-UUID `EntityTransformClip.pathId`**: When `usesNonUuidPath == true`, `pathSignature` safely falls back to `ActorPathLibrary.geometryRevision()`.
- **Standalone / unbound `ActorTrackSampleCache` callers (`relatedTracks == null`)**: If a track has cross-actor relations (`!targetActorIds.isEmpty()`) and no scene `RelatedTrackResolver` was supplied (e.g., isolated unit helpers outside `ActorRuntimeController`), `relatedActorsSignature` safely falls back to `ActorTrack.globalSamplingRevision()`. Independent tracks still get `0L` in O(1).
- **Top-level `ActorRuntimeController.update()` frame-dirty gate**: Still checks global revisions to decide whether to run the frame loop at all; inside the loop, unaffected actors hit their per-track `ActorTrackSampleCache` in O(1).
- **Project / world switch lifecycle**: `ActorRuntimeController.setEnabled(false)`, `clearPropPreviews()`, and `sampleCache.clear()` remain authoritative full-reset barriers.

---

## 5. Performance Benchmark Results (Pure-Java JUnit)

> All timings below are pure-Java JUnit measurements on Windows (JDK 25). Real Minecraft client FPS, GPU frame time, and Sodium+Iris+BSL rendering are **`NOT_MEASURED`** and require manual in-game verification.

### 5.1 Cache Invalidation Blast Radius (Before vs After)

| Scenario | G.1 Baseline | G.2.2 Result |
|---|---|---|
| Register unused `AnimationAsset` (5 actors) | `5/5` clip inv, `5/5` pose inv, `5/5` prop miss (**100%**) | **`0/5` clip inv, `0/5` pose inv, `0/5` prop miss (0%)** |
| Edit 1 of **100 independent actors** (XL) | `99/99` pose inv, `99/99` prop miss (**100%**) | **`0/99` clip inv, `0/99` pose inv, `0/99` prop miss (0%)** (`0.2542ms` total to re-check all 99) |
| Edit shared `AnimationAsset` (2 referencing, 1 unrelated) | `3/3` invalidated | **`2/2` referencing invalidated, `0/1` unrelated** |
| Edit `Actor0` with `FOLLOW`/`MIRROR`/`LOOK_AT`/`PASS_OBJECT` + 2-hop `D→C→A` + unrelated `B` | All invalidated | **`5/5` dependents invalidated, `0/1` unrelated `B`** |

### 5.2 G.2.1 Prop Optimization Non-Regression & S/M/L/XL Stress

| Benchmark | G.1 Baseline | G.2.1 | G.2.2 |
|---|---:|---:|---:|
| 1,000 prop events @ 95% (40f) | `0.7454 ms` (`38,120` exec) | `0.0066 ms` (`451` exec) | `0.0218 ms` (`p50=0.0080 ms`, `451` exec) |
| G21-R02 10,000 prop events (fwd / rev / rnd) | `NOT_MEASURED` | `NOT_MEASURED` | `0.0634 ms (exec=2)` / `0.2112 ms (cpHit=20)` / `0.7442 ms` |
| G21-R02 20,000 prop events (fwd / rev / rnd) | `NOT_MEASURED` | `NOT_MEASURED` | `0.1146 ms (exec=4)` / `1.3454 ms (cpHit=20)` / `0.7794 ms` |
| Tier S (5 actors / 10 props / 60s, 30f) | `0.4780 ms` (`150` exec) | `0.2585 ms` (`5` exec) | `0.3685 ms` (`5` exec) |
| Tier M (20 actors / 40 props / 180s, 30f) | `0.5360 ms` (`590` exec) | `0.3876 ms` (`20` exec) | `0.4567 ms` (`20` exec) |
| Tier L (50 actors / 100 props / 600s, 30f) | `0.7451 ms` (`1,440` exec) | `0.2796 ms` (`48` exec) | `0.7318 ms` (`48` exec) |
| Tier XL (100 actors / 200 props / 1200s, 30f) | `0.8354 ms` (`2,879` exec) | `0.6821 ms` (`96` exec) | `0.8163 ms` (`96` exec) |

### 5.3 `ActorPerformanceMetrics` Hook Status
All previously unhooked G.1 counters are now wired and verified:
- `poseEvalCount` / `poseEvalNanos` → `ActorRuntimeController.TrackRuntime.applyRigProfile()`
- `pathSampleCount` / `pathSampleNanos` → `EntityClipSampler.applyActorRoute()`
- `relationEvalCount` / `relationEvalNanos` → `ActorRelationTimeResolver.resolveInto()`
- Invalidation reason breakdown (`invalidationByTrackEdit`, `invalidationByAssetChange`, `invalidationByPathChange`, `invalidationByRelationChange`, `invalidationByPropDefChange`, `invalidationByOther`) → `ActorTrackSampleCache`.

---

## 6. Full Build & Test Statistics

Command executed:
```powershell
.\gradlew.bat test build --rerun-tasks
```

- **Result**: `BUILD SUCCESSFUL in 2m 28s`
- **JUnit XML Tally**: `suites=566`, `total=3,879`, `passed=3,875`, `failures=0`, `errors=0`, `skipped=4` (the 4 pre-existing skipped external/FFmpeg integration tests; `+7` new test methods in `Phase28G22ActorCacheDependencyTest` vs G.2.1's `3,872`).

---

## 7. Open / Deferred Items & `MANUAL_REQUIRED` In-Game Checklist

### Deferred (Outside G.2.2)
- **G.2.3**: `ActorPropPreviewVisual.sync()` dirty-checking & `DisplayEntity` visibility lifecycle optimization.
- **G.3**: Long-running memory, checkpoint `issues` capping/deduplication, texture/model/world-switch resource lifecycle audit.

### `MANUAL_REQUIRED` — In-Game Verification Checklist
- [ ] **Edit isolation**: In a multi-actor scene, editing Actor A's keyframes/path/props updates A smoothly without causing flicker or re-evaluation glitches on unrelated actors.
- [ ] **Shared asset edit**: Editing a shared animation asset updates all actors using it; registering an unused animation asset causes no visual disturbance.
- [ ] **Cross-actor relations**: Moving/editing leader A updates `FOLLOW`, `MIRROR`, `LOOK_AT`, `PASS_OBJECT`, and 2-hop chained actors immediately; removing the relation cleanly decouples them.
- [ ] **Undo / Redo & project switch**: Undo/Redo, save/reopen, and switching projects leave zero stale props or poses.
- [ ] **Export & shaders**: Video export (and cancel-export → continue editing) matches timeline preview under Sodium + Iris + BSL.
