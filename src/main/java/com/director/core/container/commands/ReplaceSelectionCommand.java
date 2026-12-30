package com.director.core.container.commands;

import com.director.core.DirectorServices;
import com.director.core.container.ContainerManager;
import com.director.core.container.visibility.ContainerBlockUpdateFlags;
import com.director.core.selection.SelectionSet;
import com.director.core.voxel.StructureBlocks;
import com.director.core.voxel.VoxelStructure.State;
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

/** The preview freezes affected positions and both states. Redo never rerolls the mix. */
public final class ReplaceSelectionCommand implements TimelineCommand {
    public static final int LIMIT = 4096;
    private final MinecraftServer server;
    private final RegistryKey<World> level;
    private final UUID player;
    private final ContainerManager manager;
    private final long revision, generation, handoff;
    private final Map<BlockPos,BlockState> before = new LinkedHashMap<>(), after = new LinkedHashMap<>();
    private int eligible, sampled;
    private boolean applied, committed;

    public ReplaceSelectionCommand(SelectionSet selection,List<State> sources,List<State> targets,
            List<Integer> weights,boolean mapping,boolean exact,int percent,int seed,
            ReplacementDistribution distribution,boolean reverse,int noiseScale) {
        var mc = MinecraftClient.getInstance();
        server=mc.getServer();
        require(server!=null && mc.world!=null && mc.player!=null,"permission");
        require(!selection.isEmpty() && selection.size()<=LIMIT && !targets.isEmpty()
                && (!mapping || sources.size()==targets.size()),"conflict");
        level=mc.world.getRegistryKey();
        player=mc.player.getUuid();
        manager=DirectorServices.get().containers();
        revision=selection.getRevision();
        generation=com.director.client.WorldPlaySession.currentGeneration();
        handoff=com.director.persistence.ProjectWorldHandoffCoordinator.completedHandoffGeneration();
        var snapshot=selection.asImmutableSnapshot();
        var order=mapping ? null : distribution.order(snapshot,seed,noiseScale,reverse);
        var positions = manager.filterUnownedBlocks(snapshot,level,null);
        var sourceIndex = new HashMap<Object,Integer>();
        var replacements = new ArrayList<BlockState>();
        try {
            for (var value:sources) {
                var state = StructureBlocks.resolveForSelection(value);
                if (sourceIndex.put(exact ? state : state.getBlock(),sourceIndex.size())!=null)
                    throw new IllegalArgumentException();
            }
            for (var value:targets) {
                var state = StructureBlocks.resolve(value);
                if (state.getBlock() instanceof net.minecraft.block.FallingBlock || !StructureBlocks.fillable(state)) throw new IllegalArgumentException();
                replacements.add(state);
            }
        } catch (IllegalArgumentException missing) {
            throw new IllegalStateException("gui.director.container.erase.missingState",missing);
        }
        run(server,level,player,world -> {
            var candidates = new HashMap<BlockPos,BlockState>();
            var mapped = mapping ? new HashMap<BlockPos,BlockState>() : null;
            for (var pos:positions) {
                checkPosition(world,pos);
                var state=world.getBlockState(pos);
                var index=sourceIndex.get(exact ? state : state.getBlock());
                if (!sourceIndex.isEmpty() && index==null) continue;
                if (state.isAir() || !StructureBlocks.fillable(state) || !safe(world,pos,state)) continue;
                candidates.put(pos,state);
                if (mapping) mapped.put(pos,replacements.get(index));
            }
            var result=ReplacementPlan.build(candidates,mapped,replacements,weights,percent,seed,order);
            eligible=candidates.size();
            sampled=result.sampled();
            after.putAll(result.changes());
            after.keySet().forEach(pos->before.put(pos,candidates.get(pos)));
        });
    }

    private static boolean safe(ServerWorld world,BlockPos pos,BlockState state) {
        return !(state.getBlock() instanceof net.minecraft.block.FallingBlock)
                && world.getBlockEntity(pos)==null && state.getHardness(world,pos)>=0
                && world.getOtherEntities(null,new Box(pos),entity->!entity.isSpectator()).isEmpty();
    }

    public boolean current() {
        var mc=MinecraftClient.getInstance();
        return mc.getServer()==server && mc.world!=null && level.equals(mc.world.getRegistryKey())
                && generation==com.director.client.WorldPlaySession.currentGeneration()
                && handoff==com.director.persistence.ProjectWorldHandoffCoordinator.completedHandoffGeneration()
                && manager==DirectorServices.get().containers()
                && !com.director.export.video.VideoExportManager.getInstance().isExporting()
                && (committed || revision==DirectorServices.get().selection().getSelectionSet().getRevision());
    }

    public int eligible() { return eligible; }
    public int sampled() { return sampled; }
    public Map<BlockPos,BlockState> targets() { return Collections.unmodifiableMap(after); }

    private Result apply(boolean undo) {
        if (applied!=undo || after.isEmpty()) return Result.NO_CHANGE;
        try {
            require(current(),"conflict");
            require(manager.filterUnownedBlocks(after.keySet(),level,null).size()==after.size(),"conflict");
            run(server,level,player,world -> BlockEditBatch.apply(undo ? after : before,undo ? before : after,
                    (pos,expected)->{
                        checkPosition(world,pos);
                        require(world.getBlockState(pos).equals(expected) && safe(world,pos,expected),"conflict");
                    },(pos,state)->{
                        if (!world.getBlockState(pos).equals(state))
                            world.setBlockState(pos,state,ContainerBlockUpdateFlags.BATCH);
                        require(world.getBlockState(pos).equals(state),"failed");
                    }));
            applied=!undo;
            committed=true;
            return Result.APPLIED;
        } catch (RuntimeException failure) {
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("Selection replacement refused",failure);
            var hud=MinecraftClient.getInstance().inGameHud;
            if (hud!=null) hud.setOverlayMessage(net.minecraft.text.Text.translatable(
                    failure.getSuppressed().length>0 ? "gui.director.container.erase.failed"
                            : DeleteWorldBlocksCommand.errorKey(failure)),false);
            return Result.REJECTED;
        }
    }

    @Override public Result executeResult() { return apply(false); }
    @Override public Result undoResult() { return apply(true); }
    @Override public void execute() { executeResult(); }
    @Override public void undo() { undoResult(); }
    @Override public String getDescription() { return com.director.i18n.DirectorI18n.translate("gui.director.library.replaceSelection")+" ("+after.size()+")"; }
}
