package com.director.core.voxel;

import com.director.core.voxel.VoxelGraphic.Material;
import java.util.List;

/** Whole-block replacement in clip-local coordinates, independent of playback order. */
public record VoxelPaint(Mode mode, Material target, float seconds, double offset,
                         List<Material> sequence, Axis axis, List<VoxelStructure.State> blocks, Timing timing) {
    public VoxelPaint(Mode mode,Material target,float seconds,double offset,List<Material> sequence,Axis axis,
                      List<VoxelStructure.State> blocks) {
        this(mode,target,seconds,offset,sequence,axis,blocks,null);
    }

    public enum Easing {
        LINEAR, IN, OUT, SMOOTH;
        double apply(double t) {
            return switch (this) {
                case LINEAR -> t;
                case IN -> t*t;
                case OUT -> t*(2-t);
                case SMOOTH -> t*t*(3-2*t);
            };
        }
    }

    public record Timing(float speed, float delay, int plays, float widthPercent, Easing easing) {
        public Timing {
            if (!(speed>=.05f && speed<=16 && delay>=0 && delay<=600 && widthPercent>=1 && widthPercent<=100)
                    || plays<0 || plays>999 || easing==null) throw new IllegalArgumentException();
        }
        public static Timing defaults(Mode mode) {
            return new Timing(1,0,mode.oneWay() ? 1 : 0,15,Easing.LINEAR);
        }
    }

    public VoxelPaint(Mode mode,Material target,float seconds,double offset,List<Material> sequence,Axis axis) {
        this(mode,target,seconds,offset,sequence,axis,null);
    }
    public enum Mode { RISE, RANDOM, SCAN, CYCLE, SEQUENCE, RAINBOW, BREATH, FLASH, WAVE, SWEEP;
        public boolean oneWay() { return this==RISE || this==RANDOM || this==SCAN; }
    }
    public enum Axis { X, NEG_X, Y, NEG_Y, Z, NEG_Z }
    public static final List<Material> SPECTRUM = List.of(Material.RED,Material.ORANGE,Material.YELLOW,
            Material.LIME,Material.CYAN,Material.BLUE);

    public VoxelPaint(Mode mode,Material target,float seconds,double offset) {
        this(mode,target,seconds,offset,null,null);
    }

    public VoxelPaint {
        if (mode==null || target==null || !(seconds>=.01f && seconds<=600)
                || !Double.isFinite(offset) || offset<0) throw new IllegalArgumentException();
        if (timing==null) timing = Timing.defaults(mode);
        if (blocks!=null) {
            if (blocks.isEmpty() || blocks.size()>64 || blocks.stream().anyMatch(java.util.Objects::isNull))
                throw new IllegalArgumentException();
            blocks = List.copyOf(blocks);
        }
        if (sequence!=null) {
            if (sequence.size()<2 || sequence.size()>16 || sequence.stream().anyMatch(java.util.Objects::isNull))
                throw new IllegalArgumentException();
            sequence = List.copyOf(sequence);
        }
    }

    public VoxelPaint shifted(double delta) {
        return new VoxelPaint(mode,target,seconds,offset+delta,sequence,axis,blocks,timing);
    }

    public Sample sample(VoxelGraphic g,double elapsed,int seed) {
        // Offset and delay are in timeline seconds, before the playback multiplier.
        double t = (elapsed+offset-timing.delay())*timing.speed()/seconds;
        boolean finished = timing.plays()>0 && t>=timing.plays();
        boolean active = t>=0 && (!finished || mode.oneWay());
        double phase = finished ? 1 : t-Math.floor(t);
        double eased = Math.min(Math.nextDown(1d),timing.easing().apply(phase));
        double progress = switch (mode) {
            case CYCLE -> timing.easing().apply(1-Math.abs(2*phase-1));
            case BREATH -> timing.easing().apply(.5-.5*Math.cos(2*Math.PI*phase));
            case FLASH -> eased<.5 ? 0 : 1;
            default -> finished ? 1 : eased;
        };
        List<? extends VoxelSurface> colors = mode==Mode.RAINBOW ? SPECTRUM
                : blocks!=null ? blocks : sequence==null ? SPECTRUM : sequence;
        return new Sample(g,mode,blocks==null ? target : blocks.getFirst(),progress,seed,colors,
                axis==null ? Axis.X : axis,active,timing.widthPercent());
    }

    public record Sample(VoxelGraphic graphic,Mode mode,VoxelSurface target,double progress,int seed,
                         List<? extends VoxelSurface> sequence,Axis axis,boolean active,float widthPercent) {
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

        boolean changesMaterial() {
            if (!active) return false;
            return switch (mode) {
                case WAVE, RAINBOW, SEQUENCE -> true;
                case SWEEP -> progress>0 && progress<1;
                default -> progress>0;
            };
        }

        /** Null preserves the original front, back and side surfaces. */
        public VoxelSurface at(int i,int z) {
            if (!active) return null;
            if (mode==Mode.SWEEP) {
                int span = switch (axis) {
                    case X, NEG_X -> graphic.width();
                    case Y, NEG_Y -> graphic.height();
                    case Z, NEG_Z -> graphic.depth();
                };
                double radius = Math.max(widthPercent/200d,.5/span);
                return Math.abs(position(i,z)-(progress*(1+2*radius)-radius)) <= radius ? target : null;
            }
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

    }

    /** A layer with its own animation restores its underlying material between passes. */
    public record Frame(VoxelClip clip, Sample global, java.util.Map<VoxelLayers.Slot,Sample> layers, VoxelFlow.Sample flow) {
        public Frame { layers = java.util.Map.copyOf(layers); }

        public VoxelSurface at(int i,int z) {
            return at(i,z,-1);
        }

        public VoxelSurface at(int i,int z,int cellIndex) {
            Sample active=global;
            if (!layers.isEmpty()) {
                var slot = clip.paintSlot(i,z,layers.containsKey(VoxelLayers.Slot.EDGE),cellIndex);
                var local = slot==null ? null : layers.get(slot);
                if (local!=null) active=local;
            }
            var painted=active==null ? null : active.at(i,z);
            return painted!=null || flow==null ? painted : flow.at(clip,i,z,cellIndex);
        }

        public VoxelMorph.Cell apply(VoxelMorph.Cell cell) {
            var graphic = clip.graphic();
            var c = cell.center();
            int x = (int)Math.floor(c.x()-graphic.offsetX());
            int y = (int)Math.floor(c.y()-graphic.offsetY());
            int z = (int)Math.floor(c.z()-graphic.offsetZ());
            var block = at((graphic.height()-1-y)*graphic.width()+x,z);
            return block==null ? cell : new VoxelMorph.Cell(c,block,block,block);
        }
    }
}
