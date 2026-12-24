# Phase 2.8-E.0 — Actor Path & Locomotion System Audit

| Field | Value |
|---|---|
| Repository | Theopote/Director_Mod |
| Prompt baseline | `411335ba` (UX.5) |
| Audit HEAD | `cab34920` (path Make Unique `28659b2f` + ground draw/project) |
| Nature | PRODUCT AND TECHNICAL AUDIT ONLY |
| Production edits | **0** |
| Allowed additions | Review docs + behavior contract tests |

Companion docs:

- [ACTOR_PATH_FUNCTION_INVENTORY.md](../design/ACTOR_PATH_FUNCTION_INVENTORY.md)
- [ACTOR_PATH_CREATIVE_WORKFLOW.md](../design/ACTOR_PATH_CREATIVE_WORKFLOW.md)
- [ACTOR_PATH_SYSTEM_IMPLEMENTATION_PLAN.md](../design/ACTOR_PATH_SYSTEM_IMPLEMENTATION_PLAN.md)

---

## 1. Call chain & ownership

```
UI entry
  ActorPathLibraryPanel / Path tool / ActorPathMovementPropertyUI
    → ActorPathController (draft waypoints, DrawMode ANCHOR|GROUND_DRAW)
    → ActorPathEditing (library Target / route Target, saveNew, attach, switchPath, makeIndependent, projectToGround)
      → ActorPathDefinition (world library asset)  OR  ActorRouteClip baked waypoints
Timeline
  ActorTrack + ActorRouteClip (sourcePathId live bind | independent)
Playback
  EntityClipSampler.applyActorRoute
    → ActorRouteMotion.once|stopTurn + ActorRouteSampler.sampleAtDistance / facingAtDistance
    → EntitySample.{position,rotation,speed,routeClip,routeLocalTime}
Runtime
  ActorRuntimeController placement → optional ActorRouteGait → LookAt overlay
```

**Ownership**

| Object | Owner | Notes |
|---|---|---|
| `ActorPathDefinition` | World path library | Reusable geometry |
| `ActorRouteClip` | ActorTrack / timeline | Schedule + bind or bake |
| `sourcePathId` | Clip → library | Live sync on library edit |
| Independent route | Clip waypoints only | After `makeIndependent` |
| Draft in controller | Session-local until confirm/sync | Unsaved paths stay local |

---

## 2. E0-01 Inventory summary

See function inventory. Highlights:

| Status | Items |
|---|---|
| COMPLETE | Create, draw (anchor+ground), add/move/delete points, curves, copy/rename/delete library, reuse/bind, makeIndependent, projectToGround, Undo for bind/geometry, Apply→Route |
| PARTIAL | Length readout, live scrub preview, gait auto-walk, jump fields (persisted, unused by authored sampler) |
| MISSING | Insert on segment, multi-select, closed path, reverse geometry, direction arrows, timeline RMB Create Route |
| MANUAL_REQUIRED | Export/scrub parity S12/S15; simultaneous root keys + route |

---

## 3. E0-02 Scene interaction

| Input | Behavior (source) |
|---|---|
| Enter path tool | Controller `begin` + TOOL property context |
| ANCHOR LMB | Pick/select anchor / gizmo |
| ANCHOR RMB | Add waypoint |
| GROUND_DRAW LMB drag | Sample ground points; click selects without leaving mode |
| Del | Delete selected anchor (min 2 when bound) |
| ESC / Cancel | Abort draft / leave |
| Confirm | `saveNew` or commit editing target |
| Play/scrub | Draft editing suspended |

**Confirmed friction (code):** dual DrawMode in one tool (intentional); no insert; single selection; no travel arrows in `ActorPathRenderer`; Apply is separate from Confirm (does not auto-enter motion arrange).

**Must not change:** global LMB/RMB actor/path contracts already accepted.

---

## 4. E0-03 Geometry & sampling

