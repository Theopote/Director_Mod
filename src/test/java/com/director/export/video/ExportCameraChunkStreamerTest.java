package com.director.export.video;

import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.5.3-B.3-H regression suite for {@link ExportCameraChunkStreamer} and
 * {@link ExportSceneReadiness} lifecycle, session isolation, rollback, view-distance
 * consistency, and capture readiness invariants.
 */
class ExportCameraChunkStreamerTest {

    private static final class FakeHost implements ExportCameraChunkStreamer.StreamHost {
        boolean singleplayer = true;
        boolean acceptServerTasks = true;
        Object server = new Object();
        Object world = new Object();
        UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000001");
        int clientViewDistance = 12;
        int serverViewDistance = 12;
        long worldPlaySessionGen = 1L;
        boolean failStreamWatchOnce = false;
        boolean failAddTicketOnce = false;
        final Deque<Runnable> serverQueue = new ArrayDeque<>();
        final List<String> ops = new ArrayList<>();

        @Override public boolean isSingleplayerAvailable() { return singleplayer; }
        @Override public Object currentServerIdentity() { return server; }
        @Override public UUID currentPlayerId() { return playerId; }
        @Override public int resolveClientViewDistance() { return clientViewDistance; }
        @Override public long worldPlaySessionGeneration() { return worldPlaySessionGen; }

        @Override
        public boolean executeOnServer(Runnable task) {
            if (!acceptServerTasks) {
                return false;
            }
            serverQueue.add(task);
            return true;
        }

        @Override
        public Object resolvePlayerWorld(Object expectedServer, UUID expectedPlayerId) {
            if (expectedServer != null && expectedServer != server) {
                return null;
            }
            if (expectedPlayerId != null && !expectedPlayerId.equals(playerId)) {
                return null;
            }
            return world;
        }

        @Override
        public int resolveViewDistance(Object expectedServer, UUID expectedPlayerId) {
            return serverViewDistance;
        }

        @Override
        public void addTicket(Object w, ExportCameraChunkStreamer.ChunkCoord center, int radius) {
            if (failAddTicketOnce) {
                failAddTicketOnce = false;
                throw new IllegalStateException("simulated addTicket failure");
            }
            ops.add("add:" + center.x() + "," + center.z() + ":" + radius);
        }

        @Override
        public void removeTicket(Object w, ExportCameraChunkStreamer.ChunkCoord center, int radius) {
            ops.add("remove:" + center.x() + "," + center.z() + ":" + radius);
        }

        @Override
        public void streamWatchFilter(Object expectedServer, Object w, UUID expectedPlayerId,
                                      ExportCameraChunkStreamer.ChunkCoord center, int radius) {
            if (failStreamWatchOnce) {
                failStreamWatchOnce = false;
                throw new IllegalStateException("simulated streamWatchFilter failure");
            }
            ops.add("watch:" + center.x() + "," + center.z() + ":" + radius);
        }

        @Override
        public void restorePlayerWatchFilter(Object expectedServer, Object w, UUID expectedPlayerId) {
            ops.add("restore");
        }

        void drainServer() {
            while (!serverQueue.isEmpty()) {
                serverQueue.poll().run();
            }
        }
    }

    @Test
    void addsNewTicketBeforeRemovingOldAndRestoresOnRelease() {
        var host = new FakeHost();
        var streamer = new ExportCameraChunkStreamer(host);
        long session = streamer.beginExportSession();

        streamer.updateForCamera(new Vec3d(8.0, 70.0, 8.0));
        // Same chunk + same view distance -> deduplicated
        streamer.updateForCamera(new Vec3d(12.5, 72.0, 14.0));
        assertEquals(1, host.serverQueue.size());
        assertTrue(streamer.isActive());
        assertEquals(ExportCameraChunkStreamer.RequestState.QUEUED, streamer.getRequestState());

        host.drainServer();
        assertEquals(List.of("add:0,0:12", "watch:0,0:12"), host.ops);
        assertEquals(ExportCameraChunkStreamer.RequestState.APPLIED, streamer.getRequestState());
        assertEquals(new ExportCameraChunkStreamer.ChunkCoord(0, 0),
                streamer.resolveActiveWatchOverride(host.world, host.playerId));

        // Move to chunk (5, -2): new ticket added & watch filter updated BEFORE old ticket removed
        host.ops.clear();
        streamer.updateForCamera(new Vec3d(84.0, 80.0, -20.0));
        host.drainServer();
        assertEquals(List.of("add:5,-2:12", "watch:5,-2:12", "remove:0,0:12"), host.ops);

        // Release removes active ticket, restores player watch filter, and is idempotent (Scenario 8)
        host.ops.clear();
        streamer.release(session);
        streamer.release(session);
        streamer.release();
        assertFalse(streamer.isActive());
        assertNull(streamer.resolveActiveWatchOverride(host.world, host.playerId));
        assertEquals(1, host.serverQueue.size());
        host.drainServer();
        assertEquals(List.of("remove:5,-2:12", "restore"), host.ops);
    }

