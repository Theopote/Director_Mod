# Phase 2.6.5.3-B.3-H: Export Camera Chunk Streaming & Lifecycle Safety

- **Baseline Commit**: `6f7ee8af07ed1ab7c4975de2a18ffc76a3959f2a`
- **Target Scope**: `DIR-069-01` through `DIR-069-08` (singleplayer export camera chunk streaming lifecycle, Vanilla ticket/watch-filter compatibility, capture readiness protocol, view-distance consistency, performance review, and post-export restoration)
- **Automated Verification**: `.\gradlew.bat test build --rerun-tasks` — **BUILD SUCCESSFUL** (`2,817` total, `2,814` passed, `0` failed, `0` errors, `3` skipped external-FFmpeg integration tests)

---

## 1. Executive Summary & Finding Status Matrix

| ID | Priority | Topic | Status | Summary |
|---|---|---|---|---|
| `DIR-069-01` | P1 | Export session isolation | `FIXED` | Added monotonic `exportSessionId`, `requestGeneration`, `WorldPlaySession` generation, and expected server/player identity binding to every server task. |
| `DIR-069-02` | P1 | Per-session resource release ownership | `FIXED` | Scoped `release(long sessionId)` and server-side `ownedResourceSessionId` + `scheduledReleaseSessionId` so stale releases never remove a newer session's ticket, overwrite a newer session's `ChunkFilter`, or enqueue duplicate server release tasks. |
| `DIR-069-03` | P1 | Request state, failure retry & rollback | `FIXED` | Added explicit `RequestState` (`IDLE`/`REQUESTED`/`QUEUED`/`APPLIED`/`FAILED`/`RELEASED`), same-chunk retry after `FAILED`, stale request coalescing, and partial-success rollback if `streamWatchFilter` fails after `addTicket`. |
| `DIR-069-04` | P1 | Vanilla ticket & watch-filter ownership conflict | `FIXED` | Bytecode inspection of MC 1.21.10 confirmed **two real P1 conflicts**: (1) `ChunkTicketType.PLAYER_LOADING` collides with Vanilla player tickets via `ticketsEqual(type, level)`; (2) `ServerChunkLoadingManager#tickEntityMovement()` calls `sendWatchPackets(player)` every tick and overwrites Director's camera `ChunkFilter` back to `player.getChunkPos()`. Fixed via a dedicated non-serialized `ChunkTicketType(NO_EXPIRATION, FOR_LOADING)` and a strictly scoped `ServerChunkLoadingManagerMixin`. |
| `DIR-069-05` | P1 | Video capture readiness protocol | `FIXED` | Unified `!waitForScene` streaming path with `ExportSceneReadiness` two-pass stability, gated on `RequestState != QUEUED` and `pendingSections == 0`, reset readiness on camera chunk change, and added `chunkStream=[...]` to worker-safe timeout diagnostics. |
| `DIR-069-06` | P2 | Client/server view-distance & cylinder consistency | `FIXED` | Added `effectiveCheckViewDistance(clientVd) = min(clientVd, serverVd)` so `ExportSceneReadiness` never waits for chunks outside the server's delivery cylinder; detected view-distance changes even when camera remains in the same chunk; mathematically verified `radius(V) = max(0, V-2)` is a strict subset of Vanilla's `ChunkFilter.isWithinDistance(..., includeEdge=true)` for all `V >= 2`. |
| `DIR-069-07` | P2 | Performance & view-distance scaling review | `VERIFIED_NO_CHANGE` / `MANUAL_PENDING` | Static/algorithmic complexity audited across view distances 8/12/24/32 and motion patterns (same-chunk O(1) fast-path, rapid-move coalescing); live GPU/disk/TPS numbers marked `MANUAL_PENDING` for real-machine acceptance. |
| `DIR-069-08` | P2 | Post-export restoration across all exit paths | `FIXED` | Wired `beginExportSession()` / `release(chunkStreamSessionId)` across all `VideoExportManager` normal, cancel, error, and client-unavailable cleanup branches, plus unconditional `release()` on `DirectorClient` disconnect/shutdown and strict multiplayer no-op. |

---

## 2. Modified Files

