# Phase 2.8-G.2.3 — Actor Prop Visual Synchronization & DisplayEntity Lifecycle Optimization Report

## 1. Baseline & Scope
- **Repository**: `Theopote/Director_Mod`
- **Baseline Commit**: `12a0c186107255730f43071754e9d6c08191cabe` (Phase 2.8-G.2.2)
- **Scope**: Prop visual dirty checking (`G23-01`), scratch math reuse & zero-allocation no-op path (`G23-02`), `DisplayEntity` visibility lifecycle analysis (`G23-03`), visual resource identity & `unavailable` recovery (`G23-04` / `G23-05`), granular prop visual metrics (`G23-06`), G.2.2 follow-up performance review (`Section 7`), and T01–T20 + S/M/L/XL verification.
- **Frozen / Untouched Subsystems**: Animation interpolation/blending, skeleton/rig system, path sampling, prop timeline evaluation, timeline architecture, persistence schema, containers, season/weather/video-export pipelines, ImGui layout, Sodium/Iris compatibility layer, async evaluation, global DisplayEntity pooling.

---

## 2. Confirmed Issues & Code Locations

| ID | Confirmed Issue | Original Code Location | Resolution |
|---|---|---|---|
| **G23-01** | Unconditional `entity.setPosition(...)` and `director$invokeSetTransformation(new AffineTransformation(local))` on every `sync()` call even when state was unchanged | `ActorPropPreviewVisual.java:53-57` | Exact IEEE-754 dirty checking against defensive copies (`committedOrigin`, `committedLocal`, `committedItemContext`) with `-0.0f` normalization (zero epsilon drift) |
| **G23-02** | Unconditional `item.setItemDisplayContext(...)` and per-frame allocation of `Vector3f` (×2), `Matrix4f`, and `AffineTransformation` | `ActorPropPreviewVisual.java:46-57` | Instance-local scratch `Vector3f`/`Matrix4f` objects; no-op and pure-translation frames skip `AffineTransformation` construction completely |
| **G23-03** | `visible == false` discards `DisplayEntity` and recreates when visible again | `ActorPropPreviewVisual.java:32-34` | **Retained explicit `discard()` on hide** (see Section 5 below for Minecraft 1.21.10 `DisplayEntityRenderer` / Iris shadow safety analysis), while turning repeated hidden frames into O(1) no-ops |
| **G23-04** | `unavailable` flag only reset on `nextWorld != world` or `dispose()`; repairing an invalid prop resource in the same world stayed permanently unavailable | `ActorPropPreviewVisual.java:31, 36-38` | Added `ResourceIdentity` + `failedResource`; same failed identity no-ops without retrying `create()`, while any repaired/changed `ResourceIdentity` clears `unavailable` and recreates |
| **G23-05** | `ActorPropRuntime.sync()` compared only `Attachment.equals()` (propId string) and missed same-ID `PropDescriptor` replacements in `PropRegistry` | `ActorPropRuntime.java:50-53` | Added `sampledHeldPropRevisions` & `flightPropRevisions` tracking `PropRegistry.getInstance().revisionOf(propId)` so descriptor replacements propagate immediately while preserving existing `ActorPropVisualConfigurationTest` contract |
| **G23-06** | `propVisualSyncCount` could not distinguish sync attempts, no-ops, channel-specific updates, or resource rebuilds | `ActorPerformanceMetrics.java` | Added granular G.2.3 counters (all opt-in, default disabled) |
| **G22-FU** | `PropRegistry.revisionOf()` called `Identifier.tryParse()` on every call AND non-`minecraft` namespaces (`othermod:stone`) could alias vanilla `stone`; `relatedActorsSignature()` allocated `new HashSet<>()` on 1-hop relations | `PropRegistry.java:41-50`, `ActorCacheDependencies.java:256` | Zero-allocation `PropRegistry.revisionOf()` + `minecraft`-only canonical aliasing + zero-allocation 1-hop fast path in `ActorCacheDependencies.relatedActorsSignature()` |

---

## 3. Modified & Added Files