    @Test
    void scenario1_delayedSessionATaskIgnoredDuringSessionB() {
        var host = new FakeHost();
        var streamer = new ExportCameraChunkStreamer(host);

        long sessionA = streamer.beginExportSession();
        streamer.updateForCamera(new Vec3d(160.0, 64.0, 0.0)); // chunk (10, 0) queued for A
        Runnable staleTaskA = host.serverQueue.poll();
        assertNotNull(staleTaskA);

        // Session A ends and Session B begins at chunk (20, 0)
        streamer.release(sessionA);
        host.drainServer();
        host.ops.clear();

        long sessionB = streamer.beginExportSession();
        streamer.updateForCamera(new Vec3d(320.0, 64.0, 0.0)); // chunk (20, 0)
        host.drainServer();
        assertEquals(List.of("add:20,0:12", "watch:20,0:12"), host.ops);

        // Delayed task from Session A arrives now -> must be dropped completely
        host.ops.clear();
        staleTaskA.run();
        assertTrue(host.ops.isEmpty());
        assertEquals(new ExportCameraChunkStreamer.ChunkCoord(20, 0),
                streamer.resolveActiveWatchOverride(host.world, host.playerId));

        streamer.release(sessionB);
        host.drainServer();
    }

    @Test
    void scenario2And3_sameChunkReExportAndDelayedOldReleaseNeverClobbersNewSession() {
        var host = new FakeHost();
        var streamer = new ExportCameraChunkStreamer(host);

        // Session A applies at chunk (4, 4)
        long sessionA = streamer.beginExportSession();
        streamer.updateForCamera(new Vec3d(68.0, 64.0, 68.0));
        host.drainServer();
        assertEquals(List.of("add:4,4:12", "watch:4,4:12"), host.ops);
        host.ops.clear();

        // Session A requests release, but its server task is delayed in queue
        streamer.release(sessionA);
        Runnable delayedReleaseA = host.serverQueue.poll();
        assertNotNull(delayedReleaseA);

        // Session B immediately starts at the EXACT SAME chunk (4, 4)
        long sessionB = streamer.beginExportSession();
        streamer.updateForCamera(new Vec3d(70.0, 64.0, 70.0));
        host.drainServer();
        // Reuses identical ticket without duplicate add, updates watch filter & ownership to B
        assertEquals(List.of("watch:4,4:12"), host.ops);
        assertEquals(new ExportCameraChunkStreamer.ChunkCoord(4, 4),
                streamer.resolveActiveWatchOverride(host.world, host.playerId));
        host.ops.clear();

        // Now delayed release from Session A executes -> MUST NOT remove B's ticket or restore filter!
        delayedReleaseA.run();
        assertTrue(host.ops.isEmpty());
        assertEquals(new ExportCameraChunkStreamer.ChunkCoord(4, 4),
                streamer.resolveActiveWatchOverride(host.world, host.playerId));

        // Only releasing Session B cleans up the ticket and restores the player filter
        streamer.release(sessionB);
        host.drainServer();
        assertEquals(List.of("remove:4,4:12", "restore"), host.ops);
    }

    @Test
    void scenario4_worldOrServerIdentityChangeDiscardsStaleTask() {
        var host = new FakeHost();
        var streamer = new ExportCameraChunkStreamer(host);

        long session = streamer.beginExportSession();
        streamer.updateForCamera(new Vec3d(16.0, 64.0, 16.0));
        assertEquals(1, host.serverQueue.size());

        // Simulate world reload / server swap before queued task runs
        host.server = new Object();
        host.worldPlaySessionGen++;
        host.drainServer();

        assertTrue(host.ops.isEmpty());
        assertEquals(ExportCameraChunkStreamer.RequestState.FAILED, streamer.getRequestState());
        assertNull(streamer.resolveActiveWatchOverride(host.world, host.playerId));

        streamer.release(session);
        host.drainServer();
    }

