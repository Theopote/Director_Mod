package com.director.export.video;

import com.director.client.WorldPlaySession;
import com.director.mixin.accessor.ServerChunkLoadingManagerAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.server.network.ChunkFilter;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ChunkTicketType;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Singleplayer-only camera-centered chunk streaming during video export.
 *
 * <p>Minecraft's integrated server normally streams chunks only around {@code ServerPlayerEntity}.
 * When a timeline camera moves away from the player during export, distant chunks around the
 * camera would remain unloaded/unstreamed. This streamer temporarily places a dedicated,
 * non-serialized loading-only {@link ChunkTicketType} at the camera's {@link ChunkPos} and updates
 * the player's {@link ChunkFilter} so chunks stream to {@code ClientWorld} without moving the
 * player entity. On export completion, cancellation, failure, or disconnect, {@link #release(long)}
 * removes only the ticket owned by that export session and restores the player's normal watch filter.</p>
 */
public final class ExportCameraChunkStreamer {
    private static final Logger LOGGER = LoggerFactory.getLogger(ExportCameraChunkStreamer.class);
    private static final ExportCameraChunkStreamer INSTANCE = new ExportCameraChunkStreamer();

    public static ExportCameraChunkStreamer getInstance() {
        return INSTANCE;
    }

    /** Lightweight chunk coordinate that does not trigger Minecraft Bootstrap in headless tests. */
    public record ChunkCoord(int x, int z) {}

    /** Explicit lifecycle state for camera chunk streaming requests (DIR-069-03). */
    public enum RequestState {
        IDLE,
        REQUESTED,
        QUEUED,
        APPLIED,
        FAILED,
        RELEASED
    }

    /** Testable server-dispatch seam so unit tests verify lifecycle without IntegratedServer. */
    interface StreamHost {
        boolean isSingleplayerAvailable();
        Object currentServerIdentity();
        UUID currentPlayerId();
        int resolveClientViewDistance();
        long worldPlaySessionGeneration();
        boolean executeOnServer(Runnable task);
        Object resolvePlayerWorld(Object expectedServer, UUID expectedPlayerId);
        int resolveViewDistance(Object expectedServer, UUID expectedPlayerId);
        void addTicket(Object world, ChunkCoord center, int radius);
        void removeTicket(Object world, ChunkCoord center, int radius);
        void streamWatchFilter(Object expectedServer, Object world, UUID expectedPlayerId, ChunkCoord center, int radius);
        void restorePlayerWatchFilter(Object expectedServer, Object world, UUID expectedPlayerId);
    }

    private final StreamHost host;
    private final AtomicLong nextSessionId = new AtomicLong(0L);
    private final AtomicLong nextRequestGen = new AtomicLong(0L);

    // Client-side session & request tracking (volatile for cross-thread reads/diagnostics)
    private volatile long activeSessionId = 0L;
    private volatile long activeWorldPlaySessionGen = 0L;
    private volatile long latestRequestGen = 0L;
    private volatile ChunkCoord lastRequestedChunk;
    private volatile int lastRequestedClientViewDistance = -1;
    private volatile int lastAppliedServerViewDistance = -1;
    private volatile RequestState requestState = RequestState.IDLE;

    // Server-thread owned active resource state (guarded by synchronized(this))
    private long ownedResourceSessionId = 0L;
    private long scheduledReleaseSessionId = 0L;
    private Object activeServer;
    private Object activeWorld;
    private UUID activePlayerId;
    private ChunkCoord activeTicketPos;
    private int activeTicketRadius;

    private ExportCameraChunkStreamer() {
        this(new LiveSingleplayerHost());
    }

    ExportCameraChunkStreamer(StreamHost host) {
        this.host = host;
    }

    public boolean isActive() {
        return activeSessionId != 0L && lastRequestedChunk != null;
    }

    public RequestState getRequestState() {
        return requestState;
    }

    public long getActiveSessionId() {
        return activeSessionId;
    }

    /**
     * DIR-070-F01: Returns {@code true} while an active singleplayer export chunk-streaming session
     * has not yet converged to {@link RequestState#APPLIED} for the current session and camera chunk.
     *
     * <p>Non-active sessions ({@code IDLE} without a request, {@code RELEASED}, multiplayer, or
     * player-camera exports) always return {@code false} so normal exports are never blocked.
     * Within an active streaming session, {@code REQUESTED}, {@code QUEUED}, {@code FAILED}, and
     * stale-chunk/stale-session {@code APPLIED} states all return {@code true} until the server
     * confirms the matching chunk or the existing capture timeout / cancel aborts cleanly.</p>
     */
    public synchronized boolean isAwaitingCameraChunk(ChunkCoord cameraChunk) {
        if (activeSessionId == 0L || lastRequestedChunk == null) {
            return false;
        }
        if (requestState != RequestState.APPLIED) {
            return true;
        }
        if (ownedResourceSessionId != activeSessionId || activeTicketPos == null) {
            return true;
        }
        if (!activeTicketPos.equals(lastRequestedChunk)) {
            return true;
        }
        return cameraChunk != null && !activeTicketPos.equals(cameraChunk);
    }

    /**
     * DIR-069-06: Bound readiness checks by the minimum of client and server effective view distance
     * when camera chunk streaming is active so export never waits for chunks the server will never send.
     */
    public int effectiveCheckViewDistance(int clientViewDistance) {
        int clampedClient = Math.max(2, clientViewDistance);
        int serverVd = lastAppliedServerViewDistance;
        if (activeSessionId != 0L && serverVd >= 2) {
            return Math.min(clampedClient, serverVd);
        }
        return clampedClient;
    }

    /**
     * DIR-069-05: Thread-safe summary for export timeout diagnostics.
     */
    public String safeTimeoutDiagnostics() {
        ChunkCoord req = lastRequestedChunk;
        return "active=" + isActive()
                + " session=" + activeSessionId
                + " state=" + requestState
                + " reqChunk=" + (req == null ? "none" : (req.x() + "," + req.z()))
                + " serverVd=" + lastAppliedServerViewDistance;
    }

    /**
     * Begin a new isolated export chunk-streaming session (DIR-069-01).
     * Returns the monotonic session ID that must be passed to {@link #release(long)}.
     */
    public synchronized long beginExportSession() {
        long sessionId = nextSessionId.incrementAndGet();
        activeSessionId = sessionId;
        activeWorldPlaySessionGen = host.worldPlaySessionGeneration();
        latestRequestGen = 0L;
        lastRequestedChunk = null;
        lastRequestedClientViewDistance = -1;
        lastAppliedServerViewDistance = -1;
        requestState = RequestState.IDLE;
        return sessionId;
    }

    /**
     * DIR-069-04: Queried by {@code ServerChunkLoadingManagerMixin} on the server thread to prevent
     * Vanilla's per-tick {@code tickEntityMovement() -> sendWatchPackets(player)} from overwriting
     * the active export camera's {@link ChunkFilter} back to the stationary player's chunk.
     */
    public synchronized ChunkCoord resolveActiveWatchOverride(Object world, UUID playerId) {
        long currentSession = activeSessionId;
        if (currentSession == 0L || ownedResourceSessionId != currentSession) {
            return null;
        }
        if (world == null || world != activeWorld || playerId == null || !playerId.equals(activePlayerId)) {
            return null;
        }
        return activeTicketPos;
    }

    /**
     * Request singleplayer integrated-server chunk loading & streaming centered on {@code cameraPos}.
     * Fast-path no-op when camera stays in the same chunk with unchanged view distance and a
     * non-failed request, or when running on a remote multiplayer server.
     */
    public void updateForCamera(Vec3d cameraPos) {
        if (cameraPos == null || !Double.isFinite(cameraPos.x) || !Double.isFinite(cameraPos.z)) {
            return;
        }
        if (!host.isSingleplayerAvailable()) {
            return;
        }
        ChunkCoord target = new ChunkCoord(MathHelper.floor(cameraPos.x) >> 4, MathHelper.floor(cameraPos.z) >> 4);
        int clientViewDist = Math.max(2, host.resolveClientViewDistance());

        final long sessionId;
        final long worldPlayGen;
        final long reqGen;
        final Object expectedServer;
        final UUID expectedPlayerId;

        synchronized (this) {
            if (activeSessionId == 0L) {
                beginExportSession();
            }
            RequestState currentState = requestState;
            boolean sameChunkAndViewDist = target.equals(lastRequestedChunk)
                    && clientViewDist == lastRequestedClientViewDistance;
            if (sameChunkAndViewDist && (currentState == RequestState.QUEUED || currentState == RequestState.APPLIED)) {
                return;
            }
            sessionId = activeSessionId;
            worldPlayGen = activeWorldPlaySessionGen;
            reqGen = nextRequestGen.incrementAndGet();
            latestRequestGen = reqGen;
            lastRequestedChunk = target;
            lastRequestedClientViewDistance = clientViewDist;
            requestState = RequestState.REQUESTED;
            expectedServer = host.currentServerIdentity();
            expectedPlayerId = host.currentPlayerId();
        }

        try {
            boolean queued = host.executeOnServer(() -> applyCameraChunkOnServer(
                    sessionId, worldPlayGen, reqGen, expectedServer, expectedPlayerId, target));
            synchronized (this) {
                if (activeSessionId == sessionId && latestRequestGen == reqGen) {
                    if (queued) {
                        if (requestState == RequestState.REQUESTED) {
                            requestState = RequestState.QUEUED;
                        }
                    } else {
                        requestState = RequestState.FAILED;
                    }
                }
            }
        } catch (RuntimeException e) {
            synchronized (this) {
                if (activeSessionId == sessionId && latestRequestGen == reqGen) {
                    requestState = RequestState.FAILED;
                }
            }
            LOGGER.warn("[VideoExport] 提交相机区块加载任务失败", e);
        }
    }

    private synchronized void applyCameraChunkOnServer(
            long sessionId,
            long expectedWorldPlayGen,
            long reqGen,
            Object expectedServer,
            UUID expectedPlayerId,
            ChunkCoord target) {
        // DIR-069-01/03: Drop stale session, coalesced request, or world/server/player mismatch.
        if (sessionId != activeSessionId || reqGen != latestRequestGen) {
            return;
        }
        if (expectedWorldPlayGen != host.worldPlaySessionGeneration()) {
            requestState = RequestState.FAILED;
            return;
        }
        Object currentServer = host.currentServerIdentity();
        if (expectedServer != null && currentServer != expectedServer) {
            requestState = RequestState.FAILED;
            return;
        }
        UUID currentPlayer = host.currentPlayerId();
        if (expectedPlayerId != null && !Objects.equals(expectedPlayerId, currentPlayer)) {
            requestState = RequestState.FAILED;
            return;
        }
        Object world = host.resolvePlayerWorld(expectedServer, expectedPlayerId);
        if (world == null) {
            requestState = RequestState.FAILED;
            return;
        }
        int viewDistance = Math.max(2, host.resolveViewDistance(expectedServer, expectedPlayerId));
        lastAppliedServerViewDistance = viewDistance;

        boolean sameApplied = ownedResourceSessionId == sessionId
                && world == activeWorld
                && target.equals(activeTicketPos)
                && viewDistance == activeTicketRadius;
        if (sameApplied) {
            requestState = RequestState.APPLIED;
            return;
        }

        long prevSessionId = ownedResourceSessionId;
        Object prevServer = activeServer;
        Object prevWorld = activeWorld;
        UUID prevPlayerId = activePlayerId;
        ChunkCoord prevPos = activeTicketPos;
        int prevRadius = activeTicketRadius;

        boolean addedNewTicket = false;
        boolean sameTicketGeometry = world == prevWorld && target.equals(prevPos) && viewDistance == prevRadius;
        try {
            // Add new ticket BEFORE removing old ticket so overlapping chunks never unload/reload.
            if (!sameTicketGeometry) {
                host.addTicket(world, target, viewDistance);
                addedNewTicket = true;
            }
            ownedResourceSessionId = sessionId;
            activeServer = expectedServer;
            activeWorld = world;
            activePlayerId = expectedPlayerId;
            activeTicketPos = target;
            activeTicketRadius = viewDistance;
            host.streamWatchFilter(expectedServer, world, expectedPlayerId, target, viewDistance);
        } catch (RuntimeException e) {
            // DIR-069-03: Roll back partial success so no orphan ticket leaks.
            if (addedNewTicket) {
                try {
                    host.removeTicket(world, target, viewDistance);
                } catch (RuntimeException rollbackError) {
                    LOGGER.warn("[VideoExport] 回滚相机区块票据失败", rollbackError);
                }
            }
            ownedResourceSessionId = prevSessionId;
            activeServer = prevServer;
            activeWorld = prevWorld;
            activePlayerId = prevPlayerId;
            activeTicketPos = prevPos;
            activeTicketRadius = prevRadius;
            requestState = RequestState.FAILED;
            LOGGER.warn("[VideoExport] 应用相机区块流式加载失败，将在后续帧重试", e);
            return;
        }

        if (prevWorld != null && prevPos != null && !sameTicketGeometry) {
            try {
                host.removeTicket(prevWorld, prevPos, prevRadius);
            } catch (RuntimeException ignored) {
                // Previous world may have already unloaded.
            }
        }
        requestState = RequestState.APPLIED;
    }

    /**
     * Unconditionally release whatever export session is currently active (disconnect / shutdown).
     */
    public void release() {
        long current = activeSessionId;
        if (current != 0L) {
            release(current);
        } else {
            // Also clean up any leftover server-side resources if a prior session wasn't tracked.
            synchronized (this) {
                if (ownedResourceSessionId != 0L) {
                    long orphanSession = ownedResourceSessionId;
                    releaseInternal(orphanSession, false);
                }
            }
        }
    }

    /**
     * Idempotently release only the resources owned by {@code sessionId} (DIR-069-02).
     * Never clears or overwrites a newer export session's ticket or {@link ChunkFilter}.
     */
    public void release(long sessionId) {
        if (sessionId <= 0L) {
            return;
        }
        releaseInternal(sessionId, true);
    }

    private void releaseInternal(long sessionId, boolean checkActiveMatch) {
        final Object expectedServer;
        final UUID expectedPlayerId;
        boolean shouldScheduleServerRelease;

        synchronized (this) {
            boolean matchesActive = activeSessionId == sessionId;
            boolean matchesOwned = ownedResourceSessionId == sessionId;
            if (checkActiveMatch && !matchesActive && !matchesOwned) {
                // Already released or superseded by a newer session.
                return;
            }
            if (scheduledReleaseSessionId == sessionId && !matchesActive) {
                // Server release task for this exact session is already queued (idempotent).
                return;
            }
            if (matchesActive) {
                activeSessionId = 0L;
                lastRequestedChunk = null;
                lastRequestedClientViewDistance = -1;
                lastAppliedServerViewDistance = -1;
                requestState = RequestState.RELEASED;
            }
            expectedServer = activeServer != null ? activeServer : host.currentServerIdentity();
            expectedPlayerId = activePlayerId != null ? activePlayerId : host.currentPlayerId();
            shouldScheduleServerRelease = matchesOwned || matchesActive;
            if (shouldScheduleServerRelease) {
                scheduledReleaseSessionId = sessionId;
            }
        }

        if (!shouldScheduleServerRelease) {
            return;
        }
        if (host.isSingleplayerAvailable()) {
            boolean queued = false;
            try {
                queued = host.executeOnServer(() -> releaseOnServer(sessionId, expectedServer, expectedPlayerId));
            } catch (RuntimeException e) {
                LOGGER.warn("[VideoExport] 提交相机区块释放任务失败", e);
            }
            if (!queued) {
                clearOwnedIfMatching(sessionId);
            }
        } else {
            clearOwnedIfMatching(sessionId);
        }
    }

    private synchronized void clearOwnedIfMatching(long sessionId) {
        if (scheduledReleaseSessionId == sessionId) {
            scheduledReleaseSessionId = 0L;
        }
        if (ownedResourceSessionId == sessionId) {
            ownedResourceSessionId = 0L;
            activeServer = null;
            activeWorld = null;
            activePlayerId = null;
            activeTicketPos = null;
            activeTicketRadius = 0;
        }
    }

    private synchronized void releaseOnServer(long releasingSessionId, Object expectedServer, UUID expectedPlayerId) {
        if (scheduledReleaseSessionId == releasingSessionId) {
            scheduledReleaseSessionId = 0L;
        }
        // DIR-069-02: Never touch resources owned by a newer export session.
        if (ownedResourceSessionId != 0L && ownedResourceSessionId != releasingSessionId) {
            return;
        }

        Object prevWorld = null;
        ChunkCoord prevPos = null;
        int prevRadius = 0;
        if (ownedResourceSessionId == releasingSessionId) {
            prevWorld = activeWorld;
            prevPos = activeTicketPos;
            prevRadius = activeTicketRadius;
            ownedResourceSessionId = 0L;
            activeServer = null;
            activeWorld = null;
            activePlayerId = null;
            activeTicketPos = null;
            activeTicketRadius = 0;
        }

        if (prevWorld != null && prevPos != null) {
            try {
                host.removeTicket(prevWorld, prevPos, prevRadius);
            } catch (RuntimeException e) {
                LOGGER.warn("[VideoExport] 释放导出相机区块票据失败", e);
            }
        }

        // Only restore Vanilla player watch filter if no newer export session has started.
        if (activeSessionId != 0L) {
            return;
        }
        Object currentWorld = host.resolvePlayerWorld(expectedServer, expectedPlayerId);
        if (currentWorld != null) {
            try {
                host.restorePlayerWatchFilter(expectedServer, currentWorld, expectedPlayerId);
            } catch (RuntimeException e) {
                LOGGER.warn("[VideoExport] 恢复玩家区块跟踪中心失败", e);
            }
        }
    }

    private static final class LiveSingleplayerHost implements StreamHost {
        /**
         * DIR-069-04: Dedicated non-serialized loading-only ticket type.
         * Identity-distinct from {@link ChunkTicketType#PLAYER_LOADING} so adding/removing
         * export camera tickets never collides with Vanilla player tickets at the same chunk.
         */
        private static volatile ChunkTicketType exportCameraTicketType;

        private static ChunkTicketType ticketType() {
            ChunkTicketType type = exportCameraTicketType;
            if (type == null) {
                type = new ChunkTicketType(ChunkTicketType.NO_EXPIRATION, ChunkTicketType.FOR_LOADING);
                exportCameraTicketType = type;
            }
            return type;
        }

        private IntegratedServer server() {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null) return null;
            IntegratedServer server = client.getServer();
            return (server != null && !server.isStopped()) ? server : null;
        }

        private ServerPlayerEntity resolvePlayer(IntegratedServer server, UUID expectedPlayerId) {
            if (server == null) return null;
            UUID id = expectedPlayerId != null ? expectedPlayerId : currentPlayerId();
            return id != null ? server.getPlayerManager().getPlayer(id) : null;
        }

        @Override
        public boolean isSingleplayerAvailable() {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.player == null) return false;
            IntegratedServer server = client.getServer();
            return server != null && !server.isStopped();
        }

        @Override
        public Object currentServerIdentity() {
            return server();
        }

        @Override
        public UUID currentPlayerId() {
            MinecraftClient client = MinecraftClient.getInstance();
            return (client != null && client.player != null) ? client.player.getUuid() : null;
        }

        @Override
        public int resolveClientViewDistance() {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.options == null) return 8;
            return Math.max(2, client.options.getClampedViewDistance());
        }

        @Override
        public long worldPlaySessionGeneration() {
            return WorldPlaySession.currentGeneration();
        }

        @Override
        public boolean executeOnServer(Runnable task) {
            IntegratedServer server = server();
            if (server == null) return false;
            server.execute(task);
            return true;
        }

        @Override
        public Object resolvePlayerWorld(Object expectedServer, UUID expectedPlayerId) {
            IntegratedServer server = server();
            if (server == null || (expectedServer != null && server != expectedServer)) return null;
            ServerPlayerEntity player = resolvePlayer(server, expectedPlayerId);
            return player != null ? player.getEntityWorld() : null;
        }

        @Override
        public int resolveViewDistance(Object expectedServer, UUID expectedPlayerId) {
            IntegratedServer server = server();
            if (server == null || (expectedServer != null && server != expectedServer)) return 8;
            ServerPlayerEntity player = resolvePlayer(server, expectedPlayerId);
            if (player == null) return 8;
            ServerWorld world = player.getEntityWorld();
            var accessor = (ServerChunkLoadingManagerAccessor) world.getChunkManager().chunkLoadingManager;
            return accessor.director$getViewDistance(player);
        }

        @Override
        public void addTicket(Object worldObj, ChunkCoord center, int radius) {
            if (worldObj instanceof ServerWorld world) {
                world.getChunkManager().addTicket(ticketType(), new ChunkPos(center.x(), center.z()), radius);
            }
        }

        @Override
        public void removeTicket(Object worldObj, ChunkCoord center, int radius) {
            if (worldObj instanceof ServerWorld world) {
                world.getChunkManager().removeTicket(ticketType(), new ChunkPos(center.x(), center.z()), radius);
            }
        }

        @Override
        public void streamWatchFilter(Object expectedServer, Object worldObj, UUID expectedPlayerId, ChunkCoord center, int radius) {
            IntegratedServer server = server();
            if (server == null || (expectedServer != null && server != expectedServer) || !(worldObj instanceof ServerWorld world)) {
                throw new IllegalStateException("Integrated server or target world unavailable during chunk watch update");
            }
            ServerPlayerEntity player = resolvePlayer(server, expectedPlayerId);
            if (player == null || player.getEntityWorld() != world) {
                throw new IllegalStateException("Server player unavailable or changed dimension during chunk watch update");
            }
            var accessor = (ServerChunkLoadingManagerAccessor) world.getChunkManager().chunkLoadingManager;
            accessor.director$sendWatchPackets(player, ChunkFilter.cylindrical(new ChunkPos(center.x(), center.z()), radius));
        }

        @Override
        public void restorePlayerWatchFilter(Object expectedServer, Object worldObj, UUID expectedPlayerId) {
            IntegratedServer server = server();
            if (server == null || (expectedServer != null && server != expectedServer) || !(worldObj instanceof ServerWorld world)) {
                return;
            }
            ServerPlayerEntity player = resolvePlayer(server, expectedPlayerId);
            if (player == null || player.getEntityWorld() != world) return;
            var accessor = (ServerChunkLoadingManagerAccessor) world.getChunkManager().chunkLoadingManager;
            accessor.director$sendWatchPackets(player);
        }
    }
}
