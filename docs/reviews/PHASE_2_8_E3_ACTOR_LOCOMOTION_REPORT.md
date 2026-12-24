# Phase 2.8-E.3 — Actor Facing, Gait & Locomotion Coordination

| Field | Value |
|---|---|
| Repository | Theopote/Director_Mod |
| Baseline | `ab274d9b345eb24a3065218eefa2ffab6dd8909e` |
| Nature | CONTROLLED CREATIVE CAPABILITY IMPROVEMENT |
| Scope | PRE-01..05 closures + E.3 facing / gait / coordination (no Archive v3, no Schema change) |

E.2-R1 accepted; PRE items folded into E.3 (no E.2-R2). Path specialty is **not** declared frozen.

---

## 1. PRE-01 … PRE-05

### PRE-01 — Path length cache (F01)

**Before:** `geometrySignature` hashed waypoint count, interpolation mode, first/mid/last points, and shared `geometryRevision`. Moving an intermediate independent control point (e.g. point 2 of 7) kept the memo and showed a stale length.

**After:** `ActorRouteMotionParams.geometrySignature` hashes **every** control point (x/y/z) plus mode, and for shared paths also `sourcePathId` + `ActorPathLibraryManager.geometryRevision()`.

`invalidateLengthCache()` is public and called on:

- Make Independent success
- Client disconnect / timeline detach (`DirectorClient`)
- Tests

Static `lengthClip` soft memo is cleared on project switch; no global cache framework added.

### PRE-02 — Terrain chord check (F02)

`pointNearAuthoredPolyline` now returns true only when **one** chord satisfies both XZ and Y slack. Different segments’ best XZ and best Y are never combined.

`reprojectedStaysOnChords` exposed for regression; stepped-polyline sample `(5,5,0)` rejects (would have passed under mixed mins).

### PRE-03 — Motion param validation (F03)

`setOnceSourceDuration` rejects:

- Zero / near-zero curve length
- Non-finite duration
- Non-finite curve length
- Non-finite or absurd final end (`start + duration > 1e6`)
- Non-finite derived speed

Failures leave start/end/sourceLength/speed/history untouched. ONCE average remains `length / sourceLength`; LOOP/PING_PONG remain authored speed.

### PRE-04 — Path editor handover (F04)

`openPathEditor`:

- Validates play/scrub, track lock/mute, clip mute, missing/locked library path **before** relying on a successful load
- Restores previous tool when activate or load fails (does not leave path tool stuck on failure)
- Edit Path / Make Independent disabled under the same `canEditAsset` gate

Make Independent commits the property session first, then bakes independent geometry and clears length memo so the next frame rebinds a fresh draft (no stale shared draft).

### PRE-05 — Test evidence

| Test | Change |
|---|---|
| `curveLengthMemoHitsSameGeometry` | No fake sample counter; asserts mid-point edit changes length |
| `selfIntersectMidpointUsesInterpolatedArc` | PARTIAL_CONTRACT — finite position + insert index |
| Missing-ref / edit-entry UI | Remain PARTIAL / MANUAL (no false ImGui proof) |

E0 audit `gaitMotionWeightUsesVisibleLength…` updated to expect **sourceLength** gating after E.3 fix.

---

## 2. Actual motion call chain

```
Timeline time
  → ActorRouteClip.sourceTime(t)          // source clock (offset + local)
  → ActorRouteMotion.once / stopTurn / distanceTravelled
  → distance along curve / signed direction / instantaneous speed
  → ActorRouteSampler.sampleAtDistance / facingAtDistance
  → EntityClipSampler.applyActorRoute     // position, rotation (if align), speed, routeLocalTime
  → ActorRouteGait (phaseCycles, motionWeight, sample/settle/applyJoints)
  → ActorPoseEvaluator (+ pose overrides)
  → LookAt / grip constraints (runtime)
  → Final actor pose
```

Production entry for tests: `EntityClipSampler.sampleSnapshot` / `sampleAt`.

---

## 3. Speed & source-clock authority

| Mode | Distance / average | Instantaneous speed |
|---|---|---|
| ONCE | `ActorRouteMotion.once` uses **sourceLength**; average = curveLength / sourceLength | once().speed(); **0** after source end / clamp |
| LOOP | authored `speed` × time | authored speed (constant) |
| PING_PONG + stop-turn | `stopTurn` travel legs | eased; **0** during in-place turn |
| SmoothTravel (ONCE) | eased progress | derivative of smoothstep × average |

