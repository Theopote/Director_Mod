# Phase 2.8-G.2.1 — Actor Prop Timeline Evaluation Optimization Report

- **Repository**: `Theopote/Director_Mod`
- **Baseline Commit**: `f176194879d83a5893206a3cd242774d85eb85a0` (Phase 2.8-G.1)
- **Scope**: Prop timeline history compilation, per-Spawn incremental forward replay, sparse immutable checkpoints, isolated historical queries, opt-in metrics, determinism differential verification, and benchmark comparison.
- **Frozen / Untouched Subsystems**: Global cache dependency graph (deferred to G.2.2), `DisplayEntity` pooling / visual sync (deferred to G.2.3), custom actor models, container animations, season/weather rendering, video export pipeline, timeline persistence schema, threading model, and UI layout.

---

## 1. Modified & Added Files

| File | Change | Role |
|---|---|---|
| `src/main/java/com/director/actor/prop/ActorPropTimelineSampler.java` | Modified | Spawn-indexed `CompiledPropTimeline`, incremental 5s horizon compilation, per-Spawn incremental `Replay` + sparse immutable `Checkpoint`s, isolated `historicalHeldAt()`, re-entrancy-safe `sampleTransforms()` snapshots, bounded thread-local cache. |
| `src/main/java/com/director/actor/runtime/ActorPerformanceMetrics.java` | Modified | Added G.2.1 opt-in prop evaluation counters (`propCompileCount`, `propEventsCompiledCount`, `propSpawnIndexRebuildCount`, `propFullRebuildCount`, `propIncrementalAdvanceCount`, `propCheckpointHits`, `propHistoricalQueryCount`, `propEventsExecutedCount`, `propCacheInvalidations`); synced `propEventsReplayedCount` to actual delta executed events. |
| `src/test/java/com/director/actor/prop/Phase28G21PropTimelineOptimizationTest.java` | Added | 8 test methods covering all 17 G.2.1 correctness scenarios, pure full-replay reference differential equivalence, 1,000-event incremental replay reduction, and warmed-up 2-round access pattern benchmarks. |
| `docs/reviews/PHASE_2_8_G21_ACTOR_PROP_EVALUATION_OPTIMIZATION_REPORT.md` | Added | This delivery report. |

---

## 2. Before / After Call Chain

### Before (G.1 Baseline `f1761948`)
1. `sampleTransforms(track, time, ...)` / `heldAt(track, time)` called `compiled(track, time)` which compiled `[0, horizon]` into a single flat `List<Event>`.
2. On every frame, `eventsInCurrentPresence(track, time, compiled.events)` linearly scanned all compiled events and called `track.findSpawnClipAt(event.time)` for each event to filter to the active `EntitySpawnClip`.
3. Every frame allocated `new Replay()` and executed every event from `cursor = 0` up to `time` — causing `O(N)` replay per frame (`38,120` event executions across 40 frames at 95% of a 1,000-event timeline).

### After (G.2.1)
1. `compiledTimeline(track, time, measure)` validates `Epoch` (track `samplingRevision`, `AnimationAssetLibrary.revision()`, `AnimationLibrary.revision()`, `PropRegistry.revision()`, `ActorPathLibraryManager.geometryRevision()`, `ActorEventSources.clockStyle(track)`).
   - **Cache hit within horizon (`time <= compiledTo`)**: zero compilation, zero re-indexing.
   - **Horizon extension (`time > compiledTo`)**: compiles **only** `(compiledTo, nextHorizon]` via `compileEventsRange(track, compiledTo, nextHorizon, true)` and appends delta events to per-Spawn timelines without clearing existing `liveReplay` or `checkpoints`.
   - **Epoch mismatch**: rebuilds `CompiledPropTimeline` cleanly and increments `propCacheInvalidations` / `propSpawnIndexRebuildCount`.
