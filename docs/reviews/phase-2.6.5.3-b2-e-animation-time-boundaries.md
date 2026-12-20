# Phase 2.6.5.3-B.2-E — Animation Time Boundaries, Zero-Duration & Terminal States

**Date:** 2026-12-20  
**Baseline HEAD (task reference):** `8a42a41637ed8ebc82f20d6e328b7eb95b53cf23`  
**Workspace HEAD at start of B.2-E work:** `6862aba909f3db10d2e7aed03058468d816d5774`  
**Scope:** DIR-055-01…07 only. No B.2-F / B.2-G / B.2-H / B.3 / B.4. No handoff rewrite. No UI parameters.

## 1. Verdict

Audit-first pass: most boundary contracts were already correct on the production sampling path. One confirmed terminal-state defect was fixed (INSTANT ENTER never set `animationFinished`). Documentation for snapshot finished-flag semantics, easing overshoot, and `WholeContainerAnimation.window` finite guards was aligned with runtime behavior.

B.2-D device acceptance and large-container performance samples are recorded as debt for B.2-H; they do not block B.2-E.

## 2. Call chain audited

```text
TimelineModel / TimelineTrack.findClipAtTime (half-open)
  → TimelineClip.containsTime (closed) / clip start-end
  → TimelineClipBlockController.calculateVisibleBlocksInternal
  → PerBlockAnimationTiming.layout / window
  → BlockAnimationEngine.sample[Preview]
       → raw progress → EasingFunction.apply → transformer / alpha
       → BlockAnimationSnapshot (visible, finished, transform)
  → WholeContainerAnimation.sample / window (parallel whole-container path)
  → TimelineSamplingContext PREVIEW | EXPORT | HEADLESS
```

Intervals kept distinct (not collapsed into one open/closed rule):

| Layer | Contract |
|---|---|
| A. Clip selection | `containsTime`: closed `[start, end]` |
| B. Track lookup | `findClipAtTime`: half-open `[start, end)` (zero-length special-case) |
| C. Animation sample | active while `start ≤ t < end`; terminal at `t ≥ end` |
| D. Zero window | `end ≤ start` → snap to terminal at `t ≥ start` |
| E. Persistent after end | ENTER keep / EXIT hide; membership sets settled |
| F. One-shot events | gated separately; not forced into pure geometry |

## 3. DIR-055 outcomes

| ID | Result | Evidence / action |
|---|---|---|
| DIR-055-01 | **PASS** | ENTER/EXIT/`nextDown`/`nextUp`/seek contracts covered by `AnimationTimeBoundaryTest`; dual interval rules retained |
| DIR-055-02 | **FIXED** (+ **PASS** policy) | True zero via `AnimationMode.INSTANT` / whole `Effect.INSTANT`. `setDuration(0)` remains clamped (`0.0001` / `0.05`). Clip `MINIMUM_LENGTH=0.05` retained. INSTANT ENTER now sets `animationFinished` |
| DIR-055-03 | **PASS** / **FIXED** | ENTER terminal drops transform (`null` identity), alpha=1, finished; EXIT stays hidden across seek/rewind; controller settled membership documented. INSTANT finished flag fixed |
| DIR-055-04 | **PASS** | Adjacent different containers at 4.999 / 5 / 5.001 / 10; cross-track independent binds; uniqueness not relaxed |
| DIR-055-05 | **PASS** | Long timeline + short duration keeps ordered local progress; illegal NaN/Inf sanitized without mutating authored clips |
| DIR-055-06 | **PASS** (docs) | All easings finite at 0/1; Back overshoot preserved (no clamp); class javadoc + i18n tooltips corrected |
| DIR-055-07 | **PASS** | PREVIEW vs EXPORT geometry parity on engine/whole samples at boundaries; particles remain context-sensitive (debt) |

## 4. Confirmed defects & locations

| Defect | Location | Fix |
|---|---|---|
| INSTANT ENTER after trigger left `animationFinished=false` while EXIT INSTANT and zero-window branch set it | `BlockAnimationEngine` INSTANT ENTER branch | Set `animationFinished=true` when `now >= blockStartTime` |
| Snapshot javadoc claimed `t==end` ⇒ finished=false | `BlockAnimationSnapshot` | Corrected to production: `now >= end` ⇒ finished |
| Easing javadoc / tooltip claimed Y always in `[0,1]` | `EasingFunction`, `en_us.json`, `zh_cn.json` | Document allowed Back/Elastic overshoot |
| `WholeContainerAnimation.window` lacked finite guards used by `sample` | `WholeContainerAnimation.window` | Mirror sample sanitization (B2-DEBT-04) |

No Section Handoff / ContainerVisibilityService rewrite.

