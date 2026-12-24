# Actor Path Creative Workflow (Phase 2.8-E.0)

Ideal flow (design): Select actor → Draw path → Adjust → Generate Route clip → Set motion → Scrub/preview.

## Current production chain (source)

```
Actor selected (ActorSelection / track)
  → ActorPathLibraryPanel / Path tool showPanel
  → ActorPathController.begin(ActorPathEditing.library|route)
  → Draft waypoints (ANCHOR RMB / GROUND_DRAW LMB drag)
  → confirm() → ActorPathEditing.saveNew → library ActorPathDefinition
  → applyToActor / Movement UI Apply
       → ActorPathEditing.attach|switchPath → ActorRouteClip on ActorTrack
       → TimelineSelection + focus wrapper clip
  → EntityClipSampler.applyActorRoute → ActorRouteMotion / Sampler
  → ActorRouteGait (optional WALK/RUN)
  → ActorRuntimeController placement + LookAt after body transform
```

## Scenario maturity (S01–S15)

| ID | Scenario | Maturity | Entry today | Gaps |
|---|---|---|---|---|
| S01 | Straight path + move | PARTIAL | Path tool → Apply | Multi-panel; no insert |
| S02 | Smooth bend | PARTIAL | SMOOTH/CATMULL | SMOOTH is corner blend not bezier; no direction arrows |
| S03 | Edit anchors + preview | PARTIAL | ANCHOR + gizmo | Draft suspends on scrub; no multi-select |
| S04 | Change duration | COMPLETE* | Route properties | *ONCE rescales speed via sourceLength |
| S05 | Change speed | PARTIAL | LOOP editable; ONCE derived | Dual-mode UX not present |
| S06 | Facing | PARTIAL | alignRotationToRoute | LookAt / root keys compete (priority below) |
| S07 | Walk/run linkage | PARTIAL | Gait if action set | No auto-apply walk; slip possible |
| S08 | Two paths sequential | PARTIAL | Two Route clips | Overlap rejected; no auto-chain UI |
| S09 | Shared path | COMPLETE | Live `sourcePathId` | Edit library updates all; Make Unique exits |
| S10 | Route + bone anim | PARTIAL | Concurrent tracks | Root route vs bone local; MANUAL_REQUIRED |
| S11 | Trim / Slip | PARTIAL | Timeline trim | Runtime OK; UI speed + gait weight use visible length |
| S12 | Reverse / seek | PARTIAL | Sampler deterministic | MANUAL_REQUIRED export parity |
| S13 | Delete / Undo | COMPLETE | Commands | Delete path blocked if referenced |
| S14 | Save / reopen | COMPLETE | Schema path defs + clips | |
| S15 | Video export | PARTIAL | Same sampler path | MANUAL_REQUIRED acceptance |

\* COMPLETE for core math where tested; UI polish separate.

## Route Clip creation loops (E0-04)

| Case | Steps (actual) | Result |
|---|---|---|
| A Actor, no path | Tool draw → confirm → Apply | Creates path + route |
| B Actor + path | Select path → Apply / attach | Binds existing |
| C Path, no Spawn | Apply still adds Route; placement needs Spawn | Actor may not appear |
| D Spawn + Create Route | No dedicated RMB “Create Route” | Use Apply / Movement UI |
| E Multi path one actor | Multiple Route clips non-overlapping | Supported |
| F Shared path | Several clips same `sourcePathId` | Live sync |
| G Edit path while used | Library edit commits → all bound routes | Sync OK |
| H Delete used path | Rejected while referenced | Safe |

## Facing / transform priority (E0-06)

1. Route sample sets body pose when Route active (`ActorRouteMotion` + optional align).
2. Root transform keyframes on Spawn still contribute via spawn sampling (inspect overlap carefully — MANUAL_REQUIRED for simultaneous root keys during route).
3. LookAt applied after placement (`ActorRuntimeController.applyLookAt`) — head/gaze overlay, can fight align-to-path yaw if both strong.
4. Bone animation local space on top of body.

## Ideal vs current friction

- User must discover Path tool + Apply; no automatic “motion arrangement” after confirm.
- Duration/speed dual authority: ONCE duration-driven; LOOP speed-driven — matches design intent but UI shows both poorly.
- Advanced jump/terrain clutter persist without creative effect on authored paths.
