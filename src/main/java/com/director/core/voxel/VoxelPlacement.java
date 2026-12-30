package com.director.core.voxel;

import net.minecraft.util.math.BlockPos;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import java.util.*;

/** Sample world cell centres through the inverse of the renderer's Y-X-Z transform. */
public final class VoxelPlacement {
    private VoxelPlacement() {}
    public static final int LIMIT = 4096;
    private static final int MAX_SCAN = 1_000_000;

    // Positive local Y rotation sends north to west, opposite Minecraft's clockwise convention.
    static net.minecraft.util.BlockRotation horizontalRotation(float yaw) {
        return switch (Math.floorMod(Math.round(yaw / 90f), 4)) {
            case 1 -> net.minecraft.util.BlockRotation.COUNTERCLOCKWISE_90;
            case 2 -> net.minecraft.util.BlockRotation.CLOCKWISE_180;
            case 3 -> net.minecraft.util.BlockRotation.CLOCKWISE_90;
            default -> net.minecraft.util.BlockRotation.NONE;
        };
    }

    public static net.minecraft.util.BlockRotation horizontalRotation(VoxelClip clip, float time) {
        var morph = VoxelMorph.sample(clip,time);
        return horizontalRotation((morph == null ? clip.sample(time) : morph.pose()).yaw());
    }