    @Test
    void scenario5_nullWorldMarksFailedAndRetriesSameChunkCleanly() {
        var host = new FakeHost();
        host.world = null;
        var streamer = new ExportCameraChunkStreamer(host);

        long session = streamer.beginExportSession();
        streamer.updateForCamera(new Vec3d(32.0, 64.0, 32.0)); // chunk (2, 2)
        host.drainServer();
        assertEquals(ExportCameraChunkStreamer.RequestState.FAILED, streamer.getRequestState());
        assertTrue(host.ops.isEmpty());

        // World becomes available; camera is STILL in chunk (2, 2) -> must retry!
        host.world = new Object();
        streamer.updateForCamera(new Vec3d(35.0, 64.0, 35.0));
        assertEquals(1, host.serverQueue.size());
        host.drainServer();

        assertEquals(ExportCameraChunkStreamer.RequestState.APPLIED, streamer.getRequestState());
        assertEquals(List.of("add:2,2:12", "watch:2,2:12"), host.ops);

        streamer.release(session);
        host.drainServer();
    }

    @Test
    void scenario6_partialSuccessRollsBackAddedTicketAndAllowsRetry() {
        var host = new FakeHost();
        var streamer = new ExportCameraChunkStreamer(host);

        long session = streamer.beginExportSession();
        host.failStreamWatchOnce = true;
        streamer.updateForCamera(new Vec3d(48.0, 64.0, 48.0)); // chunk (3, 3)
        host.drainServer();

        // addTicket succeeded then streamWatchFilter threw -> must roll back newly added ticket
        assertEquals(List.of("add:3,3:12", "remove:3,3:12"), host.ops);
        assertEquals(ExportCameraChunkStreamer.RequestState.FAILED, streamer.getRequestState());
        assertNull(streamer.resolveActiveWatchOverride(host.world, host.playerId));

        // Next frame on same chunk retries and succeeds
        host.ops.clear();
        streamer.updateForCamera(new Vec3d(48.0, 64.0, 48.0));
        host.drainServer();
        assertEquals(List.of("add:3,3:12", "watch:3,3:12"), host.ops);
        assertEquals(ExportCameraChunkStreamer.RequestState.APPLIED, streamer.getRequestState());

        streamer.release(session);
        host.drainServer();
    }

    @Test
    void scenario7_viewDistanceChangeInSameChunkUpdatesRadiusAndCheckBound() {
        var host = new FakeHost();
        host.clientViewDistance = 16;
        host.serverViewDistance = 10;
        var streamer = new ExportCameraChunkStreamer(host);

        long session = streamer.beginExportSession();
        streamer.updateForCamera(new Vec3d(8.0, 64.0, 8.0)); // chunk (0, 0)
        host.drainServer();
        assertEquals(List.of("add:0,0:10", "watch:0,0:10"), host.ops);
        // DIR-069-06: readiness check view distance bounded by min(client=16, server=10) == 10
        assertEquals(10, streamer.effectiveCheckViewDistance(16));
        assertEquals(8, ExportSceneReadiness.radius(streamer.effectiveCheckViewDistance(16)));

        // Client & server view distance increases while camera remains in chunk (0, 0)
        host.ops.clear();
        host.clientViewDistance = 14;
        host.serverViewDistance = 14;
        streamer.updateForCamera(new Vec3d(9.0, 64.0, 9.0));
        assertEquals(1, host.serverQueue.size());
        host.drainServer();
        assertEquals(List.of("add:0,0:14", "watch:0,0:14", "remove:0,0:10"), host.ops);
        assertEquals(14, streamer.effectiveCheckViewDistance(14));

        streamer.release(session);
        host.drainServer();
    }

    @Test
    void scenario9_rapidConsecutiveCameraMovesCoalesceStaleRequests() {
        var host = new FakeHost();
        var streamer = new ExportCameraChunkStreamer(host);
        long session = streamer.beginExportSession();

        streamer.updateForCamera(new Vec3d(0.0, 64.0, 0.0));    // (0, 0)
        streamer.updateForCamera(new Vec3d(16.0, 64.0, 0.0));   // (1, 0)
        streamer.updateForCamera(new Vec3d(32.0, 64.0, 0.0));   // (2, 0)
        streamer.updateForCamera(new Vec3d(48.0, 64.0, 0.0));   // (3, 0)
        assertEquals(4, host.serverQueue.size());

        // Drain all queued tasks: first 3 must be coalesced away, only (3, 0) executes!
        host.drainServer();
        assertEquals(List.of("add:3,0:12", "watch:3,0:12"), host.ops);

        streamer.release(session);
        host.drainServer();
    }

