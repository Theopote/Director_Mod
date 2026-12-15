package com.director.core.container.commands;

import com.director.core.DirectorServices;
import com.director.core.container.*;
import com.director.core.container.visibility.ContainerBlockUpdateFlags;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** A confirmed selection, scoped to one integrated server and one dimension. */
public final class DeleteWorldBlocksCommand implements ContainerCommand {
    public static final int LIMIT = 4096;
    private final ContainerManager manager;
    private final List<Container> roots;
    private final Map<UUID, Member> members = new LinkedHashMap<>();
    private final Map<BlockPos, BlockState> expected = new LinkedHashMap<>();
    private final Map<BlockPos, NbtCompound> data = new HashMap<>();
    private final MinecraftServer server;
    private final RegistryKey<World> level;
    private final UUID playerId;
    private final DeleteContainersCommand detach;
    private boolean deleted;
    private record Member(Container item, long revision, long storeRevision, Container parent) {}

    public DeleteWorldBlocksCommand(ContainerManager manager, Collection<Container> selection) {
        this.manager = manager;
        var client = MinecraftClient.getInstance();
        server = client.getServer();
        require(server != null && client.player != null && client.world != null, "permission");
        playerId = client.player.getUuid();
        level = client.world.getRegistryKey();
        roots = List.copyOf(manager.getTopLevelSelection(selection));
        for (var root : roots) collect(root);
        require(!expected.isEmpty(), "empty");
        detach = new DeleteContainersCommand(manager, roots);
        onServer(world -> {
            for (var entry : expected.entrySet()) {
                var pos = entry.getKey();
                checkPosition(world, pos);
                require(world.getBlockState(pos).equals(entry.getValue()), "conflict");
                var be = world.getBlockEntity(pos);
                require((be != null) == entry.getValue().hasBlockEntity(), "conflict");
                if (be != null) {
                    var nbt = BlockEntityNbtIO.capture(world, be);
                    require(nbt != null, "conflict");
                    data.put(pos, nbt.copy());
                }
            }
        });
    }

    private void collect(Container item) {
        require(item.getType() != ContainerType.DEMOLITION && !item.isHidden() && manager.isEditable(item)
                && !DirectorServices.get().containerTimeline().isContainerOnTimeline(item.getId()), "blocked");
        require(members.put(item.getId(), new Member(item, item.getGeometryRevision(),
                item.getBlockStore().getRevision(), item.getParent())) == null, "conflict");
        if (item.getBlockCount() > 0) {
            require(level.equals(item.getLevelKey()), "dimension");
            require(item.getBlockCount() <= LIMIT - expected.size(), "limit");
            require(manager.filterUnownedBlocks(item.getBlocksView(), level, item.getId()).size()
                    == item.getBlockCount(), "conflict");
            for (var pos : item.getBlocksView()) {
                var saved = item.getBlockStore().get(pos);
                require(saved != null && saved.state != null && !saved.state.isAir()
                        && expected.putIfAbsent(pos.toImmutable(), saved.state) == null, "conflict");
            }
        }
        for (var child : item.getChildren()) collect(child);
    }

    public int count() { return expected.size(); }
    public int containers() { return members.size(); }
    public int entities() { return data.size(); }
    public String name() {
        return String.join("、", roots.stream().limit(3).map(Container::getName).toList())
                + (roots.size() > 3 ? " …" : "");
    }
    public String dimension() { return level.getValue().toString(); }

    private static void require(boolean valid, String key) {
        if (!valid) throw new IllegalStateException("gui.director.container.erase." + key);
    }

    private static void checkPosition(ServerWorld world, BlockPos p) {
        require(!world.isOutOfHeightLimit(p) && world.getWorldBorder().contains(p)
                && world.getChunkManager().isChunkLoaded(p.getX() >> 4, p.getZ() >> 4), "unloaded");
    }

