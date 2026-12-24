# Phase 2.8-C.2.0 — Actor Asset Ownership & Persistence Transaction Audit

**Repository**: Theopote/Director_Mod  
**Baseline**: `253d5cc2d6eac4fc947ee8c2094519c05cef1e42`  
**Nature**: AUDIT & ARCHITECTURE ONLY  
**Production code changes**: **0**  
**Path motion system**: frozen (E.R 20/20 device pass) — not modified

Companion docs:

- `docs/design/ACTOR_ASSET_OWNERSHIP_MATRIX.md`
- `docs/design/ACTOR_PROJECT_ASSET_SNAPSHOT_DESIGN.md`
- `docs/design/ACTOR_ASSET_TRANSACTION_RECOVERY_PLAN.md`
- Tests: `Phase28C20AssetOwnershipAuditTest`

---

## 1. Stage status

| Item | Status |
|---|---|
| Phase 2.8-E.R device acceptance | 20/20 passed; path specialty staged-frozen |
| C.2.0 scope | Audit + design + defect-proof tests only |
| C.2.1+ implementation | **Not started** (blocked pending review) |

---

## 2. Recent commit review

| Commit | Summary | Verdict |
|---|---|---|
| `389ae703` | Path library follows project save/switch/rollback; archive `actor_paths.json`; in-memory txn snapshot | **Direction correct; durable recovery incomplete (C2-F01); empty vs missing indistinguishable (C2-F02)** |
| `7ce469e9` | Shared path delete keeps last geometry via `ActorPathBoundGeometry` | Direction correct; keep frozen for motion — only ownership/isolation interactions audited |
| `253d5cc2` | Make Independent tool rebind; undo must not revive missing `sourcePathId` | Direction correct |

Normal A→B→A and Java-catch rollback tests are **necessary but not sufficient**. Hard-crash recovery must cover the third disk domain.

---

## 3. Confirmed defects (with code evidence)

### C2-F01 — Incomplete crash recovery for project-switch transactions — **P0**

**Evidence**

1. Third domain written before COMMITTED:

```462:471:src/main/java/com/director/persistence/ProjectLoadTransaction.java
                if (replaceActorPaths && actorPathsFile != null) {
                    WorldJsonFile.write(actorPathsFile,
                            com.director.actor.path.persistence.ActorPathPersistence.snapshot(
                                    com.director.actor.path.ActorPathLibraryManager.getInstance()));
                }

                // 不可逆提交边界：双文件均落盘成功后，写入 COMMITTED 状态标记（Task E & Task H）
                journal.status = STATUS_COMMITTED;
                activeHooks.beforeCommitMarkerWrite(journalFile);
                AtomicFileWriter.writeString(journalFile, GSON.toJson(journal));
```

2. Journal / bak cover only timeline + containers:

```45:48:src/main/java/com/director/persistence/ProjectLoadTransaction.java
    public static final String TX_DIR_NAME = ".tx";
    public static final String TX_JOURNAL_NAME = "pending_switch.json";
    public static final String TX_TIMELINE_BAK = "timeline_model.json.tx-bak";
    public static final String TX_CONTAINERS_BAK = "containers.dat.tx-bak";
```

```95:109:src/main/java/com/director/persistence/ProjectLoadTransaction.java
    public static final class TransactionJournal {
        public Integer schemaVersion;
        public String status;
        ...
        public Long containersBackupLength;
        public String containersBackupSha256;
        public String restoreBatchId;
    }
```

3. Startup recovery restores two domains only (`recoverIncompleteTransaction` ~194–220).

4. Path rollback is memory-first (`oldActorPathsSnapshot` ~302–303; `performRollback` ~662–668). Process death drops the snapshot.

**Crash window**

1. Switch A→B  
2. `actor_paths.json` already B  
3. COMMITTED not written  
4. Process exits  
5. Restart restores A timeline/containers; **paths remain B** → Frankenstein workspace  

**Minimal fix**: see `ACTOR_ASSET_TRANSACTION_RECOVERY_PLAN.md` (journal v2 + `actor_paths.json.tx-bak` + recovery). **Not implemented in C.2.0.**

**Test**: `t04_*` / `t06_*` / `t07_*` in `Phase28C20AssetOwnershipAuditTest` — expected **FAIL** until C.2.1.

---

### C2-F02 — Old project vs intentional empty path project indistinguishable — **P1**

**Evidence**

Save omits entry when empty:

