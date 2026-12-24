# Phase 2.8-E.1-R1 — Actor Path Editing Correctness

| Field | Value |
|---|---|
| Repository | Theopote/Director_Mod |
| Baseline | `6d9c89f2` |
| Nature | STRICT CORRECTIVE PATCH |
| Scope | Geometry-layer correctness only — no E.2/E.3 |

## 1. Baseline

Started from E.1 delivery `6d9c89f2`. Preserved E.1 features (stroke FSM, insert UI, arrows, Complete/Apply split).

## 2. R01–R06 matrix

| ID | Issue | Resolution |
|---|---|---|
| R01 | Budget thin keeps distant end, deletes terrain keys | **Refuse** when necessary height/turn keys exceed budget; never invent end-to-end chords. Optional spacing may drop; necessary never. Chord validation via `chordsRespectTerrainKeys`. |
| R02 | Null origin blocks DRAWING; move lies about mutation | First valid sample becomes origin; `move` returns true only when points change |
| R03 | Insert preferred control chord | LINEAR → chord; SMOOTH/CATMULL → position on sampled curve + control interval index |
| R04 | insertAnchor ignored sync / allowed append | Strict `1..size-1`; rollback points/selection on sync failure |
| R05 | Failure restored only first selection | Failure path **does not mutate** selection (multi-select preserved) |
| R06 | Length recomputed every frame | Local `geometryRevision` cache on `getCurveLengthBlocks` |

## 3. Ground projection validity

- Necessary keypoints = start, end, Δy ≥ `HEIGHT_KEEP`, plan turns ≥ `TURN_KEEP_DEG`.
- If `necessaryCount > maxAnchors` → empty result + localized refusal (no asset).
- Surviving LINEAR bake must not skip unmarked height/turn keys between kept anchors.
- `ActorPathEditing.projectToGround` still refuses `!valid()`; original path untouched.

## 4. Budget strategy

**Prefer refuse over fake truncate.** Keeping the original distant endpoint while deleting middle stairs is not truncation — it is an illegal chord. Users shorten/split paths when refused.

## 5. Ground stroke

`IDLE → ARMED → DRAWING`:

- Press with null candidate stays ARMED.
- First non-null `move` sample sets `origin` (no DRAWING yet).
- Threshold vs origin starts DRAWING and appends origin + sample.
- `move` false when capped / duplicate spacing / still arming.
- Cancel restores snapshot; controller clamps `selectedAnchorIndex` only when a stroke was active.

## 6. Curve insert

`nearestPreferringCurve` / `midpointAfter(..., mode)`:

- Map arc position on `ActorRouteSampler.sampleCurvePositions` to control interval.
- Return **curve** coordinates (not chord re-projection).
- Reject near-endpoint duplicates.

## 7. Commit rollback

`insertAnchor` snapshots points + selection; on `!syncDraftToStorage()` restores both and gizmo. Delete path reloads bound source if sync fails.

## 8. Selection isolation

`applyPathToSelectedActor` only calls `selectItem` after successful attach/commit. Catch block no longer rebuilds selection.

## 9. Performance

Dirty-flag length cache only. Renderer still samples when editing (unchanged). No global cache system. Visuals MANUAL_REQUIRED.

## 10. Tests

- New: `Phase28E1R1PathCorrectnessTest` (T01–T23 coverage)
- Strengthened: `Phase28E1GroundProjectionConsistencyTest.t16…` — refuses illegal budget results

## 11. Build

Command: `.\gradlew.bat test build --rerun-tasks`

| Metric | Value |
|---|---|
| Status | **BUILD SUCCESSFUL** (4m 7s) |
| Tests | **3400** |
| Failures | **0** |
| Errors | **0** |
| Skipped | **3** |

E.1 was 3388; this patch adds R1 correctness coverage.

## 12. Files

**Production:** `ActorPathGroundProjection.java`, `ActorPathGroundStroke.java`, `ActorPathAnchorInsert.java`, `ActorPathController.java`, `en_us.json`, `zh_cn.json`

**Tests/docs:** `Phase28E1R1PathCorrectnessTest.java`, `Phase28E1GroundProjectionConsistencyTest.java`, this report

## 13. Freeze

No Schema/Archive v2, journal, chunk barrier, BlockEntity, COMMITTED, containers, Sodium/Iris, camera/audio, runtime ownership, export snapshot, skeletal/IK, Route motion sampler, or gait algorithm changes. Did not enter E.2/E.3.

## 14. Unverified (MANUAL_REQUIRED)

- In-world stroke with null-then-valid ground hits
- Iris/Sodium arrow/overlay visuals
- Export frame without overlays (code-gated; visual check)

## 15. E.2 suggestions

1. Route UI effective speed → `getSourceLength()` for ONCE.
2. Duration/speed presentation dual-mode (single authority).
3. Timeline create-Route discoverability.
4. Post-Complete Apply nudge when actor selected.

## Stop

E.1-R1 complete. Await review — do not expand scope.
