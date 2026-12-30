package com.director.core.voxel;

import java.util.*;
import static com.director.core.voxel.VoxelEffects.Morph;
import static com.director.core.voxel.VoxelGraphic.Material;

/** A transition belongs to the outgoing clip. Resolve adjacency on demand after timeline edits. */
public final class VoxelMorph {
    private VoxelMorph() {}

    private static VoxelClip neighbor(VoxelClip clip, boolean forward) {
        var track = clip.getParentTrack();
        if (track == null || clip.hidden()) return null;
        float cut = forward ? clip.getEndTime() : clip.getStartTime();
        VoxelClip found = null;
        for (var item : track.getClips()) {
            if (item == clip || !(item instanceof VoxelClip candidate) || candidate.hidden()) continue;
            if (candidate.getStartTime()<cut && candidate.getEndTime()>cut) return null;
            if ((forward ? candidate.getStartTime() : candidate.getEndTime()) != cut) continue;
            if (found != null) return null;
            found = candidate;
        }
        return found;
    }

    public static VoxelClip adjacent(VoxelClip clip) {
        var next = neighbor(clip,true);
        return next != null && neighbor(next,false)==clip ? next : null;
    }

    public static VoxelClip target(VoxelClip clip) {
        return clip.effects().morph()==Morph.OFF ? null : adjacent(clip);
    }

    public static boolean incoming(VoxelClip clip) {
        var previous = neighbor(clip,false);
        return previous != null && target(previous)==clip;
    }

    public static boolean active(VoxelClip clip,float time) {
        return time>=clip.getStartTime() && time<=clip.getEndTime()
                && time>=clip.getEndTime()-clip.effects().seconds() && target(clip)!=null;
    }

    public record Point(double x,double y,double z) {
        double distance(Point p) {
            double dx=x-p.x,dy=y-p.y,dz=z-p.z;
            return dx*dx+dy*dy+dz*dz;
        }
    }
    public record Cell(Point center, VoxelSurface front, VoxelSurface side, VoxelSurface back) {}
    public record Pair(Cell from,Cell to) {}
    public record Plan(VoxelGraphic source,VoxelGraphic target,Morph mode,List<Pair> pairs) {}
    public record Block(Cell surface,double x,double y,double z,double size) {}
    public record Frame(VoxelGraphic.Pose pose,List<Block> blocks) {}

    private static LinkedHashMap<Point,Cell> cells(VoxelClip clip) {
        var cells = new LinkedHashMap<Point,Cell>();
        var g = clip.graphic();
        if (g.structure()!=null) {
            for (var c:g.structure().cells()) {
                var point = new Point(g.offsetX()+c.x()+.5,g.offsetY()+c.y()+.5,c.z()+.5+g.offsetZ());
                var state = g.structure().palette().get(c.material());
                cells.put(point,new Cell(point,state,state,state));
            }
            return cells;
        }
        for (int i=clip.nextCell(0);i>=0;i=clip.nextCell(i+1)) {
            VoxelSurface solid = g.palette()!=null ? g.fill(i) : g.image()!=null ? clip.pixel(i) : clip.isBorder(i) ? g.finish().edge() : null;
            for (int z=0;z<clip.layers(i);z++) {
                var center = new Point(g.offsetX()+i%g.width()+.5, g.offsetY()+g.height()-i/g.width()-.5,
                        z+.5+g.offsetZ());
                if (g.layers()!=null) solid = clip.layerMaterial(i,z);
                cells.put(center,solid==null ? new Cell(center,g.material(),g.finish().side(),g.finish().back())
                        : new Cell(center,solid,solid,solid));
            }
        }
        return cells;
    }

    static Plan plan(VoxelClip source,VoxelClip target,Morph mode) {
        var remaining = cells(target);
        var pairs = new ArrayList<Pair>();
        var unmatched = new ArrayList<Cell>();
        for (var cell : cells(source).values()) {
            var same = remaining.remove(cell.center);
            if (same!=null) pairs.add(new Pair(cell,same));
            else unmatched.add(cell);
        }
        var available = new ArrayList<>(remaining.values());
        var index = mode==Morph.REBUILD || unmatched.isEmpty()
                ? null : new VoxelIndex(available);
        for (var cell : unmatched) {
            int best = index==null ? -1 : index.take(cell.center);
            pairs.add(new Pair(cell,best<0 ? null : available.set(best,null)));
        }
        for (var cell : available) if (cell!=null) pairs.add(new Pair(null,cell));
        return new Plan(source.graphic(),target.graphic(),mode,List.copyOf(pairs));
    }

    public static Frame sample(VoxelClip clip,float time) {
        return sample(clip,time,clip.effects());
    }

    public static Frame sample(VoxelClip clip,float time,VoxelEffects effects) {
        if (effects.morph()==Morph.OFF || time<clip.getStartTime() || time>clip.getEndTime()
                || time<clip.getEndTime()-effects.seconds()) return null;
        var next = adjacent(clip);
        if (next==null) return null;
        double start = Math.max(clip.getStartTime(),(double)clip.getEndTime()-effects.seconds());
        double t = Math.clamp((time-start)/(clip.getEndTime()-start),0,1);
        t = t*t*(3-2*t);
        var pose = clip.sample(time).interpolate(next.sample(next.getStartTime()),t);
        var sourcePaint = effects.paintAt(clip,time);
        var targetPaint = next.effects().paintAt(next,next.getStartTime());
        return clip.morphFrame(next,t,pose,effects.morph(),sourcePaint,targetPaint);
    }

    static Frame interpolate(Plan plan,double t,VoxelGraphic.Pose pose,
                                     VoxelPaint.Frame source,VoxelPaint.Frame target) {
        var blocks = new ArrayList<Block>(plan.pairs.size());
        for (var pair : plan.pairs) {
            if (pair.from==null || pair.to==null) {
                var cell = pair.from==null ? pair.to : pair.from;
                var paint = pair.from==null ? target : source;
                if (paint!=null) cell = paint.apply(cell);
                double scale = pair.from==null ? t : 1-t;
                if (scale>0) blocks.add(new Block(cell,cell.center.x,cell.center.y,cell.center.z,scale));
                continue;
            }
            var a = pair.from.center;
            var b = pair.to.center;
            double lift = plan.mode==Morph.ARC ? Math.sqrt(a.distance(b))*t*(1-t) : 0;
            var cell = t<.5 ? pair.from : pair.to;
            var paint = t<.5 ? source : target;
            blocks.add(new Block(paint==null ? cell : paint.apply(cell), a.x+(b.x-a.x)*t,
                    a.y+(b.y-a.y)*t+lift,a.z+(b.z-a.z)*t,1));
        }
        return new Frame(pose,Collections.unmodifiableList(blocks));
    }
}