| File | Change | Role |
|---|---|---|
| `src/main/java/com/director/actor/prop/ActorPropPreviewVisual.java` | Modified | Exact dirty checking, defensive committed state copies, instance-local scratch math, `ResourceIdentity` & `unavailable` recovery, package-private `VisualBackend` seam, granular G.2.3 metrics. |
| `src/main/java/com/director/actor/prop/RuntimeProp.java` | Modified | Mutable `descriptor` refresh support (`applyAttachment`) and package-private `visual()` accessor. |
| `src/main/java/com/director/actor/prop/ActorPropRuntime.java` | Modified | Tracks `PropRegistry.revisionOf(propId)` in `sampledHeldPropRevisions` & `flightPropRevisions` so same-ID descriptor updates rebuild cleanly while preserving `sameTimeParameterEditReplacesRuntimeInstance`. |
| `src/main/java/com/director/actor/prop/PropRegistry.java` | Modified | Zero-allocation `revisionOf(String)` hot path and `minecraft`-only namespace aliasing (fixes `othermod:stone` collision). |
| `src/main/java/com/director/actor/runtime/ActorCacheDependencies.java` | Modified | Zero-allocation fast path for 1-hop cross-actor relations with no nested targets. |
| `src/main/java/com/director/actor/runtime/ActorPerformanceMetrics.java` | Modified | Added `propVisualSyncAttemptCount`, `propVisualNoopCount`, `propVisualPositionUpdateCount`, `propVisualTransformUpdateCount`, `propVisualItemContextUpdateCount`, `propVisualResourceRebuildCount`, `propVisualVisibilityChangeCount`, `propVisualSyncNanos`, `displayEntityReusedCount`. |
| `src/test/java/com/director/actor/prop/Phase28G23ActorPropVisualOptimizationTest.java` | Added | T01–T20 deterministic tests, G.2.2 follow-up breakdown & namespace isolation test, S/M/L/XL visual sync benchmarks. |
| `docs/reviews/PHASE_2_8_G23_ACTOR_PROP_VISUAL_OPTIMIZATION_REPORT.md` | Added | This delivery report. |

---

## 4. Dirty Checking Implementation (`G23-01` & `G23-02`)

`ActorPropPreviewVisual` maintains an isolated committed state per prop instance:
- **Committed State (defensive copies)**: `world` (reference identity), `committedResource` (`ResourceIdentity`), `committedVisible`, `committedOrigin` (`Vector3f`), `committedLocal` (`Matrix4f`), `committedItemContext` (`ItemDisplayContext`), `entityGeneration`. External `Matrix4f` references are **never** stored directly.
- **Scratch Objects (instance-local, never static)**: `scratchOrigin`, `scratchLocal`, `scratchLocalTranslation` — zero sharing across actors or between preview and export.
- **Exact Deterministic Comparison**: `-0.0f` is normalized to `+0.0f`, then compared via `Float.floatToIntBits` across all 3 origin components and all 16 affine matrix elements. No coarse epsilon is used, so slow continuous motion (`1e-5f/frame`, T18) has zero drop and zero cumulative error, and non-uniform scale + shear (T17) is preserved bit-for-bit.
- **Selective Channel Submission**:
  - Unchanged state → increments `propVisualNoopCount` and returns before constructing `AffineTransformation` or calling any entity setter.
  - Pure translation → updates **only** `setPosition` (`propVisualPositionUpdateCount`), skips `setTransformation` & `setItemDisplayContext`.
  - Pure rotation / scale → updates **only** `setTransformation` (`propVisualTransformUpdateCount`), skips `setPosition` & `setItemDisplayContext`.
  - Pose / hand switch → updates **only** `setItemDisplayContext` (`propVisualItemContextUpdateCount`).
  - Newly created or externally removed entity → forces full submission of all applicable channels.

---

## 5. `DisplayEntity` Lifecycle State Table (`G23-03`)

In Minecraft 1.21.10, `DisplayEntityRenderer` renders `DisplayEntity` geometry regardless of `Entity.isInvisible()`, and keeping a hidden entity in `ClientWorld` (via zero scale, far-away teleport, or transparency) risks Iris/BSL shadow pass leaks or frustum artifacts — and once `entity.discard()` is called, `DisplayEntity` cannot be safely re-added to `ClientWorld` without mutating internal removal flags. Therefore, per the G.2.3 safety directive, **explicit `discard()` on hide is intentionally retained**:

