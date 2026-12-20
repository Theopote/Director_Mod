# Phase 2.6.5.3-B.2-B — Animation Clip Conflict & Composition Determinism

**Date:** 2026-12-20  
**Baseline:** `46bc1697c7b75de82f31713cef316a053f97e484`  
**Scope:** B.2.3 only (DIR-052). No blender, no B.2.4–B.2.8.

## 1. Verdict

Product law is **one container ↔ one CONTAINER timeline clip**. Playback does not blend overlapping clips; it assumes uniqueness and last-writes per `containerId` if the invariant is broken. B.2-B documents that law, closes the `setBoundContainerId` rebind hole, and adds production-path regression tests.

**Recommend entering B.2.4** after device acceptance of this round.

## 2. Architecture (real call chain)

```text
TimelineModel.getAllTracks()
  → CONTAINER tracks (skip locked / invisible / muted → trackEnabled=false)
  → every TimelineClip with boundContainerId
       → sampleClipFrame / calculateVisibleBlocksInternal
       → maps keyed by containerId (LinkedHashMap; last write wins)
  → beginTimelineFrame (clear RenderEntries)
  → registerWholeContainerEntries OR registerRenderEntriesForContainer
  → BlockVisualStateManager.addRenderEntry(pos)  // last write per BlockPos
  → cleanupContainersNoLongerControlled (absent containerIds only)
  → BlockAnimationRenderer draws overrideSnapshot
```

There is **no** “active-at-time” clip query on the block path (`TimelineTrack.findClipAtTime` is unused here).

## 3. Conflict rule matrix

| Scenario | Product rule | Enforcement |
|---|---|---|
| Same container, second clip (same/cross track) | **Reject** | `TimelineTrack.canAddClip` → `isContainerAlreadyOnOtherTimelineClip`; persistence load abort; `DuplicateClipCommand` / `SplitClipCommand` gates |
| Same container, rebind via `setBoundContainerId` after on-track | **Reject** (this round) | `TimelineClip.setBoundContainerId` + `hasConflictingContainerBinding` |
| Adjacent clips, different containers | **Allowed** | Layout soft non-overlap; joint `containsTime` closed; `findClipAtTime` half-open prefers later |
| Same-track time overlap, different containers | UI soft-prevent; model allows | `TimelineClipLayoutResolver` / drop / drag |
| WHOLE_CONTAINER vs PER_BLOCK | One scope per config; cannot two clips same container | `ClipAnimationConfig.AnimationScope`; uniqueness |
| ENTER finished (right of end) | Keeps full world/render sets | `calculateVisibleBlocksInternal` `currentTime > effectiveEnd` |
| DEMOLITION / EXIT finished | Clears blocks | Container type demolition branch |
| Muted / locked / hidden track | Normal container hidden | `trackEnabled=false` → empty sets |
| HashMap render order | Draw order not composition priority | Documented residual (translucent overlays) |

**No new mixing, weights, or UI parameters.**

## 4. Findings & fixes

| ID | Evidence | Action |
|---|---|---|
| DIR-052-01 | Playback samples all CONTAINER clips; maps by `containerId` | Documented |
| DIR-052-02 | Uniqueness at add/load; UI duplicate/split refuse container clips | Documented + tests |
| DIR-052-02 hole | `setBoundContainerId` previously unbound by `canAddClip` | **Fixed** — refuse conflicting rebind when `parentTrack != null`; recovery uses `forceBoundContainerId` |
| DIR-052-03 | `beginTimelineFrame` clears entries; store not written by sample | Confirmed; tests for config immutability / no duplicate membership |
| DIR-052-04 | Controller-path coverage was thin (B2-DEBT-05) | **Added** `TimelineClipCompositionDeterminismTest` |

## 5. Final state ownership (one sample cycle)

1. Authored: `TimelineClip` + `ClipAnimationConfig`  
2. Base: `Container` / `BlockStore` (read-only on sample path)  
3. Sampled: `ClipFrameSample` / `BlockAnimationSnapshot`  
4. Resolved visual: `BlockVisualStateManager.RenderEntry` (cleared each frame)  
5. World visibility: `ContainerVisibilityService` targets from controller  

Finished ENTER clips remain “controlling” to the right (intentional). Cleanup only when the containerId disappears from this frame’s maps (track mute/remove/unbind).

## 6. Files changed

| File | Why |
|---|---|
| `TimelineClip.java` | Conflict-safe `setBoundContainerId` + `forceBoundContainerId` |
| `TimelineTrack.java` | `hasConflictingContainerBinding` |
| `ContainerTimelineService.java` | Recovery remap uses trusted force bind |
| `ContainerTimelineServiceTest.java` | Legacy attach helper uses force bind |
| `TimelineClipCompositionDeterminismTest.java` | Cases A–F reachable rules + controller visibility |
| This review | Delivery |

## 7. Build

```text
gradlew.bat test build --rerun-tasks
BUILD SUCCESSFUL in 51s
9 actionable tasks: 9 executed
```

JUnit aggregate: **2683** tests, **0** failures, **0** errors, **3** skipped.  
New tests: **10** methods in `TimelineClipCompositionDeterminismTest`.

## 8. Debt (unchanged / carried)

- B1-DEBT-01…04  
- B2-DEBT-01…04  
- B2-DEBT-05: partially addressed (composition rules + controller visibility); full `update()` multi-clip integration with live world still later  
- B2-DEBT-06 (new): `renderByLevel` HashMap iteration order for multi-container overlays  

## 9. Device checklist

1. Drag two containers onto the timeline as adjacent clips — joint frame should not flicker.  
2. Attempt to place the same container twice (same/other track) — must refuse.  
3. Mute a container track — container animation/world overlay should clear for normal containers.  
4. Delete a container clip — control should release; no leftover override.  
5. Scrub past ENTER end then back before start — right side full, left side empty.  
6. Demolition clip past end — empty world set.  
7. Confirm BlockStore / geometry unchanged after scrubbing.

## 10. Stop

B.2-B complete. Await review before B.2.4 (RNG reproducibility).
