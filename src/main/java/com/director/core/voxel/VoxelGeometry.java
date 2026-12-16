package com.director.core.voxel;

import java.util.*;
import net.minecraft.util.math.BlockPos;
import static com.director.core.voxel.VoxelGraphic.*;

/** Parametric source retained alongside the sparse playback snapshot. */
public record VoxelGeometry(Kind kind,int width,int height,int depth,int radius,int tube,int turns) {
    public enum Kind { BOX, SPHERE, RING, CYLINDER, HELIX }

    public VoxelGeometry {
        if (kind==null || width<1 || width>64 || height<1 || height>64 || depth<1 || depth>64
                || radius<1 || radius>32 || tube<1 || tube>8 || turns<1 || turns>16
                || ((kind==Kind.RING || kind==Kind.HELIX) && tube>radius))
            throw new IllegalArgumentException();
    }

    public static VoxelGeometry defaults(Kind kind) {
        return new VoxelGeometry(kind,12,12,8,6,1,2);
    }

    private static void add(Map<BlockPos,VoxelStructure.State> cells,VoxelStructure.State state,int x,int y,int z) {
        cells.put(new BlockPos(x,y,z),state);
        if (cells.size()>VoxelStructure.LIMIT) throw new IllegalArgumentException();
    }

    public VoxelGraphic generate(String label, Material material,Pose start,Pose end,Anchor anchor) {
        String id = material.name().toLowerCase(Locale.ROOT);
        if (material.ordinal()<=Material.ORANGE.ordinal()) id += "_concrete";
        var state = new VoxelStructure.State("minecraft:"+id,Map.of());
        var cells = new HashMap<BlockPos,VoxelStructure.State>();
        switch (kind) {
            case BOX -> {
                for (int x=0;x<width;x++) for (int y=0;y<height;y++) for (int z=0;z<depth;z++)
                    add(cells,state,x,y,z);
            }
            case SPHERE, CYLINDER -> {
                boolean sphere = kind==Kind.SPHERE;
                for (int x=-radius;x<=radius;x++) for (int z=-radius;z<=radius;z++)
                    for (int y=sphere ? -radius : 0;y<=(sphere ? radius : height-1);y++)
                        if (x*x+z*z+(sphere ? y*y : 0)<=radius*radius)
                            add(cells,state,x,y,z);
            }
            case RING, HELIX -> {
                // Sample at most half a cell apart and stamp a circular tube around the path.
                double angle = Math.PI*2*(kind==Kind.RING ? 1 : turns);
                int rise = kind==Kind.RING ? 0 : height-1;
                int steps = (int)Math.ceil(2*Math.hypot(radius*angle,rise));
                int r = tube-1;
                var centres = new HashSet<BlockPos>();
                for (int i=0;i<=steps;i++) {
                    double t = (double)i/steps;
                    int cx=(int)Math.round(radius*Math.cos(angle*t));
                    int cy=(int)Math.round(rise*t);
                    int cz=(int)Math.round(radius*Math.sin(angle*t));
                    if (!centres.add(new BlockPos(cx,cy,cz))) continue;
                    for (int x=-r;x<=r;x++) for (int y=-r;y<=r;y++) for (int z=-r;z<=r;z++)
                        if (x*x+y*y+z*z<=r*r) add(cells,state,cx+x,cy+y,cz+z);
                }
            }
        }
        var g = VoxelStructure.capture(label,cells);
        var shape = new VoxelStructure(g.structure().palette(),g.structure().cells(),this);
        return new VoxelGraphic(label,g.width(),g.height(),g.mask(),g.depth(),material,start,end,
                anchor,null,null,"",null,"",shape);
    }
}
