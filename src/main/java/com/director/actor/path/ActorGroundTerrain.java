package com.director.actor.path;

import net.minecraft.entity.Entity;
import net.minecraft.world.World;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import java.util.*;

/** Block-collision queries with explicit bounds, independent of preview entity position/lifetime. */
public final class ActorGroundTerrain implements GroundRoute.Terrain {
    public interface CollisionWorld {
        boolean loaded(Box bounds);
        Iterable<Box> collisions(Box bounds);
        /** True when any block collision intersects {@code bounds}; may short-circuit. */
        default boolean blocked(Box bounds) {
            return collisions(bounds).iterator().hasNext();
        }
    }
    private final CollisionWorld world;
    private final double width,height;
    public ActorGroundTerrain(Entity entity) { this(entity,new org.joml.Vector3f(1)); }
    public ActorGroundTerrain(Entity entity,org.joml.Vector3f scale) {
        this(entity.getEntityWorld(),new ActorCollisionDimensions(entity.getWidth(),entity.getHeight()).scaled(scale));
    }
    public ActorGroundTerrain(World world,ActorCollisionDimensions dimensions) {
        this(new CollisionWorld() {
            public boolean loaded(Box box) {
                int minX=BlockPos.ofFloored(box.minX,0,box.minZ).getX()>>4;
                int maxX=BlockPos.ofFloored(box.maxX,0,box.maxZ).getX()>>4;
                int minZ=BlockPos.ofFloored(box.minX,0,box.minZ).getZ()>>4;
                int maxZ=BlockPos.ofFloored(box.maxX,0,box.maxZ).getZ()>>4;
                for(int x=minX;x<=maxX;x++) for(int z=minZ;z<=maxZ;z++)
                    if(!world.getChunkManager().isChunkLoaded(x,z)) return false;
                return true;
            }
            public Iterable<Box> collisions(Box box) {
                var result=new ArrayList<Box>();
                for(var shape:world.getBlockCollisions(null,box)) result.addAll(shape.getBoundingBoxes());
                // DIR-041 (Plan A): treat active virtual ice cells as read-only walking support for actors
                // without writing any real ice blocks or collision shapes into the Minecraft world.
                var ice = com.director.season.WaterFreezeManager.get();
                if (ice.hasVirtualIce()) {
                    int minX = (int) Math.floor(box.minX), maxX = (int) Math.floor(box.maxX);
                    int minY = (int) Math.floor(box.minY), maxY = (int) Math.floor(box.maxY);
                    int minZ = (int) Math.floor(box.minZ), maxZ = (int) Math.floor(box.maxZ);
                    BlockPos.Mutable cursor = new BlockPos.Mutable();
                    for (int x = minX; x <= maxX; x++) {
                        for (int y = minY; y <= maxY; y++) {
                            for (int z = minZ; z <= maxZ; z++) {
                                if (ice.isVirtualIceAt(world, cursor.set(x, y, z))) {
                                    Box iceBox = new Box(x, y, z, x + 1.0, y + 1.0, z + 1.0);
                                    if (iceBox.intersects(box)) {
                                        result.add(iceBox);
                                    }
                                }
                            }
                        }
                    }
                }
                return result;
            }
            public boolean blocked(Box box) {
                for(var shape:world.getBlockCollisions(null,box)) {
                    if(!shape.isEmpty()) return true;
                }
                var ice = com.director.season.WaterFreezeManager.get();
                if (ice.hasVirtualIce()) {
                    int minX = (int) Math.floor(box.minX), maxX = (int) Math.floor(box.maxX);
                    int minY = (int) Math.floor(box.minY), maxY = (int) Math.floor(box.maxY);
                    int minZ = (int) Math.floor(box.minZ), maxZ = (int) Math.floor(box.maxZ);
                    BlockPos.Mutable cursor = new BlockPos.Mutable();
                    for (int x = minX; x <= maxX; x++) {
                        for (int y = minY; y <= maxY; y++) {
                            for (int z = minZ; z <= maxZ; z++) {
                                if (ice.isVirtualIceAt(world, cursor.set(x, y, z))) {
                                    Box iceBox = new Box(x, y, z, x + 1.0, y + 1.0, z + 1.0);
                                    if (iceBox.intersects(box)) {
                                        return true;
                                    }
                                }
                            }
                        }
                    }
                }
                return false;
            }
        },dimensions);
    }
    public ActorGroundTerrain(CollisionWorld world,ActorCollisionDimensions dimensions) {
        this.world=Objects.requireNonNull(world); Objects.requireNonNull(dimensions);
        width=dimensions.width(); height=dimensions.height();
    }
    public ActorCollisionDimensions dimensions() { return new ActorCollisionDimensions(width,height); }
    private double halfWidth() { return Math.max(.05,width/2-.001); }
    @Override public OptionalDouble floor(double x,double z,double y,double up,double down) {
        if(!Double.isFinite(x)||!Double.isFinite(y)||!Double.isFinite(z)||!Double.isFinite(up)||!Double.isFinite(down)||up<0||down<0) return OptionalDouble.empty();
        double half=halfWidth();
        var column=new Box(x-half,y-down-.001,z-half,x+half,y+up+.001,z+half);
        if(!world.loaded(column)) return OptionalDouble.empty();
        // Highest clear headroom wins; try candidates from top so the first success is final.
        var candidates=new ArrayList<Double>();
        for(var box:world.collisions(column)) {
            if(box.maxY>y+up+1e-5 || box.maxY<y-down-1e-5) continue;
            candidates.add(box.maxY);
        }
        candidates.sort(Comparator.reverseOrder());
        double last=Double.NaN;
        for(double surface:candidates) {
            if(surface==last) continue;
            last=surface;
            if(clear(new Vec3d(x,surface,z))) return OptionalDouble.of(surface);
        }
        return OptionalDouble.empty();
    }
    @Override public boolean clear(Vec3d feet) {
        if(feet==null || !Double.isFinite(feet.x)||!Double.isFinite(feet.y)||!Double.isFinite(feet.z)) return false;
        double half=halfWidth(),epsilon=Math.min(.001,height/4);
        var body=new Box(feet.x-half,feet.y+epsilon,feet.z-half,feet.x+half,feet.y+height-epsilon,feet.z+half);
        return world.loaded(body) && !world.blocked(body);
    }
}