Visible trim does **not** retime ONCE average. Gait `motionWeight` for ONCE uses **sourceLength** (ACT-A-06 / ACT-A-14 closure).

---

## 4. Facing modes & priority

| Capability | Behavior |
|---|---|
| Align to path on | Body yaw/pitch from route tangent (`facingAtDistance` / stop-turn facing); PING_PONG return leg negates |
| Align off | Sampler does not overwrite rotation (fixed / manual / other layers own body) |
| LookAt | Head (and optional maintain) after body pose — body not forced to face gaze target |
| Pose override | Can mask arms/legs/head/body over automatic gait joints |
| Endpoint stop-turn | In-place yaw during turn progress; gait weight follows turn speed |

No new persistent facing enum; product uses existing `alignRotationToRoute` + LookAt + pose overrides.

---

## 5. Gait phase & speed

- Phase is **distance-driven**: `phaseCycles = distanceTravelled / stride` (deterministic in source time).
- Intensity / walk↔run blend uses **sample.speed** (instantaneous), not visible duration.
- `motionWeight` releases start/stop for ONCE on source clock; zero at endpoints → no moonwalk.
- Trim does not restart phase for the same source local time.
- Automatic blend only when rig supports WALK and RUN and action is not explicit — other ActorTypes / profiles respected.

---

## 6. Bone / animation coordination (existing rules)

Documented, not redesigned:

1. Route owns **root position** (and optional body facing) while active.
2. Automatic gait fills locomotion joints unless pose override / explicit action / unsupported rig.
3. Pose overrides and shared/spawn animation layers apply per existing masks (arms can wave while legs gait).
4. LookAt solves head after body.
5. Grip / prop constraints after pose.
6. `ActorMovementSource` surfaces route vs transform conflict; transform override warned in inspector.

No new general animation layering system (deferred to D if needed).

---

## 7. Real fixes this round

1. Independent mid-waypoint length memo invalidation (all-point signature).
2. Same-segment terrain chord nearness.
3. ONCE duration edit rejects zero-length / non-finite / absurd end.
4. Path editor validate-then-activate + tool restore; lock/mute gates.
5. Make Independent commits session first + length cache clear.
6. Gait `motionWeight` uses `getSourceLength()` not visible length.
7. Align-to-path moved to Motion card; playhead instantaneous speed readout.
8. Length memo cleared on client disconnect.
9. Honest PRE-05 / E0 test evidence.

---

## 8. Deferred / not implemented

| Item | Status |
|---|---|
| New persistent facing modes beyond align on/off | Not required; reuse existing (`alignRotationToRoute` only) |
| Optional “apply walk when attaching route” UX | Deferred — still auto-infer from speed / explicit Action |
| Hide or document dead `jump*` route fields | Deferred — persist/copy only; not read by `applyActorRoute` |
| LookAt vs align-to-path priority copy in UI | Deferred — align checkbox present; no priority notes yet |
| Align + LookAt priority unit test | Deferred (D / E.R) |
| Physical foot IK / complex turn physics | Out of scope |
| New animation layering framework | Deferred (D) |
| Full ImGui edit-path / export pipeline auto proof | MANUAL_REQUIRED |
| Path specialty final freeze | **Not declared** |

Call-chain audit (explore): no `ActorPoseSampler`; composition is `EntityClipSampler` → `ActorRouteGait` / `ActorPoseEvaluator` → `ActorRuntimeController`. Transform clears `routeClip` when it wins; LookAt overlays after root placement.

---

## 9. UI changes

Four-section layout kept (asset / motion / timeline / advanced).

- Align-to-path promoted to Motion (high frequency).
- Playhead instantaneous speed (readonly).
- Edit Path + Make Independent share lock/mute/play disable.
- Advanced retains interpolation + ping-pong stop-turn.
- No new window; no Schema fields.

---

## 10. Performance evidence

| Concern | Finding |
|---|---|
| Length memo | Soft per-clip; invalidated by full geometry signature / project clear |
| Curve sampling | Existing `ActorRouteSampler` curve cache unchanged; no precision reduction |
| Gait | Pure functions of sample + profile; no frame accumulation |
| Facing | `facingAtDistance` windowed tangent; no new per-frame full resample beyond existing |