2. `compiled.timelineFor(track, time)` resolves the owning `SpawnTimeline` directly via `IdentityHashMap<EntitySpawnClip, SpawnTimeline>` (or `unbound` only when no Spawn owns `time` and `track.getActorRef() == null`).
3. `advanceLive(spawnTimeline, time, measure)`:
   - **Forward / same time (`time >= liveReplay.time`)**: advances `liveReplay` incrementally from `cursor` to `upperBound(events, time)`, executing only newly crossed events (`O(delta)`), recording sparse checkpoints every `CHECKPOINT_STRIDE = 32` events at complete timestamp boundaries.
   - **Reverse scrub (`time < liveReplay.time`)**: binary-searches `spawnTimeline.checkpoints` for the latest checkpoint `<= time`, restores immutable checkpoint state (`held`, active in-flight `thrown`, `issues`, `cursor`), and advances only the small remainder `[cp.cursor, upperBound(time))` (`<= 32` events typically). Falls back to full reset (`cursor = 0`) only if no checkpoint precedes `time`.

---

## 3. Correctness Invariants & Isolation Guarantees

### 3.1 Spawn Isolation
- Each `EntitySpawnClip` owns an independent `SpawnTimeline` (its own `events`, `liveReplay`, and `checkpoints`) keyed by `IdentityHashMap<EntitySpawnClip, SpawnTimeline>`.
- `indexEvents()` always resolves `EntitySpawnClip owner = track.findSpawnClipAt(event.time)` first; an event enters `unbound` **only** when `owner == null && track.getActorRef() == null`. This preserves exact parity with the G.1 `eventsInCurrentPresence` contract for both bound tracks (`actorRef != null`) and unbound unit-test tracks (`actorRef == null`) with or without `EntitySpawnClip`s.
- Switching between Spawn A and Spawn B never leaks held props, thrown projectiles, or diagnostics across Spawns, and never triggers a full rebuild on either Spawn.

### 3.2 Simultaneous Events & Checkpoint Boundary Safety
- Event sorting preserves G.1 deterministic tie-breaking: `time` → type priority (`ATTACH_PROP` < `SWITCH_PROP` < `DETACH_PROP` < `THROW_PROP`) → event `id`.
- Checkpoints are recorded **only** when `cursor == events.size() || events.get(cursor).time > event.time` so simultaneous events at the same timestamp are never split across a checkpoint boundary.
- Checkpoints store immutable copies of `held`, active in-flight `thrown` (filtered to `cpTime - t.event.time < flightTime`), and `issues`.

### 3.3 Historical Query & Re-entrancy Isolation
- `historicalHeldAt(track, time)` allocates a fresh local `Replay`, performs a read-only binary search on `spawnTimeline.checkpoints`, and advances the local `Replay` without touching `spawnTimeline.liveReplay` or mutating `checkpoints`.
- `sampleTransforms()` snapshots immutable copies of `held`, `issues`, and `thrown` **before** invoking `launchTransform.resolve(...)`, so nested `historicalHeldAt()` callbacks during throw launch-transform resolution cannot observe or mutate live replay state.

### 3.4 Cache Capacity & Lifecycle
- `CACHE` remains a `ThreadLocal<Map<ActorTrack, CompiledPropTimeline>>` backed by `WeakHashMap` with a hard cap `MAX_CACHED_TRACKS = 256` (evicting on insert when full) plus `clearThreadCache()` for deterministic tests and lifecycle cleanup.
- Per-Spawn checkpoints are bounded by `MAX_CHECKPOINTS_PER_SPAWN = 256` (`CHECKPOINT_STRIDE = 32`, covering up to 8,192 events per Spawn with O(1) bounded memory).

---

## 4. Performance Metrics & Transparency

`ActorPerformanceMetrics` remains **disabled by default** (`enabled = false`, zero overhead in production).

| Counter | Semantics in G.2.1 | Hook Status |
|---|---|---|
| `propCompileCount` | Number of event range compilations (initial + 5s horizon extensions) | Hooked |
| `propEventsCompiledCount` | Total prop events compiled across initial + delta ranges | Hooked |
| `propSpawnIndexRebuildCount` | Full `CompiledPropTimeline` index builds (cold start or Epoch invalidation) | Hooked |
| `propHistoryRebuildCount` | Total prop evaluation entries (`heldAt` / `sampleTransforms`) | Hooked |
| `propIncrementalAdvanceCount` | Live forward/same-time incremental advances (`time >= liveReplay.time`) | Hooked |
| `propFullRebuildCount` | True full replays from `cursor = 0` (when no checkpoint precedes target time) | Hooked |
| `propCheckpointHits` | Checkpoint restores (reverse scrubs and historical queries) | Hooked |
| `propHistoricalQueryCount` | `historicalHeldAt()` calls | Hooked |
| `propEventsExecutedCount` / `propEventsReplayedCount` | **Actual delta events executed** (`end - startCursor`), never cumulative `cursor` | Hooked |
| `propCacheInvalidations` | `CompiledPropTimeline` Epoch mismatches replacing a cached entry | Hooked |
| `poseEvalCount`, `pathSampleCount`, `relationEvalCount` | Declared for G.2.2 / G.3 runtime hooks | **Unhooked (`NOT_MEASURED` in G.2.1)** |