- Interpolation: LINEAR / SMOOTH (corner blend) / CATMULL via `ActorRouteSampler`.
- Length + arc table: cached per clip identity (`CURVES`); invalidated when controls/mode diverge.
- ONCE travel: **arc progress from `getSourceLength()`** (`ActorRouteMotion.once`).
- LOOP/PING_PONG: speed × time; ping-pong may negate facing; optional stop-turn.
- No closed-path topology.
- **Not modified this phase.** Potential corner cases (duplicate points, zero segments) rely on existing sampler guards — no new performance claims without measurement.

---

## 5. E0-04 Route create loops

| Case | Code path | Easy? |
|---|---|---|
| A No path | Tool confirm → Apply/attach | Medium — multi-panel |
| B Has path | Apply / Movement UI | Medium |
| C No Spawn | Route can exist; actor invisible | Failure mode soft |
| D Spawn + create | No RMB Create Route | Must use tool Apply |
| E Multi routes | Non-overlap enforced | OK |
| F Shared | Live `sourcePathId` | OK |
| G Edit shared | Library commit updates all | OK |
| H Delete used | Rejected while referenced | OK |

---

## 6. E0-05 Timeline / ACT-A-06 / ACT-A-14

**Runtime (CONFIRMED fixed for motion):**

```702:706:src/main/java/com/director/timeline/playback/entity/EntityClipSampler.java
        float sourceLength = Math.max(0.0001f, active.getSourceLength());
        ...
        float effectiveSpeed = fit ? curveLength / sourceLength : Math.max(0.05f, active.getSpeed());
```

`ActorRouteMotion.once` also uses `getSourceLength()`. Covered by `Phase273R1ActorTrimSourceTimeTest`.

**Remaining mismatches (CONFIRMED by audit test):**

1. **UI** `ActorRouteClipPropertyAdapter` shows effective speed as `curveLength / clip.getLength()` — after trim, **overstates** speed vs runtime.
2. **Gait** `ActorRouteGait.motionWeight` uses `getLength()` for ONCE ramp window — after trim, late `routeLocalTime` can force weight 0 while motion still runs (`Phase28E0ActorPathSystemAuditTest`).

Duration edit on ONCE still changes visible range (and when untrimmed, sourceLength follows length); Slip/trim preserve source clock by design.

---

## 7. E0-06 Facing

| Layer | Authority |
|---|---|
| Route body yaw/pitch | `alignRotationToRoute` + sampler facing / stop-turn facing |
| Ping-pong reverse | Direction negate when in return half |
| LookAt | Applied after placement in `ActorRuntimeController` — can overlay path facing |
| Bone anim | Local joints |
| Root keyframes | Separate spawn/transform path — MANUAL_REQUIRED if concurrent with route |

---

## 8. E0-07 Gait

- Distance phase: `ActorRouteGait.phaseCycles` ← `ActorRouteMotion.distanceTravelled` (good).
- Auto walk/run blend only when action is WALK/RUN and not always “apply walk on Apply”.
- `motionWeight` trim issue → E.3.
- No new animation engine required.

---

## 9. E0-08 UI matrix (disposition)

| Entry | Class |
|---|---|
| Path library | KEEP |
| Path tool + modes | KEEP / REPAIR (post-confirm flow, visuals) |
| Route / Movement properties | KEEP / REPAIR (duration↔speed presentation) |
| Timeline RMB Create Route | MISSING → E.2 decide KEEP-missing vs add |
| Jump/terrain advanced | ADVANCED / HIDE for authored paths |

---

## 10. E0-09 Parameters

Single authority already exists:

- ONCE → duration/`sourceLength` drives travel; speed derived.
- LOOP/PING_PONG → speed drives travel.

**Do not add a second conflicting speed authority.** Ideal dual-mode UI is presentation-only over this model. Fold jump* into advanced.

---

## 11. E0-10 Lifecycle

Shared live bind, copy, makeIndependent, delete-with-refs, save/load tested in path editing tests. World library vs project archive ownership nuances → defer detail to **C.2** (no Archive v2 changes here).

---

## 12. E0-11 Performance

Evidence: `ActorRouteSampler` caches curve/length per clip; rebuild when waypoints/mode change. **No measured bottleneck claimed.** Dragging invalidates via sampling revision — expected. Multi-actor share of library path: each clip samples independently (acceptable unless profiling says otherwise).