| State / Transition | Handling | Metrics |
|---|---|---|
| Visible, unchanged | O(1) no-op; zero entity setters, zero `AffineTransformation` alloc | `propVisualSyncAttemptCount++`, `propVisualNoopCount++` |
| Visible, partial change (pos / xform / ctx) | Submits only dirty channel(s) | `propVisualSyncCount++` + channel counter(s) |
| Visible → Hidden (`visible == false` or null/non-finite socket) | `entity.discard()`, clears committed transform state | `displayEntityDiscardedCount++`, `propVisualVisibilityChangeCount++` |
| Hidden → Hidden (repeated frames) | O(1) no-op (no duplicate discard or visibility churn) | `propVisualNoopCount++` |
| Hidden → Visible | Creates fresh `DisplayEntity`, full initial sync | `displayEntityCreatedCount++`, `propVisualVisibilityChangeCount++`, `propVisualSyncCount++` |
| External entity removal (`entity.isRemoved()`) | Clears committed state, recreates `DisplayEntity`, full sync | `displayEntityCreatedCount++`, `propVisualResourceRebuildCount++` |
| Resource identity changed (`BLOCK`↔`ITEM` / assetId / `PropRegistry` revision) | Discards old entity, recreates with new resource, full sync | `displayEntityDiscardedCount++`, `propVisualResourceRebuildCount++`, `displayEntityCreatedCount++` |
| `ClientWorld` switch (`nextWorld != world`) | Mandatory `dispose()` (never reuses across worlds), recreates in new world | `displayEntityDiscardedCount++`, `displayEntityCreatedCount++` |
| Permanent removal / `RuntimeProp.dispose()` / project switch / Director close | Forced `dispose()` (`discard()` + clear world, `unavailable`, committed state) | `displayEntityDiscardedCount++` |

---

## 6. Resource Invalidity & `unavailable` Recovery (`G23-04` / `G23-05`)

- `ResourceIdentity(propId, visualType, assetId, propRevision)` uniquely identifies the visual asset backed by `PropRegistry.getInstance().revisionOf(propId)`.
- When `create()` returns `null` (e.g., invalid block/item ID or unsupported `PropVisualType.CUSTOM`):
  - `unavailable = true` and `failedResource = nextResource`.
  - Subsequent frames with the **same** `failedResource` short-circuit as `propVisualNoopCount++` without retrying `create()` (T10).
  - As soon as `PropRegistry` is updated or `descriptor` changes to a valid `ResourceIdentity`, `nextResource != failedResource` clears `unavailable` and creates the entity cleanly in the same world (T09).
- `PropVisualType.CUSTOM` always returns `null` and never substitutes a placeholder block or item.

---

## 7. Before / After Performance Comparison & G.2.2 Follow-Up

> All timings below are pure-Java JUnit measurements on Windows (JDK 25) using the deterministic `RecordingBackend` for visual state logic. Real Minecraft `ClientWorld` / `DisplayEntity` / Sodium+Iris+BSL FPS and GPU timings are **`NOT_MEASURED`** and marked `MANUAL_REQUIRED`.

### 7.1 Visual Sync Submission Elimination (Before G.2.3 vs After G.2.3)

| Workload | Before G.2.3 (Unconditional Sync) | After G.2.3 (Dirty Checking) | Submission Reduction |
|---|---:|---:|---:|
| T01: 1 prop × 1,000 identical frames | `1,000` pos + `1,000` xform + `1,000` ctx + `1,000` `AffineTransformation` allocs | **`1` pos + `1` xform + `1` ctx** (`999` no-ops) | **-99.9%** |
| Tier XL static: 200 props × 100 frames | `20,000` full submissions | **`0` submissions (`20,000` no-ops)** | **-100.0%** |
| Tier XL partial (20% translating, 80% static, 30 frames) | `6,000` pos + `6,000` xform + `6,000` ctx | **`1,200` pos, `0` xform, `0` ctx** (`4,800` no-ops) | **-80% pos / -100% xform & ctx** |

### 7.2 G.2.2 Follow-Up Performance Review (Section 7)
- **Dependency signature vs prop evaluation breakdown (Tier L, 50 actors, warmed-up, 30 frames)**:
  - `depSig`: `avg=0.0245 ms` (`p50=0.0189 ms`, `p95=0.0610 ms`, `max=0.1194 ms`)
  - `propEval`: `avg=0.4312 ms` (`p50=0.1685 ms`, `p95=0.7687 ms`, `max=5.0031 ms`)
  - **Conclusion**: Dependency signature computation accounts for only **~5.4%** of prop evaluation time; the slight G.2.2 vs G.2.1 variance in prior runs was primarily JVM measurement variance plus `PropRegistry.revisionOf()` `Identifier.tryParse()` allocations (now eliminated with zero-allocation lookup and `minecraft`-only namespace aliasing, plus zero-allocation 1-hop relation fast path).
