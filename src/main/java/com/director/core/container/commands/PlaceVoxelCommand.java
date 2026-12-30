package com.director.core.container.commands;

import com.director.client.renderer.VoxelRenderer;
import com.director.core.DirectorServices;
import com.director.core.container.*;
import com.director.core.container.visibility.ContainerBlockUpdateFlags;
import com.director.core.voxel.*;
import com.director.ui.timeline.commands.TimelineCommand;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.world.World;
import java.util.*;
import static com.director.core.container.commands.LocalWorldEdit.*;

/** Frozen preview. Confirmation, undo and redo compare against the expected world snapshot. */
public final class PlaceVoxelCommand implements TimelineCommand {
    private final MinecraftServer server;
    private final RegistryKey<World> level;
    private final UUID player;
    private final ContainerManager manager;
    private final Container container;
    private final Map<BlockPos,BlockState> before = new LinkedHashMap<>(), after = new LinkedHashMap<>();
    private final Set<BlockPos> skipped = new LinkedHashSet<>();
    public enum Skip { OWNED, PROTECTED, ENTITY, OCCUPIED, SAME }
    private final Map<Skip,Integer> reasons = new EnumMap<>(Skip.class);
    public Map<Skip,Integer> reasons() { return Collections.unmodifiableMap(reasons); }
    private final long geometry, store;
    private final String label;
    private int replaced;
    private boolean applied;

    public PlaceVoxelCommand(VoxelClip clip, float time, boolean unit, boolean overwrite, boolean convert) {
        var mc = MinecraftClient.getInstance();
        server = mc.getServer();
        require(server != null && mc.player != null && mc.world != null, "permission");
        level = mc.world.getRegistryKey();
        player = mc.player.getUuid();
        manager = DirectorServices.get().containers();
        label = clip.getLabel();
        var grid = VoxelPlacement.raster(clip,time,unit);
        var free = manager.filterUnownedBlocks(grid.keySet(),level,null);
        var rotation = VoxelPlacement.horizontalRotation(clip,time);
        var states = new HashMap<VoxelSurface,BlockState>();
        try {
            for (var material : grid.values()) states.computeIfAbsent(material,m ->
                    m instanceof VoxelStructure.State saved ? StructureBlocks.resolve(saved).rotate(rotation)
                            : VoxelRenderer.block((VoxelGraphic.Material)m).getDefaultState());
        } catch (IllegalArgumentException unavailable) {
            throw new IllegalStateException("gui.director.container.erase.missingState",unavailable);
        }
        run(server,level,player,world -> grid.forEach((pos,material) -> {
            checkPosition(world,pos);
            var state = world.getBlockState(pos);
            var target = states.get(material);
            Skip reason = null;
            if (!free.contains(pos)) reason = Skip.OWNED;
            else if (state.hasBlockEntity() || world.getBlockEntity(pos)!=null || !state.getFluidState().isEmpty())
                reason = Skip.PROTECTED;
            else if (!clear(world,pos)) reason = Skip.ENTITY;
            else if (!state.isAir() && !overwrite) reason = Skip.OCCUPIED;
            else if (!state.isAir() && (!state.isOpaqueFullCube() || state.getHardness(world,pos)<0
                    || !state.isFullCube(world,pos))) reason = Skip.PROTECTED;
            else if (!convert && state.equals(target)) reason = Skip.SAME;
            if (reason!=null) {
                reasons.merge(reason,1,Integer::sum);
                skipped.add(pos);
                return;
            }
            if (!state.isAir() && !state.equals(target)) replaced++;
            before.put(pos,state);
            after.put(pos,target);
        }));
        container = convert ? new Container(manager.generateUniqueName(label),ContainerType.GENERAL) : null;
        if (convert) {
            require(manager.limitBlocksForContainer(container,after.keySet()).size()==after.size(),"conflict");
            container.setLevelKey(level);
            container.addBlocks(after.keySet());
            after.forEach((pos,state) -> container.getBlockStore().add(pos,new BlockStore.Entry(state,null)));
        }
        geometry = convert ? container.getGeometryRevision() : 0;
        store = convert ? container.getBlockStore().getRevision() : 0;
    }

