# Phase 2.8-C.2.2-R1 — Actor Instance Transaction & Snapshot Finalization

**Baseline**: `cca3799f54e26580ad5bf564cce28568f0df8558`  
**Scope**: Strictly limited to C22-F01…F05 closure. No C.2.3.  
**Preserved**: Project-scoped actors/groups, `actor_registry.json`, PRESENT/ABSENT/NOT_APPLICABLE, journal v3, Archive Format v2, Timeline Schema v2, shared asset ownership.

---

## 1. Review findings → root causes

| ID | Issue | Root cause |
|---|---|---|
| **C22-F01** | Four-domain rollback not atomic | Actor registry memory/disk restore ran **outside** `performRollback`; memory failure ignored for `rollbackOk`; cleanup could run before registry disk restore |
| **C22-F02** | Archive may save stale pending | `snapshotJsonForArchive()` preferred `pendingSnapshot` over live registry |
| **C22-F03** | Pre-commit fail loses save opportunity / identity | `replaceAllInMemory` cleared in-place + discarded deferred; `commitEmptyActorRegistryForReset` discarded deferred before durable proof; rollback used deep-copy objects |
| **C22-F04** | Lenient v3 journal fields | Missing `replaceActorRegistry` / `actorRegistryExisted` silently defaulted to `false` |
| **C22-F05** | Snapshot validation gaps | Strict skin rejected all `/`; style non-finite fell back; no duplicate member check; legacy refs missed relation/camera LookAt |

---

## 2. Call chains (before → after)

### Open-project commit failure rollback

**Before:**  
`catch` → restore registry memory (log-only) → `performRollback` (timeline/containers/paths, may cleanup tx) → separate registry disk restore

**After:**  
`catch` → unified `performRollback(...)` including:
1. memory registry via `restoreLiveRegistrySession(liveInstance)` (affects `ok`)
2. memory paths / containers / timeline
3. restore prior recovery-block flags (all four domains)
4. disk restore for all participating domains including registry
5. **cleanup journal/baks only if `ok`**

### Archive save

**Before:** pending JSON if present → else live  
**After:** always `ActorRegistryPersistence.snapshot(live registry)`

### New-project empty registry disk commit

**Before:** `discardDeferredSaves()` then write empty  
**After:** disk-only empty write; discard only in `applyInMemoryActorClearAfterResetCommit` after durable proof

---

## 3. Files changed

| File | Change |
|---|---|
| `ProjectLoadTransaction.java` | Unified four-domain `performRollback`; strict v3 journal fields; no early discard on empty registry commit; test seams for memory/disk registry rollback |
| `ActorRegistryManager.java` | Live archive authority; reference-swap replace; `restoreLiveRegistrySession` + re-arm save from live |
| `ActorRegistryPersistence.java` | `requireSafeSkinReference` (relative OK, traversal rejected); `readStyleStrict`; duplicate group members rejected |
| `ActorRegistryLegacyProjectCompat.java` | Collect ActorTrack, relation targets, camera LookAt actor ids |
| `Phase28C22R1ActorInstanceFinalizationTest.java` | **New** T01–T16 |
| Fixture updates | C.2.1 / Phase2741 journals use V2 when path-only; C.2.2 T07 asserts live authority |

---

## 4. Four-domain rollback & recovery matrix

| Event | Timeline | Containers | Paths | Actor registry | Journal/baks |
|---|---|---|---|---|---|
| Pre-COMMITTED fail, all restores OK | restored | restored | restored | live instance restored + save re-armed | cleaned |
| Registry memory restore fail | best-effort | best-effort | best-effort | fail → `ok=false` | **kept** |
| Registry disk restore fail | may restore | may restore | may restore | fail → `ok=false` | **kept** |
| Incomplete `ok` | — | — | — | — | lock **all four** ordinary writes |
| `RECOVERY_FAILED` (corrupt v3 / bad bak) | untouched until verified | same | same | same | kept + locked |
| COMMITTED leftover | no pre-commit rollback | same | same | same | cleanup only |

COMMITTED-after-proof contract unchanged (no pre-commit rollback).

---

## 5. Snapshot authority & deferred save