```267:299:src/main/java/com/director/persistence/DirectorProjectArchive.java
            byte[] actorPathsBytes = null;
            var actorPathLib = com.director.actor.path.ActorPathLibraryManager.getInstance();
            if (actorPathLib != null && !actorPathLib.isEmpty()) {
                actorPathsBytes = ...
            }
            ...
                    if (finalActorPaths != null && finalActorPaths.length > 0) {
                        writeZipEntry(zos, ENTRY_ACTOR_PATHS, finalActorPaths);
                    }
```

Load treats missing as empty list:

```521:527:src/main/java/com/director/persistence/DirectorProjectArchive.java
        // 10) 严格解析可选的工程级演员路径库快照（旧工程包不含该条目时为空列表，避免继承上一工程路径）
        java.util.List<...> stagedActorPaths = java.util.List.of();
        if (actorPathsBytes != null && actorPathsBytes.length > 0) {
            stagedActorPaths = ... parseSnapshotStrict(...);
        }
```

| State | Today |
|---|---|
| A. Old Format v2 without entry | Clear paths |
| B. New project with intentional empty paths | Same (no entry) |
| C. Non-empty snapshot | Restore |

**Compat strategy (design)**

| Archive state | Policy |
|---|---|
| Missing `actor_paths.json` | **Legacy compat**: do not silently destroy resolvable world-library refs still needed by timeline `sourcePathId`; prefer keep-or-diagnose (C.2.1 details). First upgrade Save As writes explicit snapshot. |
| Present + `paths:[]` | Intentional empty project path domain |
| Present + non-empty | Restore project paths |
| Present + corrupt / 0-byte | Fail load (already close via `parseSnapshotStrict`) |
| Standalone timeline JSON | Do not replace path library (`standaloneJson` already gates `replaceActorPaths`) |

Must not silently drop valid old shared-path references without diagnosis / bake opportunity.

**Test**: `t02_*` expected **FAIL** (wants explicit empty entry).

---

### C2-F03 — New project clears paths and ignores flush result — **P1**

```79:83:src/main/java/com/director/actor/path/ActorPathLibraryManager.java
    public static synchronized void clearForProjectReset() {
        getInstance().clear();
        flushCurrent();
    }
```

Called from `TimelinePanel` after reset commit (~732) without checking write success. If paths are project-private this clear is conceptually OK, but:

- Flush failure still reports new-project success.  
- Long-lived reusable path templates (future) must not live in this same clear target.

**Test**: `t10_*` expected **FAIL** (wants `boolean` return).

---

### C2-F04 — Ownership inconsistency across actor assets — **P1 (design)**

Paths projectizing; actors/animations/rigs/models/skins still world-global. Full matrix in `ACTOR_ASSET_OWNERSHIP_MATRIX.md`. Target architecture in `ACTOR_PROJECT_ASSET_SNAPSHOT_DESIGN.md`.

---

## 4. C2-A01 checklist (txn integrity)

| Check | Status |
|---|---|
| 1. Durable original path file backup | **Missing** |
| 2. Existence recorded in journal | **Missing** |
| 3. Backup length + SHA | **Missing** |
| 4. PREPARED / IN_PROGRESS recovery includes paths | **Missing** |
| 5. COMMITTED cleanup leaves paths | OK (does not roll back — correct) |
| 6. Abnormal process-exit recovery | **Incomplete** |
| 7. Recovery-failure save protection for paths | **Missing** (timeline/containers only) |
| 8. Tx dir cleanup includes path bak | N/A (no bak) |
| Java catch memory+disk rollback | Present (`t08` documents known-good) |

---

## 5. C2-A06 — Path mirror / independent (7ce469e9 / 253d5cc2)

| Topic | Finding |
|---|---|
| Shared edit → local mirror | `ActorPathBoundGeometry.mirrorLocalFromLibrary` on library edit |
| Multi-actor same path | Shared library id; mirrors update bound clips |
| Delete shared path | Last geometry baked before remove (`ActorPathLibrary.remove`) |
| Undo resurrecting dead `sourcePathId` | Addressed in `253d5cc2` (keep; do not regress) |
| Make Independent tool rebind | Addressed in `253d5cc2` |
| `replaceAll` on switch | Clears library then loads project set; same UUID across projects → geometry replaced (`t09` PASS) |
| Full timeline scan cost | Mirror helpers scan bound clips; acceptable for now; freeze motion path — no C.2.0 change |

No production changes in C.2.0.

