package com.director.core.voxel;

import net.minecraft.util.math.BlockPos;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import java.util.*;

/** Sample world cell centres through the inverse of the renderer's Y-X-Z transform. */
public final class VoxelPlacement {
    private VoxelPlacement() {}
    private static final int MAX_SCAN = 1_000_000;

    public static Map<BlockPos,VoxelGraphic.Material> raster(VoxelClip clip, float time, boolean unitSize) {
        var g = clip.graphic();
        var pose = clip.sample(time);
        double size = unitSize ? 1 : pose.scale();
        var rotation = new Quaterniond().rotationYXZ(Math.toRadians(pose.yaw()),
                Math.toRadians(pose.pitch()), Math.toRadians(pose.roll()));
        var origin = new Vector3d(g.offsetX(),g.offsetY(),-g.depth()*.5);
        var min = new Vector3d(Double.POSITIVE_INFINITY);
        var max = new Vector3d(Double.NEGATIVE_INFINITY);
        for (int n=0; n<8; n++) {
            var corner = new Vector3d(origin).add((n&1)==0?0:g.width(), (n&2)==0?0:g.height(),
                    (n&4)==0?0:g.depth()).mul(size).rotate(rotation).add(pose.x(),pose.y(),pose.z());
            min.min(corner);
            max.max(corner);
        }
        long volume = (long)Math.ceil(max.x-min.x+2) * (long)Math.ceil(max.y-min.y+2) * (long)Math.ceil(max.z-min.z+2);
        if (volume > MAX_SCAN) throw new IllegalArgumentException();
        var result = new LinkedHashMap<BlockPos,VoxelGraphic.Material>();
        var inverse = rotation.conjugate();
        var p = new Vector3d();
        for (int y=(int)Math.floor(min.y)-1; y<=max.y; y++)
            for (int z=(int)Math.floor(min.z)-1; z<=max.z; z++)
                for (int x=(int)Math.floor(min.x)-1; x<=max.x; x++) {
                    p.set(x+.5-pose.x(),y+.5-pose.y(),z+.5-pose.z()).rotate(inverse).div(size).sub(origin);
                    int col = (int)Math.floor(p.x+1e-7), row = g.height()-1-(int)Math.floor(p.y+1e-7);
                    int layer = (int)Math.floor(p.z+1e-7);
                    if (col<0 || col>=g.width() || row<0 || row>=g.height() || layer<0) continue;
                    int i = row*g.width()+col;
                    if (!clip.occupied(i) || layer>=clip.layers(i)) continue;
                    result.put(new BlockPos(x,y,z),g.image()!=null ? clip.pixel(i)
                            : clip.isBorder(i) ? g.finish().edge() : g.material());
                    if (result.size()>VoxelGraphic.LIMIT) throw new IllegalArgumentException();
                }
        return Collections.unmodifiableMap(result);
    }
}
