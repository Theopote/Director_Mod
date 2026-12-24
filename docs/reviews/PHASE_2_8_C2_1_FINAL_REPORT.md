# Phase 2.8-C.2.1-Final — Transaction Final Gate

**Baseline**: `47b08801a433c9daf00fd8461e5ab62ba079bdec` (C.2.1-R1)  
**Scope**: Final gate only — no C.2.2, no path-motion / archive-format changes  
**Preserved from R1**: disk-first reset, COMMITTED-before-memory-clear, RecoveryOutcome branching, deferred path discard, journal v2, legacy compat

---

## 1. Baseline & final

| Item | Value |
|---|---|
| Start | `47b08801` |
| Delivery | Local Final fixes + `Phase28C21FinalTransactionGateTest` + this report |
| R1 report | `PHASE_2_8_C2_1_R1_TRANSACTION_CLOSURE_REPORT.md` — T16 grade corrected to **CONTRACT**; Gradle section already filled (0 fail) |
| C.2.2 | **Not started** |

*Final commit SHA to be recorded after ChatGPT freeze approval.*

---

## 2. FINAL-01 … FINAL-04 results

### FINAL-01 — Irreversible commit vs cleanup (fixed)

**Issue**: WRJ promote + `clearResetCommitProof` shared one `try`; cleanup exception could set `restorePromoted=false` and look like pre-commit failure.

**Fix** (`TimelinePanel.resetWorkspace`):

1. **Durable proof stage**: `writeResetCommitProof` and/or WRJ → `COMMITTED_PENDING_RESTORE` only. Set `durableProofEstablished` when `proofWritten \|\| restorePromoted`.
2. **Cleanup stage** (separate try): best-effort `clearResetCommitProof`. Failure is logged only — **never** revokes durable proof.
3. **Runtime stage**: `committedReset=true` then memory clear / archive unbind / handoff.
4. **Catch**: if `durableProofEstablished && !committedReset` → complete runtime handoff + `markDegraded`; **no** `rollbackIncompleteResetInProcess`. If `!durableProofEstablished` → pre-commit rollback as before.

**C2-R1 preserved**: when proof written but WRJ not promoted, **keep** `COMMITTED pending_switch.json` (do not clear).

**Evidence**: Final T01, T02.

### FINAL-02 — Timeline `resetProjectFile` false (hardened)

**Source evidence** (unchanged writer semantics):

- `WorldJsonFile.write` → `AtomicFileWriter` (temp + atomic move). Failure before successful move leaves the previous main file.
- `resetProjectFile`: backup-first; on `IOException` returns `false` without claiming success; only calls `SAVE_GUARD.loaded` after successful write.
- Test seam `forceResetProjectFileFailureForTests` returns `false` **before any mutation**.

**Call-site change**: `attemptDiskRollback=true` on timeline reset failure so IN_PROGRESS baks are recovered (or locked) instead of blindly deleting the journal via `clearResetCommitProof`.

Memory session remains untouched on this path.

**Evidence**: Final T03.

### FINAL-03 — Recovery protection (verified, no new manager)

| Check | Result |
|---|---|
| Three-domain locks on `RECOVERY_FAILED` | `lockAllDomainsForWorld` — T04 |
| Ordinary path write / autosave | `ActorPathPersistence.requireWritableForSave` refuses when blocked — T04 |
| Ordinary save does not clear locks | Only successful recover / explicit unlock clears |
| Project switch / new project | `hasUnresolvedTransaction` blocks new begin |
| `NO_PENDING` ≠ success | `handleResetDiskRollback` keeps memory; abort handoff |
| Dirty / archive binding | Not cleared on recovery-failed / pre-commit abort |
| User message | Explicit “磁盘恢复失败已锁定写入，请勿覆盖恢复现场” |
| After RECOVERED, path re-save | Deferred discard + unlock → `saveImmediately` works — T05 |

`abortBeforeCommit` after `RECOVERY_FAILED` only releases handoff barrier; it does **not** clear Dirty or unbind archive.