| Rule | Behavior |
|---|---|
| Archive authority | **Live** `ActorRegistry` only |
| Deferred queue | Disk coalescing only; never overrides archive |
| Successful replace | Discard deferred for bound file; new registry is sole source |
| Pre-commit rollback | Restore **exact** pre-mutation registry instance; discard stale pending; `submit` fresh snapshot from live |
| New-project pre-proof | Do not discard deferred on empty disk write |

---

## 6. Journal version policy

| Schema | Policy |
|---|---|
| **v1** | Historical dual-domain; path/registry presence without v1 fields → lock (unchanged) |
| **v2** | Path domain required; no registry fields required |
| **v3** | **Must** declare `replaceActorRegistry` + `actorRegistryExisted`; missing = corrupt → `RECOVERY_FAILED` + lock |
| Corrupt / bad SHA | Verify **all** required baks before any main rewrite |

Fixtures that previously wrote “current schema” without registry fields were corrected to **V2**.

---

## 7. Snapshot validation & legacy refs

- Style: non-finite → reject snapshot (strict path).
- Group members: duplicate UUID → reject.
- Skin: allow `skins/<id>.png`; reject `..`, empty segments, absolute paths.
- Legacy ABSENT collect: ActorTrack ref, `ActorRelationClip.targetActorId`, camera `LookAtActorId`.
- Missing shared assets still do not block open (unchanged soft degrade).

---

## 8. Test evidence

Suite: `Phase28C22R1ActorInstanceFinalizationTest`

| ID | Focus | Grade |
|---|---|---|
| T01/T03 | Registry disk rollback fail → four-domain lock + journal kept | **BEHAVIOR** |
| T02 | Memory rollback fail → incomplete rollback message | **BEHAVIOR** |
| T04 | Full four-domain recover cleans journal | **BEHAVIOR** |
| T05/T06 | Stale pending ≠ archive for actor/group | **BEHAVIOR** |
| T07 | New-project pre-commit fail → identity + save opportunity | **BEHAVIOR** |
| T08 | Open fail → original Actor identity | **BEHAVIOR** |
| T09 | Successful switch drops old deferred | **BEHAVIOR** |
| T10 | v3 missing registry fields → RECOVERY_FAILED | **BEHAVIOR** |
| T11 | v2 journal still recovers | **BEHAVIOR** |
| T12 | Corrupt registry bak → no main mutation | **BEHAVIOR** |
| T13 | Non-finite style rejected | **CONTRACT** |
| T14 | Legal relative skin vs traversal | **CONTRACT** |
| T15 | Legacy relation + camera LookAt collection | **CONTRACT** |
| T16 | COMMITTED cleanup fail ≠ rollback | **BEHAVIOR** |

Real JVM kill / ImGui toasts: **MANUAL_REQUIRED** (not claimed).

---

## 9. Full Gradle

```text
.\gradlew.bat test build --rerun-tasks
```

| Metric | Result |
|---|---|
| Tests | **3567** |
| Passed | **3564** |
| Failures | **0** |
| Errors | **0** |
| Skipped | **3** |
| Build | **BUILD SUCCESSFUL** |
| Duration | **4m 13s** |
| New tests | **+14** vs C.2.2 3553 (`Phase28C22R1ActorInstanceFinalizationTest`) |
| Deleted | **0** |

---

## 10. Not yet verified on device

1. Real process kill mid Stage-4 with registry domain.  
2. Selection Hub / preview holding Actor refs across a failed open (identity restore covered in unit test; full UI path MANUAL).  
3. Path-domain early `discardDeferredSaves` in `commitEmptyActorPathsForReset` (out of R1 actor scope; unchanged).

---

## 11. Device acceptance checklist

1. Edit actor name while deferred save pending → Save Project → reopen archive → **new** name.  
2. Fail open (inject / corrupt) with Dirty actors → session actors & Ctrl+S still work.  
3. New Project cancel/fail before proof → actors remain; Save still writes them.  
4. Corrupt v3 pending_switch missing registry flags → domains locked; restart keeps evidence.  
5. Legacy project with camera LookAt actor + relation → reopen migrates needed actors only.

---

## 12. Stop

C.2.2-R1 complete. **Do not enter C.2.3** until review acceptance.  
Do not self-declare full actor-system freeze.
