package com.director.core.container.commands;

import java.util.Collection;
import java.util.function.ToDoubleFunction;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.noise.PerlinNoiseSampler;
import net.minecraft.util.math.random.Random;

/** Rank sampled positions without changing the chosen subset or weighted quotas. */
public enum ReplacementDistribution {
    RANDOM, HEIGHT, EAST, SOUTH, RADIAL, NOISE;

    public static final int MAX_SCALE = 128;

    ToDoubleFunction<BlockPos> order(Collection<BlockPos> selection, int seed, int scale, boolean reverse) {
        if (this == RANDOM) return null;
        ToDoubleFunction<BlockPos> score = switch (this) {
            case HEIGHT -> BlockPos::getY;
            case EAST -> BlockPos::getX;
            case SOUTH -> BlockPos::getZ;
            case RADIAL -> {
                int left=Integer.MAX_VALUE, bottom=left, north=left;
                int right=Integer.MIN_VALUE, top=right, south=right;
                for (var pos : selection) {
                    left=Math.min(left,pos.getX());
                    right=Math.max(right,pos.getX());
                    bottom=Math.min(bottom,pos.getY());
                    top=Math.max(top,pos.getY());
                    north=Math.min(north,pos.getZ());
                    south=Math.max(south,pos.getZ());
                }
                double x=(left+(double)right)/2, y=(bottom+(double)top)/2, z=(north+(double)south)/2;
                yield pos -> {
                    double dx=pos.getX()-x, dy=pos.getY()-y, dz=pos.getZ()-z;
                    return dx*dx+dy*dy+dz*dz;
                };
            }
            case NOISE -> {
                if (scale<1 || scale>MAX_SCALE) throw new IllegalArgumentException("noise scale");
                var noise=new PerlinNoiseSampler(Random.create(seed));
                double frequency=1.0/scale;
                yield pos -> noise.sample(pos.getX()*frequency,pos.getY()*frequency,pos.getZ()*frequency);
            }
            default -> throw new AssertionError(this);
        };
        return reverse ? pos -> -score.applyAsDouble(pos) : score;
    }
}
