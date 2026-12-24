# Phase 2.8-E.R — Actor Path System Final Review

| Field | Value |
|---|---|
| Repository | Theopote/Director_Mod |
| Baseline | `eefe05bd9660893ebf6a47a0fba73e66f8499f57` |
| Nature | FINAL PATH SPECIALTY REVIEW & ACCEPTANCE PREPARATION |
| Scope | Correctness closure + creative-flow readiness; no C.2 / D |

E.3 accepted. This stage prepares device acceptance. **Path specialty is not declared frozen.**

---

## 1. ER-01 … ER-08 results

### ER-01 — Path editor target correctness — **Fixed**

`openPathEditor` now:

- Shared: success only when `editingLibraryPathId` equals the requested Path ID.
- Independent: success only when `editingClip == source` and no library path is bound (`loadRouteClipForEditing`).
- Does not treat “path tool already open on another target” as success.
- On failure: if the user was already on the path tool, restores the previous library/clip target instead of clearing the tool; otherwise restores the previous non-path tool.

Added `ActorPathController.loadRouteClipForEditing` so independent loads do not call `activate()` (which wiped the prior session via `beginNewDraft`).

### ER-02 — Make Independent handover — **Fixed**

Keeps commit-before-bake. On success: clears session, invalidates length memo, **returns immediately** from `renderProperties` so the same frame cannot continue drawing the pre-independence draft. Next frame opens a fresh session on the independent clip (selection retained).

### ER-03 — Humanoid facing — **Adjusted + documented**

| Family | Align-to-path facing |
|---|---|
| HUMANOID / VILLAGER | Yaw from tangent XZ; **pitch forced to 0** (upright on slopes) |
| QUADRUPED / CUSTOM | Full 3D yaw + pitch retained |

Pitch capability is not deleted. No Schema change. Vertical humanoid paths stay upright (3D tangent still computed for non-upright families / sampler helpers). Device check still required for look.

### ER-04 — Instantaneous speed display — **Fixed**

`ActorRouteMotionParams.playheadSampleSpeed(clip, t)`:

- 0 before / after visible window, muted, zero-length, ONCE endpoints
- ONCE / LOOP / PING_PONG (+ stop-turn zero during turn)
- UI label: **path sample speed** (not actor world velocity)
- Warning when Transform overrides route at playhead

### ER-05 — Length cache lifecycle — **Extended**

`invalidateLengthCache` now also runs from `ContainerTimelineService.setTimelineModel` (new project / open other / rebind), plus prior disconnect + Make Independent. Soft per-clip memo only — no global cache framework. Signature still covers all waypoints + shared revision.

### ER-06 — Creative workflow — **Reviewed (code + entry points)**

| Step | Status |
|---|---|
| Create actor → draw independent / shared → edit anchors → finish asset | Supported (path tool + library) |
| Apply path → select Route Clip → motion params → preview | Supported |
| Re-edit path / trim / Make Independent / Undo | Supported after ER-01/02 |
| Save / reopen / export | Existing persistence; **MANUAL_REQUIRED** for full round-trip |

No new windows. Duplicate entry points (track summary + clip inspector) kept intentional. Dead jump UI not exposed as authoring controls.

### ER-07 — Property panel — **Closed**

Four sections retained. Legacy `jump*` fields: persist/copy only; **not shown as editable**; advanced note explains no runtime consumer. Align + path sample speed in Motion; stop-turn in Advanced.

### ER-08 — Test evidence — **Corrected**

| Test | Grade |
|---|---|
| `t19SeekDeterministicVsReplay` | PARTIAL_CONTRACT (same sampler twice ≠ runtime play/export) |
| `t06VerticalPathFiniteFacing` | PARTIAL_CONTRACT + upright humanoid |
| `t06bHumanoidSlopeStaysUpright` | BEHAVIOR_VERIFIED |
| `t10TrimKeepsSourceGait` | BEHAVIOR_VERIFIED (sourceLength) |
| `t24UnsupportedRig…` | PARTIAL_CONTRACT (supports gate + pose differ) |
| `pre01Invalidate…` / ER-05 | BEHAVIOR_VERIFIED |
| UI / export / full determinism | MANUAL_REQUIRED |

