# Phase 2.8-E.R — Manual Acceptance Plan (Device)

Use this checklist on a real Minecraft client with Director Mod. Mark Pass / Fail / N/A.  
Do **not** treat automated sampler tests as a substitute for these steps.

Baseline: `eefe05bd` + E.R commits under review.

---

## A. Tooling & selection

| # | Step | Expect |
|---|---|---|
| A1 | Create player actor; select it | Inspector shows actor; path tool available |
| A2 | Open Path tool; draw ≥3 anchors; finish independent route | Route Clip created & selected; four-section inspector |
| A3 | Draw / save a **shared** library path; apply to actor | Ownership “shared”; Edit Path / Make Independent enabled |
| A4 | While editing shared path, click Edit Path on **another** actor’s different path | Target switches correctly; no silent success on wrong path |
| A5 | With path tool already editing Path A, fail to open locked/missing Path B | Error shown; **still editing Path A** (tool not cleared) |
| A6 | Pause required: try Edit Path while playing | Blocked with pause message; tool state intact |

## B. Geometry & length

| # | Step | Expect |
|---|---|---|
| B1 | Independent 7-point path; move middle control point | Curve length updates immediately |
| B2 | Shared path: edit geometry in library | Bound clips update; Undo restores |
| B3 | New project / open other project in same world | No stale length from previous project |
| B4 | Make Independent after dragging a motion slider | Commits first; next frame shows independent ownership; selection kept |

## C. Motion & trim

| # | Step | Expect |
|---|---|---|
| C1 | ONCE: set source duration / average speed | Average = length ÷ source; LOOP seed speed updated |
| C2 | Trim visible window left & right | Average unchanged; mid-trim gait still walks |
| C3 | Playhead before / inside / after clip | Path sample speed 0 / >0 / 0 |
| C4 | ONCE at endpoint | Sample speed 0; no sliding feet |
| C5 | PING_PONG + stop-turn | Speed 0 during in-place turn |
| C6 | Transform overlapping route | Warning: path sample ≠ actor motion |

## D. Facing & performance

| # | Step | Expect |
|---|---|---|
| D1 | Player on gentle slope, align on | Body upright; yaw follows path |
| D2 | Player on steep ramp | Still upright (no banana lean) |
| D3 | Cow / sheep on same slope | May pitch with 3D tangent (allowed) |
| D4 | Align off + LookAt building | Body fixed/manual; head looks |
| D5 | Vertical climb path (player) | Finite facing; upright body; note if yaw flickers |
| D6 | Walk + wave / grip item | Gait legs + upper action coexist |

## E. Persistence & export

| # | Step | Expect |
|---|---|---|
| E1 | Save project; reopen | Paths, clips, trim, align restored |
| E2 | Undo/Redo across Make Independent | Shared ↔ independent restore correctly |
| E3 | Export short video of slope walk | Matches preview facing & gait (no moonwalk) |
| E4 | Seek / reverse scrub to same frame as play | Pose matches preview (report any drift) |

## F. Negative / polish

| # | Step | Expect |
|---|---|---|
| F1 | Mute track / clip; Edit Path | Disabled or unavailable |
| F2 | Zero-length / coincident points | Duration-by-speed rejected; no crash |
| F3 | Advanced section | No jump authoring controls; legacy note visible |
| F4 | Narrow inspector | Four sections readable; no clipped primary controls |

---

## Sign-off

| Role | Name | Date | Result |
|---|---|---|---|
| Device tester | | | |
| Code review (ChatGPT) | | | |
| Product owner | | | |

**Path specialty final freeze:** only after this plan passes and review signs off. Agents must not self-declare freeze.