    @Test
    void scenario10_cancelFollowedByImmediateReExportLeavesNoOrphanTickets() {
        var host = new FakeHost();
        var streamer = new ExportCameraChunkStreamer(host);

        // Export 1 moves to (1, 1) and cancels
        long s1 = streamer.beginExportSession();
        streamer.updateForCamera(new Vec3d(20.0, 64.0, 20.0));
        host.drainServer();
        streamer.release(s1);
        host.drainServer();
        assertEquals(List.of("add:1,1:12", "watch:1,1:12", "remove:1,1:12", "restore"), host.ops);

        // Immediate Export 2 moves to (8, -3) and finishes cleanly
        host.ops.clear();
        long s2 = streamer.beginExportSession();
        streamer.updateForCamera(new Vec3d(130.0, 64.0, -40.0));
        host.drainServer();
        streamer.release(s2);
        host.drainServer();
        assertEquals(List.of("add:8,-3:12", "watch:8,-3:12", "remove:8,-3:12", "restore"), host.ops);
        assertFalse(streamer.isActive());
    }

    @Test
    void scenario11_multiplayerIsStrictlyNoOp() {
        var host = new FakeHost();
        host.singleplayer = false;
        var streamer = new ExportCameraChunkStreamer(host);

        long session = streamer.beginExportSession();
        streamer.updateForCamera(new Vec3d(100.0, 64.0, 100.0));
        assertFalse(streamer.isActive());
        assertTrue(host.serverQueue.isEmpty());
        assertTrue(host.ops.isEmpty());

        streamer.release(session);
        host.drainServer();
        assertTrue(host.ops.isEmpty());
    }

    @Test
    void scenario12_readinessRequiresTwoStablePassesAndNeverWaitsOutsideCylinder() {
        var readiness = new ExportSceneReadiness();

        // Missing chunks -> not ready
        assertFalse(readiness.ready(3, false));
        // Chunks just arrived (missing == 0), but terrain/sections still pending -> not ready
        assertFalse(readiness.ready(0, true));
        // First clean pass after chunks arrived -> still requires second pass for mesh/upload stability
        assertFalse(readiness.ready(0, false));
        // Second consecutive clean pass -> ready!
        assertTrue(readiness.ready(0, false));

        // Reset on camera chunk change clears accumulated stability
        readiness.reset();
        assertFalse(readiness.ready(0, false));
        assertTrue(readiness.ready(0, false));

        // Geometry check (DIR-069-06): every chunk counted by ExportSceneReadiness.missingChunks
        // for radius(V) is strictly inside Vanilla's ChunkFilter.isWithinDistance(cx, cz, V, x, z, true).
        for (int viewDist : new int[]{2, 4, 8, 12, 24, 32}) {
            int checkRadius = ExportSceneReadiness.radius(viewDist);
            int missingInsideVanillaCylinder = ExportSceneReadiness.missingChunks(0.0, 0.0, checkRadius, (x, z) -> {
                long dx = Math.max(0, Math.abs(x) - 2);
                long dz = Math.max(0, Math.abs(z) - 2);
                return dx * dx + dz * dz < (long) viewDist * (long) viewDist;
            });
            assertEquals(0, missingInsideVanillaCylinder,
                    "Readiness check must never wait for chunks outside Vanilla cylindrical filter at vd=" + viewDist);
        }
    }

    @Test
    void watchOverrideStrictlyScopedToActiveWorldAndPlayer() {
        var host = new FakeHost();
        var streamer = new ExportCameraChunkStreamer(host);

        long session = streamer.beginExportSession();
        streamer.updateForCamera(new Vec3d(64.0, 64.0, -32.0)); // (4, -2)
        host.drainServer();

        assertEquals(new ExportCameraChunkStreamer.ChunkCoord(4, -2),
                streamer.resolveActiveWatchOverride(host.world, host.playerId));
        assertNull(streamer.resolveActiveWatchOverride(new Object(), host.playerId));
        assertNull(streamer.resolveActiveWatchOverride(host.world, UUID.randomUUID()));

        streamer.release(session);
        assertNull(streamer.resolveActiveWatchOverride(host.world, host.playerId));
        host.drainServer();
    }