---

## 13. E0-12 UX.5 leftovers

| ID | Finding | Status |
|---|---|---|
| A | `PropertiesPanel` on ROOT/BONE: if `render` returns false → `renderProjectPanel()` | POTENTIAL — arbitration/`isInspecting`/`snapshot` usually align; stale edge → overview flash |
| B | Make Unique → `cancelNumericDraft()` | MANUAL_REQUIRED — discards uncommitted numeric draft by design against stale asset |
| C | Path anchors vs actor/tool selection | PARTIAL — tool owns anchors while active; competition when leaving tool |
| D | After path edit, property target restore | PARTIAL — Apply focuses Route; Confirm alone may leave tool context |

---

## 14. Scenarios S01–S15

See [ACTOR_PATH_CREATIVE_WORKFLOW.md](../design/ACTOR_PATH_CREATIVE_WORKFLOW.md). No fabricated device results; maturity from code + existing tests.

---

## 15. Prioritized issues

### P1 — Core creation friction

| ID | Issue | Evidence | Fix hint | Scope |
|---|---|---|---|---|
| E0-P1-01 | Confirm path ≠ enter motion arrange | Controller confirm vs separate Apply | E.1/E.2: after confirm offer Apply/focus Route | Path tool UX |
| E0-P1-02 | No insert / multi-select anchors | `ActorPathController` single index | E.1 | Controller + renderer |
| E0-P1-03 | No timeline Create Route discoverability | No RMB create route | E.2 menu or stronger Apply | Timeline / Movement UI |

### P2 — Motion correctness / incomplete

| ID | Issue | Evidence | Fix hint | Scope |
|---|---|---|---|---|
| E0-P2-01 | UI effective speed uses `getLength()` | `ActorRouteClipPropertyAdapter` L140–142 | Use `getSourceLength()` for ONCE display | Adapter only |
| E0-P2-02 | Gait `motionWeight` uses `getLength()` | `ActorRouteGait` L20–21 + audit test | Align ramp to `getSourceLength()` | Gait |
| E0-P2-03 | Jump/terrain authored dead | Fields persist; sampler ignores GroundRoute for authored | Hide advanced / document bake-only | UI |
| E0-P2-04 | LookAt vs align-to-path | Runtime order | E.3 clarify / priority UI | Runtime docs + light UX |

### P3 — Workflow / feedback

| ID | Issue | Fix |
|---|---|---|
| E0-P3-01 | No direction arrows | E.1 renderer |
| E0-P3-02 | Weak path length “格” readout | E.1/E.2 |
| E0-P3-03 | Dual-mode duration/speed presentation | E.2 presentation-only |

### P4 — Visual / copy

Minor i18n/hints — defer to F.

**No P0 path data-corruption found** in this audit (delete-while-referenced blocked; undo present for key edits).

---

## 16. Implementation plan

See [ACTOR_PATH_SYSTEM_IMPLEMENTATION_PLAN.md](../design/ACTOR_PATH_SYSTEM_IMPLEMENTATION_PLAN.md): **E.1 → E.2 → E.3 → E.R**. Do not start E.1 until review.

---

## 17. Freeze compliance

No changes to journal, chunk barrier, BlockEntity NBT, COMMITTED boundary, Timeline Schema v2, Archive Format v2, containers, Sodium/Iris, camera/audio core, Actor Runtime ownership, export snapshot format.

---

## 18. Build & tests

Command:

```bat
.\gradlew.bat test build --rerun-tasks
```

| Metric | Value |
|---|---|
| Status | **BUILD SUCCESSFUL** (2m 27s) |
| Tests | **3370** |
| Failures | **0** |
| Errors | **0** |
| Skipped | **3** |
| New tests | `Phase28E0ActorPathSystemAuditTest` (**+2** contracts) |
| Production code diff | **0** |

Compared to UX.5 report (3361 / 0 fail / 3 skip): +9 tests on tree include prior path commits (`28659b2f`, `cab34920`) plus these 2 audit contracts.

---

## Stop

E.0 complete. **Do not enter E.1** without explicit instruction.
