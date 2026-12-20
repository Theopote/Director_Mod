# Phase 2.6.5.3-B.2-A — Block Animation Sampling Determinism

**Date:** 2026-12-20  
**Baseline:** `c5479d8c2d88319ddcf56d3ffc40f1c6dd599bf0`  
**Scope:** B.2.1 time sampling / interpolation + B.2.2 base state & transform accumulation  
**Out of scope:** B.2.3–B.2.8, container R3, UI / camera / FFmpeg / project format

## 1. Verdict

Geometry evaluation for per-block and whole-container clips is already a **pure function of timeline seconds + config + seeded RNG**. No evidence that animation sampling accumulates transforms across frames or writes into `BlockStore`.

This round: audit + minimal finite-time guards + determinism regression tests. No animation-engine rewrite.

## 2. Architecture (real classes)

```text
TimelineModel (double currentTime seconds; float getCurrentTime())
  ├─ PREVIEW play: UIPlaybackBridge → PlaybackOrchestrator.tick
  │                 → TimelineClipBlockController.update
  ├─ SEEK/SCRUB: PlaybackCommandsImpl.seek / TimelinePlayheadMarkerController
  │                 → TimelineClipBlockController.update (PREVIEW context)
  └─ EXPORT: VideoRenderPipeline.prepareExportFrame
               → TimelineSamplingContext.EXPORT
               → TimelinePlaybackSampler.bindPlayheadOrThrow
               → driveWorldAtBoundPlayhead → TimelineClipBlockController.update

TimelineClipBlockController
  → WholeContainerAnimation.sample
    OR PerBlockAnimationTiming + BlockAnimationEngine.sample|samplePreview
  → BlockAnimationSnapshot
  → BlockVisualStateManager / BlockAnimationRenderer (draws overrideSnapshot; no re-sample)
```

| Role | Class | Path |
|---|---|---|
| Clock | `TimelineModel` | `timeline/model/TimelineModel.java` |
| Preview driver | `PlaybackOrchestrator` | `ui/timeline/playback/PlaybackOrchestrator.java` |
| Export/offline | `TimelinePlaybackSampler` | `timeline/playback/TimelinePlaybackSampler.java` |
| Block clips | `TimelineClipBlockController` | `timeline/playback/block/TimelineClipBlockController.java` |
| Per-block eval | `BlockAnimationEngine` | `core/animation/BlockAnimationEngine.java` |
| Whole-container | `WholeContainerAnimation` | `core/animation/WholeContainerAnimation.java` |
| Pose carrier | `BlockAnimationSnapshot` | `core/animation/BlockAnimationSnapshot.java` |

`ContainerAnimationController` is UI preset editing only — not on the sample path.

## 3. Time sources & units

| Layer | Unit |
|---|---|
| `TimelineModel.currentTime` | seconds (`double`) |
| Block / whole-container sample `now`/`time` | seconds (`float` from `getCurrentTime()`) |
| Clip / block windows | seconds |
| Progress | `(now - start) / (end - start)` ∈ [0,1] then easing |
| Game tick / `world.getTime` | **not** used for block pose |
| Export grid | `(float)(start + index / (double) fps)` |

Zero-duration: per-block `blockEnd <= blockStart` snaps; whole-container `end <= start` → stationary.  
Pause: time does not advance; controller may reuse last render entries (no incremental transform).  
Reverse transport: not supported; EXIT uses `1 - tEased` as **phase math**, not playback reverse.

## 4. Animation state ownership

| State | Owner | Mutated by sample? |
|---|---|---|
| Container geometry / `BlockStore` | Container persistence | **No** (read-only via render resolve) |
| Authored `ClipAnimationConfig` | Timeline clip | **No** (params copied to ThreadLocal) |
| `BlockAnimationSnapshot` | Per sample frame | Fresh each call |
| ONE_SHOT effect gates | `BlockAnimationEngine.EffectRuntimeGate` | Yes when `emitEffects=true` (pose path uses `samplePreview`) |
| Controller caches | `TimelineClipBlockController` | Cache of last pose; invalidated by time/config |

**Stateful by design (do not “purify”):** particle one-shot gates. Pose sampling for scrub/export uses `samplePreview` / EXPORT (`allowsParticles=false`).

## 5. Confirmed findings & fixes

| ID | Finding | Action |
|---|---|---|
| DIR-051-01 | Non-finite `now`/`time`/`clip` inputs could reach progress math; `EasingFunction.apply` did not sanitize NaN (`Math.max`/`min` leave NaN) | **Fixed** — finite guards in `BlockAnimationEngine.sample`, `WholeContainerAnimation.sample`, `EasingFunction.apply` |
| DIR-051-01 | Seek uses partial PREVIEW `update()`; export uses EXPORT + `driveFullWorldSample` | **Recorded** as B2-DEBT-01 (no rewire this round) |
| DIR-051-01 | Play accumulates `double`; samples via `float getCurrentTime()` | **Recorded** as B2-DEBT-02; TimelineModel already rejects non-finite playhead |
| DIR-051-02 | Transform accumulation / BlockStore pollution | **Not found** — fresh matrices, ThreadLocal params cleared, store read-only |
| DIR-051-03 | Cross-entry pose determinism tests | **Added** `BlockAnimationSamplingDeterminismTest` |

## 6. Files changed

| File | Why |
|---|---|
| `BlockAnimationEngine.java` | Finite clip/`now` guard |
| `WholeContainerAnimation.java` | Finite clip/`time` guard |
| `EasingFunction.java` | Non-finite progress → 0 |
| `BlockAnimationSamplingDeterminismTest.java` | Repeat / seek / rewind / boundaries / zero / non-finite / delay / no param mutation / no accum |
| This review | Delivery |

## 7. Tests & build

```text
gradlew.bat test build --rerun-tasks
BUILD SUCCESSFUL in 49s
9 actionable tasks: 9 executed
```

JUnit aggregate (all `build/test-results/test/*.xml`): **2673** tests, **0** failures, **0** errors, **3** skipped.

New suite `BlockAnimationSamplingDeterminismTest` (10 methods) covers production evaluators `BlockAnimationEngine.samplePreview` and `WholeContainerAnimation.sample` (not a reimplemented formula).

## 8. B.1 debt (unchanged this round)

| ID | Item |
|---|---|
| B1-DEBT-01 | `hasUsableSnapshot` does not require non-null `BlockState` |
| B1-DEBT-02 | Partial geometry commit then throw may leave unbound dimension |
| B1-DEBT-03 | Orphan heal before capacity limit |
| B1-DEBT-04 | Live-world intake exception coverage |

## 9. Open issues / next

| ID | Item | Suggest |
|---|---|---|
| B2-DEBT-01 | Seek/scrub vs export subsystem order | B.2.6 or shared sampler helper |
| B2-DEBT-02 | float vs double playhead edge cases | Measure with equality tests at production entry |
| B.2.3+ | Clip stacking, RNG hardening, cache, perf | Later phases |

## 10. Device acceptance checklist

1. Open a project with FADE_IN / ASSEMBLE / whole-container TRANSFORM clips.  
2. Play from 0 to a mid-clip time; note pose.  
3. Scrub directly to the same time — pose should match.  
4. Scrub past the clip then back — pose should match.  
5. Pause and re-render — pose should not drift.  
6. Export a short range covering that time — pose should match preview (particles may differ).  
7. Confirm hidden-container base blocks are unchanged after scrubbing animations.

## 11. Stop

B.2-A complete. Await review before B.2.3+.