- `src/main/java/com/director/export/video/ExportCameraChunkStreamer.java` — Session isolation, per-session resource ownership, explicit `RequestState`, partial-success rollback, dedicated non-serialized `ChunkTicketType`, `resolveActiveWatchOverride`, view-distance change detection, `effectiveCheckViewDistance`, `safeTimeoutDiagnostics`, and idempotent `scheduledReleaseSessionId`.
- `src/main/java/com/director/mixin/ServerChunkLoadingManagerMixin.java` — Prevents Vanilla's per-tick `tickEntityMovement() -> sendWatchPackets(player)` from clobbering Director's active camera `ChunkFilter` while strictly scoped to the active export session's `(ServerWorld, playerUuid)`.
- `src/main/resources/director.client.mixins.json` — Registered `ServerChunkLoadingManagerMixin`.
- `src/main/java/com/director/export/video/ExportSceneReadiness.java` — Added `reset()` to clear stale `stablePasses` when the camera crosses chunk boundaries.
- `src/main/java/com/director/export/video/VideoRenderPipeline.java` — Bounded chunk readiness by `effectiveCheckViewDistance`, reset readiness on camera chunk change, required two-pass stability + non-queued streamer state during streaming capture, and added `chunkStream=[...]` to timeout diagnostics.
- `src/main/java/com/director/export/video/VideoExportManager.java` — Bound each export lifecycle to its own `chunkStreamSessionId = beginExportSession()` and passed it to `release(chunkStreamSessionId)` in all `finally` / fallback branches.
- `src/test/java/com/director/export/video/ExportCameraChunkStreamerTest.java` — Expanded from 2 to 12 targeted regression tests covering all required B.3-H scenarios against real production code.

---

## 3. DIR-069-01 & DIR-069-02: Session Isolation & Per-Session Release Ownership

- **Root Cause**: Previous `ExportCameraChunkStreamer` tracked only a boolean `active` and `lastRequestedChunk`. A delayed server task from Export A could execute during Export B (especially if both used the same `ChunkCoord`), and Export A's asynchronous `releaseOnServer()` could remove Export B's ticket or call `restorePlayerWatchFilter()` over Export B's `ChunkFilter`. Repeated `release()` calls before the server queue drained could also enqueue duplicate server release tasks.
- **Fix**:
  - `beginExportSession()` allocates a monotonic `activeSessionId` and records `WorldPlaySession.currentGeneration()`.
  - Every queued `applyCameraChunkOnServer(...)` captures `(sessionId, expectedWorldPlayGen, reqGen, expectedServer, expectedPlayerId, target)` and drops immediately if any identity/generation no longer matches.
  - Server-side ticket/watch ownership is tagged with `ownedResourceSessionId`. `releaseOnServer(releasingSessionId, ...)` returns immediately if `ownedResourceSessionId != 0 && ownedResourceSessionId != releasingSessionId`, and skips `restorePlayerWatchFilter` if a newer `activeSessionId != 0` has already started.
  - `scheduledReleaseSessionId` deduplicates repeated `release(sessionId)` / `release()` calls while a release task is already queued.

---

## 4. DIR-069-03: Request State Machine, Retry & Partial-Success Rollback

- **Explicit States**: `IDLE -> REQUESTED -> QUEUED -> APPLIED | FAILED -> RELEASED`.
- **Same-Chunk Retry**: `updateForCamera` fast-path skips only when `(target, clientViewDistance)` is unchanged **and** `requestState` is `QUEUED` or `APPLIED`. If a previous request transitioned to `FAILED` (e.g., transient `world == null`, player unavailable, or server exception), the next frame on the same chunk automatically retries.
- **Coalescing**: Rapid consecutive camera moves increment `latestRequestGen`; superseded queued tasks exit immediately on the server thread without touching tickets or watch filters.
- **Atomic Partial-Success Rollback**: `applyCameraChunkOnServer` executes `addTicket -> streamWatchFilter -> removeOldTicket`. If `streamWatchFilter` throws (including if the integrated server, player, or target world vanished mid-apply), the newly added ticket is immediately rolled back via `removeTicket`, previous ownership state is restored, and `requestState` becomes `FAILED`.

---

## 5. DIR-069-04: Minecraft 1.21.10 Bytecode Verification & Vanilla Compatibility

Inspected mapped Minecraft 1.21.10 bytecode (`minecraft-merged-...-1.21.10+build.3-v2.jar`) via `javap -c`:

