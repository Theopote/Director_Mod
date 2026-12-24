# Phase 2.8-E.1 — Actor Path Drawing & Scene Editing Delivery

| Field | Value |
|---|---|
| Repository | Theopote/Director_Mod |
| Baseline | `1c571b69` (E.0 audit) |
| Nature | CONTROLLED PRODUCT IMPLEMENTATION |
| Production scope | Path draw/edit/projection/render/UI only |

## 1. Baseline

Started from `1c571b69`. E.0 docs read; ground-draw / projection from `cab34920` re-audited and fixed in this phase.

## 2. E.0 issue matrix

| ID | Issue | E.1 action |
|---|---|---|
| E01 | Confirm → motion arrange friction | **Partial** — Complete vs Apply separated; Apply requires actor + focuses Route; timeline RMB create deferred to E.2 |
| E02 | No insert on segment | **Fixed** — `ActorPathAnchorInsert` + controller/UI + preview |
| E03 | Timeline create Route entry | **Deferred** — E.2 |
| E04 | UI speed after trim | **Deferred** — E.2 |
| E05 | Gait weight after trim | **Deferred** — E.3 |
| E06 | Dead jump/terrain params | **Partial** — Advanced collapse + copy; no runtime rewrite |
| E07 | Direction arrows | **Fixed** — `ActorPathRenderer` tangent arrows |
| E08 | Property context after edit | **Partial** — Apply focuses Route; Cancel/Complete clear aids; no new selection manager |
| E09 | Length/speed readout | **Partial** — curve length in path info; speed UI → E.2 |
| 3.1 | Ground click appends point | **Fixed** |
| 3.2 | Distance-only decimate | **Fixed** |
| 3.3 | Cancel stroke incomplete | **Fixed** |
| 3.4 | Snap must stay optional | **Kept** — ANCHOR snap checkbox; aerial safe-band |

## 3. Ground-draw click root cause

`updateGroundDraw` appended on press (`appendGroundPoint(first)`), then on release treated unmoved strokes as “select” — but the point was already committed to `pathPoints`.

## 4. Stroke state & cancel

New `ActorPathGroundStroke`:

| Phase | Behavior |
|---|---|
| IDLE | No gesture |
| ARMED | Press recorded candidate + snapshot; **no mutation** |
| DRAWING | Motion ≥ ~0.2 blocks; origin then samples appended |
| Release SELECT | Restore snapshot; pick anchor |
| Release COMMIT | Keep points; **one** `syncDraftToStorage` |
| Cancel | Restore snapshot (mode switch / ESC / UI capture / playback lock / reset) |

## 5. Insert algorithm

`ActorPathAnchorInsert` projects onto **control polyline chords** (valid for LINEAR/SMOOTH/CATMULL controls). Insert index = segment start + 1. Midpoint-after-selection fallback. Preview while armed / near curve. Undo via existing library/route `Target.commit` when bound.

## 6. Ground projection decimation

`decimateDetailed` keeps:

- Start & end
- Height discontinuities ≥ `HEIGHT_KEEP` (0.35)
- Plan turns ≥ `TURN_KEEP_DEG` (28°)
- Spacing fill between keypoints

Over `maxAnchors`: importance thin (height + turn), set `budgetLimited` / truncated warning — **no silent long chord across stairs**.

## 7. Control-point budget

Insert refuses at 2048. Projection budget thinning + truncated warning; failed projection creates no library entry.

## 8. Render feedback

`ActorPathRenderer`: start/end emphasis, selected/hover colors, control polyline vs motion curve, direction arrows (~2.25 blocks), insert preview “+”, **skipped while exporting**.

## 9. UI entry

`EditorToolPropertyAdapter` regrouped: Info / Draw / Shape / Advanced / Actions (Cancel, Complete, Apply). No new Dockspace.

## 10. Complete vs Apply

- **Complete** (`finalizePath`): save/confirm geometry only — no Route clip.
- **Apply**: requires selected actor; editing existing instance commits only; library/draft uses `attach` and focuses wrapper; failure restores prior selection when possible.

## 11. Lifecycle

ESC cancels stroke → insert arm → drag → draft/clear. Mode switch cancels stroke. Deactivate/`resetState` clears gizmos, selection, insert preview, stroke. Export omits overlays.

## 12. Protection matrix

| Area | Status |
|---|---|
| Actor create/clone/group | Untouched |
| Route sampling / ONCE sourceLength | Untouched |
| Schema / Archive v2 | Untouched |
| Sodium/Iris | Untouched |
| Camera/audio/runtime ownership | Untouched |

## 13. Tests & build

Command: `.\gradlew.bat test build --rerun-tasks`

| Metric | Value |
|---|---|
| Status | **BUILD SUCCESSFUL** (2m 34s) |
| Tests | **3388** |
| Failures | **0** |
| Errors | **0** |
| Skipped | **3** |

New suites:

- `Phase28E1ActorPathEditingTest`
- `Phase28E1GroundProjectionConsistencyTest`

E.0 report build evidence (3370 / 0 / 3) remains valid for that commit; this phase adds path-editing coverage on top.

## 14. Modified files

**Production**

- `ActorPathController.java`
- `ActorPathGroundStroke.java` *(new)*
- `ActorPathAnchorInsert.java` *(new)*
- `ActorPathGroundProjection.java`
- `ActorPathRenderer.java`
- `EditorToolPropertyAdapter.java`
- `en_us.json` / `zh_cn.json`

**Tests / docs**

- `Phase28E1ActorPathEditingTest.java`
- `Phase28E1GroundProjectionConsistencyTest.java`
- This report

## 15. Freeze confirmation

No journal, chunk barrier, BlockEntity NBT, COMMITTED, Schema/Archive v2, containers, Sodium/Iris core, camera/audio core, actor runtime ownership, export snapshot format, or skeletal IK core changes.

## 16. Leftovers

- Timeline RMB Create Route (E.2)
- Duration/speed UI authority display (E.2)
- Gait `motionWeight` vs `sourceLength` (E.3)
- Multi-select anchors (deferred)
- Full Iris/Sodium visual MANUAL_REQUIRED

## 17. E.2 suggestions

1. Fix Route property effective speed → `getSourceLength()` for ONCE.
2. Dual-mode duration/speed presentation (single authority).
3. Optional track-menu Create Route.
4. Stronger post-Complete “Apply to actor” nudge when actor selected.

## 18. Manual acceptance

- [ ] ANCHOR: RMB add, LMB select/move, snap on/off aerial
- [ ] GROUND: click selects without add; drag paints; cancel restores
- [ ] Insert preview + insert + undo
- [ ] Project to ground on stairs keeps steps; original unchanged
- [ ] Arrows/start/end; export has no overlays
- [ ] Complete without Route; Apply focuses Route
- [ ] ESC / tool switch / play lock cleanup

## Stop

E.1 complete. Do **not** enter E.2 without review.
