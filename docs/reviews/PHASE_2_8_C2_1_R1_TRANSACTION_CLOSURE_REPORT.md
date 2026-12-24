# Phase 2.8-C.2.1-R1 — Project Reset Transaction Closure

**Phase**: C.2.1-R1 only (no C.2.2)  
**Baseline**: `1c55d13d8560c7f3ca7db57d5895b8c7fbf9290c`  
**Goal**: Close C2.1-F01–F06 reset / COMMITTED / recovery / deferred-save risks without expanding path motion or actor-instance projectization.

---

## 1. Baseline & final commit

| Item | Value |
|---|---|
| Baseline | `1c55d13` — C.2.1 path persistence delivery |
| This delivery | C.2.1-R1 production fixes + `Phase28C21R1ResetTransactionTest` + this report |
| Freeze | ActorRouteSampler / Motion / Gait, Archive Format v2, Timeline Schema v2, WRJ format — **untouched** |
| Scope | Reset transaction closure only |

*Final git commit SHA to be recorded by the maintainer after ChatGPT review approval.*

---

## 2. R01–R08 fix evidence

### R01 — Complete in-memory rollback (C2.1-F01)

**Problem**: Path-domain failure called `loadFromFile` / path reload, discarding unsaved session.

**Fix** (`TimelinePanel.resetWorkspace`):

1. Capture handoff / WRJ **PREPARED** as before.
2. Disk-only: `resetProjectFile` + `commitEmptyActorPathsForReset` (no memory clear).
3. Durable proof gate (see R02).
4. **Only then** `model.resetInMemoryToDefaults()`, `applyInMemoryPathClearAfterResetCommit()`, archive unbind, undo clear.
5. On any pre-commit failure: `handleResetDiskRollback` → disk recover; **memory / Dirty / Undo / archive binding left intact** (no `loadFromFile`).

**Evidence**: R1 T01–T04 via production `resetWorkspace(false)` + path write block.

### R02 — COMMITTED irreversible boundary (C2.1-F02)

State machine:

| Stage | Meaning | Crash window |
|---|---|---|
| A | Disk domains written (empty timeline + empty paths) | IN_PROGRESS journal + baks present → restart recovers old disk |
| B | Durable proof: `writeResetCommitProof` **or** WRJ → `COMMITTED_PENDING_RESTORE` | No irreversible memory yet |
| C | Runtime irreversible: memory clear, archive unbind, undo clear | Proof already durable |
| D | WRJ promote (when containers restore) | Alternate proof if journal COMMITTED write failed |
| E | `submitWorldRestoreHandoff` / cleanup | Post-commit; degraded path if restore submit fails |

**No-container**: `preparedJournal == null` → `proofWritten` **required**. Failure → disk rollback, no success.

**With-container**: `proofWritten \|\| restorePromoted`. Both false → rollback; do **not** clear IN_PROGRESS / unbind / report success.

**Evidence**: T05 (no container), T06 (WRJ alternate proof), T07 (both proofs fail).

### R03 — RecoveryOutcome branching (C2.1-F03)

`handleResetDiskRollback` / catch path:

| Outcome | Behavior |
|---|---|
| `RECOVERED` | Delete matching WRJ if any; abort handoff; keep memory session; user message “已回滚磁盘并保留当前编辑会话” |
| `RECOVERY_FAILED` | **Keep** journal + baks; domains locked; **no** reload of mixed workspace; forbid ordinary overwrite messaging |
| `NO_PENDING` | Not treated as success; keep memory; abort handoff |

`ACTIVE_RESET_BATCH_ID` cleared in `finally` via `clearActiveResetBatchThreadLocal()` (T10).

### R04 — Transaction protection coverage (C2.1-F04/F05 matrix)

- `lockAllDomainsForWorld` locks timeline + containers + **actor_paths** on recovery failure paths (corrupt journal, bad bak, v1 unsafe, illegal v2).
- Path recovery block used by `ActorPathPersistence.writeSnapshot*` / txn write.
- Unlock only after successful recover cleanup.

**Evidence**: T08/T09/T11/T12.

### R05 — Deferred save vs project identity (C2.1-F05)

Reused existing `ActorLibrarySaveQueue`:

- `discard(Path)` / `hasPending` on queue.
- `ActorPathLibraryManager.replaceAllInMemory` discards bound-file deferred writes before swap.
- `discardDeferredSaves()` + `commitEmptyActorPathsForReset` discard before empty txn write.

**Evidence**: T13/T14. No new async framework.

### R06 — Journal v1/v2 strictness (C2.1-F04)

