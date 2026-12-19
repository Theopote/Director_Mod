# Phase 2.6.5.3-B.1-R1 — Container Integrity Finalization

**Date:** 2026-12-19  
**Baseline:** `0e28a5f5cda4f6b2c5a049536b41ce5157036b53`  
**Previous implementation:** `d8108c6f022fd6922d3344bccafb18293cfd6669`  
**Scope:** DIR-049-01 … DIR-049-05 only (no B.2)

## 1. Summary

B.1 capture-then-commit is retained. This R1 pass tightens selection cleanup, restore-snapshot completeness before `clearBlocks`, uncommitted-capture rollback, hide-after-intake retry with stale-task guards, and regression tests.

## 2. DIR-049 outcomes

| ID | Result | Production call chain |
|---|---|---|
| DIR-049-01 | **Fixed** | `ContainerIntakeSubscriber` → `ContainerIntake.selectionRemovals` → frozen-set `removeFromSelection` (never `clearSelection` on reject). Manager still removes only `committed`. |
| DIR-049-02 | **Fixed** | `Container.clearBlocks` → `ensureReleaseSnapshot` → `isCompleteReleaseSnapshot` (every geometry pos needs non-null `BlockState`; BE NBT required when source has it) → refuse clear / keep `blockStore` on failure. |
| DIR-049-03 | **Fixed** | `ContainerIntake.commit` → `rollbackUncommittedCaptures` only for this call’s `newlyCaptured` ∖ `toCommit`; bind dimension only after ≥1 geometry commit. |
| DIR-049-04 | **Fixed** | `addBlocksResult` / `AddBlocksToContainerCommand.syncHiddenContainer` → `requestHideAfterIntake` → server `hideContainerOnServer` + one deferred retry; `shouldRetryHideAfterIntake` skips released/visible/empty. Reuses `pendingTasks` / `cancelPendingTasks` / `clearAll`. |
| DIR-049-05 | **Strengthened** | `ContainerIntegrityFinalizationTest` + hardened assertions in `ContainerOwnershipIntegrityTest` (no conditional assertion skips). |

## 3. Selection cleanup (DIR-049-01)

```text
Realtime / manual intake
  → ContainerManager.addBlocksResult → ContainerIntake.commit
  → ContainerIntake.selectionRemovals(result)
       REJECTED_* → empty (selection unchanged)
       else → committed ∪ alreadyOwned
  → deferred MC.execute with frozen Set.copyOf(removals)
       → removeFromSelection only; suppressingSelectionEvents avoids re-intake
```

Preserved: cross-dimension / locked / owned-by-others / missing-chunk / failed / over-limit positions. Later user picks outside the frozen set survive deferred cleanup.

## 4. Restore snapshot completeness (DIR-049-02)

```text
Hidden Container.clearBlocks
  → visibilityOrNull() null → refuse, keep blockStore
  → ensureReleaseSnapshot
       empty geometry → true
       backfill existing runtime snapshot
       isCompleteReleaseSnapshot? else createSnapshotFromBlockStore + re-check
  → incomplete → return false (original BlockStore retained)
  → complete → restoreContainerBlocks then clear geometry/store
```

Non-empty ≠ complete. Completeness is evaluated only at release/clear/handoff (not per frame).

## 5. Capture/commit rollback (DIR-049-03)

```text
captureNewFromWorld → newlyCaptured
addBlocks(toCommit) → filter geometry
rollbackUncommittedCaptures(store, newlyCaptured, toCommit)
  → remove only orphans from this capture batch
```

Pre-existing store entries are never rolled back. `APPLIED` requires non-empty successful `toCommit`.

## 6. Visibility sync (DIR-049-04)

Data commit success is independent of world hide success. Failure path: log + one deferred `hideContainerOnServer` after re-resolving the live container by id. Shutdown/`clearAll` clears `pendingTasks`; release paths continue to `cancelPendingTasks`. Snapshots are not discarded because hide sync failed.

## 7. Tests

| Suite | Coverage |
|---|---|
| `ContainerIntegrityFinalizationTest` | Reject selection removals; deferred pick preserve; ownership/missing/failed; incomplete/null-state snapshot; rollback; hide-retry guards; undo/redo no-op path; re-intake hide; null-world capture |
| `ContainerOwnershipIntegrityTest` | Prior DIR-048 cases; unconditional hidden-clear assert; undo+redo on command |

```text
gradlew.bat test build --rerun-tasks
```

## 8. Residual risk

- Full live-world capture → commit → hide retry still depends on in-game verification (unit tests cannot bootstrap `Blocks.*` / `ServerWorld`).
- Completeness requires non-null `BlockState`; BE-only test entries are intentionally incomplete.
- Hide retry is one deferred pass after enqueue failure; sustained world-unavailable cases still rely on later user hide/show / pending task drain.
- Stopped at B.1-R1; B.2 (block-animation sample determinism) not started.
