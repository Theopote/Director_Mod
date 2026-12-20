# Phase 2.6.5.3-B.2-D — Random Sequence & Animation Reproducibility

**Date:** 2026-12-20  
**Baseline HEAD (start):** `8fae510bb2af300552cb34001c8c6c7a8263717d`  
**Scope:** DIR-054-01…07 only. No B.2-E. No UI / mouse / FFmpeg / uniqueness / auto-fade / lock changes.

## 1. Verdict

Geometry RNG and FLOOD random sequences were mostly intentional but had three concrete defects:

1. Engine double-XORed `pos` after the controller already did → all blocks shared one transform stream.  
2. `LAYER_RANDOM` / `GLOBAL_RANDOM` indexed into ConcurrentHashMap iteration order.  
3. Timeline save/load used `EffectInstance.copy()` → new UUIDs each round-trip.

Minimal fixes applied; no second RNG framework.

## 2. DIR-054 outcomes

| ID | Result | Evidence / action |
|---|---|---|
| DIR-054-01 | **Fixed** | `BlockAnimationEngine`: `rand.setSeed(randomSeed)` only |
| DIR-054-02 | **Fixed** | Stable relative-ordered pick + translation-invariant flood seed; default path sorts by `asLong` |
| DIR-054-03 | **Fixed** | Persistence save/load uses `effect.snapshot()`; paste still `copy()` |
| DIR-054-04 | **PASS** (geometry) | Sample is pure in `(config,t,seed)`; seek/rewind tests |
| DIR-054-05 | **PASS** | Sequence cache already keys geometryRevision + params; regenerate on set change |
| DIR-054-06 | **Measured** | n=1000 ≈1.56ms; n=10000 ≈7.36ms (one-shot generate, this machine) |
| DIR-054-07 | **Documented** | ONE_SHOT gates remain stateful; self-seeded dust uses `t` float — debt |

## 3. Seed lifecycle (production)

```text
Container UUID LSB ⊕ BlockPos.asLong()
  → TimelineClipBlockController (per-block sample)
  → BlockAnimationEngine.setSeed(randomSeed)   // no second ⊕ pos
  → transformer Random

FLOOD RANDOM:
  extent(sx,sy,sz) ⊕ count  → globalSeed (translation-invariant)
  sort group by relativePacked(pos, bboxMin)
  → pick index (seed % size)
  → BFS

Effects:
  save/load: snapshot() keeps UUID
  paste: copy() fresh UUID (intentional)
```

## 4. Files changed

| File | Why |
|---|---|
| `BlockAnimationEngine.java` | Remove double-XOR |
| `BlockSequenceGenerator.java` | Stable flood random + default sort + invariant seed |
| `TimelineModelPersistence.java` | Effect UUID round-trip |
| `RandomSequenceReproducibilityTest.java` | DIR-054 regressions |
| This review | Delivery |

## 5. Build

```text
gradlew.bat test build --rerun-tasks
BUILD SUCCESSFUL in 50s
9 actionable tasks: 9 executed
```

JUnit aggregate: **2706** tests, **0** failures, **0** errors, **3** skipped.  
New suite: `RandomSequenceReproducibilityTest` (11 methods).

## 6. Debt carried

- B1-DEBT-*, B2-DEBT-01…06  
- **B2-DEBT-07:** Particle self-seeds embedding float `t`; preview vs export particle budget (`nanoTime`)  
- **B2-DEBT-08:** Absolute `asLong` tie-break for non-random score sorts can theoretically reorder under translation when scores tie (left unchanged per “do not retune non-random modes”)  
- B.2-E boundaries next  

## 7. Device checklist

1. ASSEMBLE / EXPLODE on a multi-block container — blocks should look individually varied (not identical motion).  
2. FLOOD + GLOBAL_RANDOM: play, scrub, reload project — same appear order.  
3. Move whole container in world — random flood order pattern should match (relative).  
4. Save/load with IMPACT_RIPPLE — particle RNG identity should not reshuffle solely due to new effect UUIDs.  
5. Property paste to another clip — effects get new IDs (expected).

## 8. Stop

B.2-D complete. Do not enter B.2-E automatically.