## 5. Time-boundary state contract

| Time | ENTER (build) | EXIT (demolish) |
|---|---|---|
| `t < start` | Hidden / not built | Original / fully visible |
| `t == start` | Initial (progress 0) | Initial (progress 0) |
| `start < t < end` | Interpolated | Interpolated |
| `t == end` | Complete (finished, identity transform) | Demolished (hidden, finished) |
| `t > end` | Hold complete | Hold demolished |

Independent overlays (post-fade, track hide, camera occlusion fade) are **not** part of this base contract.

## 6. Zero-duration policy

| Layer | Policy |
|---|---|
| `TimelineClip` | Rejects zero length via `MINIMUM_LENGTH` (0.05s) — retained |
| `ClipAnimationConfig.setDuration` | Clamps to ≥ `0.0001` (per-block) / `0.05` (whole) — retained |
| True zero sampling | `AnimationMode.INSTANT` or whole `Effect.INSTANT` → zero window snap |
| ENTER zero | Before trigger: hidden; at/after: complete built + finished |
| EXIT zero | Before trigger: original; at/after: demolished + finished |
| Illegal times | Non-finite → safe fallback; no silent rewrite of project data |

## 7. ENTER / EXIT terminal contract

- ENTER terminal: visible, alpha=1, raw/eased=1, finished=true, temporary matrix cleared (`null`).
- EXIT terminal: not visible, finished=true, no ghost via membership empty after effective end for demolition.
- Permanent user transforms ≠ temporary animation pose.
- Post-fade / occlusion opacity may continue after base terminal.

## 8. Files changed

| File | Why |
|---|---|
| `BlockAnimationEngine.java` | INSTANT ENTER sets `animationFinished` |
| `BlockAnimationSnapshot.java` | Accurate finished-flag docs |
| `EasingFunction.java` | Overshoot documentation |
| `WholeContainerAnimation.java` | Finite guards on `window()` |
| `en_us.json` / `zh_cn.json` | Easing tooltip accuracy |
| `AnimationTimeBoundaryTest.java` | DIR-055 production-path coverage |
| This review | Delivery |

## 9. Automated tests

Suite: `com.director.core.animation.AnimationTimeBoundaryTest` (**20** methods).

Covers: ENTER/EXIT boundaries, INSTANT true zero, duration clamp policy, ultra-short, illegal time, long+short precision, whole/per-block terminals, last sequence block, adjacent + cross-track, seek/rewind, PREVIEW/EXPORT geometry, easing endpoints/overshoot, locked-track purity note.

B.2-D suite `RandomSequenceReproducibilityTest` retained (regression via full build).

## 10. Build

```text
gradlew.bat test build --rerun-tasks
BUILD SUCCESSFUL in 51s
9 actionable tasks: 9 executed
```

JUnit aggregate: **2728** tests, **0** failures, **0** errors, **3** skipped.  
New suite: `AnimationTimeBoundaryTest` (**20** methods).  
Net +22 vs B.2-D report’s 2706 (20 new + other pre-existing suite drift on this HEAD).

## 11. Unresolved / debt

| ID | Item | Stage |
|---|---|---|
| B2-H-PERF-01 | 100k seq: controller peak 166.45ms; step1_visible 110.17ms; step3 109.64ms; BlockAnimations render peak 105.84ms | B.2-H |
| B2-H-PERF-02 | `sequenceVisits=50168` with `renderEntries=1` still 19.08ms — traversal cost | B.2-H |
| B2-H-PERF-03 | Section Handoff pending peak sample 66 | B.2-H |
| B2-H-PERF-04 | Negative stage timings in perf logs | later timing audit |
| B2-DEBT-07 | Particle ONE_SHOT / float self-seed preview vs export | B.2-F / B.4 |
| COMPAT | Sodium/Iris seasonal ice duplicate render | separate compatibility |
| AUTH | Mojang/Realms 401 in dev | ignore for SP |

## 12. Device checklist (B.2-E)

1. Seek playhead to ENTER end — final pose, no leftover spin/scale/fade from temp animation.  
2. Seek to EXIT end — blocks gone; scrub lock/hide track; no ghost restore.  
3. INSTANT / zero-window build and demolish at trigger frame.  
4. Adjacent clips A `[0,5]` / B `[5,10]` — no blank frame at t=5.  
5. Scrub backward from after-end to before-start — states match direct seek.  
6. Export a boundary frame — geometry matches preview at same time (ignore particles).  
7. Confirm auto-fade still default-off; camera-ray occlusion unchanged.

## 13. Proceed to B.2-F?

**Yes, after device QA of the checklist above.** B.2-E does not require waiting on B.2-H performance work.
