# Phase 2.8-C.2.2 — Actor Instance Project Ownership

**Baseline**: `0e047874e5d3cbdd520338bd9c6dc9eaa567216b` (C.2.1-Final freeze)  
**Delivery**: `ec38bcb1e779032ae7dcdfa96428498131fe173a`  
**Scope**: Actor instances / groups belong to Director projects; shared asset libraries remain world-scoped.  
**Not in scope**: C.2.3 shared-asset packaging; path motion / gait / sampler; Archive Format v3; Timeline Schema v2; WRJ format.

---

## 1. Baseline & final commits

| Item | Value |
|---|---|
| Start | `0e047874` — C.2.1-Final |
| Feature | `c89f1747` — actor registry in archive + txn domain |
| Test sync | `ec38bcb1` — audit / journal-compat assertions for C.2.2 |
| C.2.1 path / Final suites | Retained as regression; Final T04/T05 hardened |

---

## 2. Actual actor data ownership

| Data | Ownership | Persistence | Notes |
|---|---|---|---|
| Actor UUID / name / type | **Project** | `actor_registry.json` (world dir + archive entry) | Instance identity |
| Appearance / limb / player model | **Project** | same | |
| Skin / customRig / customModel **ids** | **Project refs** → shared libs | ids in registry; binaries in world libs | Missing asset ≠ open failure |
| Actor groups + members | **Project** | same file (`groups[]`) | No separate group file |
| Actor tracks / spawn / route clips | **Project** | timeline | Existing |
| Actor paths | **Project** | `actor_paths.json` | C.2.1 |
| Animation / custom rig / custom model / skins | **Shared world library** | own world files | Not cleared on New Project |
| Preview entities / selection / tool state | **Runtime only** | not archived | Cleared on switch/reset |

**Single file**: actors + groups share `actor_registry.json` (archive entry `ENTRY_ACTOR_REGISTRY`).

**Lifecycle**: load via `DirectorProjectArchive.prepareAndValidate` → staging registry → `ProjectLoadTransaction` commit replaces memory + disk; New Project uses disk-empty then `applyInMemoryActorClearAfterResetCommit` after durable proof.

**Dirty**: actor create/edit/group commands go through `TimelineCommandBridge` / `StateChangeCommand` → model dirty; registry also uses `ActorLibrarySaveQueue`. `hasMeaningfulProjectContent` now true for actors/groups alone.

---

## 3. Actor snapshot format & compatibility

| Kind | Meaning |
|---|---|
| **PRESENT** | Entry exists (including valid empty `actors:[]`) |
| **ABSENT** | Legacy Format v2 ZIP without entry |
| **NOT_APPLICABLE** | Standalone timeline JSON import |

- New saves always embed `actor_registry.json` (empty snapshot ≠ missing).
- Zero-byte entry rejected (not a valid empty snapshot).
- Reuses existing Gson actor/group serialization (`ActorRegistryPersistence`).
- No preview entities, selection, or runtime caches.
- **ABSENT**: `ActorRegistryLegacyProjectCompat.resolveReferencedFromWorld` — only timeline-referenced actors (+ complete groups); never copies entire world registry; unresolved refs kept with diagnostics; tracks not deleted.
- Historical appearance not in old archives **cannot** be reconstructed — report does not claim otherwise.
- Re-save after legacy open writes a full PRESENT snapshot.

Archive Format stays **v2**; Timeline Schema stays **v2**.

---

## 4. Save / Open / Save As / New Project

### Save
`DirectorProjectArchive.saveArchive` → `ActorRegistryManager.snapshotJsonForArchive()` (pending deferred queue preferred over stale disk).

### Open
1. `prepareAndValidate` parses/validates registry **without** mutating global registry.  
2. `ProjectLoadTransaction.execute` after COMMITTED: `replaceAllInMemory`, disk write, discard deferred, clear preview, path/selection cleanup via existing workspace callback.

### Save As
Same UUID allowed across A/B; instance attributes independent in each ZIP (T05/T06).

### New Project
Disk-first (C.2.1 contract) + empty actor registry commit before proof; after durable proof: clear actors/groups/paths/timeline; keep Animation / CustomRig / CustomModel / skins; clear preview & selection.

---

## 5. Transaction domain & exception matrix

**Journal schema**: **v3** (current). v1/v2 still recoverable. Null v3 registry flags default to `false` (lenient leftover journals).

| Domain | Backup / SHA / bak | Recovery lock |
|---|---|---|
| Timeline | yes | SaveGuard |
| Containers | yes | recovery blocked |
| Actor Paths | yes | recovery blocked |
| **Actor Registry** | yes (`actor_registry.json.tx-bak`) | recovery blocked |