    @Test
    void dir070F01_readinessGatesRequestedQueuedFailedAndStaleChunkEvenWhenMissingIsZero() {
        var host = new FakeHost();
        var streamer = new ExportCameraChunkStreamer(host);
        var readiness = new ExportSceneReadiness();
        var chunkA = new ExportCameraChunkStreamer.ChunkCoord(2, 3);
        var chunkB = new ExportCameraChunkStreamer.ChunkCoord(5, 6);

        // IDLE (before any request) must NEVER block normal exports
        assertFalse(VideoRenderPipeline.isCameraChunkStreamPending(streamer, chunkA));
        assertFalse(VideoRenderPipeline.evaluateStreamingReadiness(readiness, streamer, chunkA, 0, false));
        assertTrue(VideoRenderPipeline.evaluateStreamingReadiness(readiness, streamer, chunkA, 0, false));

        // Active session with QUEUED request -> missingChunks==0 must NOT pass readiness
        readiness.reset();
        long session = streamer.beginExportSession();
        streamer.updateForCamera(new Vec3d(36.0, 64.0, 52.0)); // chunk (2, 3)
        assertEquals(ExportCameraChunkStreamer.RequestState.QUEUED, streamer.getRequestState());
        assertTrue(VideoRenderPipeline.isCameraChunkStreamPending(streamer, chunkA));
        assertFalse(VideoRenderPipeline.evaluateStreamingReadiness(readiness, streamer, chunkA, 0, false));
        assertFalse(VideoRenderPipeline.evaluateStreamingReadiness(readiness, streamer, chunkA, 0, false));

        // Server applies chunkA -> APPLIED for chunkA passes after 2 stable passes,
        // but mismatched cameraChunk (chunkB) MUST remain gated!
        host.drainServer();
        assertEquals(ExportCameraChunkStreamer.RequestState.APPLIED, streamer.getRequestState());
        assertTrue(VideoRenderPipeline.isCameraChunkStreamPending(streamer, chunkB));
        assertFalse(VideoRenderPipeline.evaluateStreamingReadiness(readiness, streamer, chunkB, 0, false));

        assertFalse(VideoRenderPipeline.isCameraChunkStreamPending(streamer, chunkA));
        assertFalse(VideoRenderPipeline.evaluateStreamingReadiness(readiness, streamer, chunkA, 0, false));
        assertTrue(VideoRenderPipeline.evaluateStreamingReadiness(readiness, streamer, chunkA, 0, false));

        // FAILED request (e.g. server watch filter throws) -> missingChunks==0 MUST remain gated!
        readiness.reset();
        host.failStreamWatchOnce = true;
        streamer.updateForCamera(new Vec3d(84.0, 64.0, 100.0)); // chunk (5, 6)
        host.drainServer();
        assertEquals(ExportCameraChunkStreamer.RequestState.FAILED, streamer.getRequestState());
        assertTrue(VideoRenderPipeline.isCameraChunkStreamPending(streamer, chunkB));
        assertFalse(VideoRenderPipeline.evaluateStreamingReadiness(readiness, streamer, chunkB, 0, false));
        assertFalse(VideoRenderPipeline.evaluateStreamingReadiness(readiness, streamer, chunkB, 0, false));

        // Retry on same chunkB succeeds -> APPLIED -> passes after 2 stable passes
        streamer.updateForCamera(new Vec3d(84.0, 64.0, 100.0));
        host.drainServer();
        assertEquals(ExportCameraChunkStreamer.RequestState.APPLIED, streamer.getRequestState());
        assertFalse(VideoRenderPipeline.isCameraChunkStreamPending(streamer, chunkB));
        assertFalse(VideoRenderPipeline.evaluateStreamingReadiness(readiness, streamer, chunkB, 0, false));
        assertTrue(VideoRenderPipeline.evaluateStreamingReadiness(readiness, streamer, chunkB, 0, false));

        // RELEASED session must not block subsequent non-streaming exports
        streamer.release(session);
        host.drainServer();
        assertEquals(ExportCameraChunkStreamer.RequestState.RELEASED, streamer.getRequestState());
        assertFalse(VideoRenderPipeline.isCameraChunkStreamPending(streamer, chunkB));
    }
}
