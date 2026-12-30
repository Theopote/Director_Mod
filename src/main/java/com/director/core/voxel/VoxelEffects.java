package com.director.core.voxel;

/** Pure clip-local sampling. No accumulated simulation state or wall-clock random values. */
public record VoxelEffects(Phase entrance, Phase exit, int seed, Morph morph, float seconds, VoxelPaint paint,
                           java.util.Map<VoxelLayers.Slot,VoxelPaint> layerPaints, VoxelFlow flow) {
    public VoxelEffects(Phase entrance,Phase exit,int seed,Morph morph,float seconds,VoxelPaint paint,
                        java.util.Map<VoxelLayers.Slot,VoxelPaint> layerPaints) {
        this(entrance,exit,seed,morph,seconds,paint,layerPaints,null);
    }
    public VoxelEffects(Phase entrance,Phase exit,int seed,Morph morph,float seconds,VoxelPaint paint) {
        this(entrance,exit,seed,morph,seconds,paint,java.util.Map.of());
    }

    public java.util.Map<VoxelLayers.Slot,VoxelPaint> shiftedLayers(double delta) {
        var result = new java.util.EnumMap<VoxelLayers.Slot,VoxelPaint>(VoxelLayers.Slot.class);
        layerPaints.forEach((slot,value) -> result.put(slot,value.shifted(delta)));
        return result;
    }
    public VoxelEffects(Phase entrance,Phase exit,int seed,Morph morph,float seconds) {
        this(entrance,exit,seed,morph,seconds,null);
    }

    public VoxelPaint.Frame paintAt(VoxelClip clip,float time) {
        return paintElapsed(clip,(double)time-clip.getStartTime());
    }

    public boolean hasPaint(VoxelGraphic g) {
        return (g.structure()==null || g.structure().geometry()!=null)
                && (paint!=null || flow!=null && !flow.muted() && VoxelFlow.available(g) || g.image()==null && !layerPaints.isEmpty());
    }

    public VoxelPaint.Frame paintElapsed(VoxelClip clip,double elapsed) {
        var g = clip.graphic();
        if (!hasPaint(g)) return null;
        var global = paint==null ? null : paint.sample(g,elapsed,seed);
        var motion=flow==null ? null : flow.sample(g,elapsed);
        boolean changes = motion!=null || global!=null && global.changesMaterial();
        if (g.image()!=null || layerPaints.isEmpty())
            return changes ? new VoxelPaint.Frame(clip,global,java.util.Map.of(),motion) : null;
        var samples = new java.util.EnumMap<VoxelLayers.Slot,VoxelPaint.Sample>(VoxelLayers.Slot.class);
        for (var entry : layerPaints.entrySet()) {
            var sample = entry.getValue().sample(g,elapsed,seed);
            // Even a delayed layer must mask a running global animation.
            samples.put(entry.getKey(),sample);
            changes |= sample.changesMaterial();
        }
        return changes ? new VoxelPaint.Frame(clip,global,samples,motion) : null;
    }
    public enum Morph { OFF, REBUILD, MOVE, ARC }
    public VoxelEffects(Phase entrance, Phase exit, int seed) {
        this(entrance,exit,seed,Morph.OFF,1);
    }
    public enum Kind { NONE, TYPE, GROW, SCAN, DISSOLVE, FLY, BURST, FALL, WAVE, SWIRL }
    public record Phase(Kind kind, float seconds, float distance, boolean reverse) {
        public Phase {
            if (kind == null || !(seconds >= .01f && seconds <= 600 && distance >= 0 && distance <= 256))
                throw new IllegalArgumentException();
        }
        public double duration() { return kind == Kind.NONE ? 0 : seconds; }
    }
    public static final Phase OFF = new Phase(Kind.NONE,1,12,false);
    public static final VoxelEffects NONE = new VoxelEffects(OFF,OFF,1);
    public VoxelEffects {
        layerPaints = layerPaints==null ? java.util.Map.of() : java.util.Map.copyOf(layerPaints);
        if (morph == null) { morph = Morph.OFF; seconds = 1; }
        if (!(seconds >= .01f && seconds <= 600)) throw new IllegalArgumentException();
        if (entrance == null || exit == null) throw new IllegalArgumentException();
    }

    public record Offset(double x,double y,double z) {}
    public static final Offset STILL = new Offset(0,0,0);

    public Frame frame(VoxelClip clip,float time) {
        double length = (double)clip.getEndTime()-clip.getStartTime();
        double elapsed = Math.clamp((double)time-clip.getStartTime(),0d,length);
        if (entrance.duration()==0 && exit.duration()==0) return null;
        boolean linked = morph!=Morph.OFF && VoxelMorph.adjacent(clip)!=null;
        double enter = entrance.duration()!=0 && VoxelMorph.incoming(clip) ? 0 : entrance.duration();
        if (linked) enter = Math.min(enter,Math.max(0,length-seconds));
        double leave = linked ? 0 : exit.duration();
        double sum = enter+leave;
        if (sum==0) return null;
        double factor = Math.min(1,length/sum);
        double in = enter*factor, out = leave*factor;
        if (elapsed<in) return new Frame(clip,entrance,elapsed/in,false,seed);
        if (elapsed>length-out && out>0) return new Frame(clip,exit,(elapsed-length+out)/out,true,seed);
        return null;
    }

    static double random(int n) {
        n ^= n >>> 16;
        n *= 0x7feb352d;
        n ^= n >>> 15;
        n *= 0x846ca68b;
        return Integer.toUnsignedLong(n ^ n >>> 16) / 4294967296d;
    }

    public record Frame(VoxelClip clip, Phase phase, double progress, boolean leaving, int seed) {
        /** Static reveal effects only need faces next to absent or not-yet-visible cells. */
        public int exposed(int i,int z) {
            return exposed(i,z,-1);
        }

        /** A structure can supply its precomputed neighbour mask instead of probing six positions. */
        public int exposed(int i,int z,int knownMask) {
            switch (phase.kind()) {
                case TYPE, GROW, SCAN, DISSOLVE -> {}
                default -> { return 63; }
            }
            int mask = knownMask>=0 ? knownMask : clip.graphic().structure()!=null
                    ? clip.structureFaces(i,z) : clip.sides(i,z);
            // Paint-only frames are fully revealed. Preserve relief column depths and sparse masks.
            if (progress>=1 && !leaving || progress<=0 && leaving) {
                if (clip.graphic().structure()!=null) return mask;
                return mask | (z==0 ? 16 : 0) | (z+1==clip.layers(i) ? 32 : 0);
            }
            int w = clip.graphic().width();
            if ((mask&1)==0 && !revealed(i-1,z)) mask |= 1;
            if ((mask&2)==0 && !revealed(i+1,z)) mask |= 2;
            if ((mask&4)==0 && !revealed(i-w,z)) mask |= 4;
            if ((mask&8)==0 && !revealed(i+w,z)) mask |= 8;
            if ((mask&16)==0 && (z==0 || !revealed(i,z-1))) mask |= 16;
            if ((mask&32)==0 && (z+1==clip.layers(i) || !revealed(i,z+1))) mask |= 32;
            return mask;
        }

        private int hash(int i,int z) {
            return (i*(clip.graphic().structure()==null ? 17 : 257)+z)^seed*0x9e3779b9;
        }

        private double order(int i,int z) {
            var g = clip.graphic();
            double value = switch (phase.kind()) {
                case TYPE -> clip.group(i);
                case GROW, FALL -> 1-(i/g.width()+.5)/g.height();
                case SCAN, WAVE -> (i%g.width()+.5)/g.width();
                default -> random(hash(i,z));
            };
            return phase.reverse() ? 1-value : value;
        }

        private boolean revealed(int i,int z) {
            if (progress<=0) return leaving;
            if (progress>=1) return !leaving;
            return (progress>=order(i,z))!=leaving;
        }

        /** Immutable result for callers retaining an offset. */
        public Offset sample(int i,int z) {
            var out = new org.joml.Vector3d();
            if (!sampleInto(i,z,out)) return null;
            return out.x==0 && out.y==0 && out.z==0 ? STILL : new Offset(out.x,out.y,out.z);
        }

        /** Caller-owned scratch vector, reset even for stationary or hidden cells. */
        public boolean sampleInto(int i,int z,org.joml.Vector3d out) {
            out.zero();
            if (progress<=0) return leaving;
            if (progress>=1) return !leaving;
            switch (phase.kind()) {
                case TYPE, GROW, SCAN, DISSOLVE -> { return revealed(i,z); }
                default -> {}
            }
            double noise = phase.kind()==Kind.FLY ? random(hash(i,z)) : 0;
            double order = phase.kind()==Kind.FLY ? (phase.reverse() ? 1-noise : noise) : order(i,z);
            double t = Math.clamp((progress-order*.45)/.55,0,1);
            if (!leaving) t = 1-t;
            if (t>=1) return false;
            if (t<=0) return true;
            var g = clip.graphic();
            int col=i%g.width(), row=i/g.width();
            int hash = hash(i,z);
            double amount = phase.distance()*t*t;
            double x = col+.5-g.width()*.5, y = g.height()*.5-row-.5;
            switch (phase.kind()) {
                case FLY -> {
                    double angle = noise*Math.PI*2;
                    out.set(Math.cos(angle)*amount, Math.sin(angle)*amount, (random(hash+71)*2-1)*amount);
                }
                case BURST -> {
                    double dz = random(hash+17)*2-1;
                    double radius = Math.max(.001, Math.sqrt(x*x+y*y+dz*dz));
                    out.set(x*amount/radius,y*amount/radius,dz*amount/radius);
                }
                case FALL -> out.set(0,leaving ? -amount : amount,0);
                case WAVE -> out.set(0,Math.sin(t*Math.PI*2)*phase.distance()*t,0);
                case SWIRL -> {
                    double a = t*Math.PI*2*(phase.reverse() ? -1 : 1);
                    double cos = Math.cos(a)-1, sin = Math.sin(a);
                    out.set(x*cos-y*sin,x*sin+y*cos,amount);
                }
                default -> {}
            }
            return true;
        }
    }
}
