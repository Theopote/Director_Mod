package com.director.core.voxel;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerType;
import net.minecraft.block.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Property;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.EmptyBlockView;
import java.util.*;

/** Copy stored geometry without toggling container visibility or requesting chunk loads. */
public final class StructureBlocks {
    private StructureBlocks() {}

    public static VoxelGraphic captureSelection(String name) {
        var world = MinecraftClient.getInstance().world;
        var positions = DirectorServices.get().selection().getSelectionSet().asUnmodifiableSet();
        if (world == null || positions.isEmpty()) throw new IllegalStateException("emptyShape");
        if (positions.size()>VoxelStructure.LIMIT) throw new IllegalStateException("shapeLimit");
        var blocks = new LinkedHashMap<BlockPos,VoxelStructure.State>();
        for (var pos:positions) {
            if (!world.getChunkManager().isChunkLoaded(pos.getX() >> 4,pos.getZ() >> 4))
                throw new IllegalStateException("noSnapshot");
            var state = world.getBlockState(pos);
            if (state.isAir()) continue;
            if (!supported(state) || state.getHardness(world,pos)<0) throw new IllegalStateException("unsupportedShape");
            blocks.put(pos.toImmutable(),describe(state));
        }
        if (blocks.isEmpty()) throw new IllegalStateException("emptyShape");
        return VoxelStructure.capture(name,blocks);
    }

    public static VoxelGraphic capture(Container root) {
        var blocks = new LinkedHashMap<BlockPos,VoxelStructure.State>();
        collect(root,blocks,new HashSet<>());
        if (blocks.isEmpty()) throw new IllegalStateException("emptyShape");
        String name = root.getName().replace('\n',' ').strip();
        if (name.isEmpty() || name.length()>128) name = "Structure";
        return VoxelStructure.capture(name,blocks);
    }

    private static void collect(Container item, Map<BlockPos,VoxelStructure.State> blocks, Set<UUID> seen) {
        var world = MinecraftClient.getInstance().world;
        if (world==null || !DirectorServices.get().containers().isRegistered(item)
                || !seen.add(item.getId()) || item.getType()==ContainerType.DEMOLITION)
            throw new IllegalStateException("invalidSource");
        if (item.getBlockCount()>0 && !world.getRegistryKey().equals(item.getLevelKey()))
            throw new IllegalStateException("sourceDimension");
        if (item.getBlockCount()>VoxelStructure.LIMIT-blocks.size()) throw new IllegalStateException("shapeLimit");
        for (var pos : item.getBlocksView()) {
            var entry = item.getBlockStore().get(pos);
            if (entry==null || entry.state==null || entry.state.isAir()) throw new IllegalStateException("noSnapshot");
            var state = entry.state;
            if (!supported(state) || state.getHardness(world,pos)<0)
                throw new IllegalStateException("unsupportedShape");
            var value = describe(state);
            if (blocks.putIfAbsent(pos.toImmutable(),value)!=null) throw new IllegalStateException("invalidSource");
        }
        for (var child:item.getChildren()) collect(child,blocks,seen);
    }

    public static VoxelImage.Swatch imageSwatch(VoxelStructure.State value) {
        var state = resolve(value);
        if (!fillable(state)) throw new IllegalArgumentException();
        var color = state.getMapColor(EmptyBlockView.INSTANCE, BlockPos.ORIGIN);
        if (color == MapColor.CLEAR) throw new IllegalArgumentException();
        return new VoxelImage.Swatch(value, color.color & 0xffffff);
    }

    public static boolean fillable(BlockState state) {
        return supported(state) && state.isOpaqueFullCube()
                && state.isFullCube(EmptyBlockView.INSTANCE,BlockPos.ORIGIN)
                && state.getHardness(EmptyBlockView.INSTANCE,BlockPos.ORIGIN)>=0;
    }

    public static VoxelStructure.State describe(BlockState state) {
        var props = new TreeMap<String,String>();
        for (var property : state.getProperties()) props.put(property.getName(),name(state,property));
        return new VoxelStructure.State(Registries.BLOCK.getId(state.getBlock()).toString(),props);
    }

    private static boolean supported(BlockState state) {
        if (state.hasBlockEntity() || !state.getFluidState().isEmpty()
                || state.getRenderType()!=BlockRenderType.MODEL) return false;
        if (state.isOpaqueFullCube() && state.isFullCube(EmptyBlockView.INSTANCE,BlockPos.ORIGIN)) return true;
        var block = state.getBlock();
        if (!Registries.BLOCK.getId(block).getNamespace().equals("minecraft")) return false;
        return block instanceof StairsBlock || block instanceof SlabBlock || block instanceof WallBlock
                || block instanceof FenceBlock || block instanceof PaneBlock || block == Blocks.GLASS
                || block == Blocks.TINTED_GLASS || block instanceof StainedGlassBlock;
    }

    private static <T extends Comparable<T>> String name(BlockState state, Property<T> property) {
        return property.name(state.get(property));
    }

    private static <T extends Comparable<T>> BlockState apply(BlockState state,Property<T> property,String value) {
        return state.with(property,property.parse(value).orElseThrow(IllegalArgumentException::new));
    }

    /** Selection accepts every registered state. World edits must use resolve instead. */
    public static BlockState resolveForSelection(VoxelStructure.State value) {
        var id=Identifier.tryParse(value.id());
        if (id==null || !Registries.BLOCK.containsId(id)) throw new IllegalArgumentException();
        var state=Registries.BLOCK.get(id).getDefaultState();
        if (state.getProperties().size()!=value.properties().size()) throw new IllegalArgumentException();
        for (var property : state.getProperties()) {
            var raw=value.properties().get(property.getName());
            if (raw==null) throw new IllegalArgumentException();
            state=apply(state,property,raw);
        }
        return state;
    }

    public static BlockState resolve(VoxelStructure.State value) {
        var state = resolveForSelection(value);
        if (!supported(state) || state.getHardness(EmptyBlockView.INSTANCE,BlockPos.ORIGIN)<0)
            throw new IllegalArgumentException();
        return state;
    }
}
