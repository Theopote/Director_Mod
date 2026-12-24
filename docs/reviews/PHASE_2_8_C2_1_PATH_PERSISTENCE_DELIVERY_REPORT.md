# Phase 2.8-C.2.1 — Actor Path Persistence & Transaction Safety Delivery

**Baseline**: `a4def808124bd661920ce6dbfbc295feee5de7a4` (C.2.0 audit)  
**Phase**: Implementation of C2-F01 / C2-F02 / C2-F03  
**Scope**: Path domain only — no C.2.2/C.2.3 actor registry/animation projectization  
**Path motion (sampler/gait/motion)**: frozen — untouched

---

## 1. Baseline & final

| Item | Value |
|---|---|
| Start | `a4def808` |
| C.2.0 intentional failures | 5 (T02/T04/T06/T07/T10 audit defects) |
| This delivery | Production fixes + `Phase28C21PathPersistenceTest` |
| Archive Format | remains **v2** |
| Timeline Schema | remains **v2** |
| Transaction Journal | **v1 → v2** (compat retained) |

---

## 2. Production change list

| Area | Files | Change |
|---|---|---|
| Txn journal + recovery | `ProjectLoadTransaction.java` | Journal schema 2; `TX_ACTOR_PATHS_BAK`; path bak length/sha; all-or-nothing restore; v1 fail-closed; reset path commit helpers |
| Archive save/load | `DirectorProjectArchive.java` | Always write `actor_paths.json`; `ActorPathSnapshotKind` ABSENT/PRESENT/NOT_APPLICABLE; reject 0-byte; legacy detach on ABSENT |
| Library replace | `ActorPathLibrary.java`, `ActorPathLibraryManager.java` | Quiet `replaceAllForProjectSwitch` / `clearForProjectReplace` (no BoundGeometry bake) |
| Path write guard | `ActorPathPersistence.java` | World-scoped `setTransactionRecoveryBlocked`; txn write API |
| Legacy compat | `ActorPathLegacyProjectCompat.java` | Detach untrusted `sourcePathId`; keep local geometry |
| Route local accessors | `ActorRouteClip.java` | `getLocalWaypoints` / local interpolation/closed |
| New project | `TimelinePanel.java` | Always `beginResetTransaction`; `commitEmptyActorPathsForReset` before COMMITTED; rollback on failure |
| Tests | `Phase28C21PathPersistenceTest.java` | Behavioral T01–T28; removed failing C.2.0 audit class |
| Compat test updates | Phase2741* journals, C0 zip assertion | Schema v2 path fields; expect empty path entry |

---

## 3. C2-F01 / F02 / F03 evidence

### C2-F01 — crash recovery

- STAGE 3 backs up raw `actor_paths.json` bytes to `actor_paths.json.tx-bak` with length+SHA **before** any main write.
- STAGE 4 writes paths then COMMITTED (unchanged irreversibility).
- `recoverIncompleteTransaction` pre-verifies timeline + containers + paths, then restores all three (or deletes path file if `actorPathsExisted=false`).
- Java rollback restores path disk from **bak bytes**, not re-serialize-after-memory.
- Tests: T07 / T07b / T09 / T10–T13 / T16.

### C2-F02 — empty vs missing

- Save always embeds valid `{version,paths:[]}` entry.
- Load: ABSENT → legacy compat; PRESENT empty → clear; PRESENT non-empty → restore; 0-byte/corrupt → reject before commit.
- Tests: T01/T02/T03/T04/T05/T06.

### C2-F03 — new project transactional clear

- `beginResetTransaction` always runs when world dir exists (even without world-restore containers) and backs up paths.
- `commitEmptyActorPathsForReset` runs **before** COMMITTED proof.
- Failure → `rollbackIncompleteResetInProcess` + reload workspace; no success report.
- Tests: T19/T20.

---

## 4. Journal v1/v2 compatibility matrix

| Journal | Status | Behavior |
|---|---|---|
| v2 | IN_PROGRESS | Strict path fields; verify all bak; restore 3 domains; cleanup |
| v2 | COMMITTED | Cleanup only; never roll back (bak fields optional) |
| v1 | IN_PROGRESS | **Fail-closed**: no main rewrite; lock timeline+containers+paths; keep journal |
| v1 | COMMITTED | Cleanup only (same as before) |
| unknown / missing fields | any | RECOVERY_FAILED + locks |
| corrupted bak | v2 IN_PROGRESS | RECOVERY_FAILED; mains untouched; locks |

---

## 5. Three-domain transaction sequence

```
BACKUP (all domains) → write pending_switch IN_PROGRESS
MEMORY commit (containers → timeline → quiet path replace)
DISK write timeline → containers → actor_paths (incl. empty)
COMMITTED marker
FINALIZE / world-restore promote / cleanup
```

