package com.director.core.voxel;

import com.director.core.voxel.VoxelLayers.Axis;
import net.minecraft.util.math.noise.PerlinNoiseSampler;
import net.minecraft.util.math.random.Random;

/** Local-space material sampling. Never use a world position or playback clock here. */
public record VoxelPattern(Axis axis, boolean reverse, int seed, int scale) {
    public VoxelPattern {
        if (axis==null || scale<1 || scale>128) throw new IllegalArgumentException();
    }

    private record Noise(int seed, PerlinNoiseSampler sampler) {}
    private static final ThreadLocal<Noise> LAST = new ThreadLocal<>();

    private double noise(double x,double y,double z) {
        Noise current=LAST.get();
        if (current==null || current.seed()!=seed) {
            current=new Noise(seed,new PerlinNoiseSampler(Random.create(seed)));
            LAST.set(current);
        }
        return current.sampler().sample((double)x/scale,(double)y/scale,(double)z/scale);
    }

    int index(int i,int z,int width,int height,int depth,int count) {
        return index(i,z,width,height,depth,count,0,0,0);
    }

    int index(int i,int z,int width,int height,int depth,int count,double phase,double shiftX,double shiftY) {
        int x=i%width, y=height-1-i/width;
        int dx=width-1, dy=height-1, dz=depth-1;
        double t=switch(axis) {
            case X -> (double)x/Math.max(1,dx);
            case Y -> (double)y/Math.max(1,dy);
            case Z -> (double)z/Math.max(1,dz);
            case RADIAL -> {
                int a=2*x-dx, b=2*y-dy, c=2*z-dz;
                yield Math.sqrt((double)(a*a+b*b+c*c)/Math.max(1,dx*dx+dy*dy+dz*dz));
            }
            case NOISE -> Math.clamp(.5+noise(x+shiftX,y+shiftY,z),0,1);
            default -> throw new IllegalStateException();
        };
        if (phase!=0 && axis!=Axis.NOISE) {
            double wave=Math.abs(t-2*phase);
            t=wave>1 ? 2-wave : wave;
        }
        if (reverse) t=1-t;
        if (axis==Axis.NOISE) return Math.min(count-1,(int)(t*count));
        double step=t*(count-1);
        int index=(int)step;
        if (VoxelEffects.random((i*257+z)^0x723af51^seed)<step-index) index++;
        return index;
    }
}
