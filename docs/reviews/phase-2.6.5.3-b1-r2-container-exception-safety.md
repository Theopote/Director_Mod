# Phase 2.6.5.3-B.1-R2 — Container Exception Safety

**Date:** 2026-12-20  
**Baseline:** `9dc09b0d33f2c9cfb28ae35828533e0533b1eb9a`  
**Scope:** DIR-050-01 … DIR-050-03 only (no B.2, no UI/camera/export changes)

## 1. Summary

Small-scope finalization of geometry ↔ BlockStore ownership classification, exception-safe capture/commit rollback, and hide-after-intake recoverability diagnostics. Capture-then-commit architecture from B.1 is retained.

## 2. DIR-050 outcomes

| ID | Result | Notes |
|---|---|---|
| DIR-050-01 | **Fixed** | Four-way classify; orphans healed into geometry; missing snapshots repaired or failed; `selectionRemovals` only dual-owned + committed |
| DIR-050-02 | **Fixed** | `commitGeometrySafely` reconciles geometry, rolls back this-batch captures only, rethrows (no false `APPLIED`); dimension bind only after successful commit |
| DIR-050-03 | **Verified / clarified** | One deferred retry; stale/released/visible skipped; warn keeps snapshot; no new scheduler |

## 3. Geometry × BlockStore (DIR-050-01)

| Geometry | BlockStore | Handling |
|---|---|---|
| Yes | Yes | `alreadyOwned` — selection may remove |
| No | No | `novel` — capture then commit |
| No | Yes | Orphan — heal via `addBlocks` when entry usable; else keep store, `failed`, selection kept |
| Yes | No | Missing snapshot — `captureNewFromWorld` when world available; else `failed`, geometry kept, selection kept |

```text
manager.addBlocksResult / AddBlocksToContainerCommand
  → ContainerIntake.commit
       → classify four states
       → healOrphanSnapshots
       → repairMissingSnapshots
       → commitNovelCaptures → commitGeometrySafely
  → ContainerIntake.selectionRemovals  // committed ∪ alreadyOwned only
```

Ownership index stays aligned with geometry through existing `notifyBlocksAdded` / `indexAdded`.

## 4. Exception recovery strategy (DIR-050-02)

```text
try:
  container.addBlocks(candidates)
  accepted = ∩ geometry
catch RuntimeException:
  accepted = ∩ geometry          // partial OK
  rollbackUncommittedCaptures(newlyCaptured, accepted)
  log + rethrow                  // never false APPLIED
finally-equivalent on success:
  rollbackUncommittedCaptures(newlyCaptured, accepted)
```

- Historical store entries (not in `newlyCaptured`) are never removed.
- Orphan heal uses empty rollback set so healing failures do not delete orphans.
- Dimension bind runs only after non-empty `committed` and no throw.

Partial success without throw → `APPLIED` with the accepted subset; failed leftovers listed in `failed` / `missingChunk`.

## 5. Hide retry recoverability (DIR-050-03)

```text
requestHideAfterIntake
  → runOnServer hideContainerOnServer
  → on throw: one deferred retry if shouldRetryHideAfterIntake(live)
       live == null / !hidden / empty → skip (released / shown / cleared)
  → second failure: warn “保留快照待手动恢复”
```

No multi-attempt scheduler. Snapshots are never discarded because hide sync failed. User recovery: hide/show again. Shutdown/`clearAll` / `cancelPendingTasks` still clear stale queue work.

## 6. Tests

| Suite | Coverage |
|---|---|
| `ContainerExceptionSafetyTest` | Orphan heal via `addBlocksResult`; geometry-only fail + selection kept; locked reject; `commitGeometrySafely` partial+throw; commit no dimension bind on throw; selectionRemovals; hide retry guards; rollback history |
| Prior B.1 / B.1-R1 suites | Still green |

## 7. Build

```text
gradlew.bat test build --rerun-tasks
```

## 8. Files touched

- `ContainerIntake.java` — four-state classify, heal/repair, `commitGeometrySafely`
- `ContainerVisibilityService.java` — clearer permanent-fail warn (DIR-050-03)
- `ContainerExceptionSafetyTest.java` — new
- This review

## 9. Residual risk

- Live-world novel capture + hide under real `ServerWorld` still needs occasional in-game confirmation.
- Usable orphan snapshot currently means `entry != null` (null `BlockState` still heals geometry; release completeness remains gated by DIR-049-02).
- Sustained world-unavailable hide still needs a later user hide/show.
- Stopped at B.1-R2; B.2 not started.
