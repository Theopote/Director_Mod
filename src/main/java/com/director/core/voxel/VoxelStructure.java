package com.director.core.voxel;

import java.util.*;
import net.minecraft.util.math.BlockPos;
import static com.director.core.voxel.VoxelGraphic.*;

/** Sparse local coordinates. Air gaps are not represented and never become owned blocks. */
public record VoxelStructure(List<State> palette, List<Cell> cells, VoxelGeometry geometry) {
    public VoxelStructure(List<State> palette,List<Cell> cells) { this(palette,cells,null); }
    public static final int LIMIT = 16_384;
    public static final int SPAN = 256;
    public record State(String id, Map<String,String> properties) implements VoxelSurface {
        public State {
            if (id==null || id.isBlank() || id.length()>256 || properties==null || properties.size()>64)
                throw new IllegalArgumentException();
            properties=Collections.unmodifiableMap(new TreeMap<>(properties));
        }
    }
    public record Cell(int x, int y, int z, int material) {
        public int column(int width,int height) { return (height-1-y)*width+x; }
    }

    public VoxelStructure {
        if (palette==null || cells==null || cells.isEmpty() || cells.size()>LIMIT
                || palette.isEmpty() || palette.size()>(geometry==null ? cells.size() : Math.max(64,cells.size()))) throw new IllegalArgumentException();
        palette=List.copyOf(palette);
        cells=List.copyOf(cells);
        var seen = new HashSet<Integer>();
        for (var c : cells) {
            if (c.x<0 || c.y<0 || c.z<0 || c.x>=SPAN || c.y>=SPAN || c.z>=SPAN
                    || c.material<0 || c.material>=palette.size() || !seen.add((c.x*SPAN+c.y)*SPAN+c.z))
                throw new IllegalArgumentException();
        }
    }

    public int validate(int width,int height,int depth,BitSet mask) {
        if (width>SPAN || height>SPAN || depth>SPAN) throw new IllegalArgumentException();
        var actual = new BitSet();
        for (var cell : cells) {
            if (cell.x>=width || cell.y>=height || cell.z>=depth) throw new IllegalArgumentException();
            actual.set(cell.column(width,height));
        }
        if (!actual.equals(mask)) throw new IllegalArgumentException();
        return cells.size();
    }

    public static VoxelGraphic capture(String name, Map<BlockPos,State> blocks) {
        if (blocks.isEmpty() || blocks.size()>LIMIT) throw new IllegalArgumentException();
        var xs=blocks.keySet().stream().mapToInt(BlockPos::getX).summaryStatistics();
        var ys=blocks.keySet().stream().mapToInt(BlockPos::getY).summaryStatistics();
        var zs=blocks.keySet().stream().mapToInt(BlockPos::getZ).summaryStatistics();
        int w=span(xs), h=span(ys), d=span(zs);
        var positions=new ArrayList<>(blocks.keySet());
        positions.sort(Comparator.comparingInt(BlockPos::getY).reversed()
                .thenComparingInt(BlockPos::getX).thenComparingInt(BlockPos::getZ));
        var ids=new LinkedHashMap<State,Integer>();
        var cells=new ArrayList<Cell>();
        var mask=new BitSet();
        for (var p:positions) {
            int index=ids.computeIfAbsent(blocks.get(p), k -> ids.size());
            var cell=new Cell(p.getX()-xs.getMin(),p.getY()-ys.getMin(),p.getZ()-zs.getMin(),index);
            cells.add(cell);
            mask.set(cell.column(w,h));
        }
        var pose=new Pose(xs.getMin()+w*.5,ys.getMin(),zs.getMin()+d*.5,0,1);
        var shape=new VoxelStructure(new ArrayList<>(ids.keySet()),cells);
        return new VoxelGraphic(name,w,h,Base64.getEncoder().encodeToString(mask.toByteArray()),d,
                Material.WHITE,pose,pose,Anchor.BOTTOM,null,null,"",null,"",shape);
    }

    private static int span(IntSummaryStatistics s) {
        long length=(long)s.getMax()-s.getMin()+1;
        if (length>SPAN) throw new IllegalArgumentException();
        return (int)length;
    }
}
