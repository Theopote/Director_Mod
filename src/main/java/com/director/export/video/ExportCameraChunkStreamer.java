package com.director.export.video;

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

import java.util.UUID;

/**
 * Singleplayer-only camera-centered chunk streaming during video export.
 *
 * <p>Minecraft's integrated server normally streams chunks only around {@code ServerPlayerEntity}.
 * When a timeline camera moves away from the player during export, distant chunks around the
 * camera would remain unloaded/unstreamed. This streamer temporarily places a non-serialized
 * {@link ChunkTicketType#PLAYER_LOADING} ticket at the camera's {@link ChunkPos} and updates
 * the player's {@link ChunkFilter} so chunks stream to {@code ClientWorld} without moving the
 * player entity. On export completion, cancellation, failure, or disconnect, {@link #release()}
 * removes the ticket and restores the player's normal watch filter.</p>
 */
public final class ExportCameraChunkStreamer {
    private static final Logger LOGGER = LoggerFactory.getLogger(ExportCameraChunkStreamer.class);
    private static final ExportCameraChunkStreamer INSTANCE = new ExportCameraChunkStreamer();

    public static ExportCameraChunkStreamer getInstance() {
        return INSTANCE;
    }

    /** Lightweight chunk coordinate that does not trigger Minecraft Bootstrap in headless tests. */
    record ChunkCoord(int x, int z) {}

    /** Testable server-dispatch seam so unit tests verify ticket lifecycle without IntegratedServer. */
    interface StreamHost {
        boolean isSingleplayerAvailable();
        void executeOnServer(Runnable task);
        Object resolvePlayerWorld();
        int resolveViewDistance();
        void addTicket(Object world, ChunkCoord center, int radius);
        void removeTicket(Object world, ChunkCoord center, int radius);
        void streamWatchFilter(Object world, ChunkCoord center, int radius);
        void restorePlayerWatchFilter(Object world);
    }

    private final StreamHost host;
    private volatile ChunkCoord lastRequestedChunk;
    private volatile boolean active;

    // Server-thread owned state (guarded by synchronized(this) for safe cross-thread release)
    private Object activeWorld;
    private ChunkCoord activeTicketPos;
    private int activeTicketRadius;

    private ExportCameraChunkStreamer() {
        this(new LiveSingleplayerHost());
    }

    ExportCameraChunkStreamer(StreamHost host) {
        this.host = host;
    }

    public boolean isActive() {
        return active;
    }

    /**
     * Request singleplayer integrated-server chunk loading & streaming centered on {@code cameraPos}.
     * Fast-path no-op when camera stays in the same chunk or when running on a remote multiplayer server.
     */
    public void updateForCamera(Vec3d cameraPos) {
        if (cameraPos == null || !Double.isFinite(cameraPos.x) || !Double.isFinite(cameraPos.z)) {
            return;
        }
        if (!host.isSingleplayerAvailable()) {
            return;
        }
        ChunkCoord target = new ChunkCoord(MathHelper.floor(cameraPos.x) >> 4, MathHelper.floor(cameraPos.z) >> 4);
        if (target.equals(lastRequestedChunk) && active) {
            return;
        }
        lastRequestedChunk = target;
        active = true;
        host.executeOnServer(() -> applyCameraChunkOnServer(target));
    }

    private synchronized void applyCameraChunkOnServer(ChunkCoord target) {
        if (!active || !target.equals(lastRequestedChunk)) {
            return;
        }
        Object world = host.resolvePlayerWorld();
        if (world == null) {
            return;
        }
        int viewDistance = Math.max(2, host.resolveViewDistance());
        if (world == activeWorld && target.equals(activeTicketPos) && viewDistance == activeTicketRadius) {
            return;
        }
        // Add new ticket BEFORE removing old ticket so overlapping chunks never unload/reload.
        host.addTicket(world, target, viewDistance);
        if (activeWorld != null && activeTicketPos != null) {
            try {
                host.removeTicket(activeWorld, activeTicketPos, activeTicketRadius);
            } catch (RuntimeException ignored) {
                // Previous world may have already unloaded.
            }
        }
        activeWorld = world;
        activeTicketPos = target;
        activeTicketRadius = viewDistance;
        host.streamWatchFilter(world, target, viewDistance);
    }