| Case | Behavior |
|---|---|
| v1 IN_PROGRESS + path file or path bak | Fail-closed + lock all domains |
| v1 IN_PROGRESS + **no** path file/bak | Safe restore timeline/containers only (provably untouched path domain) |
| v2 illegal: `replaceActorPaths=false` + `actorPathsExisted=true` | Reject |
| v2 illegal: path bak meta without replace / missing SHA / negative length | Reject |
| COMMITTED leftovers | Cleanup only; bak fields optional |

**Evidence**: T12, T17; C.2.1 suite T16 etc.

### R07 — Preserve C.2.1 normal behavior

Regression covered by existing `Phase28C21PathPersistenceTest` + R1 T15/T16/T18 (Save As isolation, empty archive entry, normal reset).

### R08 — Automated acceptance

New class: `Phase28C21R1ResetTransactionTest` (T01–T18 mapped below). Full Gradle: see §12.

---

## 3. Reset transaction sequence (production)

```
reserveHandoff
  → beginResetTransaction (IN_PROGRESS + timeline/path baks)
  → optional WRJ PREPARED (non-empty restore descriptors)
  → resetProjectFile (disk timeline empty)          [memory intact]
  → commitEmptyActorPathsForReset (disk paths empty) [memory intact]
  → writeResetCommitProof OR WRJ promote
  → IF durable proof OK:
        committedReset=true
        resetInMemoryToDefaults + applyInMemoryPathClearAfterResetCommit
        markFileTransactionCommitted + clearActiveProjectArchive
        clearWorkspaceEditingState (+ optional containers.clear)
        submitWorldRestoreHandoff
     ELSE:
        rollbackIncompleteResetInProcess (RecoveryOutcome branch)
        abortBeforeCommit — no success UI
  → finally: clearActiveResetBatchThreadLocal
```

---

## 4. COMMITTED state transitions

```
(none) → IN_PROGRESS (beginReset)
IN_PROGRESS → COMMITTED journal proof (writeResetCommitProof)
           OR WRJ COMMITTED_PENDING_RESTORE (alternate)
IN_PROGRESS → recover → RECOVERED (cleanup) | RECOVERY_FAILED (lock+keep)
COMMITTED leftover → cleanup only (never roll back mains)
```

---

## 5. With vs without container restore

| | No containers | With restore descriptors |
|---|---|---|
| WRJ PREPARED | skipped (`preparedJournal=null`) | saved + attachJournal |
| Proof required | `writeResetCommitProof` only | proof **or** WRJ promote |
| Proof fail only | rollback + keep session | promote OK → proceed (T06) |
| Proof + promote fail | n/a | rollback + keep session (T07) |
| Post-commit | no WRJ handoff work | `submitWorldRestoreHandoff` |

---

## 6. Memory vs disk rollback contract

| Layer | Pre-COMMITTED failure | Post-COMMITTED |
|---|---|---|
| Disk | Restore from `.tx` baks or lock on `RECOVERY_FAILED` | New empty project is authority |
| Memory timeline/paths | **Unchanged** (unsaved edits kept) | Cleared to defaults / empty library |
| Dirty / edit revision | Kept | Cleared with workspace |
| Undo/Redo | Kept | Cleared in `clearWorkspaceEditingState` |
| Archive binding | Kept | Cleared |
| Success UI | Forbidden | Allowed |

**Forbidden**: using `loadFromFile` / `reloadForCurrentWorld` as “full memory rollback”.

---

## 7. Unsaved edit protection

Verified by T01–T04 against production `TimelinePanel.resetWorkspace`:

- Unsaved duration / path geometry retained after path-domain write failure.
- Dirty + active `.director` binding retained.
- Undo stack retained.
- ThreadLocal batch id cleared.

---

## 8. Recovery-failure protection matrix

| Trigger | Journal | Baks | Path lock | Timeline lock | Reload workspace |
|---|---|---|---|---|---|
| Bad path SHA / missing bak | keep | keep | yes | yes | **no** |
| Illegal v2 fields | keep | — | yes | yes | **no** |
| v1 + path present | keep | keep | yes | yes | **no** |
| Clean recover | delete | delete | unlock | unlock | disk only; memory session untouched on reset abort |

Ordinary save cannot clear recovery blocks (existing txn recovery guard).

---

## 9. Deferred save task lifecycle

```
scheduleSave → ActorLibrarySaveQueue.pending[boundFile]
project replace / reset empty write → discard(boundFile)
A→B switch → discard A’s bound file before quiet replace
recovery blocked → writeSnapshot refuses overwrite
```

T13/T14 inject pending snapshots and assert discard on `replaceAllInMemory` / `commitEmptyActorPathsForReset`.

---

## 10. Original C.2.0 five failing contracts ↔ tests