No unrelated performance rewrite. Call-count microbenchmarks not added (would not change production path).

---

## 11. Test evidence

Suite: `Phase28E3ActorLocomotionTest` (+ PRE fixes in E2-R1 / E0).

| ID | Topic | Grade |
|---|---|---|
| PRE-01 | Mid control point length | BEHAVIOR_VERIFIED |
| PRE-02 | Same-segment chord | BEHAVIOR_VERIFIED |
| PRE-03 | Duration reject | BEHAVIOR_VERIFIED |
| T01 | Straight facing | BEHAVIOR_VERIFIED |
| T03 | Fixed facing | BEHAVIOR_VERIFIED |
| T04 | U-turn yaw finite | PARTIAL_CONTRACT |
| T05 | Duplicate points | BEHAVIOR_VERIFIED |
| T06 | Vertical path | BEHAVIOR_VERIFIED |
| T07 | PING_PONG reverse | BEHAVIOR_VERIFIED |
| T08 | ONCE end speed 0 | BEHAVIOR_VERIFIED |
| T09 | SmoothTravel instant | BEHAVIOR_VERIFIED |
| T10 | Trim keeps gait | BEHAVIOR_VERIFIED |
| T12 | Retime same arc phase | BEHAVIOR_VERIFIED |
| T13 | Zero speed gait | BEHAVIOR_VERIFIED |
| T19 | Seek determinism | BEHAVIOR_VERIFIED |
| T23 | Shared revision length | PARTIAL_CONTRACT |
| T24 | Unsupported rig | PARTIAL_CONTRACT |
| E3-10 UI / export | — | MANUAL_REQUIRED |

---

## 12. Build result

Command:

```text
.\gradlew.bat test build --rerun-tasks
```

| Metric | Value |
|---|---|
| Status | BUILD SUCCESSFUL |
| Tests | 3,462 completed (3 skipped) |
| Failures / errors | 0 / 0 |
| Duration | 4m 4s |

---

## 13. Modified files

- `src/main/java/com/director/ui/actor/path/ActorRouteMotionParams.java`
- `src/main/java/com/director/ui/actor/path/ActorPathGroundProjection.java`
- `src/main/java/com/director/ui/properties/adapters/ActorRouteClipPropertyAdapter.java`
- `src/main/java/com/director/actor/runtime/ActorRouteGait.java`
- `src/main/java/com/director/client/DirectorClient.java`
- `src/main/resources/assets/director/lang/en_us.json`
- `src/main/resources/assets/director/lang/zh_cn.json`
- `src/test/java/com/director/actor/runtime/Phase28E3ActorLocomotionTest.java` *(new)*
- `src/test/java/com/director/ui/actor/path/Phase28E2R1RouteMotionClosureTest.java`
- `src/test/java/com/director/actor/path/Phase28E0ActorPathSystemAuditTest.java`
- `docs/reviews/PHASE_2_8_E3_ACTOR_LOCOMOTION_REPORT.md` *(this file)*

---

## 14. E.R device acceptance suggestions

1. Independent 7-point path: move point 2; inspector curve length + ONCE duration-by-speed update immediately.
2. Shared library edit: both bound actors update length; undo restores.
3. Edit Path with missing ref / locked path / while playing: error, previous tool restored.
4. Make Independent with pending panel drag: commits then rebinds; no silent discard.
5. Align on vs off on curve + LookAt at building: body follows path, head looks.
6. SmoothTravel ONCE: gait slows at ends, stops at endpoint (no slide).
7. Trim left/right: mid-source gait phase continuous vs untrimmed.
8. PING_PONG with stop-turn: in-place turn, gait pauses during turn.
9. Seek / reverse scrub / export same frame: pose matches.
10. Cow / custom idle-only style actor: no forced player walk cycle.

---

## 15. Freeze boundary confirmation

**Not modified:** Timeline Schema v2, Archive Format v2, World Restore Journal, chunk persistence barrier, BlockEntity NBT, COMMITTED transaction boundary, containers, Sodium/Iris, camera/audio cores, Actor Runtime ownership, export resource snapshots, general IK core, project asset ownership architecture.

Did not enter C.2 / D. Did not redesign the whole actor UI. Did **not** announce path-specialty final freeze.