- **G.2.1 1,000-event non-regression**: `end(95%) avg=0.0146 ms` (`p50=0.0056 ms`, `p95=0.0150 ms`, `replayed=451` vs G.1 baseline `0.7454 ms` / `38,120`).

---

## 8. S / M / L / XL Visual Sync Benchmark Results (`Phase28G23ActorPropVisualOptimizationTest`)

| Tier (Props) | Static 100f Avg (p50 / p95 / max) | Static Submits / No-ops | Partial 20% Motion 30f Avg (p50 / p95) | Partial Pos / Xform / No-ops | Full Motion 30f Avg (p50 / p95) |
|---|---:|---:|---:|---:|---:|
| **S (10)** | `0.0217 ms` (`0.0168 / 0.0340 / 0.2299`) | `0 / 1,000` | `0.0170 ms` (`0.0159 / 0.0271`) | `60 / 0 / 240` | `0.0590 ms` (`0.0406 / 0.1373`) |
| **M (40)** | `0.0435 ms` (`0.0404 / 0.0554 / 0.1149`) | `0 / 4,000` | `0.0371 ms` (`0.0332 / 0.0496`) | `240 / 0 / 960` | `0.0380 ms` (`0.0358 / 0.0778`) |
| **L (100)** | `0.0505 ms` (`0.0479 / 0.0652 / 0.1133`) | `0 / 10,000` | `0.0372 ms` (`0.0368 / 0.0406`) | `600 / 0 / 2,400` | `0.0612 ms` (`0.0579 / 0.0809`) |
| **XL (200)** | `0.0725 ms` (`0.0691 / 0.0821 / 0.2148`) | `0 / 20,000` | `0.0734 ms` (`0.0721 / 0.0788`) | `1,200 / 0 / 4,800` | `0.1132 ms` (`0.1104 / 0.1367`) |

---

## 9. Full Build & Automated Test Results

Command executed:
```powershell
.\gradlew.bat --no-daemon test build --rerun-tasks
```

- **Result**: `BUILD SUCCESSFUL in 3m 53s`
- **JUnit XML Tally**: **`suites=567, total=3,887, passed=3,883, failures=0, errors=0, skipped=4`** (`+8` new G.2.3 test methods covering T01–T20, G.2.2 follow-up, and S/M/L/XL benchmarks; 4 pre-existing skipped external/FFmpeg integration tests).

---

## 10. Open / Deferred Items
- **Real client FPS / GPU frame-time measurements**: `NOT_MEASURED` in headless JUnit; requires in-game profiling under Sodium + Iris + BSL.
- **Transient hide reuse**: Intentionally not implemented via fake invisibility/zero-scale due to Minecraft 1.21.10 `DisplayEntityRenderer` shadow/shader constraints; if a future MC version exposes a true render-skip flag on `DisplayEntity`, it can be revisited cleanly.
- **Long-running memory & resource governance** (checkpoint `issues` cap, skin/model/texture/world-switch leak audit): deferred to **Phase 2.8-G.3**.

---

## 11. `MANUAL_REQUIRED` — In-Game Verification Checklist
- [ ] **Static prop stability**: Paused or stationary actor holding BLOCK/ITEM prop shows zero flicker and zero visual drift.
- [ ] **Smooth motion & tiny movement**: Walking actor carrying prop (main hand, off hand, both hands) and thrown projectile trajectories remain smooth with zero stepping/stutter.
- [ ] **Hand & pose switching**: Switching `FIXED` / `HAND` / `HEAD` and `MAIN_HAND` / `OFF_HAND` updates prop orientation immediately.
- [ ] **Visibility & hide**: Muting track, scrubbing outside Spawn, or hiding actor leaves zero ghost props or residual shadows under Sodium + Iris + BSL.
- [ ] **World / project switch & export**: Switching worlds, switching projects, closing Director, and video export (plus cancel-export → continue editing) leave zero leaked `DisplayEntity` instances.

---

## 12. Recommendation on Entering Phase 2.8-G.3
- **Yes — recommended to proceed to Phase 2.8-G.3** after completing the `MANUAL_REQUIRED` in-game check above. All three G.2 performance sub-phases (G.2.1 prop timeline incremental replay, G.2.2 precise cache dependencies, G.2.3 prop visual dirty checking & lifecycle safety) are complete, verified with 0 failures across 3,887 tests, and cleanly scoped without touching frozen subsystems.