Suite: `Phase28ERPathAcceptanceTest` (+ E.3 updates).

---

## 2. Confirmed fixes (evidence)

1. Strict openPathEditor target match + prior path-tool restore — ER tests + adapter.
2. Make Independent early return — adapter.
3. Humanoid upright / quadruped 3D pitch — `EntityClipSampler.applyRouteFacing`.
4. `playheadSampleSpeed` + overridden warning — params + i18n.
5. Timeline rebind clears length memo — `ContainerTimelineService`.
6. Evidence grade corrections — E.3 / E.R tests.

---

## 3. End-to-end path creation flow (as supported)

1. Select actor → Path tool  
2. Draw independent anchors **or** library path  
3. Edit / insert / delete / interpolate  
4. Finish / save library asset  
5. Apply to actor → Route Clip selected  
6. Motion: ONCE duration/speed, LOOP speed, align, smooth  
7. Timeline: visible trim (source clock preserved)  
8. Preview play / scrub  
9. Edit path again (shared or independent)  
10. Make Independent when needed  
11. Undo/Redo  
12. Save project → reopen → export *(device)*

---

## 4. Capabilities currently supported

- Independent + shared path geometry; edit / make independent  
- LINEAR / SMOOTH / CATMULL_ROM; ground project authoring  
- ONCE / LOOP / PING_PONG; smooth travel; endpoint stop-turn  
- Source clock vs visible trim; average + path sample speed  
- Align-to-path (upright humanoids); LookAt / pose layers unchanged  
- Distance-driven gait with sourceLength release  
- Transform-vs-route conflict hints  

## 5. Deferred / not implemented

- Apply-walk-on-route convenience UX  
- Jump runtime consumer (fields kept for compatibility only)  
- LookAt vs path priority copy in UI beyond Transform warning  
- Full runtime play↔seek↔export determinism proof  
- Path specialty **final freeze** (await ChatGPT review + user device acceptance)

---

## 6–7. Tests & performance

See ER-08 table. Soft length memo: O(1) hit / O(waypoints) signature; cleared on project rebind. No curve precision reduction.

---

## 8. Build

```text
.\gradlew.bat test build --rerun-tasks
```

| Metric | Value |
|---|---|
| Status | BUILD SUCCESSFUL |
| Tests | 3,470 completed (3 skipped) |
| Failures / errors | 0 / 0 |
| Duration | 3m 4s |

---

## 9. Modified files

- `ActorRouteClipPropertyAdapter.java`
- `ActorPathController.java` (`loadRouteClipForEditing`)
- `EntityClipSampler.java` (upright facing)
- `ActorRouteMotionParams.java` (`playheadSampleSpeed`)
- `ContainerTimelineService.java`
- `en_us.json` / `zh_cn.json`
- `Phase28E3ActorLocomotionTest.java`
- `Phase28ERPathAcceptanceTest.java` *(new)*
- `PHASE_2_8_ER_ACTOR_PATH_FINAL_REVIEW.md`
- `PHASE_2_8_ER_MANUAL_ACCEPTANCE_PLAN.md`

---

## 10. Device checklist

See `PHASE_2_8_ER_MANUAL_ACCEPTANCE_PLAN.md`.

---

## 11. Freeze boundary

**Unchanged:** Timeline Schema v2, Archive v2, World Restore Journal, chunk barrier, BlockEntity NBT, COMMITTED transactions, containers, Sodium/Iris, camera/audio cores, Actor Runtime ownership, export snapshots, general IK, asset ownership architecture. No C.2 / D work. **Did not announce path system final freeze.**
