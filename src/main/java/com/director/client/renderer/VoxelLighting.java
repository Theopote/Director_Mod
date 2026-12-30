package com.director.client.renderer;

import com.director.core.voxel.VoxelGraphic;
import com.director.lighting.PointLightRuntime;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.LightType;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/** The mesh stays in local space. Only the light grid is shared, for one world render pass. */
final class VoxelLighting {
    interface Grid {
        int packed(BlockPos pos);
        float brightness(Direction direction, boolean shaded);
    }

    static Grid world(ClientWorld world) {
        return new Grid() {
            private final Long2IntOpenHashMap samples = new Long2IntOpenHashMap();
            @Override public int packed(BlockPos pos) {
                long key = pos.asLong();
                int value = samples.getOrDefault(key,-1);
                if (value>=0) return value;
                int block = world.getLightLevel(LightType.BLOCK,pos);
                int sky = world.getLightLevel(LightType.SKY,pos);
                // Read the light storage directly, without querying or creating a terrain block.
                value = PointLightRuntime.sample(LightmapTextureManager.pack(block,sky),
                        pos.getX()+.5,pos.getY()+.5,pos.getZ()+.5);
                samples.put(key,value);
                return value;
            }

            @Override public float brightness(Direction side, boolean shaded) {
                return world.getBrightness(side,shaded);
            }
        };
    }

    private final Grid grid;
    private final VoxelGraphic.Pose pose;
    private final Quaterniond rotation;
    private final Vector3d center = new Vector3d();
    private final BlockPos.Mutable probe = new BlockPos.Mutable();
    private final Vector3d[] normals = new Vector3d[6];
    private final float[] brightness = new float[6];
    private final float unshaded;
    private double radius;

    VoxelLighting(Grid grid, VoxelGraphic.Pose pose) {
        this.grid=grid;
        this.pose=pose;
        rotation=new Quaterniond().rotationYXZ(Math.toRadians(pose.yaw()),
                Math.toRadians(pose.pitch()), Math.toRadians(pose.roll()));
        unshaded=grid.brightness(Direction.UP,false);
        for (var d:Direction.values()) {
            var n=new Vector3d(d.getOffsetX(),d.getOffsetY(),d.getOffsetZ()).rotate(rotation);
            normals[d.ordinal()]=n;
            // Blend the world's directional shade continuously while rotating between axes.
            brightness[d.ordinal()]=(float)(
                    n.x*n.x*grid.brightness(n.x<0 ? Direction.WEST : Direction.EAST,true)
                    + n.y*n.y*grid.brightness(n.y<0 ? Direction.DOWN : Direction.UP,true)
                    + n.z*n.z*grid.brightness(n.z<0 ? Direction.NORTH : Direction.SOUTH,true));
        }
    }

    void cell(VoxelGraphic g,double x,double y,double z) {
        center(g.offsetX()+x+.5,g.offsetY()+y+.5,z+.5+g.offsetZ(),1);
    }

    // Morph coordinates are already centered relative to the pose, including the anchor.
    void center(double x,double y,double z,double size) {
        center.set(x,y,z).mul(pose.scale(),pose.scaleY(),pose.scaleZ()).rotate(rotation).add(pose.x(),pose.y(),pose.z());
        radius=size*.5;
    }

    float shade(Direction side,boolean shaded) {
        return shaded ? brightness[side.ordinal()] : unshaded;
    }

    int light(Direction side,int emission) {
        var n=normals[side.ordinal()];
        double distance=radius*switch(side.getAxis()) {
            case X -> pose.scale();
            case Y -> pose.scaleY();
            case Z -> pose.scaleZ();
        }+1e-6;
        probe.set(center.x+n.x*distance,center.y+n.y*distance,center.z+n.z*distance);
        int packed=grid.packed(probe);
        // A luminous material raises only its own block light, never the world's sky channel.
        return (packed & 0xffff0000) | Math.max(packed & 0xffff, emission << 4);
    }
}
