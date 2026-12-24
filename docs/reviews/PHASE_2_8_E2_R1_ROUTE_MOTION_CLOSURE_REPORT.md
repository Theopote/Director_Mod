# Phase 2.8-E.2-R1 — Route Motion Semantic Closure

| Field | Value |
|---|---|
| Repository | Theopote/Director_Mod |
| Baseline | `ede0135fc2c65ff76b275fe15b260fadbaab7489` |
| Nature | CONTROLLED CORRECTNESS FIX |
| Scope | Motion time/speed semantics only — no E.3 |

## R01 — Visible duration = Trim

**Before:** Panel `setTimeRange` + null `storedSourceLength` made source follow visible → 5s visible became 8 b/s.

**After:** `ActorRouteMotionParams.trimVisibleDuration` calls existing `EntityClip.trimTimeRange`.

| Op | sourceLength | visible | avg speed |
|---|---|---|---|
| Original | 10s | 10s | 4 b/s |
| Timeline trim → 5s | 10s | 5s | 4 b/s |
| Panel visible → 5s | 10s | 5s | 4 b/s |

## R02 — Explicit retime vs source window

Trimmed retime keeps timeline start/end and `sourceOffset`; only updates stored source length.

- Fully past source → warning (`source_fully_past`); endpoint clamp retained.
- Partial overflow → warning (`source_partially_past`).
- No silent clip delete / neighbor move.

## R03 — ONCE vs LOOP speed authority

| Mode | Authority | UI |
|---|---|---|
| ONCE | `sourceLength` (+ curve length) | Derived average; may exceed 20 with hint |
| LOOP / PING_PONG | Authored `speed` | Slider 0.05–20 |

`setOnce*` rejects NaN / Inf / negative / `<0.1s` / out-of-range speed / zero-length (returns false, no mutate). Seeded `speed` remains a LOOP hand-off only.

## R04 — Curve length reuse

`ActorRouteMotionParams.curveLength` memos per clip + geometry signature (waypoints ends/mid, mode, shared `geometryRevision`). Adapter computes once per frame and passes into `averageSpeed(clip, curveLen)`. No global cache framework.

## R05 — Segment insert interpolation

- Join samples duplicated (same arc, next segment tag) so intervals own true start arcs.
- `midpointAfter` arc-lerps between bracketing samples.
- `nearestPreferringCurve` projects onto sample chords within the owning interval.

Runtime `sampleCurvePositions` / motion sampling unchanged.

## R06 — Terrain chord check

`linearAnchorsPassTerrain` still requires GroundRoute success without warning and end reach; adds `reprojectedStaysOnChords` (XZ + Y slack vs authored LINEAR chords).

## R07 — Property panel asset card

- Shared / Independent / **Missing reference** (not shown as independent).
- **Edit path** + **Make independent** on asset card.
- Four-section layout kept; no new window.

## R08 / R09 — Tests & evidence

New: `Phase28E2R1RouteMotionClosureTest` (R09.1–16).

E.2 suite evidence corrected: T04 real slip; T08/T14/T15/T24/T25 marked PARTIAL_CONTRACT or narrowed; T09 rejects illegal inputs; T26 uses production `setInterpolationMode`.

## Time semantics (before → after)

| Field | E.2 panel bug | E.2-R1 |
|---|---|---|
| Visible duration edit | Could retime | Trim only |
| Source duration edit | Retime | Retime + past-source hints |
| Average ONCE speed | Derived | Derived (unchanged formula) |
| LOOP speed | Authored | Authored; labeled separately |

## Build

Command: `.\gradlew.bat test build --rerun-tasks`

| Metric | Value |
|---|---|
| Status | **BUILD SUCCESSFUL** (4m 28s) |
| Tests | **3442** |
| Failures / Errors | **0 / 0** |
| Skipped | **3** |

E.2 was 3427; this patch adds E.2-R1 closure coverage.

## Files

**Production:** `ActorRouteMotionParams.java`, `ActorRouteClipPropertyAdapter.java`, `ActorPathAnchorInsert.java`, `ActorRouteSampler.java`, `ActorPathGroundProjection.java`, `en_us.json`, `zh_cn.json`

**Tests/docs:** `Phase28E2R1RouteMotionClosureTest.java`, `Phase28E2RouteMotionAuthoringTest.java`, this report

## Unverified (MANUAL_REQUIRED)

- ImGui control-mode toggle feel
- Controller Apply auto-select path
- Full project save/load (beyond DTO)
- Preview vs export pipeline identity
- In-world terrain chord clearance beyond synthetic Terrain

## Freeze

No Schema/Archive v2, journal, chunk barrier, BlockEntity, COMMITTED, containers, Sodium/Iris, camera/audio, runtime ownership, export snapshot, skeletal/IK, gait, or facing-core changes. Did not enter E.3. E.2 not declared frozen.

## Stop

Await code review.
