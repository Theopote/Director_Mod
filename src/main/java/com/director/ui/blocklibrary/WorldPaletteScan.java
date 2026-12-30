package com.director.ui.blocklibrary;

import com.director.core.selection.SelectionSet;
import com.director.core.voxel.StructureBlocks;
import com.director.core.voxel.VoxelStructure.State;
import net.minecraft.block.BlockState;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import java.lang.ref.WeakReference;
import java.util.*;

/** Read only on the client thread. Cancel the entire draft when the source changes. */
final class WorldPaletteScan {
    private final WeakReference<ClientWorld> world;
    private final WeakReference<SelectionSet> selection;
    private final long revision;
    private final Iterator<BlockPos> positions;
    private final boolean fill;
    private final Map<BlockState,Optional<State>> states = new IdentityHashMap<>();
    private final SelectionComposition composition = new SelectionComposition();
    final int total;
    int scanned, air, unavailable, unsupported;
    SelectionComposition.Result result;

    WorldPaletteScan(ClientWorld world,SelectionSet selection,boolean fill) {
        this.world=new WeakReference<>(world);
        this.selection=new WeakReference<>(selection);
        this.fill=fill;
        revision=selection.getRevision();
        total=selection.size();
        positions=selection.asUnmodifiableSet().iterator();
    }

    private Optional<State> describe(BlockState state) {
        try {
            if (fill && !StructureBlocks.fillable(state)) return Optional.empty();
            return Optional.of(StructureBlocks.describe(state));
        } catch (RuntimeException unsupported) { return Optional.empty(); }
    }

    boolean advance(ClientWorld current,SelectionSet selected) {
        if (current==null || current!=world.get() || selected==null || selected!=selection.get()
                || selected.getRevision()!=revision) return false;
        if (result!=null) return true;
        long start=System.nanoTime();
        try {
            for (int n=0;n<2048 && positions.hasNext();n++) {
                if (n>0 && System.nanoTime()-start>=2_000_000L) break;
                var pos=positions.next();
                scanned++;
                if (current.isOutOfHeightLimit(pos) || !current.getChunkManager()
                        .isChunkLoaded(pos.getX()>>4,pos.getZ()>>4)) {
                    unavailable++;
                    continue;
                }
                var state=current.getBlockState(pos);
                if (state.isAir()) { air++; continue; }
                var value=states.computeIfAbsent(state,this::describe);
                if (value.isEmpty()) unsupported++;
                else composition.add(value.get());
            }
            if (!positions.hasNext()) result=composition.finish();
            return selected.getRevision()==revision;
        } catch (ConcurrentModificationException changed) { return false; }
    }
}
