package com.director.core.container.commands;

import net.minecraft.client.MinecraftClient;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Shared integrated-server boundary for confirmed container and voxel edits. */
final class LocalWorldEdit {
    private LocalWorldEdit() {}
    static void require(boolean valid, String key) {
        if (!valid) throw new IllegalStateException("gui.director.container.erase." + key);
    }

    static void checkPosition(ServerWorld world, BlockPos p) {
        require(!world.isOutOfHeightLimit(p) && world.getWorldBorder().contains(p)
                && world.getChunkManager().isChunkLoaded(p.getX() >> 4, p.getZ() >> 4), "unloaded");
    }

    static void run(MinecraftServer server, RegistryKey<World> level, UUID playerId, Consumer<ServerWorld> operation) {
        require(!com.director.persistence.ProjectWorldHandoffCoordinator.isWorldMutationBlocked(), "blocked");
        final long capturedWorldGen = com.director.client.WorldPlaySession.currentGeneration();
        final long capturedHandoffGen = com.director.persistence.ProjectWorldHandoffCoordinator.completedHandoffGeneration();
        var client = MinecraftClient.getInstance();
        require(server == client.getServer() && client.world != null && level.equals(client.world.getRegistryKey())
                && client.player != null && playerId.equals(client.player.getUuid()), "dimension");
        var gate = new AtomicBoolean();
        Runnable work = () -> {
            if (!gate.compareAndSet(false, true)) return;
            // C1-R01 & C2-G3: 服务端执行前校验交接门禁、世界会话代次与工程交接代次，
            // 即使旧回调在交接完成、屏障解除后才执行，也绝不会写入新工程或新世界。
            require(!com.director.persistence.ProjectWorldHandoffCoordinator.isWorldMutationBlocked()
                    && capturedWorldGen == com.director.client.WorldPlaySession.currentGeneration()
                    && capturedHandoffGen == com.director.persistence.ProjectWorldHandoffCoordinator.completedHandoffGeneration(),
                    "blocked");
            var world = server.getWorld(level);
            var player = server.getPlayerManager().getPlayer(playerId);
            require(world != null && player != null && player.getEntityWorld() == world && player.isCreative()
                    && server.isHost(player.getPlayerConfigEntry()), "permission");
            operation.accept(world);
        };
        if (server.isOnThread()) {
            work.run();
            return;
        }
        var task = server.submit(work);
        try {
            task.get(2, TimeUnit.SECONDS);
        } catch (TimeoutException | InterruptedException ex) {
            // Cancel before dispatch only. A started write must finish or compensate before returning.
            if (gate.compareAndSet(false, true)) throw new IllegalStateException("gui.director.container.erase.busy");
            task.join();
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof RuntimeException error) throw error;
            throw new IllegalStateException("gui.director.container.erase.failed", ex);
        }
    }

}
