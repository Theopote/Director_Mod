# Phase 2.8-E.2 — Actor Route Motion & Timeline Authoring

| Field | Value |
|---|---|
| Repository | Theopote/Director_Mod |
| Baseline | `7ea5027c2308f5c4341e5f39d39d7bd0b2660e1a` |
| Nature | CONTROLLED PRODUCT IMPLEMENTATION |
| Scope | PRE E.1-R1 leftovers + Route motion time/speed authoring; no E.3 |

## 1. Actual baseline

Started from E.1-R1 `7ea5027`. Preserved path editing (stroke, insert, projection refuse). Did not rewrite `ActorRouteSampler` runtime motion sampling; only added authoring-tagged `sampleCurveWithSegments`.

## 2. PRE-01 … PRE-05

| ID | Issue | Result |
|---|---|---|
| PRE-01 | Curve length cache invalidation | **Done.** `ActorPathController.bumpGeometry()` on add/delete/insert, drag cancel, interpolation switch, load/clear/reload, stroke mutate. Local revision only — no global cache framework. |
| PRE-02 | Self-intersect interval localization | **Done.** Insert uses `ActorRouteSampler.sampleCurveWithSegments` segment tags; no post-hoc nearest-control remapping for SMOOTH/CATMULL. Runtime sample path unchanged. |
| PRE-03 | Ground projection chord validity | **Done.** `linearAnchorsPassTerrain` reuses `GroundRoute.compile` / `Terrain`. Budget refuse retained. Illegal end-to-end chords fail validation. |
| PRE-04 | Real failure / Undo tests | **Done.** `t18` forces bound save failure + point rollback; `t19` insert Undo/Redo; budget `project()` refuse; obstacle chord; select-without-mutate stroke. |
| PRE-05 | Localized projection errors | **Done.** `projectMessage` uses distinct keys: `project_too_few_anchors`, `project_sample_invalid`, `project_no_ground`, `project_budget_refused`, `project_result_too_short`, `project_chord_blocked` (en/zh). |

## 3. Route time semantics table

| Field | Source | Authority | Persisted | UI edit | Trim | Stretch/Retime | Runtime | Export |
|---|---|---|---|---|---|---|---|---|
| `startTime` | `EntityClip` | Timeline placement | Yes | Timeline / panel | Moves with left trim | Move only | Sampler window | DTO |
| `visibleLength` (`getLength`) | `end-start` | Visible window | Via start/end | Visible duration | Changes | Not speed | Gate / display | Via range |
| `sourceLength` | Stored or falls back to visible | **ONCE source clock** | Yes (`sourceLength`) | Source duration / by-speed | Preserved | Explicit retime | `ActorRouteMotion.once` | DTO |
| `sourceOffset` | Slip / left trim | Source phase | Yes | Readout (slip via trim) | Updates | Keep on retime | `sourceTime()` | DTO |
| `localTime` | `scene - start` | Derived | No | — | — | — | Sampler | — |
| `sourceTime` | `local + offset` | Derived | No | — | — | — | Motion | — |
| `curveLength` | Sampled geometry | Path asset | No (computed) | Read-only | — | — | Length/speed | — |
| `effectiveSpeed` (ONCE avg) | `curveLength / sourceLength` | **Derived** | No (speed field mirrored) | Display / by-speed entry | Unchanged | Changes with retime | Instantaneous via motion | — |
| `motionMode` (`LoopMode`) | Clip | Authored mode | Yes | Loop combo | — | — | Motion branch | DTO |

No second persistent motion-time authority was added. `ControlMode` is UI-only.

## 4. Motion parameter authority

For ONCE:

\[
v_{\mathrm{avg}} = L / T_{\mathrm{source}}
\]

- Dual entry (by duration / by speed) both call `ActorRouteMotionParams`.
- Switching control mode does not dirty the project.
- Trim must not inflate average speed (visible ≠ source).
- Shared path geometry edits update `L` display; referenced clips keep timeline / source clock unless user retimes.

LOOP / PING_PONG: average/travel uses authored `speed` (existing runtime).

## 5. Trim / Slip / Move / Retime

| Op | Behavior |
|---|---|
| Trim | `trimTimeRange` — visible window + `sourceOffset` / stored `sourceLength`; average ONCE speed unchanged |
| Slip | Phase via `sourceOffset` (existing clip clock) |
| Move | `setTimeRange` translate — speed/source unchanged |
| Retime | `setOnceSourceDuration` / `setOnceAverageSpeed` — explicit; trimmed clips update source clock only |

Ordinary trim is not converted into retime. Non-actor track editors untouched.

## 6. Motion modes

| Mode | `sourceLength` | Period | Average speed | Notes |
|---|---|---|---|---|
| ONCE | Full travel time | One pass | `L / sourceLength` | SmoothTravel affects instantaneous profile only |
| LOOP | Visible/source as stored | Continuous at `speed` | Authored `speed` | No new loop modes |
| PING_PONG | As stored | Out-and-back (+ optional stop-turn) | Authored `speed` | Endpoint turn unchanged |

## 7. Route create entry matrix

| Entry | Creates path asset | Creates Route clip | Notes |
|---|---|---|---|
| Complete / `finalizePath` | Yes (`saveNew`) | No | Complete ≠ Apply |
| Apply / `applyPathToSelectedActor` | No (may sync library) | Yes (`attach`) | Selects created/updated clip on success; failure does not clear multi-select |
| Library save | Yes | No | |
| Shared apply (`attach` + `sourcePathId`) | Ref | Yes | Ownership preserved |
| Make independent | Bake into clip | No new clip | Other refs unchanged |
| Copy / timeline menus | Existing commands | Existing | Unchanged policy |

## 8. Route vs Spawn

