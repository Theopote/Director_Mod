package com.director.core.voxel;

import java.util.*;
import net.minecraft.util.math.BlockPos;
import static com.director.core.voxel.VoxelGraphic.*;

/** Parametric source retained alongside the sparse playback snapshot. */
public record VoxelGeometry(Kind kind,int width,int height,int depth,int radius,int tube,int turns,int wall) {
    public VoxelGeometry(Kind kind,int width,int height,int depth,int radius,int tube,int turns) {
        this(kind,width,height,depth,radius,tube,turns,0);
    }
    public enum Kind { BOX, SPHERE, RING, CYLINDER, HELIX, CONE, DISC, PYRAMID }

    public VoxelGeometry {
        if (kind==null || width<1 || width>64 || height<1 || height>64 || depth<1 || depth>64
                || radius<1 || radius>32 || tube<1 || tube>8 || turns<1 || turns>16 || wall<0 || wall>16
                || ((kind==Kind.RING || kind==Kind.HELIX) && (tube>radius || wall!=0)))
            throw new IllegalArgumentException();
    }

    public static VoxelGeometry defaults(Kind kind) {
        return new VoxelGeometry(kind,12,12,8,6,1,2);
    }

    // These solids are convex. Checking the six axial extremes erodes by whole cell layers.
    private boolean interior(int x,int y,int z) {
        return wall>0 && inside(x-wall,y,z) && inside(x+wall,y,z)
                && inside(x,y,z-wall) && inside(x,y,z+wall)
                && (kind==Kind.DISC || inside(x,y-wall,z) && inside(x,y+wall,z));
    }

    private boolean inside(int x,int y,int z) {
        if (kind==Kind.SPHERE) return x*x+y*y+z*z<=radius*radius;
        if (y<0 || y>=height) return false;
        if (kind==Kind.BOX) return x>=0 && x<width && z>=0 && z<depth;
        if (kind==Kind.CONE || kind==Kind.PYRAMID) {
            int span = Math.max(1,height-1);
            int edge = radius*(span-y);
            if (kind==Kind.PYRAMID) return Math.max(Math.abs(x),Math.abs(z))*span<=edge;
            return (x*x+z*z)*span*span<=edge*edge;
        }
        return x*x+z*z<=radius*radius;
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
            case BOX, SPHERE, CYLINDER, CONE, DISC, PYRAMID -> {
                boolean box = kind==Kind.BOX;
                int low = box ? 0 : -radius;
                int bottom = kind==Kind.SPHERE ? -radius : 0;
                int top = kind==Kind.SPHERE ? radius : kind==Kind.DISC ? 0 : height-1;
                for (int x=low;x<=(box ? width-1 : radius);x++)
                    for (int z=low;z<=(box ? depth-1 : radius);z++)
                        for (int y=bottom;y<=top;y++)
                            if (inside(x,y,z) && !interior(x,y,z)) add(cells,state,x,y,z);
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
