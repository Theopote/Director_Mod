package com.director.export.video;

import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.commands.ContainerCommand.Result;
import com.director.core.container.commands.DeleteWorldBlocksCommand;
import com.director.core.container.commands.DeleteContainersCommand;
import com.director.core.container.visibility.ContainerBlockUpdateFlags;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.world.GameMode;

import java.util.List;

final class ContainerEraseAcceptance {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static void run(ClientGameTestContext context) {
        var server = context.computeOnClient(client -> client.getServer());
        var id = context.computeOnClient(client -> client.player.getUuid());
        var pos = context.computeOnClient(client -> client.player.getBlockPos().withY(280));
        var task = server.submit(() -> {
            var world = server.getOverworld();
            var second = pos.east();
            int flags = ContainerBlockUpdateFlags.BATCH;
            var item = new Container("Erase acceptance");
            item.setLevelKey(world.getRegistryKey());
            item.addBlocks(List.of(pos, second));
            var manager = new ContainerManager();
            var player = server.getPlayerManager().getPlayer(id);
            var old = player.interactionManager.getGameMode();
            player.changeGameMode(GameMode.CREATIVE);
            check(world.isAir(pos) && world.isAir(second), "Test positions not empty");
            world.setBlockState(pos, Blocks.CHEST.getDefaultState(), flags);
            ((ChestBlockEntity)world.getBlockEntity(pos)).setStack(0, new ItemStack(Items.APPLE, 3));
            world.setBlockState(second, Blocks.STONE.getDefaultState(), flags);
            item.getBlockStore().capture(world, pos);
            item.getBlockStore().capture(world, second);

            var group = new Container("Erase group", com.director.core.container.ContainerType.GROUP);
            group.addChild(item);
            manager.addContainer(group);
            try {
                var selection = List.of(group, item);
                player.changeGameMode(GameMode.SURVIVAL);
                try {
                    new DeleteWorldBlocksCommand(manager, selection);
                    throw new AssertionError("Survival deletion allowed");
                } catch (IllegalStateException denied) {
                    check(denied.getMessage().endsWith(".permission"), "Unexpected permission error");
                }
                player.changeGameMode(GameMode.CREATIVE);
                var stale = new DeleteWorldBlocksCommand(manager, selection);
                check(stale.containers() == 2 && stale.entities() == 1 && stale.count() == 2, "Incorrect deletion scope");
                ((ChestBlockEntity)world.getBlockEntity(pos)).setStack(0, new ItemStack(Items.APPLE, 4));
                check(stale.executeResult() == Result.REJECTED && manager.isRegistered(item), "Stale inventory accepted");
                var command = new DeleteWorldBlocksCommand(manager, selection);
                check(command.executeResult() == Result.APPLIED && !manager.isRegistered(item), "Delete failed");
                check(world.isAir(pos) && world.isAir(second), "Blocks survived");
                world.setBlockState(second, Blocks.GOLD_BLOCK.getDefaultState(), flags);
                check(command.undoResult() == Result.REJECTED, "Undo overwrote replacement");
                check(world.isAir(pos) && world.getBlockState(second).isOf(Blocks.GOLD_BLOCK), "Partial undo");
                world.setBlockState(second, Blocks.AIR.getDefaultState(), flags);
                check(command.undoResult() == Result.APPLIED && manager.isRegistered(item), "Undo failed");
                check(manager.isRegistered(group) && item.getParent() == group, "Hierarchy not restored");
                check(command.executeResult() == Result.APPLIED, "Redo failed");
                check(command.undoResult() == Result.APPLIED, "Second undo failed");
                check(new DeleteContainersCommand(manager, selection).executeResult() == Result.APPLIED, "Release failed");
                var stack = ((ChestBlockEntity)world.getBlockEntity(pos)).getStack(0);
                check(stack.isOf(Items.APPLE) && stack.getCount() == 4, "Inventory not restored");
                check(world.getBlockState(second).isOf(Blocks.STONE), "Release modified world");
            } finally {
                if (manager.isRegistered(group)) manager.removeContainer(group);
                world.setBlockState(pos, Blocks.AIR.getDefaultState(), flags);
                world.setBlockState(second, Blocks.AIR.getDefaultState(), flags);
                server.getPlayerManager().getPlayer(id).changeGameMode(old);
            }
        });
        context.waitFor(client -> task.isDone(), 400);
        task.join();
    }
}