Existing runtime/sampler relationship retained. Routes may be authored outside Spawn (legal data); no auto Spawn expand/create. Locked/muted/playback still reject property commits. Overlap rejects via existing `rejectOverlap`.

## 9. Shared / independent ownership

Verified: shared length updates without retiming refs; independent bake clears `sourcePathId` and isolates geometry; copy/attach reference semantics unchanged. No Archive Format upgrade.

## 10. Property panel

`ActorRouteClipPropertyAdapter` regrouped:

- A Path asset (ownership, curve length)
- B Motion (control mode UI-only, source duration / avg speed, loop)
- C Timeline (visible duration, source offset readout)
- D Advanced (interpolation, align, ping-pong turn)

Uses existing Cards / ImGui dockspace. No new window. Orientation/gait not redesigned.

`ActorPathMovementPropertyUI` ONCE speed now uses `getSourceLength()`.

## 11. Feature protection matrix

| Area | Status |
|---|---|
| Timeline Schema v2 | Untouched |
| Archive Format v2 | Untouched |
| Journal / chunk barrier / BlockEntity | Untouched |
| COMMITTED / containers / Sodium/Iris | Untouched |
| Camera / audio / Actor Runtime ownership | Untouched |
| Export snapshot / skeletal / IK / gait / facing core | Untouched |
| Route runtime sampler rewrite | Not done (tagged authoring helper only) |

## 12. Edit transactions

`ActorRoutePropertyEditSession` captures source clock with geometry/time/speed. One gesture → one Undo. ESC / stale target cancel. Control-mode toggle does not commit. Existing NumericFieldReset / gesture patterns reused.

## 13. Performance

- Controller length cache + `geometryRevision` (local).
- No per-frame library file I/O added.
- Panel uses computed length helpers; no global cache manager.

## 14. Automated test evidence

Suite: `Phase28E2RouteMotionAuthoringTest` (+ strengthened `Phase28E1R1PathCorrectnessTest`).

| ID | Topic | Evidence |
|---|---|---|
| T01 | ONCE source vs avg speed | BEHAVIOR_VERIFIED |
| T02–T03 | L/R trim keeps avg speed | BEHAVIOR_VERIFIED |
| T04 | Slip phase | BEHAVIOR_VERIFIED |
| T05 | Move keeps speed | BEHAVIOR_VERIFIED |
| T06–T07 | Duration/speed dual entry | BEHAVIOR_VERIFIED |
| T08 | Control mode UI-only | BEHAVIOR_VERIFIED |
| T09 | Illegal/zero length | BEHAVIOR_VERIFIED |
| T10 | Trimmed explicit retime | BEHAVIOR_VERIFIED |
| T11–T12 | LOOP / PING_PONG | BEHAVIOR_VERIFIED |
| T13–T16 | Complete vs Apply / fail selection | BEHAVIOR_VERIFIED |
| T17–T19 | Spawn / lock / overlap | PARTIAL_CONTRACT |
| T20–T22 | Shared / independent | BEHAVIOR_VERIFIED |
| T23–T25 | Undo / persist / sample agree | BEHAVIOR_VERIFIED |
| T26–T27 | Cache + PRE regression | BEHAVIOR_VERIFIED |
| T28 | Prior suites present | PARTIAL_CONTRACT (full green via Gradle) |

## 15. Build result

Command: `.\gradlew.bat test build --rerun-tasks`

| Metric | Value |
|---|---|
| Status | **BUILD SUCCESSFUL** (4m 21s) |
| Tests | **3427** |
| Failures / Errors | **0 / 0** |
| Skipped | **3** |

E.1-R1 was 3400; this phase adds E.2 authoring coverage and PRE regression tests.

## 16. Modified files

**Production**

- `ActorRouteSampler.java` — `sampleCurveWithSegments` / `SegmentSample`
- `ActorPathAnchorInsert.java` — segment-tagged insert
- `ActorPathController.java` — cache bumps
- `ActorPathEditing.java` — Target tracks source clock
- `ActorPathGroundProjection.java` — per-reason messages + `linearAnchorsPassTerrain`
- `ActorRouteMotionParams.java` — **new** dual-entry helpers
- `ActorRoutePropertyEditSession.java` — source clock in State
- `ActorRouteClipPropertyAdapter.java` — panel regroup + ONCE authority UI
- `ActorPathMovementPropertyUI.java` — ONCE uses `sourceLength`
- `en_us.json` / `zh_cn.json` — route panel + projection keys

**Tests / docs**

- `Phase28E1R1PathCorrectnessTest.java`
- `Phase28E2RouteMotionAuthoringTest.java` — **new**
- `PHASE_2_8_E2_ROUTE_MOTION_AUTHORING_REPORT.md` — this file

## 17. Freeze confirmation

No Schema/Archive v2, journal, chunk barrier, BlockEntity, COMMITTED, containers, Sodium/Iris, camera/audio, runtime ownership, export snapshot, skeletal/IK, gait, or facing-core changes. Did not enter E.3.

## 18. Unverified (MANUAL_REQUIRED)

- In-game ImGui panel interaction (control mode toggle feel, drag gesture Undo)
- Real Minecraft terrain projection / chord clearance beyond synthetic `Terrain` doubles
- Full timeline trim/slip gizmos UX vs property panel parity
- Export frame visual vs preview under easing (avg vs instantaneous labeling in UI copy)

## 19. E.3 suggestions

1. Orientation / gait depth (explicitly deferred).
2. Stronger Spawn effectiveness hints without deleting legal history.
3. Optional user action: “keep speed when shared path length changes”.
4. Manual acceptance of property panel layout in Minecraft UI scale.

## Stop

E.2 complete. Await code review — do not enter E.3.
