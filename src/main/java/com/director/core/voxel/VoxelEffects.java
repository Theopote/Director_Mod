package com.director.core.voxel;

/** Pure clip-local sampling. No accumulated simulation state or wall-clock random values. */
public record VoxelEffects(Phase entrance, Phase exit, int seed, Morph morph, float seconds) {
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
        boolean linked = VoxelMorph.target(clip) != null;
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

    private static double random(int n) {
        n ^= n >>> 16;
        n *= 0x7feb352d;
        n ^= n >>> 15;
        n *= 0x846ca68b;
        return Integer.toUnsignedLong(n ^ n >>> 16) / 4294967296d;
    }

    public record Frame(VoxelClip clip, Phase phase, double progress, boolean leaving, int seed) {
        /** Static reveal effects only need faces next to absent or not-yet-visible cells. */
        public int exposed(int i,int z) {
            switch (phase.kind()) {
                case TYPE, GROW, SCAN, DISSOLVE -> {}
                default -> { return 63; }
            }
            boolean sparse = clip.graphic().structure()!=null;
            int mask = sparse ? clip.structureFaces(i,z) : clip.sides(i,z);
            int w = clip.graphic().width();
            if ((mask&1)==0 && sample(i-1,z)==null) mask |= 1;
            if ((mask&2)==0 && sample(i+1,z)==null) mask |= 2;
            if ((mask&4)==0 && sample(i-w,z)==null) mask |= 4;
            if ((mask&8)==0 && sample(i+w,z)==null) mask |= 8;
            if ((mask&16)==0 && (z==0 || sample(i,z-1)==null)) mask |= 16;
            if ((mask&32)==0 && (z+1==clip.layers(i) || sample(i,z+1)==null)) mask |= 32;
            return mask;
        }

        /** Null means invisible. The returned translation is in local voxel units. */
        public Offset sample(int i,int z) {
            var g = clip.graphic();
            if (progress<=0) return leaving ? STILL : null;
            if (progress>=1) return leaving ? null : STILL;
            int col=i%g.width(), row=i/g.width();
            int hash = (i*(g.structure()==null ? 17 : 257)+z)^seed*0x9e3779b9;
            double noise = random(hash);
            double order = switch (phase.kind()) {
                case TYPE -> clip.group(i);
                case GROW, FALL -> 1-(row+.5)/g.height();
                case SCAN, WAVE -> (col+.5)/g.width();
                default -> noise;
            };
            if (phase.reverse()) order = 1-order;
            switch (phase.kind()) {
                case TYPE, GROW, SCAN, DISSOLVE -> {
                    return (progress >= order) != leaving ? STILL : null;
                }
                default -> {}
            }
            double t = Math.clamp((progress-order*.45)/.55,0,1);
            if (!leaving) t = 1-t;
            if (t>=1) return null;
            if (t<=0) return STILL;
            double amount = phase.distance()*t*t;
            double x = col+.5-g.width()*.5, y = g.height()*.5-row-.5;
            double angle = noise*Math.PI*2;
            return switch (phase.kind()) {
                case FLY -> new Offset(Math.cos(angle)*amount, Math.sin(angle)*amount, (random(hash+71)*2-1)*amount);
                case BURST -> {
                    double dz = random(hash+17)*2-1;
                    double radius = Math.max(.001, Math.sqrt(x*x+y*y+dz*dz));
                    yield new Offset(x*amount/radius,y*amount/radius,dz*amount/radius);
                }
                case FALL -> new Offset(0,leaving ? -amount : amount,0);
                case WAVE -> new Offset(0,Math.sin(t*Math.PI*2)*phase.distance()*t,0);
                case SWIRL -> {
                    double a = t*Math.PI*2*(phase.reverse() ? -1 : 1);
                    yield new Offset(x*(Math.cos(a)-1)-y*Math.sin(a),x*Math.sin(a)+y*(Math.cos(a)-1),amount);
                }
                default -> STILL;
            };
        }
    }
}
