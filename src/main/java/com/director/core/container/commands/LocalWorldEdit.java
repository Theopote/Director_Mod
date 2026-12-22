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
        var client = MinecraftClient.getInstance();
        require(server == client.getServer() && client.world != null && level.equals(client.world.getRegistryKey())
                && client.player != null && playerId.equals(client.player.getUuid()), "dimension");
        var gate = new AtomicBoolean();
        Runnable work = () -> {
            if (!gate.compareAndSet(false, true)) return;
            // C1-R01: 服务端执行前二次门禁，阻止交接前排队的 PlaceVoxel / DeleteWorldBlocks 在交接期间写入真实世界
            require(!com.director.persistence.ProjectWorldHandoffCoordinator.isWorldMutationBlocked(), "blocked");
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