On any pre-COMMITTED failure: restore memory + restore disk from raw bak for all mutated domains.

---

## 6. Crash windows

| Window | Result |
|---|---|
| After path write, before COMMITTED | Restart restores A timeline+containers+paths |
| After COMMITTED | Keep B; cleanup leftovers |
| A had no paths file; B wrote one; crash | Restore deletes path file |
| Path bak missing/len/sha bad | RECOVERY_FAILED; protect scene |
| Recovery interrupted then fixed | Retry can RECOVERED (T15) |

Crash sims labeled **PARTIAL_CONTRACT** (disk scene). Production txn bak generation covered by **FULL_CONTRACT** T07b / T16.

---

## 7. Legacy migration (ABSENT entry)

1. Quiet-clear project path library (do not inherit current workspace).
2. For each route with `sourcePathId`: if local waypoints ≥ 2 → clear sourcePathId; else clear + diagnose.
3. Do not invent paths or merge geometry across clips.
4. First new Save embeds explicit snapshot.

---

## 8. Empty / corrupt snapshot handling

| Case | Result |
|---|---|
| Missing entry | Legacy |
| Valid empty JSON | Clear project paths |
| Valid non-empty | Restore |
| Zero-byte | Reject load |
| Corrupt JSON | Reject load |

---

## 9. New-project transaction

Documented in §3 F03. Path clear is no longer a post-COMMITTED `clearForProjectReset()` side effect.

---

## 10. Recovery-failure write protection

- `ActorPathPersistence.setTransactionRecoveryBlocked(path, true)` per world file.
- Ordinary create/edit/flush/save paths hit `requireWritableForSave`.
- Cleared on successful recovery / successful project commit finalize.
- Isolated across worlds (T26).

---

## 11. Memory replace & event isolation

- Project switch uses `replaceAllForProjectSwitch` — **no** `mirrorAllInLibrary`.
- User delete still uses `remove` → BoundGeometry bake (T28).
- Path tool reset remains post-COMMITTED `ActorPathController.resetForProjectSwitch`.

---

## 12. Dirty & Save As

- Path create via `ActorPathEditing.saveNew` bumps `editRevision` (T24).
- Save As A/B with same Path UUID: independent archives (T23).

---

## 13. Test evidence grades

| ID | Grade | Notes |
|---|---|---|
| T01/T06 | FULL | Legacy baked geometry |
| T02–T05 | FULL | Empty/nonempty/corrupt/0-byte |
| T07 | PARTIAL_CONTRACT | Disk IN_PROGRESS scene |
| T07b | FULL_CONTRACT | Production hooks prove bak before path write |
| T08/T27 | FULL | COMMITTED cleanup |
| T09–T15 | PARTIAL/FULL | Bak integrity + lock + retry |
| T16 | FULL_CONTRACT | Java inject before COMMITTED |
| T17/T18 | FULL | v1 fail-closed / v2 strict |
| T19/T20 | FULL | Reset path commit |
| T21–T26 | FULL | Quiet replace, isolation, dirty, standalone, locks |
| T28 | FULL | Shared delete bake regression |

---

## 14. Gradle result

```
.\gradlew.bat test build --rerun-tasks
3512 tests, 0 failures, 0 errors, 3 skipped
BUILD SUCCESSFUL
```

Skipped: same 3 pre-existing skips as prior phases (not path-persistence related).  
C.2.0’s five intentional audit failures are gone — replaced by behavioral contracts in `Phase28C21PathPersistenceTest`.

---

## 15. Remaining risks

- No real multi-JVM process-kill harness (PARTIAL_CONTRACT for hard crash).
- v1 IN_PROGRESS now fail-closed (stricter than pre-C.2.1 auto timeline restore).
- Actor registry / animations still world-global (C.2.2+).
- Reset abort reloads timeline via `loadFromFile`; edge cases if SAVE_GUARD already odd.

---

## 16. Device acceptance checklist

1. Save empty project → zip contains `actor_paths.json` empty snapshot.  
2. A→B switch, force-kill mid-load after paths written → reopen restores A paths.  
3. Open pre-path Format v2 project with shared route → motion uses local bake; no foreign path.  
4. New project with paths → empty library; Ctrl+S does not resurrect old paths.  
5. Save As B, edit B path, reopen A → A unchanged.  
6. Shared path delete still bakes last geometry.  
7. Recovery-failed world blocks path save until fixed.

---

## 17. Freeze confirmation

Untouched: ActorRouteSampler/Motion/Gait, path draw core, IK, Sodium/Iris, camera/audio/export cores, World Restore Journal format, chunk barrier, BlockEntity NBT, Timeline Schema v2, Archive Format v2 number.

---

## Stop

C.2.1 complete for ChatGPT review. **Do not start C.2.2.**
