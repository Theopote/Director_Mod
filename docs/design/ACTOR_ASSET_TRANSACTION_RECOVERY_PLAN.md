# Actor Asset Transaction Recovery Plan

**Phase**: 2.8-C.2.0 (design) → implement in **C.2.1**  
**Baseline**: `253d5cc2`  
**Defect**: C2-F01 — path domain not covered by durable project-switch recovery

---

## 1. Current call chain (production)

```
DirectorProjectArchive.loadArchive
  → prepare (.director → PreparedArchive including stagedActorPaths)
  → ProjectLoadTransaction.execute
       STAGE 3 BACKUP:
         - snapshot timeline bytes → timeline_model.json.tx-bak + length/sha
         - snapshot containers → containers.dat.tx-bak + length/sha
         - write pending_switch.json status=IN_PROGRESS
         - oldActorPathsSnapshot = snapshotDefinitions()   // MEMORY ONLY
       STAGE 4 COMMIT:
         - replaceAllInMemory(prepared.actorPaths)
         - WorldJsonFile.write(timeline)
         - WorldJsonFile.write(containers) [if replace]
         - WorldJsonFile.write(actor_paths.json)           // THIRD DOMAIN
         - journal.status=COMMITTED; write journal          // commit boundary
       on Java exception before COMMITTED:
         performRollback → replaceAllInMemory(oldSnapshot)
                        → restore timeline/containers from bak
                        → rewrite actor_paths.json from restored memory
       on process kill after path write, before COMMITTED:
         recoverIncompleteTransaction on next start
           → restores timeline + containers ONLY
           → leaves actor_paths.json as Project B          // C2-F01
```

Evidence:

- `TransactionJournal` fields: timeline*/containers* only — no `actorPaths*` (`ProjectLoadTransaction.java` ~95–109).
- Backup constants: `TX_TIMELINE_BAK`, `TX_CONTAINERS_BAK` only (~45–48).
- `recoverIncompleteTransaction` restores timeline/containers only (~194–220).
- Path write sits **before** COMMITTED marker (~462–471).
- Memory rollback exists (~662–668, ~731–734) — insufficient for hard crash.

---

## 2. Minimal fix (C.2.1) — do not implement in C.2.0

### 2.1 Extend journal (schemaVersion → 2)

Add fields (wrapper types, same strict validation style):

| Field | Purpose |
|---|---|
| `actorPathsExisted` | Whether world `actor_paths.json` existed before switch |
| `actorPathsBackupLength` | Backup byte length |
| `actorPathsBackupSha256` | Backup integrity |
| `replaceActorPaths` | True for full `.director` (false for standalone timeline JSON) |

Keep `JOURNAL_SCHEMA_VERSION` bump; reject unknown versions as today.

### 2.2 Durable backup file

| Constant | Value |
|---|---|
| `TX_ACTOR_PATHS_BAK` | `actor_paths.json.tx-bak` |

On STAGE 3:

1. If `actor_paths.json` exists → copy to bak + record length/sha + `actorPathsExisted=true`.
2. If missing → `actorPathsExisted=false` (no bak file).
3. Persist journal **before** any domain disk write (already true for timeline/containers).

### 2.3 Commit order (keep COMMITTED as single irreversibility boundary)

Recommended order (unchanged conceptually):

1. Write timeline  
2. Write containers (if replace)  
3. Write actor_paths.json (full snapshot, **including empty**)  
4. Write journal `COMMITTED`  
5. Promote world-restore journal / cleanup

Empty path domain must still write a valid `{version,paths:[]}` so recovery can distinguish “cleared” vs “never touched”.

### 2.4 `recoverIncompleteTransaction` (IN_PROGRESS)

After verifying path bak (same `readAndVerifyBackup` helper):

| `actorPathsExisted` | Action |
|---|---|
| true | Restore bak → `actor_paths.json` |
| false | `Files.deleteIfExists(actor_paths.json)` |
| field missing (old journal v1) | **Do not touch** path file; treat as RECOVERY_FAILED or degraded path-lock (prefer fail-closed) |

Then cleanup all three bak files + journal.

### 2.5 COMMITTED leftover

Unchanged: cleanup temps only; never roll back any domain (including paths).

### 2.6 Java catch rollback

Keep memory snapshot rollback; disk path restore should prefer bak bytes (like timeline) instead of re-serializing post-memory-restore, so bak remains source of truth if memory restore partially fails.

### 2.7 Save / load guards

On recovery failure involving path bak corruption:

- Extend save guards analogous to timeline/container locks for `actor_paths.json` (or reuse ACTOR domain PersistenceSaveStatus + explicit block).
- Do not delete main files or bak.

### 2.8 New project / reset

`clearForProjectReset`:

- Return `boolean` flush result.
- Callers (`TimelinePanel` reset) must fail closed if flush fails **or** participate in the same durable reset transaction pattern already used for timeline (prefer aligning with existing reset IN_PROGRESS journal — extend that path similarly).

---

## 3. Crash scenarios (acceptance for C.2.1)

| # | Scenario | Expected |
|---|---|---|
| T04 | Path written, COMMITTED not written, process kill | Restart restores A timeline+containers+**paths** |
| T05 | COMMITTED written, leftover journal | Keep B everywhere; cleanup only |
| T06 | A had no actor_paths.json; B wrote one; crash before COMMITTED | Restart deletes path file (back to non-existent) |
| T07 | Path bak SHA mismatch | RECOVERY_FAILED; lock writes; keep mains |
| T08 | Java exception before COMMITTED | Memory+disk consistent with A (already mostly true) |

Tests must not substitute Java catch for process-kill recovery.

---

## 4. Out of scope for path recovery fix

- Actor registry / animation / rig / model domains (C.2.2–C.2.3)
- Changing COMMITTED semantics for containers/timeline
- Path sampler / gait / motion
- World Restore Journal block restore logic (only ensure path bak does not break existing restoreBatchId promotion)

---

## 5. Rollout

1. Land journal v2 + bak + recovery + tests (C.2.1).  
2. Explicit empty archive entry + old-project compat (C.2.1, with C2-F02).  
3. Broader asset snapshot domains later (C.2.3) reusing the same three-phase backup pattern.
