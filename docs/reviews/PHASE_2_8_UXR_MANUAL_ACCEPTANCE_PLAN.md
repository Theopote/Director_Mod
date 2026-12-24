# Phase 2.8-UX.R — Manual Acceptance Plan (Actor Creative Workflow)

**Prerequisite:** UX.5 code delivery accepted.  
**Scope:** Full in-game creative loop on a real Minecraft client.  
**Not started by UX.5.** This document only defines the acceptance checklist.

---

## Environment

- Latest UX.5 build (`test build` green).
- zh_CN and en_US locales once each for critical strings.
- Fresh project + one saved project reopen.
- At least two humanoid actors; one non-humanoid (e.g. cow) for rig rejection.
- Video export enabled for S16.

---

## S01–S16 creative loop

| ID | Task | Start | Expected | Fail signals | Automation | Manual |
|---|---|---|---|---|---|---|
| S01 | Create actor + first place | Place tool | Spawn under playhead; selected; Undo removes | Silent no-op; wrong track | place tests | yes |
| S02 | Clone + independent appearance | list clone + place | Separate Spawn; clone identity | Shared unintended transform | partial | yes |
| S03 | Multi appearance / despawn | place + despawn menu | Presence gaps correct | Overlap spawn | partial | yes |
| S04 | Adjust position no new Spawn | Transform / relocate | Same Spawn count; pose updated | Extra Spawn created | UX5 T18 | yes |
| S05 | Path move | Path tool + library | Route drives actor | Wrong actor | path tests | yes |
| S06 | Pose gallery preset | Pose tool gallery | Pose applied / Undo | Wrong asset | gallery tests | yes |
| S07 | Bone keyframe authoring | Pose + bone props | Keys on unique asset; draft apply/cancel | Write to shared without warning | authoring tests | yes |
| S08 | Apply shared animation | Actors→Animation | Spawn preset bound; Spawn focused | No focus; second library | UX5 T06 | yes |
| S09 | Make Unique + edit | Bone「制作独立副本」 | New asset; other refs intact; next key writes copy | Stale shared write | UX5 T02–T04 | yes |
| S10 | Held item / interactions | existing UI | Works as pre-UX.5 | Regression | existing | yes |
| S11 | Look-at target | menu「出场内嵌注视」+ Look tool | Spawn-owned interval; clear label | Confused with track LookAt | UX5 T12 | yes |
| S12 | Multi-actor / group | list groups | Group place/select clean | Cross-edit | UX2-R1 | yes |
| S13 | Undo/Redo | after S01–S11 ops | Correct restore | Broken Make Unique undo | UX5 T04 | yes |
| S14 | Save + reopen | project save | Bindings + assets restore | Lost unique asset | PARTIAL T14 | **required** |
| S15 | Play / scrub / reverse seek | timeline | No edit while playing; seek OK | Edit during play | T03/play gates | yes |
| S16 | Video export | export UI | Completes; actors visible | Crash / missing actors | MANUAL | **required** |

---

## Cross-cutting checks

1. Pose tool「打开动画素材库」: opens Actors panel if closed; Animation tab selected; selection preserved; draft not silently lost.
2. Property panel page matches selection (root keys / bone keys / identity / tool / timeline) — no wrong inspector.
3. Playback / locked track / export: Make Unique and numeric reset blocked with clear reason.
4. Skeleton mismatch: humanoid asset on cow rejected with message (UX5 T05).
5. Relation MIRROR / PASS_OBJECT: disabled +「未实现」; cannot commit.

---

## Pass criteria

- All S01–S16 either Pass or Waived with written reason.
- No P0/P1 regressions vs UX.4 accepted behaviors.
- UX.R report filed; actor UX specialty freeze decision is **reviewer-owned**, not agent-owned.

---

## Out of scope

C.2 ownership restructure; animation math; Schema/Archive format changes; Sodium/Iris; camera/audio core.