1. **Ticket Ownership Conflict (CONFIRMED & FIXED)**:
   - `ChunkLevelManager$NearbyChunkTicketUpdater` adds `ChunkTicketType.PLAYER_LOADING` tickets for Vanilla players.
   - `ChunkTicketManager#ticketsEqual(a, b)` checks `a.getType() == b.getType() && a.getLevel() == b.getLevel()` (reference equality on `ChunkTicketType`).
   - Reusing `ChunkTicketType.PLAYER_LOADING` risks colliding with and removing Vanilla's own player loading ticket when camera and player share a chunk/level.
   - Verified `ChunkTicketManager` checks `ticket.getType().shouldSerialize()` before disk serialization and does not require `Registries.TICKET_TYPE` registration for non-serialized tickets.
   - **Fix**: `LiveSingleplayerHost` lazily creates a dedicated, reference-distinct, non-serialized loading-only ticket type `new ChunkTicketType(ChunkTicketType.NO_EXPIRATION, ChunkTicketType.FOR_LOADING)` (`shouldSerialize() == false`, `isForLoading() == true`, `isForSimulation() == false`).
2. **Per-Tick `ChunkFilter` Overwrite (CONFIRMED & FIXED)**:
   - `ServerChunkLoadingManager#tickEntityMovement()` runs every server tick and invokes `sendWatchPackets(player)` for every watching player.
   - `sendWatchPackets(player)` compares `player.getChunkFilter()` against `ChunkFilter.cylindrical(player.getChunkPos(), getViewDistance(player))` and immediately overwrites it back to the stationary player's chunk whenever they differ.
   - **Fix**: Added `ServerChunkLoadingManagerMixin` injecting at `HEAD` of `sendWatchPackets(ServerPlayerEntity)`. Only when `ExportCameraChunkStreamer#resolveActiveWatchOverride(this.world, player.getUuid())` returns a non-null `ChunkCoord` does it preserve `ChunkFilter.cylindrical(cameraChunk, getViewDistance(player))` (and no-op when already matched). Clearing the session immediately restores 100% Vanilla behavior.

---

## 6. DIR-069-05: Video Capture Readiness Protocol

- Full ordered pipeline: `Timeline Camera Sample -> Camera Chunk Request (QUEUED) -> Server Ticket & Watch Filter (APPLIED) -> Client Chunk Delivery (missingChunks == 0) -> Terrain/Section Mesh Readiness (pendingSections == 0, 2 consecutive stable passes) -> Frame Capture`.
- In `VideoRenderPipeline#awaitScene`:
  - Tracks `head.lastObservedCameraChunk`; crossing into a new chunk calls `head.readiness.reset()` so stale stability from a prior chunk cannot pass prematurely.
  - Treats `chunkStreamer.getRequestState() == QUEUED` as pending chunk work (`wait_chunks`).
  - Requires `head.readiness.ready(missing, streamingPending)` (2 consecutive clean passes) even when `waitForScene == false` while camera chunk streaming is active, preventing capture on the exact arrival tick before chunk meshes build/upload.
  - Cancellation continues to abort waits immediately via `ExportCaptureWait.await(..., VideoExportManager.getInstance()::checkCanceled, ...)`.
  - Timeout warning logs now include `chunkStream=[active=... session=... state=... reqChunk=... serverVd=...]` alongside `missingChunks`, `pendingSections`, `pointLightPending`, `seasonPending`, and `season=[...]`.

---

## 7. DIR-069-06: Client / Server View-Distance & Cylinder Consistency

- Inspected `ChunkFilter#isWithinDistance(cx, cz, viewDistance, x, z, includeEdge)` bytecode:
  - `offset = includeEdge ? 2 : 1` (`forEach` uses `includeEdge = true`, i.e., `offset = 2`).
  - Condition: `max(0, |x - cx| - 2)^2 + max(0, |z - cz| - 2)^2 < viewDistance^2`.
- `ExportSceneReadiness#missingChunks` checks `dx^2 + dz^2 <= radius^2` with `radius = max(0, effectiveViewDistance - 2)`.
- Because `max(0, |dx| - 2) <= |dx|`, every chunk inside `dx^2 + dz^2 <= (V - 2)^2` satisfies `max(0, |dx|-2)^2 + max(0, |dz|-2)^2 <= (V - 2)^2 < V^2` for all `V >= 2`, **provided** `V <= serverViewDistance`.
- `ExportCameraChunkStreamer#effectiveCheckViewDistance(clientVd)` returns `min(clientVd, lastAppliedServerViewDistance)` while streaming is active, eliminating deadlocks when client render distance exceeds integrated server view distance.
- Changing client view distance while the camera stays in the same chunk invalidates `lastRequestedClientViewDistance` and re-submits the server update.