    private static boolean clear(ServerWorld world, BlockPos pos) {
        return world.getOtherEntities(null,new Box(pos),entity -> !entity.isSpectator()).isEmpty();
    }

    public Map<BlockPos,BlockState> targets() { return Collections.unmodifiableMap(after); }
    public Set<BlockPos> skipped() { return Collections.unmodifiableSet(skipped); }
    public int replaced() { return replaced; }
    public String dimension() { return level.getValue().toString(); }
    public String name() { return container == null ? label : container.getName(); }

    private void mutate(boolean undo) {
        run(server,level,player,world -> BlockEditBatch.apply(undo ? after : before, undo ? before : after,
                (pos,expected) -> {
                    checkPosition(world,pos);
                    require(world.getBlockState(pos).equals(expected) && world.getBlockEntity(pos)==null
                            && (undo && before.get(pos).isAir() || clear(world,pos)), "conflict");
                }, (pos,state) -> {
                    if (!world.getBlockState(pos).equals(state))
                        world.setBlockState(pos,state,ContainerBlockUpdateFlags.BATCH);
                    require(world.getBlockState(pos).equals(state),"failed");
                }));
    }

    private void register(boolean add) {
        if (container == null) return;
        if (add) manager.addContainer(container);
        else manager.removeContainer(container);
        require(manager.isRegistered(container)==add,"failed");
    }

    private Result apply(boolean undo) {
        if (applied != undo || after.isEmpty()) return Result.NO_CHANGE;
        try {
            require(manager == DirectorServices.get().containers()
                    && !com.director.export.video.VideoExportManager.getInstance().isExporting()
                    && !com.director.persistence.ProjectWorldHandoffCoordinator.isWorldMutationBlocked(),"dimension");
            require(manager.filterUnownedBlocks(after.keySet(),level,undo && container != null ? container.getId() : null)
                    .size()==after.size(),"conflict");
            if (container != null) {
                var visibility = DirectorServices.get().visibilityOrNull();
                require((undo ? manager.isEditable(container) : manager.getContainer(container.getId())==null)
                        && container.getGeometryRevision()==geometry && container.getBlockStore().getRevision()==store
                        && level.equals(container.getLevelKey()) && !container.isHidden() && container.getParent()==null
                        && !container.hasChildren() && (visibility==null || !visibility.busyForWorldDelete(container.getId()) && !visibility.hasSnapshot(container))
                        && !DirectorServices.get().containerTimeline().isContainerOnTimeline(container.getId()),"conflict");
            }
            mutate(undo);
            try { register(!undo); }
            catch (RuntimeException failure) {
                try { if (container!=null && manager.isRegistered(container)!=undo) register(undo); }
                catch (RuntimeException e) { failure.addSuppressed(e); }
                try { mutate(!undo); } catch (RuntimeException e) { failure.addSuppressed(e); }
                throw failure;
            }
            applied = !undo;
            return Result.APPLIED;
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("Voxel world edit failed",e);
            var hud = MinecraftClient.getInstance().inGameHud;
            if (hud != null) hud.setOverlayMessage(net.minecraft.text.Text.translatable(
                    e.getSuppressed().length>0 ? "gui.director.container.erase.failed" : DeleteWorldBlocksCommand.errorKey(e)),false);
            return Result.REJECTED;
        }
    }

    @Override public void execute() { executeResult(); }
    @Override public Result executeResult() { return apply(false); }
    @Override public void undo() { undoResult(); }
    @Override public Result undoResult() { return apply(true); }
    @Override public String getDescription() { return "Voxel • "+label+" ("+after.size()+")"; }
}
