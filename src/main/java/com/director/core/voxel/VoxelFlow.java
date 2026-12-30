package com.director.core.voxel;

import com.director.core.voxel.VoxelLayers.Axis;
import java.util.List;
import com.director.core.voxel.VoxelPaint.Easing;

/** One closed cycle per period. Offset keeps the right half of a split in phase. */
public record VoxelFlow(float seconds, boolean backwards, double offset, float initialRate, List<Key> keys, boolean muted) {
    public VoxelFlow(float seconds,boolean backwards,double offset,float initialRate,List<Key> keys) {
        this(seconds,backwards,offset,initialRate,keys,false);
    }
    public static final int LIMIT=256;

    public record Key(double time,float rate,boolean restart,double ramp,Easing easing,double progress) {
        public Key(double time,float rate,boolean restart,double ramp) {
            this(time,rate,restart,ramp,Easing.LINEAR,0);
        }
        public Key edited(double at,float speed,boolean reset,double duration,Easing curve) {
            return new Key(at,speed,reset,duration,curve,curve==easing && duration==ramp ? progress : 0);
        }

        // Normalize the remaining portion after a split without dividing by tiny endpoint differences.
        double fraction(double t) {
            double u=progress;
            if (u==0) return easing.apply(t);
            return switch (easing) {
                case LINEAR, OUT -> easing.apply(t);
                case IN -> t*(2*u+(1-u)*t)/(1+u);
                case SMOOTH -> t*(6*u+(3-6*u)*t-2*(1-u)*t*t)/(1+2*u);
            };
        }
        public Key(double time,float rate,boolean restart) { this(time,rate,restart,0); }
        public Key {
            if (easing==null || !(progress>=0 && progress<=1) || !Double.isFinite(time) || time<0 || !(ramp>=0 && ramp<=600) || !(Math.abs(rate)<=16))
                throw new IllegalArgumentException();
        }
    }

    public VoxelFlow(float seconds,boolean backwards,double offset) {
        this(seconds,backwards,offset,1,List.of());
    }

    public VoxelFlow {
        if (!(seconds>=.05f && seconds<=600f) || !Double.isFinite(offset) || offset<0
                || !(Math.abs(initialRate)<=16) || keys==null || keys.size()>LIMIT)
            throw new IllegalArgumentException();
        keys=List.copyOf(keys);
        double previous=-1;
        for (var key:keys) {
            if (key.time()<=previous) throw new IllegalArgumentException();
            previous=key.time();
        }
    }

    /** Move or duplicate a draft key. Never replace a key already at the destination. */
    public static List<Key> relocate(List<Key> keys,int source,double destination,boolean copy) {
        if (copy && keys.size()>=LIMIT) throw new IllegalArgumentException();
        var key=keys.get(source);
        var moved=key.edited(destination,key.rate(),key.restart(),key.ramp(),key.easing());
        var result=new java.util.ArrayList<>(keys);
        if (!copy) result.remove(source);
        int at=java.util.Collections.binarySearch(result,moved,java.util.Comparator.comparingDouble(Key::time));
        if (at>=0) throw new IllegalArgumentException();
        result.add(-at-1,moved);
        return List.copyOf(result);
    }

    public VoxelFlow withKeys(List<Key> value) {
        return new VoxelFlow(seconds,backwards,offset,initialRate,value,muted);
    }

    private record Motion(double distance,double rate,double remaining,Key active) {}

    @FunctionalInterface
    public interface RateSegment {
        void accept(double start,double end,double from,double to);
    }

    /** Signed playback multiplier including the global direction. */
    public double rateAt(double elapsed) {
        if (muted) return 0;
        double rate=motion(elapsed,true).rate();
        return rate==0 ? 0 : backwards ? -rate : rate;
    }

    /** Draw linear spans exactly and subdivide eased spans for display. */
    public void visitRates(double duration,RateSegment visitor) {
        if (muted || !(duration>0) || !Double.isFinite(duration)) return;
        motion(duration,false,visitor);
    }

    private void span(RateSegment visitor,double start,double end,double from,double to) {
        if (backwards) { from=-from; to=-to; }
        if (start<end && from*to<0) {
            double zero=start+(end-start)*from/(from-to);
            visitor.accept(start,zero,from,0);
            visitor.accept(zero,end,0,to);
        } else if (start<end || from!=to) visitor.accept(start,end,from,to);
    }

    // Simpson integration is exact for all four velocity curves (degree at most three).
    private Motion motion(double elapsed,boolean includeBoundary) {
        return motion(elapsed,includeBoundary,null);
    }

