package com.director.core.voxel;

import java.util.*;
import com.director.core.voxel.VoxelStructure.State;

/** Local coordinates keep the pattern fixed under motion, rotation and seeking. */
public record VoxelLayers(Map<Slot,Mix> overrides, Axis gradient, boolean reverse, int seed, int scale) {
    public VoxelLayers(Map<Slot,Mix> overrides, Axis gradient) {
        this(overrides,gradient,false,0,8);
    }

    public VoxelPattern pattern() { return new VoxelPattern(gradient,reverse,seed,scale); }

    public enum Slot { FRONT, BACK, SIDE, EDGE }
    public enum Axis { NONE, X, Y, Z, RADIAL, NOISE }

    public record Mix(List<State> blocks, List<Integer> weights) {
        public Mix {
            if (blocks == null || blocks.isEmpty() || blocks.size()>64) throw new IllegalArgumentException();
            blocks = List.copyOf(blocks);
            weights = VoxelGraphic.validatedWeights(blocks, weights);
        }
    }

    public VoxelLayers {
        if (overrides == null || gradient == null || scale<1 || scale>128) throw new IllegalArgumentException();
        overrides = Map.copyOf(overrides);
    }

    private State pick(VoxelGraphic g, int i, int z, Slot slot) {
        Mix mix = slot == null ? null : overrides.get(slot);
        var blocks = mix == null ? g.palette() : mix.blocks();
        if (blocks == null) return null;
        var weights = mix == null ? g.weights() : mix.weights();
        int seedZ = g.structure()==null ? 0 : z;
        if (gradient == Axis.NONE)
            return blocks.get(VoxelGraphic.paletteIndex(i,seedZ,blocks.size(),weights));
        return blocks.get(pattern().index(i,z,g.width(),g.height(),g.depth(),blocks.size()));
    }

    static Slot textSlot(int depth,int z,boolean border) {
        return border ? Slot.EDGE : z==depth-1 ? Slot.FRONT : z==0 ? Slot.BACK : Slot.SIDE;
    }

    static Slot geometrySlot(boolean front,boolean back,boolean x,boolean y,boolean edges) {
        boolean edge = x && y || (front || back) && (x || y);
        return edge && edges ? Slot.EDGE : front ? Slot.FRONT : back ? Slot.BACK : x || y ? Slot.SIDE : null;
    }

    VoxelSurface text(VoxelGraphic g,int i,int z,boolean border) {
        Slot slot = textSlot(g.depth(),z,border);
        var block = pick(g,i,z,slot);
        if (block != null) return block;
        return switch (slot) {
            case EDGE -> g.finish().edge();
            case FRONT -> g.material();
            case BACK -> g.finish().back();
            case SIDE -> g.finish().side();
        };
    }

    private static int key(int x,int y,int z) {
        return ((x+1)*258+y+1)*258+z+1;
    }

    VoxelStructure bake(VoxelGraphic g) {
        var shape = g.structure();
        var occupied = new HashSet<Integer>();
        for (var c : shape.cells()) occupied.add(key(c.x(),c.y(),c.z()));
        var ids = new LinkedHashMap<State,Integer>();
        var cells = new ArrayList<VoxelStructure.Cell>(shape.cells().size());
        for (var c : shape.cells()) {
            int k = key(c.x(),c.y(),c.z());
            boolean front = !occupied.contains(k+1), back = !occupied.contains(k-1);
            boolean x = !occupied.contains(k+258*258) || !occupied.contains(k-258*258);
            boolean y = !occupied.contains(k+258) || !occupied.contains(k-258);
            Slot slot = geometrySlot(front,back,x,y,overrides.containsKey(Slot.EDGE));
            var state = pick(g,c.column(g.width(),g.height()),c.z(),slot);
            if (state == null) state = shape.palette().get(c.material());
            int id = ids.computeIfAbsent(state, ignored -> ids.size());
            cells.add(new VoxelStructure.Cell(c.x(),c.y(),c.z(),id));
        }
        return new VoxelStructure(List.copyOf(ids.keySet()),cells,shape.geometry());
    }
}