---

## 5. Determinism & Regression Verification

`Phase28G21PropTimelineOptimizationTest` validates all 17 G.2.1 correctness scenarios, including differential comparison against a test-only pure full-replay reference (`ReferenceFullReplay`):
1. Forward continuous playback (held + in-flight projectile parity)
2. Same-frame repeat sampling (0 extra events executed)
3. Reverse scrub & random jumps across 120-event timeline (exact parity with `ReferenceFullReplay`)
4. Multi-Spawn isolation (`Spawn A` / `Spawn B` + gap between Spawns)
5. Simultaneous events at identical timestamp (`ATTACH -> SWITCH -> THROW` ordering + checkpoint boundary safety)
6. Looping animation markers across 5s horizon + shared `AnimationAsset` mutation invalidation
7. Mid-flight reverse scrub restoring active projectile + `historicalHeldAt()` non-interference (including nested inside `sampleTransforms` callback)
8. Early event edit via `ActorClipPropertyEditSession`, Undo, and Redo
9. Invalid prop diagnostics (`PROP_EMPTY_SLOT`) parity
10. Bounded cache verification (`300` tracks sampled → `threadCacheSize() <= 256`)
11. 1,000-event continuous forward playback (`40` frames at 95%): `propEventsExecutedCount <= 5`, `propIncrementalAdvanceCount == 40`, `propFullRebuildCount == 0`.

> Note: During full-suite regression testing, existing tests (`PropRegistryAndHoldDefaultsTest`, `AnimationPackAndPropBoneTest`, `ActorAuditEventRegressionTest`) caught an edge case where an unbound `ActorTrack` (`actorRef == null`) still contained `EntitySpawnClip`s. Fixing `CompiledPropTimeline.indexEvents()` to always index by `findSpawnClipAt(event.time)` first resolved all 3 tests cleanly.

---

## 6. Benchmark Comparison: G.1 Baseline vs G.2.1

> All measurements below are pure-Java JUnit benchmarks on Windows (JDK 25). Real Minecraft client FPS, GPU frame time, and Sodium+Iris+BSL frame pacing are **`NOT_MEASURED`** in headless tests and require manual in-game verification.

### 6.1 Prop History Scaling (`Phase28G1ActorPerformanceAuditBenchmarkTest`, 600s single Spawn, 40 frames per window)

| Events | Position | G.1 Baseline Avg | G.2.1 Avg | Time Change | G.1 Replayed (40f) | G.2.1 Executed (40f) | Event Reduction |
|---:|---|---:|---:|---:|---:|---:|---:|
| 10 | end (95%) | `0.0374 ms` | `0.0014 ms` | **-96.3%** | `400` | `4` | **-99.0%** |
| 100 | end (95%) | `0.0769 ms` | `0.0018 ms` | **-97.7%** | `3,840` | `45` | **-98.8%** |
| 500 | end (95%) | `0.1868 ms` | `0.0037 ms` | **-98.0%** | `19,080` | `226` | **-98.8%** |
| **1,000** | **end (95%)** | **`0.7454 ms`** (`p50=0.7931`, `p95=0.9860`, `max=1.0593`) | **`0.0066 ms`** (`p50=0.0034`, `p95=0.0158`, `max=0.1125`) | **-99.1%** | **`38,120`** | **`451`** *(450 on 300s→570s jump + 1 on 39 frames)* | **-98.8%** |

*(G.2.1 targets: `>= 90%` reduction in replayed events and `>= 50%` reduction in end-of-timeline avg time — both exceeded by a wide margin.)*

### 6.2 S / M / L / XL Pure-Java Stress Tiers (`Phase28G1ActorPerformanceAuditBenchmarkTest`, 30 frames)