| C.2.0 intentional FAIL | Defect | C.2.1 / R1 coverage |
|---|---|---|
| `t02_emptyLibraryDoesNotWriteExplicitEmptySnapshotEntry` | C2-F02 empty entry | C21 T01/T02; R1 T16 zip entry |
| `t04_crashAfterPathWriteBeforeCommittedRestoresOldPathsOnRestart` | C2-F01 path bak restore | C21 T07/T07b/T20; R1 T08/T09 |
| `t06_journalMustRecordActorPathsExistenceForRecovery` | C2-F01 journal fields | C21 journal tests; R1 T16 fields |
| `t07_noActorPathsTxBackupConstant` | C2-F01 `TX_ACTOR_PATHS_BAK` | Constant + R1 T16 |
| `t10_clearForProjectResetShouldExposeFlushResult` | C2-F03 boolean API | Deprecated boolean retained; R1 T16 reflection |

---

## 11. New tests — evidence grades

| ID | Case | Grade | Notes |
|---|---|---|---|
| T01–T04 | Unsaved session on path write fail | **FULL** | Real `resetWorkspace` + recovery block |
| T05 | No-container proof fail | **FULL** | Force proof fail seam |
| T06 | Container + proof fail / WRJ promote | **FULL** | Real WRJ descriptors |
| T07 | Proof + promote both fail | **FULL** | Force proof + WRJ write hook |
| T08–T09 | Recovery failed / keep evidence | **FULL** | Corrupted path bak SHA |
| T10 | ACTIVE_RESET_BATCH_ID cleanup | **FULL** | Success + failure paths |
| T11 | Path lock with timeline | **FULL** | Missing path bak |
| T12 | Illegal v2 combo | **FULL** | |
| T13–T14 | Deferred save discard | **FULL** | Queue inject |
| T15 | Save As same UUID isolation | **FULL** | Regression |
| T16 | C.2.0 five contracts | **CONTRACT** | Zip entry + field/API presence — not full project-switch BEHAVIOR |
| T17 | v1 safe restore w/o paths | **FULL** | |
| T18 | Normal reset clears after commit | **FULL** | |
| Real JVM kill mid-reset | — | **MANUAL_REQUIRED** | Not claimed |
| Full ImGui “New Project” menu UX | — | **MANUAL_REQUIRED** | Panel API used |

Test seams (test-only): `ProjectLoadTransaction.forceResetCommitProofFailureForTests`, existing `WorldRestoreJournal.setWriteHookForTesting`, `ActorPathPersistence.setTransactionRecoveryBlocked`.

---

## 12. Full Gradle result

Command:

```text
.\gradlew.bat test build --rerun-tasks
```

| Metric | Result |
|---|---|
| Tests | **3525** |
| Failures | **0** |
| Errors | **0** |
| Skipped | **3** |
| Build | **BUILD SUCCESSFUL** (4m 7s, `--rerun-tasks`) |

Delta vs C.2.1 delivery (3512): **+13** from `Phase28C21R1ResetTransactionTest`.

---

## 13. Remaining risks & device acceptance

1. **Real process kill** between disk empty-write and proof — covered by journal contract + unit recovery; needs one manual kill test on device.
2. **Autosave racing reset** — deferred path queue discarded; timeline autosave mid-reset still relies on existing handoff barrier (spot-check MANUAL).
3. **Save As A/B continuous UX** — T15 covers archive bytes; full UI flow MANUAL_REQUIRED.
4. **v1 journals with ambiguous path provenance** — intentionally fail-closed when path file/bak exists.

---

## 14. Freeze confirmation

Not modified in R1:

- `ActorRouteSampler` / `ActorRouteMotion` / `ActorRouteGait`
- Path draw / control-point editor core
- Actor Runtime ownership, skeletal / IK, container render
- Sodium/Iris, camera, audio, video export core
- BlockEntity NBT, Chunk persistence barrier
- World Restore Journal **data format**
- Timeline Schema v2, Director Archive Format v2

Allowed local fixes only: reset / recovery call chain, path deferred discard, journal validation, tests, this report.

**C.2.2 not started.**

---

## Production files touched (R1)

| File | Role |
|---|---|
| `TimelinePanel.java` | Disk-first reset; proof gate; RecoveryOutcome branch; no loadFromFile rollback |
| `ProjectLoadTransaction.java` | Disk-only `commitEmpty*`; `applyInMemoryPathClear*`; v1 path-proof heuristic; stricter v2 validate; proof fail seam |
| `ActorPathLibraryManager.java` | `discardDeferredSaves` / discard on replace |
| `ActorLibrarySaveQueue.java` | `discard` / `hasPending` |
| `TimelineModel.java` | Public `resetInMemoryToDefaults` |
| `ProjectCommandsImpl.java` | Test archive bind helper |
| `Phase28C21R1ResetTransactionTest.java` | T01–T18 |
| This report | Delivery evidence |