    private Motion motion(double elapsed,boolean includeBoundary,RateSegment visitor) {
        double time=0, distance=offset, rate=initialRate, ramp=0;
        float target=initialRate;
        Key active=null;
        for (int i=0;;i++) {
            Key next=i<keys.size() ? keys.get(i) : null;
            boolean done=next==null || next.time()>elapsed || (!includeBoundary && next.time()==elapsed);
            double dt=(done ? elapsed : next.time())-time;
            double changing=Math.min(dt,ramp);
            double t=ramp==0 ? 1 : changing/ramp;
            double end=t==1 ? target : rate+(target-rate)*active.fraction(t);
            boolean curved=ramp>0 && active.easing()!=Easing.LINEAR;
            if (visitor!=null) {
                if (curved && changing>0) {
                    double prev=time, value=rate;
                    int steps=(int)Math.ceil(24*t);
                    for (int j=1;j<=steps;j++) {
                        double at=time+changing*j/steps;
                        double v=j==steps ? end : rate+(target-rate)*active.fraction(t*j/steps);
                        if (value*v<0) {
                            // The chord crosses zero at a different time than the eased rate.
                            double lo=prev, hi=at;
                            for (int step=0;step<32;step++) {
                                double mid=(lo+hi)*.5;
                                double test=rate+(target-rate)*active.fraction((mid-time)/ramp);
                                if ((test<0)==(value<0)) lo=mid;
                                else hi=mid;
                            }
                            double zero=(lo+hi)*.5;
                            span(visitor,prev,zero,value,0);
                            span(visitor,zero,at,0,v);
                        } else span(visitor,prev,at,value,v);
                        prev=at;
                        value=v;
                    }
                } else if (changing>0 || time>0) span(visitor,time,time+changing,rate,end);
                if (dt>changing) span(visitor,time+changing,done ? elapsed : next.time(),end,end);
            }
            double mean=curved ? (rate+4*(rate+(target-rate)*active.fraction(t*.5))+end)/6 : (rate+end)*.5;
            distance+=mean*changing+target*(dt-changing);
            if (done) return new Motion(distance,end,ramp-changing,active);
            active=next;
            if (next.restart()) distance=0;
            time=next.time();
            rate=end;
            target=next.rate();
            ramp=next.ramp();
        }
    }

    double traveled(double elapsed) { return motion(elapsed,true).distance(); }

    public VoxelFlow before(double cut) {
        return withKeys(keys.stream().filter(k -> k.time()<cut).toList());
    }

    public VoxelFlow shifted(double delta) {
        if (!Double.isFinite(delta) || delta<0) throw new IllegalArgumentException();
        var state=motion(delta,false);
        double distance=state.distance();
        if (distance<0) distance=(distance%seconds+seconds)%seconds;
        var right=new java.util.ArrayList<Key>();
        for (var k:keys) if (k.time()>=delta)
            right.add(k.edited(k.time()-delta,k.rate(),k.restart(),k.ramp(),k.easing()));
        if (state.remaining()>0 && (right.isEmpty() || right.getFirst().time()>0)) {
            var k=state.active();
            double progress=1-(1-k.progress())*(state.remaining()/k.ramp());
            right.addFirst(new Key(0,k.rate(),false,state.remaining(),k.easing(),progress));
        }
        return new VoxelFlow(seconds,backwards,distance,(float)state.rate(),right,muted);
    }

    public static boolean available(VoxelGraphic g) {
        if (g.image()!=null) return g.image().pattern()!=null;
        var layers=g.layers();
        return layers!=null && layers.gradient()!=Axis.NONE &&
                (g.palette()!=null && g.palette().size()>1 ||
                 layers.overrides().values().stream().anyMatch(mix -> mix.blocks().size()>1));
    }

    Sample sample(VoxelGraphic g,double elapsed) {
        if (muted || !available(g)) return null;
        var pattern=g.image()!=null ? g.image().pattern() : g.layers().pattern();
        double cycles=traveled(elapsed)/seconds*(backwards ? -1 : 1);
        double phase=cycles-Math.floor(cycles);
        if (phase==0) return null;
        double angle=phase*2*Math.PI;
        return new Sample(pattern,phase,Math.sin(angle)*pattern.scale(),(1-Math.cos(angle))*pattern.scale());
    }

    record Sample(VoxelPattern pattern,double phase,double dx,double dy) {
        VoxelSurface at(VoxelClip clip,int i,int z,int cellIndex) {
            var g=clip.graphic();
            if (g.image()!=null) {
                var colors=g.image().swatches();
                boolean relief=pattern.axis()==Axis.Z;
                int index=pattern.index(i,relief ? clip.layers(i)-1 : 0,g.width(),g.height(),
                        relief ? g.depth() : 1,colors.size(),phase,dx,dy);
                return colors.get(index).block();
            }
            var slot=clip.paintSlot(i,z,false,cellIndex);
            var mix=slot==null ? null : g.layers().overrides().get(slot);
            var blocks=mix==null ? g.palette() : mix.blocks();
            if (blocks==null || blocks.size()<2) return null;
            return blocks.get(pattern.index(i,z,g.width(),g.height(),g.depth(),blocks.size(),phase,dx,dy));
        }
    }
}