| Tier | G.1 Avg | G.2.1 Avg | Time Change | G.1 Replayed | G.2.1 Executed | Event Reduction |
|---|---:|---:|---:|---:|---:|---:|
| S (5 actors / 10 props / 60s) | `0.4780 ms` | `0.2585 ms` | **-45.9%** | `150` | `5` | **-96.7%** |
| M (20 actors / 40 props / 180s) | `0.5360 ms` | `0.3876 ms` | **-27.7%** | `590` | `20` | **-96.6%** |
| L (50 actors / 100 props / 600s) | `0.7451 ms` | `0.2796 ms` | **-62.5%** | `1,440` | `48` | **-96.7%** |
| XL (100 actors / 200 props / 1200s) | `0.8354 ms` | `0.6821 ms` | **-18.4%** | `2,879` | `96` | **-96.7%** |

### 6.3 Warmed-Up 2-Round Access Pattern Breakdown (`Phase28G21PropTimelineOptimizationTest`, 1,000 events / 600s)

| Pattern (40 frames) | Round 1 Avg (p50 / p95 / max) | Round 2 Avg (p50 / p95 / max) | `inc` | `full` | `cpHit` | `histQ` | `exec` |
|---|---|---|---:|---:|---:|---:|---:|
| `steady-forward@95%` | `0.0142ms` (`0.0091 / 0.0268 / 0.0843`) | `0.0091ms` (`0.0048 / 0.0311 / 0.0408`) | `40` | `0` | `0` | `0` | `0` |
| `reverse-scrub (570s→30s)` | `0.0219ms` (`0.0194 / 0.0430 / 0.0679`) | `0.0135ms` (`0.0126 / 0.0206 / 0.0527`) | `0` | `0` | `40` | `0` | `633` |
| `random-jump (0..600s)` | `0.1087ms` (`0.0376 / 0.3845 / 0.5358`) | `0.1293ms` (`0.0379 / 0.4339 / 0.8545`) | `19` | `1–2` | `19–20` | `0` | `6,796–7,029` |
| `forward + historical` | `0.0220ms` (`0.0158 / 0.0483 / 0.1062`) | `0.0262ms` (`0.0256 / 0.0507 / 0.1209`) | `40` | `0` | `40` | `40` | `399` |
| `cross-spawn-switch` (2×200) | `0.0083ms` (`0.0067 / 0.0219 / 0.0256`) | — | `40` | `0` | `0` | `0` | `0` |

---

## 7. Full Build & Test Results

Command executed:
```powershell
.\gradlew.bat test build --rerun-tasks
```

- **Result**: `BUILD SUCCESSFUL in 2m 41s`
- **JUnit XML Tally**: `suites=565`, `total=3,872`, `passed=3,868`, `failures=0`, `errors=0`, `skipped=4` (the 4 pre-existing skipped external/FFmpeg integration tests; `+8` new G.2.1 test methods vs G.1's `3,864`).

---

## 8. Deferred Items & `MANUAL_REQUIRED` In-Game Acceptance Checklist

### Deferred (Strictly Outside G.2.1)
- **G.2.2**: Per-actor cache invalidation dependency graph (shared `AnimationAsset`, `FOLLOW`/`MIRROR`/`PASS_OBJECT` cross-actor dependencies).
- **G.2.3**: `ActorPropPreviewVisual.sync()` dirty-checking & `DisplayEntity` visibility lifecycle optimization.
- **G.3**: Long-running memory, texture, model, and world-switch resource lifecycle audit.

### `MANUAL_REQUIRED` — In-Game Verification Checklist
- [ ] **Continuous playback**: Actor with multiple prop attach/switch/detach/throw events displays exact props with zero flicker.
- [ ] **Reverse scrub & random jump**: Dragging timeline backward across throw/switch/attach events restores held prop and mid-flight projectile accurately.
- [ ] **Multi-Spawn isolation**: Actor with 2+ `EntitySpawnClip`s does not carry held props from Spawn 1 into Spawn 2.
- [ ] **Early edit + Undo/Redo**: Editing an earlier prop event immediately updates downstream playback state; Undo/Redo restores cleanly.
- [ ] **Export & shaders**: Video export with Sodium + Iris + BSL produces identical prop visuals and trajectories without state drift.
