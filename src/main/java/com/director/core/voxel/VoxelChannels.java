package com.director.core.voxel;

import com.director.timeline.model.TimelineInterpolation;
import static com.director.timeline.model.TimelineInterpolation.*;

/** An absent curve skips this key on that channel. A null mode uses the key default. */
public record VoxelChannels(Curve position, Curve rotation, Curve scale) {
    public static final Curve DEFAULT=new Curve(null,0,1);
    public static final VoxelChannels ALL=new VoxelChannels(DEFAULT,DEFAULT,DEFAULT);

    public VoxelChannels {
        if (position==null && rotation==null && scale==null) throw new IllegalArgumentException();
    }

    public Curve get(int index) {
        return switch(index) {
            case 0 -> position;
            case 1 -> rotation;
            case 2 -> scale;
            default -> throw new IllegalArgumentException();
        };
    }

    public VoxelChannels with(int index,Curve curve) {
        return new VoxelChannels(index==0 ? curve : position,index==1 ? curve : rotation,index==2 ? curve : scale);
    }

    public record Curve(TimelineInterpolation mode,double start,double end) {
        public Curve {
            if (!(start>=0 && start<end && end<=1)) throw new IllegalArgumentException();
        }
        public TimelineInterpolation effective(TimelineInterpolation fallback) {
            return mode==null ? fallback : mode;
        }
        double fraction(double t,TimelineInterpolation fallback) {
            if (t<=0 || t>=1) return Math.clamp(t,0,1);
            return switch(effective(fallback)) {
                case LINEAR -> t;
                case STEP -> 0;
                case SMOOTH -> difference(start,start+t*(end-start),t)/difference(start,end,1);
            };
        }
        // Factor out the common segment length in the smoothstep difference.
        private static double difference(double a,double b,double fraction) {
            return fraction*(2*a*(1-a)+2*b*(1-b)+a*(1-b)+b*(1-a));
        }
    }

    /** Transfer a cut segment's remaining easing to the right-hand boundary key. */
    public static void split(VoxelClip left,VoxelClip right,float time,VoxelGraphic.Pose boundary) {
        var at=(VoxelKeyframe)right.findKeyframeAt(time,0);
        for (int axis=0;axis<3;axis++) {
            VoxelKeyframe previous=null;
            float end=left.getEndTime();
            for (var item:left.getClipKeyframes()) {
                var k=(VoxelKeyframe)item;
                if (k.channels().get(axis)==null) continue;
                if (k.getTime()>=time) { end=k.getTime(); break; }
                previous=k;
            }
            if (previous==null || end==time) continue;
            var curve=previous.channels().get(axis);
            var mode=curve.effective(previous.getInterpolation());
            if (mode==LINEAR) continue;
            double t=((double)time-previous.getTime())/((double)end-previous.getTime());
            double cut=curve.start+t*(curve.end-curve.start);
            if (mode==SMOOTH)
                previous.setChannels(previous.channels().with(axis,new Curve(curve.mode,curve.start,cut)));
            if (at==null) {
                at=new VoxelKeyframe(time,boundary);
                right.addKeyframe(at);
            }
            at.setValue(boundary);
            at.setChannels(at.channels().with(axis,new Curve(mode,mode==STEP ? 0 : cut,curve.end)));
        }
    }
}