    /**
     * Idempotently release any active export chunk ticket and restore the player's normal chunk filter.
     * Safe to call on export finish, cancel, error, disconnect, or shutdown.
     */
    public void release() {
        boolean wasActive = active || lastRequestedChunk != null;
        active = false;
        lastRequestedChunk = null;
        if (!wasActive) {
            return;
        }
        if (host.isSingleplayerAvailable()) {
            host.executeOnServer(this::releaseOnServer);
        } else {
            synchronized (this) {
                activeWorld = null;
                activeTicketPos = null;
                activeTicketRadius = 0;
            }
        }
    }

    private synchronized void releaseOnServer() {
        Object prevWorld = activeWorld;
        ChunkCoord prevPos = activeTicketPos;
        int prevRadius = activeTicketRadius;
        activeWorld = null;
        activeTicketPos = null;
        activeTicketRadius = 0;
        if (prevWorld != null && prevPos != null) {
            try {
                host.removeTicket(prevWorld, prevPos, prevRadius);
            } catch (RuntimeException e) {
                LOGGER.warn("[VideoExport] 释放导出相机区块票据失败", e);
            }
        }
        Object currentWorld = host.resolvePlayerWorld();
        if (currentWorld != null) {
            try {
                host.restorePlayerWatchFilter(currentWorld);
            } catch (RuntimeException e) {
                LOGGER.warn("[VideoExport] 恢复玩家区块跟踪中心失败", e);
            }
        }
    }

    private static final class LiveSingleplayerHost implements StreamHost {
        private volatile UUID trackedPlayerId;

        private IntegratedServer server() {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null) return null;
            IntegratedServer server = client.getServer();
            return (server != null && !server.isStopped()) ? server : null;
        }

        private ServerPlayerEntity resolvePlayer(IntegratedServer server) {
            UUID id = trackedPlayerId;
            if (id == null) {
                MinecraftClient client = MinecraftClient.getInstance();
                if (client != null && client.player != null) {
                    id = client.player.getUuid();
                    trackedPlayerId = id;
                }
            }
            return id != null ? server.getPlayerManager().getPlayer(id) : null;
        }

        @Override
        public boolean isSingleplayerAvailable() {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.player == null) return false;
            trackedPlayerId = client.player.getUuid();
            IntegratedServer server = client.getServer();
            return server != null && !server.isStopped();
        }

        @Override
        public void executeOnServer(Runnable task) {
            IntegratedServer server = server();
            if (server != null) {
                server.execute(task);
            }
        }

        @Override
        public Object resolvePlayerWorld() {
            IntegratedServer server = server();
            if (server == null) return null;
            ServerPlayerEntity player = resolvePlayer(server);
            return player != null ? player.getEntityWorld() : null;
        }

        @Override
        public int resolveViewDistance() {
            IntegratedServer server = server();
            if (server == null) return 8;
            ServerPlayerEntity player = resolvePlayer(server);
            if (player == null) return 8;
            ServerWorld world = player.getEntityWorld();
            var accessor = (ServerChunkLoadingManagerAccessor) world.getChunkManager().chunkLoadingManager;
            return accessor.director$getViewDistance(player);
        }

        @Override
        public void addTicket(Object worldObj, ChunkCoord center, int radius) {
            if (worldObj instanceof ServerWorld world) {
                world.getChunkManager().addTicket(ChunkTicketType.PLAYER_LOADING, new ChunkPos(center.x(), center.z()), radius);
            }
        }

        @Override
        public void removeTicket(Object worldObj, ChunkCoord center, int radius) {
            if (worldObj instanceof ServerWorld world) {
                world.getChunkManager().removeTicket(ChunkTicketType.PLAYER_LOADING, new ChunkPos(center.x(), center.z()), radius);
            }
        }

        @Override
        public void streamWatchFilter(Object worldObj, ChunkCoord center, int radius) {
            IntegratedServer server = server();
            if (server == null || !(worldObj instanceof ServerWorld world)) return;
            ServerPlayerEntity player = resolvePlayer(server);
            if (player == null || player.getEntityWorld() != world) return;
            var accessor = (ServerChunkLoadingManagerAccessor) world.getChunkManager().chunkLoadingManager;
            accessor.director$sendWatchPackets(player, ChunkFilter.cylindrical(new ChunkPos(center.x(), center.z()), radius));
        }

        @Override
        public void restorePlayerWatchFilter(Object worldObj) {
            IntegratedServer server = server();
            if (server == null || !(worldObj instanceof ServerWorld world)) return;
            ServerPlayerEntity player = resolvePlayer(server);
            if (player == null || player.getEntityWorld() != world) return;
            var accessor = (ServerChunkLoadingManagerAccessor) world.getChunkManager().chunkLoadingManager;
            accessor.director$sendWatchPackets(player);
        }
    }
}
