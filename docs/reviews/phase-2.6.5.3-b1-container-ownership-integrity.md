# Phase 2.6.5.3-B.1 — Container Ownership & Snapshot Integrity

**Date:** 2026-12-19  
**Baseline:** `5f308a603f7390ee2b1e115f46bce4722caa4bc8`  
**Implementation commit:** `d8108c6f022fd6922d3344bccafb18293cfd6669`

## 1. Root causes (confirmed in production paths)

| ID | Root cause |
|---|---|
| DIR-048-01 | `ContainerManager.addBlocks` bound dimension from `world` before capture and filtered ownership with the container key while reading blocks from a possibly different world; `AddBlocksToContainerCommand` filtered with `world.getRegistryKey()` — inconsistent. |
| DIR-048-02/03 | Geometry + ownership were committed before `BlockStore.addAllFromWorld`, which silently skipped unloaded chunks (`void` return). |
| DIR-048-04 | Re-intake passed already-owned positions into `addAllFromWorld`, which always `data.put` and could overwrite stone snapshots with AIR after hide. |
| DIR-048-05 | `ContainerPersistence` decode wrote via `raw().put`, bypassing `revision++` / section invalidation. Read-only uses of `raw()`/`get()` elsewhere were audited. |
| DIR-048-06 | `Container.clearBlocks` called async `restoreContainerBlocks` then unconditionally cleared `blockStore`, dropping the only base snapshot if handoff failed. |

## 2. Production call chains (after fix)

```text
Selection / intake / command
  → ContainerManager.addBlocksResult / createFromSelection / AddBlocksToContainerCommand
       → ContainerIntake.commit
            → dimension check (DIR-048-01)
            → filterUnownedBlocks + limitBlocksForContainer
            → BlockStore.captureNewFromWorld  (no overwrite; returns CaptureBatchResult)
            → container.addBlocks(captured only)  // ownership index via notifyBlocksAdded
            → hide / selection remove committed only

Hidden clear
  → Container.clearBlocks
       → Visibility.ensureReleaseSnapshot  (handoff)
       → restoreContainerBlocks (async OK only after durable snapshot exists)
       → clear geometry + blockStore
```

## 3. DIR-048 outcomes

| ID | Result |
|---|---|
| DIR-048-01 | **Fixed** — `ContainerIntake.isCrossDimension` + bind dimension only after successful capture. |
| DIR-048-02 | **Fixed** — capture-then-commit; no geometry/index without snapshot. |
| DIR-048-03 | **Fixed** — `CaptureBatchResult.missingChunk`; uncaptured stay in selection. No force-load. |
| DIR-048-04 | **Fixed** — `captureNewFromWorld` never overwrites; commands use `actuallyAdded` / `alreadyOwned`. |
| DIR-048-05 | **Audited + one write path fixed** — persistence load uses `addAll`. SeasonComposition / clone / visibility read only. No blanket deep-copy API change. |
| DIR-048-06 | **Fixed** — refuse clear when handoff fails; `ensureReleaseSnapshot` before discard. |

## 4. Data consistency constraints

1. Bound containers reject other dimensions.
2. Unbound containers bind only after ≥1 successful capture.
3. Novel blocks require a successful base capture (SeasonComposition preserved).
4. Existing store entries are immutable under normal intake.
5. Selection loses only committed positions.
6. Hidden clear requires durable visibility snapshot handoff.

## 5. Files changed

- `BlockStore.java` — `CaptureBatchResult`, `captureNewFromWorld`
- `ContainerIntake.java` — shared commit path
- `ContainerManager.java` — `addBlocksResult`, `createFromSelection`
- `AddBlocksToContainerCommand.java` — uses `ContainerIntake`
- `Container.java` — safe `clearBlocks`
- `ContainerVisibilityService.java` — `ensureReleaseSnapshot`
- `ContainerPersistence.java` — load via `addAll`
- `ContainerIntakeSubscriber.java` / selection actions — keep uncaptured selected
- `ContainerPropertyAdapter.java` — respect clear failure
- `ContainerOwnershipIntegrityTest.java` — regressions
- This review

## 6. Tests & build

```text
gradlew.bat test build --rerun-tasks
BUILD SUCCESSFUL in 50s
9 actionable tasks: 9 executed
```

New suite: `ContainerOwnershipIntegrityTest`.

## 7. Not verified on device / residual risk

- Full in-game intake across unloaded chunk borders (unit tests cover logic without live World).
- Async restore completion after successful handoff still depends on visibility tick budget (handoff guarantees snapshot durability, not instantaneous world write).
- Multi-container runtime conflict policy remains B.3 scope.
- Did not enter B.2 animation determinism work.