    private void onServer(Consumer<ServerWorld> operation) {
        var client = MinecraftClient.getInstance();
        require(server == client.getServer() && client.world != null && level.equals(client.world.getRegistryKey())
                && client.player != null && playerId.equals(client.player.getUuid()), "dimension");
        var gate = new AtomicBoolean();
        Runnable work = () -> {
            if (!gate.compareAndSet(false, true)) return;
            var world = server.getWorld(level);
            var player = server.getPlayerManager().getPlayer(playerId);
            require(world != null && player != null && player.getEntityWorld() == world && player.isCreative()
                    && server.isHost(player.getPlayerConfigEntry()), "permission");
            var visibility = DirectorServices.get().visibilityOrNull();
            if (visibility != null) for (var id : members.keySet())
                require(!visibility.busyForWorldDelete(id), "blocked");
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

    private void write(ServerWorld world, BlockPos pos, boolean restore) {
        var state = restore ? expected.get(pos) : Blocks.AIR.getDefaultState();
        world.setBlockState(pos, state, ContainerBlockUpdateFlags.BATCH);
        require(world.getBlockState(pos).equals(state), "failed");
        if (restore && data.containsKey(pos)) {
            var be = world.getBlockEntity(pos);
            require(BlockEntityNbtIO.restore(be, data.get(pos).copy(), world.getRegistryManager()), "failed");
            require(data.get(pos).equals(BlockEntityNbtIO.capture(world, be)), "failed");
            world.updateListeners(pos, state, state, net.minecraft.block.Block.NOTIFY_LISTENERS);
        }
    }

    private void mutate(boolean restore) {
        onServer(world -> {
            for (var pos : expected.keySet()) {
                checkPosition(world, pos);
                var state = restore ? Blocks.AIR.getDefaultState() : expected.get(pos);
                require(world.getBlockState(pos).equals(state), "conflict");
                if (!restore && data.containsKey(pos))
                    require(data.get(pos).equals(BlockEntityNbtIO.capture(world, world.getBlockEntity(pos))), "conflict");
            }
            var written = new ArrayList<BlockPos>();
            try {
                for (var pos : expected.keySet()) {
                    written.add(pos);
                    write(world, pos, restore);
                }
            } catch (RuntimeException failure) {
                for (var pos : written.reversed()) {
                    try { write(world, pos, !restore); }
                    catch (RuntimeException rollback) { failure.addSuppressed(rollback); }
                }
                throw failure;
            }
        });
    }

    private void validateTree(Container item, Set<UUID> seen) {
        var saved = members.get(item.getId());
        require(saved != null && saved.item == item && seen.add(item.getId()) && saved.parent == item.getParent()
                && saved.revision == item.getGeometryRevision() && saved.storeRevision == item.getBlockStore().getRevision()
                && manager.isEditable(item) && !item.isHidden() && (item.getBlockCount() == 0 || level.equals(item.getLevelKey()))
                && !DirectorServices.get().containerTimeline().isContainerOnTimeline(item.getId()), "blocked");
        require(manager.filterUnownedBlocks(item.getBlocksView(), level, item.getId()).size()
                == item.getBlockCount(), "conflict");
        for (var child : item.getChildren()) validateTree(child, seen);
    }

    private Result apply(boolean restore) {
        if (deleted != restore) return Result.NO_CHANGE;
        try {
            if (restore) {
                require(detach.canRestore() && manager.filterUnownedBlocks(expected.keySet(), level, null).size() == count(), "conflict");
                for (var saved : members.values()) {
                    require(manager.getContainer(saved.item.getId()) == null
                            && saved.item.getGeometryRevision() == saved.revision
                            && saved.item.getBlockStore().getRevision() == saved.storeRevision, "conflict");
                    if (saved.parent != null && !members.containsKey(saved.parent.getId()))
                        require(manager.isEditable(saved.parent) && !saved.parent.isHidden(), "blocked");
                }
            } else {
                var seen = new HashSet<UUID>();
                for (var root : roots) validateTree(root, seen);
                require(seen.size() == members.size(), "conflict");
            }
            mutate(restore);
            try {
                var result = restore ? detach.undoResult() : detach.executeResult();
                require(result == Result.APPLIED, "failed");
            } catch (RuntimeException failure) {
                mutate(!restore);
                throw failure;
            }
            deleted = !restore;
            return Result.APPLIED;
        } catch (RuntimeException failure) {
            if (errorKey(failure).endsWith(".failed") || failure.getSuppressed().length > 0)
                LoggerFactory.getLogger(getClass()).error("World deletion or restoration failed", failure);
            else LoggerFactory.getLogger(getClass()).warn("World change refused: {}", errorKey(failure));
            var client = MinecraftClient.getInstance();
            if (client.inGameHud != null) client.inGameHud.setOverlayMessage(
                    net.minecraft.text.Text.translatable(errorKey(failure)), false);
            return Result.REJECTED;
        }
    }

    public static String errorKey(RuntimeException error) {
        String message = error.getMessage();
        return message != null && message.startsWith("gui.director.container.erase.")
                ? message : "gui.director.container.erase.failed";
    }

    @Override public void execute() { executeResult(); }
    @Override public Result executeResult() { return apply(false); }
    @Override public void undo() { undoResult(); }
    @Override public Result undoResult() { return apply(true); }
    @Override public String getDescription() { return "删除容器及世界方块 (" + count() + ")"; }
}
