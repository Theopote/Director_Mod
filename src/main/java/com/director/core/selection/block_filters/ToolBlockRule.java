package com.director.core.selection.block_filters;

import com.director.core.voxel.StructureBlocks;
import com.director.core.voxel.VoxelStructure.State;
import net.minecraft.block.*;
import java.util.*;

public record ToolBlockRule(BlockMode mode,List<State> choices,boolean exact) {
    public enum BlockMode { GLOBAL, ONLY, EXCLUDE, INTERSECT }
    public static final ToolBlockRule DEFAULT = new ToolBlockRule(BlockMode.GLOBAL,List.of(),false);
    public ToolBlockRule {
        Objects.requireNonNull(mode);
        choices = List.copyOf(choices);
    }

    public boolean matchesGroup() { return mode==BlockMode.ONLY || mode==BlockMode.INTERSECT; }

    /** Null cancels the entire task, including exclusion and intersection. */
    public BlockFilterPipeline pipeline(BlockFilterPipeline global) {
        if (mode==BlockMode.GLOBAL) return global;
        if (choices.isEmpty()) return null;
        var states = new HashSet<BlockState>();
        var blocks = new HashSet<Block>();
        try {
            for (var choice : choices) {
                var state = StructureBlocks.resolveForSelection(choice);
                states.add(state);
                blocks.add(state.getBlock());
            }
        } catch (IllegalArgumentException missing) { return null; }
        var result = exact ? compose(global,mode,states,state->state)
                : compose(global,mode,blocks,BlockState::getBlock);
        return result.add(BlockFilters.nonAir());
    }

    /** Compose a task-local rule without modifying the shared selection pipeline. */
    public static <T> BlockFilterPipeline compose(BlockFilterPipeline global,BlockMode mode,java.util.Set<T> selected,
                                          java.util.function.Function<net.minecraft.block.BlockState,T> key) {
        var pipeline = mode==BlockMode.GLOBAL || mode==BlockMode.INTERSECT
                ? global.clone() : new BlockFilterPipeline();
        if (mode!=BlockMode.GLOBAL) {
            var snapshot = java.util.Set.copyOf(selected);
            pipeline.add(BlockFilters.custom(state -> !snapshot.isEmpty()
                    && snapshot.contains(key.apply(state))!=(mode==BlockMode.EXCLUDE)));
        }
        return pipeline;
    }

}