---

## 8. DIR-069-07: Performance & Scaling Review

| Scenario / View Distance | Algorithmic / Scheduling Assessment | Live Minecraft Metric |
|---|---|---|
| Stationary camera (same chunk) | `O(1)` fast-path return, zero server tasks, zero ticket/watch churn | `MANUAL_PENDING` |
| Slow pan / orbit (1 chunk / few seconds) | Single coalesced server task per chunk crossing; `addTicket` before `removeTicket` keeps overlapping chunks resident | `MANUAL_PENDING` |
| Fast fly-through / teleport cut | Rapid consecutive `updateForCamera` calls coalesce via `latestRequestGen`; only latest chunk executes | `MANUAL_PENDING` |
| View distances 8 / 12 / 24 / 32 | Cylindrical ticket & watch filter scale as `O(V^2)` chunks on integrated server; readiness check bounded by `min(clientVd, serverVd) - 2` | `MANUAL_PENDING` |

*(No live GPU/disk/TPS benchmarks were fabricated from headless unit tests; real-machine performance validation remains `MANUAL_PENDING`.)*

---

## 9. DIR-069-08: Post-Export Restoration Verification

| Exit / Lifecycle Path | Verified Behavior |
|---|---|
| Normal completion | `VideoExportManager` calls `release(chunkStreamSessionId)` on client restore -> removes ticket, clears watch override, restores player `ChunkFilter`. |
| User cancel | Same `finally` path releases `chunkStreamSessionId` and restores player `ChunkFilter`. |
| Capture error / timeout | Same `finally` path releases `chunkStreamSessionId` and restores player `ChunkFilter`. |
| Client unavailable during restore | Fallback branches call `release(chunkStreamSessionId)` and clear server ownership safely without throwing. |
| World disconnect / client shutdown | `DirectorClient` calls `ExportCameraChunkStreamer.getInstance().release()` unconditionally. |
| Cancel + immediate re-export | Session A `release(A)` cannot affect Session B (`ownedResourceSessionId == B`); zero orphan tickets. |
| Multiplayer remote server | `isSingleplayerAvailable() == false` -> strict no-op; zero server tasks or tickets. |

---

## 10. Automated Test Results & Freeze Readiness

- **Command**: `.\gradlew.bat test build --rerun-tasks`
- **Result**: `BUILD SUCCESSFUL` (exit code `0`)
- **JUnit XML Totals**:
  - Total: `2,817` (`+10` new tests in `ExportCameraChunkStreamerTest`)
  - Passed: `2,814`
  - Failures: `0`
  - Errors: `0`
  - Skipped: `3` (pre-existing `FFmpegVideoEncoderIntegrationTest` external `ffmpeg` binary dependency)
- **Covered B.3-H Regression Scenarios (`ExportCameraChunkStreamerTest`)**:
  1. Delayed Session A task ignored during Session B.
  2. Session A & B targeting the exact same `ChunkCoord` without duplicate tickets.
  3. Delayed `release(A)` executing after Session B starts without removing B's ticket or overwriting B's `ChunkFilter`.
  4. Server / `WorldPlaySession` identity change discarding stale tasks.
  5. Transient `world == null` marking `FAILED` and retrying on the same chunk.
  6. Partial-success rollback (`addTicket` ok + `streamWatchFilter` throws -> removes newly added ticket, marks `FAILED`, retries cleanly).
  7. View-distance change in the same chunk updating radius and `effectiveCheckViewDistance`.
  8. Idempotent repeated `release(session)` / `release()` queuing at most one server release task.
  9. Rapid consecutive camera moves coalescing stale queued requests.
  10. Cancel followed by immediate re-export leaving zero orphan tickets.
  11. Multiplayer strict no-op.
  12. `ExportSceneReadiness` two-pass stability, `reset()`, and cylindrical boundary subset proof across view distances 2/4/8/12/24/32, plus `(world, playerId)` watch-override scoping.

**Next Step**: Awaiting independent code review and user real-machine acceptance before freezing the B.3 render compatibility baseline.
