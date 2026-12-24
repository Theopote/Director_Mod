# Actor Path System Implementation Plan (post E.0)

Derived from Phase 2.8-E.0 audit. Do **not** start E.1 until review sign-off.

## E.1 — Path draw & scene edit

**Problems:** Missing insert-on-segment, multi-select, direction arrows; mode clarity (ANCHOR vs GROUND_DRAW); post-confirm does not enter motion arrange; path length readout weak.

**Scope:** `ActorPathController`, `ActorPathRenderer`, path tool property UI, limited i18n. No sampler math rewrite unless bug-fixed with tests.

**Protect:** Anchor LMB/RMB contract; Undo commands; library CRUD; ground draw already shipped.

**Tests:** Insert/delete/select hit tests; draw mode switch; confirm→selection focus.

**Manual:** Draw, insert, move, delete, ESC/cancel, mode switch, no residual gizmos.

## E.2 — Route motion & timeline

**Problems:** No timeline RMB create Route; after-path workflow multi-step; duration↔speed UX vs trim; UI effectiveSpeed uses `getLength()`; optional clip create discoverability.

**Scope:** Route create entry (tool Apply polish and/or track menu), `ActorRouteClipPropertyAdapter` / Movement UI dual-mode **presentation** (single authority: keep ONCE=`sourceLength`, LOOP=`speed`), breadcrumb after Apply.

**Protect:** `ActorRouteMotion` ONCE/LOOP semantics; overlap rejection; live bind + makeIndependent; Archive/Schema.

**Tests:** Trim+duration UI consistency; create+focus Route; multi-route non-overlap.

**Manual:** S04–S05, S08, S11.

## E.3 — Facing, gait, action linkage

**Problems:** No auto walk apply; gait `motionWeight` uses visible length on ONCE; LookAt vs align-to-path; jump fields dead for authored paths.

**Scope:** Gait weight vs `sourceLength`; optional “apply walk when route” UX; document/hide jump advanced; facing priority notes in UI — **no new animation engine**.

**Protect:** `ActorRouteGait` distance phase; runtime ownership; LookAt pipeline.

**Tests:** Trim does not change gait distance phase; align + LookAt priority unit where possible.

**Manual:** S06–S07, S10, S12.

## E.R — Full path performance acceptance

**Problems:** Export/scrub parity MANUAL_REQUIRED; save/load already covered in unit tests.

**Scope:** Acceptance checklist only + bugfixes from E.1–E.3; no architecture churn.

**Protect:** All prior actor UX acceptance (create/clone/spawn/keys/export baseline).

**Manual:** S13–S15 + multi-actor shared path + Iris/Sodium smoke.

## Explicit non-goals (defer)

| Item | Defer to |
|---|---|
| Animation Make Unique draft prompt (UX.5-B) | C.2 / F |
| Properties arbitration false→overview | F (targeted fix, not selection rewrite) |
| Closed path / reverse geometry | Only if creators demand after E.1 |
| GroundRoute runtime cling | Prefer bake (`projectToGround`) — already chosen |
| Archive Format v2 / Schema v2 changes | Frozen |

## Dependency order

```
E.1 (edit UX) → E.2 (timeline/motion UX) → E.3 (facing/gait) → E.R
C.2 parallel only for shared-asset ownership beyond path Make Unique
```