    public static Map<BlockPos,VoxelSurface> raster(VoxelClip clip, float time, boolean unitSize) {
        var g = clip.graphic();
        var morph = VoxelMorph.sample(clip,time);
        var pose = morph==null ? clip.sample(time) : morph.pose();
        var size = unitSize ? new Vector3d(1) : pose.factors();
        var rotation = new Quaterniond().rotationYXZ(Math.toRadians(pose.yaw()),
                Math.toRadians(pose.pitch()), Math.toRadians(pose.roll()));
        var origin = new Vector3d(g.offsetX(),g.offsetY(),g.offsetZ());
        if (morph!=null) {
            var result = new LinkedHashMap<BlockPos,VoxelSurface>();
            var inverse = new org.joml.Matrix3d().rotation(new Quaterniond(rotation).conjugate());
            int scans = 0;
            for (var cell : morph.blocks()) {
                var center = new Vector3d(cell.x(),cell.y(),cell.z()).mul(size).rotate(rotation).add(pose.x(),pose.y(),pose.z());
                scans = cube(result,center,inverse,new Vector3d(size).mul(cell.size()),cell.surface().front(),scans);
            }
            return Collections.unmodifiableMap(result);
        }
        var paint = clip.effects().paintAt(clip,time);
        var frame = clip.effects().frame(clip,time);
        if (frame==null && (unitSize || pose.unit()) && VoxelGrid.aligned(g,unitSize
                ? new VoxelGraphic.Pose(pose.x(),pose.y(),pose.z(),pose.yaw(),1,pose.pitch(),pose.roll()) : pose))
            return exact(clip,paint,rotation,origin,pose);
        if (g.structure()!=null) {
            var result = new LinkedHashMap<BlockPos,VoxelSurface>();
            var inverse = new org.joml.Matrix3d().rotation(new Quaterniond(rotation).conjugate());
            int scans = 0;
            var offset = new Vector3d();
            var center = new Vector3d();
            int cellIndex = -1;
            for (var cell:g.structure().cells()) {
                cellIndex++;
                if (frame!=null && !frame.sampleInto(cell.column(g.width(),g.height()),cell.z(),offset)) continue;
                center.set(origin).add(cell.x()+.5+offset.x(),cell.y()+.5+offset.y(),cell.z()+.5+offset.z())
                        .mul(size).rotate(rotation).add(pose.x(),pose.y(),pose.z());
                var painted = paint==null ? null : paint.at(cell.column(g.width(),g.height()),cell.z(),cellIndex);
                scans=cube(result,center,inverse,size,painted!=null ? painted : g.structure().palette().get(cell.material()),scans);
            }
            return Collections.unmodifiableMap(result);
        }
        if (frame != null) return moving(clip,frame,paint,rotation,origin,pose,size);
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
        var result = new LinkedHashMap<BlockPos,VoxelSurface>();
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
                    var painted = paint==null ? null : paint.at(i,layer);
                    result.put(new BlockPos(x,y,z),painted!=null ? painted : g.layers()!=null ? clip.layerMaterial(i,layer) : g.palette()!=null ? g.fill(i) : g.image()!=null ? clip.pixel(i)
                            : clip.isBorder(i) ? g.finish().edge() : g.material());
                    if (result.size()>LIMIT) throw new IllegalArgumentException();
                }
        return Collections.unmodifiableMap(result);
    }

    private static Map<BlockPos,VoxelSurface> exact(VoxelClip clip,VoxelPaint.Frame paint,
            Quaterniond rotation,Vector3d origin,VoxelGraphic.Pose pose) {
        if (clip.count()>LIMIT) throw new IllegalArgumentException();
        var g=clip.graphic();
        var result=new LinkedHashMap<BlockPos,VoxelSurface>();
        var center=new Vector3d();
        if (g.structure()!=null) {
            int index=0;
            for (var cell:g.structure().cells()) {
                int i=cell.column(g.width(),g.height());
                var painted=paint==null ? null : paint.at(i,cell.z(),index++);
                center.set(origin).add(cell.x()+.5,cell.y()+.5,cell.z()+.5).rotate(rotation).add(pose.x(),pose.y(),pose.z());
                result.put(BlockPos.ofFloored(center.x,center.y,center.z),
                        painted!=null ? painted : g.structure().palette().get(cell.material()));
            }
        } else {
            for (int i=clip.nextCell(0);i>=0;i=clip.nextCell(i+1)) {
                for (int z=0;z<clip.layers(i);z++) {
                    center.set(origin).add(i%g.width()+.5,g.height()-.5-i/g.width(),z+.5)
                            .rotate(rotation).add(pose.x(),pose.y(),pose.z());
                    var painted=paint==null ? null : paint.at(i,z);
                    result.put(BlockPos.ofFloored(center.x,center.y,center.z),
                            painted!=null ? painted : g.layers()!=null ? clip.layerMaterial(i,z) : g.palette()!=null ? g.fill(i)
                            : g.image()!=null ? clip.pixel(i) : clip.isBorder(i) ? g.finish().edge() : g.material());
                }
            }
        }
        if (result.size()!=clip.count()) throw new IllegalArgumentException();
        return Collections.unmodifiableMap(result);
    }

    private static Map<BlockPos,VoxelSurface> moving(VoxelClip clip, VoxelEffects.Frame frame, VoxelPaint.Frame paint,
            Quaterniond rotation, Vector3d origin, VoxelGraphic.Pose pose, Vector3d size) {
        var result = new LinkedHashMap<BlockPos,VoxelSurface>();
        var g = clip.graphic();
        var inverse = new org.joml.Matrix3d().rotation(new Quaterniond(rotation).conjugate());
        int scans = 0;
        var delta = new Vector3d();
        var c = new Vector3d();
        for (int i=clip.nextCell(0); i>=0; i=clip.nextCell(i+1)) {
            for (int z=0;z<clip.layers(i);z++) {
                if (!frame.sampleInto(i,z,delta)) continue;
                c.set(origin).add(i%g.width()+.5+delta.x(),g.height()-.5-i/g.width()+delta.y(),
                        z+.5+delta.z()).mul(size).rotate(rotation).add(pose.x(),pose.y(),pose.z());
                var painted = paint==null ? null : paint.at(i,z);
                scans = cube(result,c,inverse,size,painted!=null ? painted : g.layers()!=null ? clip.layerMaterial(i,z) : g.palette()!=null ? g.fill(i) : g.image()!=null ? clip.pixel(i)
                        : clip.isBorder(i) ? g.finish().edge() : g.material(),scans);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private static int cube(Map<BlockPos,VoxelSurface> result, Vector3d c, org.joml.Matrix3d inverse,
                            Vector3d size, VoxelSurface material, int scans) {
        var p = new Vector3d();
        // A long thin block must not consume the scan budget of a cube with the same diagonal.
        var m=inverse;
        double rx=(Math.abs(m.m00)*size.x+Math.abs(m.m01)*size.y+Math.abs(m.m02)*size.z)*.5+1e-5;
        double ry=(Math.abs(m.m10)*size.x+Math.abs(m.m11)*size.y+Math.abs(m.m12)*size.z)*.5+1e-5;
        double rz=(Math.abs(m.m20)*size.x+Math.abs(m.m21)*size.y+Math.abs(m.m22)*size.z)*.5+1e-5;
        for (int y=(int)Math.ceil(c.y-ry-.5); y<=c.y+ry-.5; y++)
            for (int k=(int)Math.ceil(c.z-rz-.5); k<=c.z+rz-.5; k++)
                for (int x=(int)Math.ceil(c.x-rx-.5); x<=c.x+rx-.5; x++) {
                    if (++scans>MAX_SCAN) throw new IllegalArgumentException();
                    p.set(x+.5,y+.5,k+.5).sub(c).mul(inverse).div(size).add(.5000001,.5000001,.5000001);
                    if (p.x<0 || p.y<0 || p.z<0 || p.x>=1 || p.y>=1 || p.z>=1) continue;
                    result.put(new BlockPos(x,y,k),material);
                    if (result.size()>LIMIT) throw new IllegalArgumentException();
                }
        return scans;
    }
}