### FINAL-04 — Tests & evidence grades

New class: `Phase28C21FinalTransactionGateTest`.

| ID | Case | Grade |
|---|---|---|
| T01 | Proof OK + cleanup throw → no pre-commit rollback | **BEHAVIOR** |
| T02 | WRJ promote OK + cleanup throw → reset succeeds | **BEHAVIOR** |
| T03 | Timeline reset write fail → disk+memory | **BEHAVIOR** |
| T04 | RECOVERY_FAILED blocks three-domain overwrite | **BEHAVIOR** |
| T05 | Pre-commit fail → path still savable after recover | **BEHAVIOR** |
| T06 | Normal reset + Save As isolation | **BEHAVIOR** |

R1 T16 reclassified **CONTRACT** (was overstated FULL).

Real JVM kill / full ImGui menu: **MANUAL_REQUIRED** — not claimed.

---

## 3. Fixes vs intentional non-changes

| Area | Action |
|---|---|
| `TimelinePanel.resetWorkspace` proof/cleanup/catch | **Fixed** |
| Timeline reset failure → disk rollback flag | **Fixed** (`attemptDiskRollback=true`) |
| `clearResetCommitProof` / `resetProjectFile` test seams | **Added** (test-only) |
| `AtomicFileWriter` / WRJ format / journal schema | **Unchanged** (already safe) |
| Autosave architecture | **Unchanged** (existing guards sufficient) |
| Path sampler/gait/motion | **Frozen / untouched** |

---

## 4. Pre-commit vs post-commit exception matrix

| When | durableProof | committedReset | Handler |
|---|---|---|---|
| beginReset / disk write / proof all fail | false | false | Disk rollback + keep memory + abort handoff |
| Proof OK, cleanup throws | true | false→true | Catch cleanup locally; continue runtime commit |
| Proof OK, runtime clear throws before `committedReset` | true | false | Catch: finish runtime + `markDegraded`; **no** rollback |
| After `committedReset`, handoff throws | true | true | `markDegraded`; return success |
| `RECOVERY_FAILED` on rollback | — | false | Keep journal/baks; lock domains; keep memory |

---

## 5. Test evidence summary

| Suite | Role |
|---|---|
| `Phase28C21FinalTransactionGateTest` | Final T01–T06 |
| `Phase28C21R1ResetTransactionTest` | R1 session / proof / recovery (regression) |
| `Phase28C21PathPersistenceTest` | C.2.1 path txn / empty snapshot (regression) |
| Existing Phase2742 C2 / C2-R1 WRJ tests | COMMITTED ↔ WRJ contracts |

---

## 6. Full Gradle result

Command:

```text
.\gradlew.bat test build --rerun-tasks
```

| Metric | Result |
|---|---|
| Tests | **3531** |
| Passed | **3528** |
| Failures | **0** |
| Errors | **0** |
| Skipped | **3** |
| Build | **BUILD SUCCESSFUL** |
| Duration | **4m 35s** |
| New tests | **+6** (`Phase28C21FinalTransactionGateTest`; R1 baseline suite was 3525) |
| Deleted tests | **0** |

---

## 7. Remaining device acceptance

1. Kill process between empty disk write and proof (IN_PROGRESS recover).
2. Kill between proof and WRJ promote (COMMITTED pending_switch retained).
3. Kill after WRJ promote, before handoff drain.
4. UI: New Project with Dirty unsaved paths — cancel mid-failure messaging.
5. After `RECOVERY_FAILED`, confirm Ctrl+S / autosave toast shows lock (not silent success).

---

## 8. C.2.1 freeze recommendation

**Recommend freeze C.2.1** after this Final gate when Gradle section above shows 0 failures / BUILD SUCCESSFUL.

Allowed next phase: **C.2.2 actor-instance projectization** only after freeze acknowledgment.

Do **not** reopen path motion, Archive Format v2, Timeline Schema v2, or WRJ data format under C.2.1.
