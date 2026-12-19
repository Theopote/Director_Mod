# Phase 2.6.5-EX-Hotfix — Camera Sampling Coverage & Video Export Reliability

**Date:** 2026-12-19  
**Baseline:** `9560a77687c43772dc21c9c177c3ed3ca761b09a`  
**Implementation commit:** `2e202a77b50526dc8f4e7c3bf86aead3e2872257`  
**Scope:** DIR-046-01 / DIR-046-02 (P0). DIR-046-03 performance noted only — deferred to Phase 2.6.6.

## 1. Root cause

Production log `latest(9).log` failed at ~98% of a 54.73s / 30fps / 1920×1080 export:

```text
java.lang.IllegalStateException: Selected timeline camera has no sample at 53.8s
  TimelineCameraController.applySampleForExport
  → VideoRenderPipeline.applyCamera
  → prepareExportFrame / onRenderWorldHead
```

Path clips use half-open `[start, end)`. Phase 2.6.5.1-R1 `holdExportEndpointSample` only held when
`timeSeconds == timelineDuration` **and** a clip ended exactly at that duration. When the camera clip
ended at ~53.8s while season/other tracks kept project duration at ~54.73s, mid-tail frames had no
active clip and no endpoint hold → hard fail after ~13 minutes of successful frames.

This was **not** FFmpeg startup failure and **not** season cleanup.

## 2. Production call chain

```text
VideoExportManager.start
  → client.submit: freeze + ExportCameraEntryPreflight.requireOrThrow  (before encoder)
  → VideoExportTask / ExportFrameSequence
       → VideoRenderPipeline.renderChannels / prepareExportFrame
            → applyCamera (CAMERA_TRACK)
                 → TimelineCameraController.applySampleForExport
                      → CameraTrackSampler.sample
                      → ExportCameraCoverage.holdSample   (DIR-046-01)
```

## 3. Camera coverage rules (DIR-046-01)

Implemented in `ExportCameraCoverage` and consumed by `TimelineCameraController.applySampleForExport`:

| Scenario | Behavior |
|---|---|
| A Continuous clips (`A.end == B.start`) | `B` is active at the boundary; no hold |
| B Mid-gap | Hold predecessor end pose via `sampleSnapshot` at `nextDown(pred.end)` |
| C Camera ends before project end | Same hold through project end / custom range / still time |
| D Leading gap | Hold first enabled clip start pose |
| Active clip fails to sample | **No hold** (corrupt / relative without entry) |
| Empty / muted track | Fail with `IllegalStateException` |

Holds are **timeline-computed snapshots**, never runtime `lastSample` or player view. Other tracks
(season, weather, containers, actors, audio) continue at the current frame time; camera shake /
actor framing decoration still runs through the existing decorate path.

## 4. Preflight (DIR-046-02)

`ExportCameraEntryPreflight` now:

1. Keeps relative-entry checks (DIR-032/033).
2. Adds coverage probes (clip boundaries + FPS frame grid, capped) sharing `ExportCameraCoverage.canResolve`.
3. Runs once per export task via existing `VideoRenderPipeline.runCameraEntryPreflight` **before**
   FFmpeg / audio / world capture.
4. Failure messages include track name, clip name, time, probe index, reason, and repair advice.

Preflight and formal export share the same hold semantics. Player-camera mode remains a no-op.

## 5. CustomPathClip entry-context warning

Log line:

```text
[CameraTrackSampler] 无法解析 PathClip 进入上下文: CustomPathClip @ 0.0s
```

`CustomPathClip` / `RecordedPathClip` / `FollowPathClip` are marked `hasExplicitEntry` and do not need
enter context. Export continued past 0s to 53.8s, so this was not the failure root cause.

**Change:** warn only when the clip actually requires enter context (`!hasExplicitEntry`). Warning
retained for relative Dolly/Crane/Orbit that proceed with runtime seed in preview.

## 6. Export failure recovery

No change to R4.6-R1 lifecycle. Sampling failure still:

- throws out of the export frame path;
- completes the task as **failed** (not success);
- runs `VideoExportManager` restore (encoder cleared, season exportHold released, timeline/camera
  restored, HUD lock released if held).

Verified by existing lifecycle tests; this hotfix does not alter that finally path beyond camera
sampling behavior.

## 7. Regression tests

- `ExportCameraEndpointHoldTest` — early camera end (~53.8/54.73 shape), mid-gap, leading gap,
  contiguous boundary, mute, relative dolly, random/reverse stability.
- `ExportCameraEntryPreflightTest` — coverage pass for early end / mid-gap / tail custom range /
  PNG still; empty track; richer failure text; leading relative crane rejected.
- `CameraSystemRegressionTest` — empty track still fails; past-clip-end export holds.

## 8. DIR-046-03 (deferred)

From `latest(9).log` (not fixed here):

- SeasonVirtualSnow peak ~252ms / sample
- BlockAnimations peak ~66ms
- Large container animation ~40k render entries / ~33ms controller

Recorded for **Phase 2.6.6**. No renderer refactor in this hotfix.

## 9. Files changed

| File | Role |
|---|---|
| `ExportCameraCoverage.java` | Shared deterministic hold + probe grid |
| `TimelineCameraController.java` | Apply hold on export; `resolveExportSample` |
| `ExportCameraEntryPreflight.java` | Full coverage preflight |
| `CameraTrackSampler.java` | Quiet unnecessary CustomPathClip enter warn |
| `ExportCameraEndpointHoldTest.java` | Coverage hold regressions |
| `ExportCameraEntryPreflightTest.java` | Preflight coverage regressions |
| `CameraSystemRegressionTest.java` | Empty vs past-end export |
| This review doc | Delivery record |

## 10. Test results

```text
gradlew.bat test build
BUILD SUCCESSFUL in 35s
9 actionable tasks: 3 executed, 6 up-to-date
```

Focused suites also green: `ExportCameraEndpointHoldTest`, `ExportCameraEntryPreflightTest`,
`CameraSystemRegressionTest`.

## 11. Not claimed / not verified on device

- Exact user project file was not available; reproduced the **class** of failure (camera ends before
  project duration) rather than byte-identical timeline data.
- Full in-game re-export of the original 54.73s project awaits user acceptance.
- Did not enter Phase 2.6.5.3-B or season/UI/tooling changes forbidden by the task book.