| Failure | Behavior |
|---|---|
| Pre-COMMITTED any domain write fail | Unified rollback (memory + disk); keep Dirty / unsaved actors |
| COMMITTED then cleanup fail | No pre-commit rollback (`durableProofEstablished`) |
| `RECOVERY_FAILED` | Lock all domains incl. registry; preserve baks |
| Deferred save after replace | `discard` on bound file — no stale overwrite |

World Restore Journal format **unchanged**.

---

## 6. Deferred save & Dirty

- Edits: `ActorProjectEditing` / deletion / placement → `saveImmediately` / `scheduleSave` + timeline Dirty via command bridge.
- Playback / scrub alone: no Dirty (unchanged).
- Project replace: `discardDeferredSaves` / `replaceAllInMemory` drops queue.
- Pre-commit New Project fail: memory actors retained; save opportunity kept.
- Meaningful content: actors or groups alone → true (closes C0 ACT-A-17).

---

## 7. Runtime handoff

- Same UUID, different instance: archive load replaces registry contents; preview cleared; `ActorSelectionHub` / path controller reset via existing project-switch cleanup.
- `ActorRuntimeController` / `ActorSelectionHub` **not** redesigned.
- Export archive bytes are immutable after write (T23).

---

## 8. Legacy migration

| Case | Behavior |
|---|---|
| ABSENT + refs resolvable | Subset registry from world |
| ABSENT + missing actor | Track kept; diagnostic |
| PRESENT empty | Clears prior workspace actors |
| Missing shared model/skin id | Open succeeds; refs retained (soft degrade) |
| After open → Save | Full PRESENT snapshot |

---

## 9. Test evidence & full build

### Primary suite
`Phase28C22ActorInstanceOwnershipTest` — T01–T25 behavioral coverage (22 `@Test` methods; several IDs combined).

| Grade use | Examples |
|---|---|
| **BEHAVIOR** | Round-trip, empty overwrite, New Project, rollback, locks, Save As isolation |
| **CONTRACT** | Export isolation, soft missing assets, journal v2 recover |
| **PARTIAL** | Deferred-prefer-pending archive capture under race |
| **MANUAL_REQUIRED** | Real process crash / ImGui toast (not claimed) |

### C.2.1-Final leftovers (merged)
| ID | Change |
|---|---|
| Final T04 | Attempts timeline + path + container autosave + registry writes under lock |
| Final T05 | Uses real `resetWorkspace` → `recoverIncompleteTransaction` unlock path (no manual unlock) |

### Full Gradle

```text
.\gradlew.bat test build --rerun-tasks
```

| Metric | Result |
|---|---|
| Tests | **3553** |
| Passed | **3550** |
| Failures | **0** |
| Errors | **0** |
| Skipped | **3** |
| Build | **BUILD SUCCESSFUL** |
| Duration | **4m 13s** |
| New tests | **+22** vs C.2.1-Final 3531 |
| Deleted tests | **0** |

---

## 10. Known limits

1. Shared animation / rig / model / skin **binaries** still world-scoped (C.2.3).  
2. ABSENT archives cannot restore historical appearance not present on disk.  
3. `ContainerPersistence.saveToFile` (txn path) bypasses recovery lock; ordinary autosave respects it (documented in Final T04).  
4. Real JVM kill / UI copy: **MANUAL_REQUIRED**.  
5. Archive total uncompressed budget still Format v2 defaults (registry counted inside existing timeline-sized cap per entry).

---

## 11. Device acceptance checklist

1. Open Project A with actors → New Project B → empty actors, shared animations still listed.  
2. Re-open A → same UUIDs / names / groups / tracks.  
3. Save As B, rename actor in B → A ZIP unchanged.  
4. Kill mid IN_PROGRESS open → restart recovers or locks all domains incl. registry.  
5. Kill after COMMITTED before cleanup → no pre-commit rollback; next start cleans leftovers.  
6. Legacy project without `actor_registry.json` → opens; Save writes snapshot; missing refs keep tracks.

---

## 12. Next-phase suggestion

**Stop here for code review.** Do **not** self-declare full actor-system freeze.

Suggested next: **Phase 2.8-C.2.3** shared creative asset library packaging (animations / rigs / models / skins), only after C.2.2 review acceptance.

Keep frozen: path sampler/motion/gait, WRJ format, Timeline Schema v2, Archive Format version number (v2 entry set may grow only by explicit phase).
