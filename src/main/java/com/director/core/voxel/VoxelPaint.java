package com.director.core.voxel;

import com.director.core.voxel.VoxelGraphic.Material;
import java.util.List;

/** Whole-block replacement in clip-local coordinates, independent of playback order. */
public record VoxelPaint(Mode mode, Material target, float seconds, double offset,
                         List<Material> sequence, Axis axis) {
    public enum Mode { RISE, RANDOM, SCAN, CYCLE, SEQUENCE, RAINBOW, BREATH, FLASH, WAVE }
    public enum Axis { X, NEG_X, Y, NEG_Y, Z, NEG_Z }
    public static final List<Material> SPECTRUM = List.of(Material.RED,Material.ORANGE,Material.YELLOW,
            Material.LIME,Material.CYAN,Material.BLUE);

    public VoxelPaint(Mode mode,Material target,float seconds,double offset) {
        this(mode,target,seconds,offset,null,null);
    }

    public VoxelPaint {
        if (mode==null || target==null || !(seconds>=.01f && seconds<=600)
                || !Double.isFinite(offset) || offset<0) throw new IllegalArgumentException();
        if (sequence!=null) {
            if (sequence.size()<2 || sequence.size()>16 || sequence.stream().anyMatch(java.util.Objects::isNull))
                throw new IllegalArgumentException();
            sequence = List.copyOf(sequence);
        }
    }

    public VoxelPaint shifted(double delta) {
        return new VoxelPaint(mode,target,seconds,offset+delta,sequence,axis);
    }

    public Sample sample(VoxelGraphic g,double elapsed,int seed) {
        double t = (elapsed+offset)/seconds;
        double phase = t-Math.floor(t);
        double progress = switch (mode) {
            case CYCLE -> 1-Math.abs(2*phase-1);
            case BREATH -> .5-.5*Math.cos(2*Math.PI*phase);
            case FLASH -> phase<.5 ? 0 : 1;
            case SEQUENCE, RAINBOW, WAVE -> phase;
            default -> Math.clamp(t,0,1);
        };
        return new Sample(g,mode,target,progress,seed,mode==Mode.RAINBOW || sequence==null ? SPECTRUM : sequence,
                axis==null ? Axis.X : axis);
    }

    public record Sample(VoxelGraphic graphic,Mode mode,Material target,double progress,int seed,
                         List<Material> sequence,Axis axis) {
        private double position(int i,int z) {
            int w = graphic.width(), h = graphic.height(), d = graphic.depth();
            return switch (axis) {
                case X -> (i%w+.5)/w;
                case NEG_X -> 1-(i%w+.5)/w;
                case Y -> 1-(i/w+.5)/h;
                case NEG_Y -> (i/w+.5)/h;
                case Z -> (z+.5)/d;
                case NEG_Z -> 1-(z+.5)/d;
            };
        }

        /** Null preserves the original front, back and side surfaces. */
        public Material at(int i,int z) {
            if (mode==Mode.SEQUENCE || mode==Mode.RAINBOW || mode==Mode.WAVE) {
                double phase = mode==Mode.SEQUENCE ? progress : progress-position(i,z);
                int n = sequence.size();
                return sequence.get(Math.floorMod((int)Math.floor(phase*n),n));
            }
            if (progress<=0) return null;
            if (progress>=1) return target;
            double threshold = switch (mode) {
                case RISE -> 1-(i/graphic.width()+.5)/graphic.height();
                case SCAN -> (i%graphic.width()+.5)/graphic.width();
                default -> VoxelEffects.random((i*257+z)^seed*0x9e3779b9);
            };
            return progress>=threshold ? target : null;
        }

        public VoxelMorph.Cell apply(VoxelMorph.Cell cell) {
            var c = cell.center();
            int x = (int)Math.floor(c.x()-graphic.offsetX());
            int y = (int)Math.floor(c.y()-graphic.offsetY());
            int z = (int)Math.floor(c.z()+graphic.depth()*.5);
            var block = at((graphic.height()-1-y)*graphic.width()+x,z);
            return block==null ? cell : new VoxelMorph.Cell(c,block,block,block);
        }
    }
}