---

## 6. C2-A05 — Dirty / autosave (summary)

| Operation | Today | Gap |
|---|---|---|
| Path create/edit via commands | Bumps timeline `editRevision` | Also writes world `actor_paths.json` immediately — OK for hybrid |
| Path-only edit with active archive | Timeline dirty → Ctrl+S / switch prompt | Archive must re-save path entry (non-empty only — F02) |
| Animation/rig/model edit | Often command-wrapped → timeline dirty | Conflates global library dirty with project dirty |
| `clearForProjectReset` | Not a timeline command | Does not itself bump revision (reset path handles project state) |

Target: separate **project dirty** vs **reusable library dirty** (matrix doc).

---

## 7. C2-A07 — Archive format options

| Scheme | Pros | Cons | Verdict |
|---|---|---|---|
| **A. Extend Format v2 optional entries + presence flags** | Low churn; matches path entry already added; old clients ignore unknown carefully | Need explicit empty vs missing | **Recommended for C.2.1** |
| B. New Format v3 | Clean slate | Forces upgrade path; out of scope now | Defer |
| C. Standalone snapshot manifest | Good for multi-domain closure | Extra complexity before C.2.3 | Defer to C.2.3 |

**C.2.0 constraint honored**: no Archive Format upgrade implemented; no Timeline Schema change.

---

## 8. C.2.1 – C.2.4 implementation plan

| Phase | Scope |
|---|---|
| **C.2.1** | Path durable txn bak+journal; explicit empty snapshot; legacy missing-entry compat; `clearForProjectReset` fail-closed; tests T01–T08 green for desired contract |
| **C.2.2** | Actor instances + groups projectization (archive entries / overlay); identity & Save As independence |
| **C.2.3** | Reusable library + project snapshot overlay for animations/rigs/models/skins; missing-ref diagnostics |
| **C.2.4** | Combined Save As / reopen / crash recovery / export acceptance |

---

## 9. Test results & evidence grades

| ID | Intent | Expected vs baseline | Evidence grade |
|---|---|---|---|
| T01 | Missing entry → empty load | PASS (current fact) | Code+test |
| T02 | Explicit empty entry on save | **FAIL** (C2-F02) | Defect proof |
| T03 | Corrupt paths rejected | PASS (strict parse) | Code+test |
| T04 | Crash recovery restores paths | **FAIL** (C2-F01) | Defect proof (simulated IN_PROGRESS) |
| T05 | COMMITTED keeps new paths | PASS | Code+test |
| T06 | Journal declares path fields | **FAIL** (C2-F01) | Structural |
| T07 | Path tx-bak constant exists | **FAIL** (C2-F01) | Structural |
| T08 | Java-catch rollback consistency | PASS (known-good) | Integration |
| T09 | Same Path ID isolation | PASS | Integration |
| T10 | clearForProjectReset returns boolean | **FAIL** (C2-F03) | Structural |
| T11 | Non-empty packaged | PASS | Integration |
| T12 | Empty JSON valid | PASS | Unit |

### Full build command result

```
.\gradlew.bat test build --rerun-tasks
3499 tests completed, 5 failed, 3 skipped
BUILD FAILED (:test) — :build not reached after test failure
```

**Only failures** (intentional AUDIT DEFECT proofs; production untouched):

| Failed test | Maps to |
|---|---|
| `t02_emptyLibraryDoesNotWriteExplicitEmptySnapshotEntry` | C2-F02 |
| `t04_crashAfterPathWriteBeforeCommittedRestoresOldPathsOnRestart` | C2-F01 |
| `t06_journalMustRecordActorPathsExistenceForRecovery` | C2-F01 |
| `t07_noActorPathsTxBackupConstant` | C2-F01 |
| `t10_clearForProjectResetShouldExposeFlushResult` | C2-F03 |

All other suites green, including T01/T03/T05/T08/T09/T11/T12 in the same class.

**Evidence grade legend**: Code = static cite; Structural = reflective API gap; Integration = archive/txn test; Device = N/A this phase.

---

## 10. Production zero-change confirmation

| Path | C.2.0 change |
|---|---|
| `src/main/**` | **None** |
| Frozen path motion / sampler / gait / IK / export / world restore / COMMITTED boundary impl | **Untouched** |
| Allowed | `docs/**`, `src/test/**` audit tests |

---

## 11. Stop condition

C.2.0 complete pending ChatGPT review. **Do not start C.2.1** until authorized.
