# Actor Path Function Inventory (Phase 2.8-E.0)

**Audit HEAD:** `cab34920` (includes path Make Unique + ground draw/project after UX.5 `411335ba`)  
**Nature:** inventory from source + tests — not manual pass/fail.

Legend: COMPLETE | PARTIAL | BROKEN | MISSING | DUPLICATE | UNREACHABLE | MANUAL_REQUIRED

| Capability | Status | Evidence | Notes |
|---|---|---|---|
| Create path (library) | COMPLETE | `ActorPathEditing.saveNew`, path tool finalize, ground paint save | Undoable |
| Scene draw (anchors) | COMPLETE | `ActorPathController` ANCHOR: RMB add, LMB select | |
| Scene draw (ground paint) | COMPLETE | `DrawMode.GROUND_DRAW`, left-drag sample | New in cab34920 |
| Add control point | COMPLETE | `handleAddPoint` / `appendGroundPoint` | Max 2048 |
| Insert control point on segment | MISSING | No insert-between API in controller | E.1 |
| Move control point | COMPLETE | Gizmo + `ActorPathWaypointTransformApplier` | ANCHOR mode |
| Delete control point | COMPLETE | Del / UI button; min 2 when bound | |
| Multi-select anchors | MISSING | Single `selectedAnchorIndex` only | E.1 |
| Height edit | COMPLETE | Gizmo Y / snap / ground bake | |
| Curve types LINEAR/SMOOTH/CATMULL | COMPLETE | `ActorRouteClip.InterpolationMode` + sampler | SMOOTH≠spline |
| Closed path | MISSING | No loop-geometry close | |
| Path reverse | MISSING | No reverse geometry/command | E.2/E.3 facing has ping-pong |
| Path copy (library) | COMPLETE | `ActorPathEditing.duplicate` | Undoable |
| Rename / lock / visibility | COMPLETE | Library panel + editing commands | |
| Delete library path | COMPLETE | Blocked while referenced | |
| Path reuse / bind | COMPLETE | `attach` / `switchPath` + `sourcePathId` | Live library bind |
| Make route independent | COMPLETE | `ActorPathEditing.makeIndependent` | 28659b2f |
| Project to ground (new path) | COMPLETE | `projectToGround` + UI | cab34920 |
| Path length display | PARTIAL | Route inspector shows count; length via effective speed | No dedicated “格” readout on tool |
| Travel direction arrows | MISSING | `ActorPathRenderer` lines/anchors only | E.1 visual |
| Live preview while scrub | PARTIAL | Runtime samples route; tool draft suspends on play/scrub | |
| Undo/Redo geometry & bind | COMPLETE | `StateChangeCommand` paths | Import/dup now undoable |
| Apply to actor → Route clip | COMPLETE | Tool Apply / Movement UI | Focuses wrapper |
| Route duration edit | COMPLETE | `ActorRouteClipPropertyAdapter` drag duration | ONCE fits speed |
| Route speed edit | COMPLETE | Disabled when ONCE (derived) | LOOP/PING_PONG editable |
| Align rotation to route | COMPLETE | `alignRotationToRoute` + sampler facing | |
| Smooth travel (ONCE ease) | COMPLETE | `ActorRouteMotion.once` | |
| Endpoint stop-turn | COMPLETE | PING_PONG + turn duration | |
| Jump / terrain fields | PARTIAL | Persist + session; runtime authored paths ignore GroundRoute | Dead creative UX |
| Auto walk/run on route | PARTIAL | `ActorRouteGait` when action WALK/RUN | No one-click “auto walk” apply |
| Timeline create Route via RMB | MISSING | Actor menu has Spawn/Animation/… not Route | Intentional? E.2 discoverability |
| Closed-loop sampling | N/A | — | Missing feature |

## Parameter map (E0-09)

| Parameter | Role |
|---|---|
| Waypoints / interpolation | Authoritative geometry (library or baked instance) |
| `sourcePathId` | Live bind vs independent |
| Clip start/end / length | Timeline schedule |
| `sourceOffset` / `sourceLength` | Trim authority for ONCE travel |
| `speed` | LOOP/PING_PONG travel rate |
| `smoothTravel` | ONCE ease-in-out along arc |
| `alignRotationToRoute` | Root yaw/pitch from tangent |
| `endpointTurnDuration` | In-place turn on ping-pong |
| Jump* / terrainRevision | Persisted; not driving authored path motion |
| UI “effective speed” | **Derived from visible `getLength()`** — can disagree with runtime `sourceLength` after trim |

## Entry disposition (E0-08)

| Entry | Disposition |
|---|---|
| Actors → Paths tab library | KEEP (reuse CRUD) |
| Path tool (toolbar) | KEEP / REPAIR (draw+edit modes, post-complete flow) |
| Path tool properties (draw mode, project, apply) | KEEP |
| ActorPathMovementPropertyUI (track/route) | KEEP / MERGE hints |
| Route clip property adapter | KEEP / REPAIR duration↔speed UX |
| Timeline RMB create Route | MISSING → consider MOVE create into tool Apply only or add menu |
| Scene gizmo on anchors | KEEP |
