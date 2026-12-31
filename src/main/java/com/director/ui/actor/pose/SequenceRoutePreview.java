package com.director.ui.actor.pose;

import com.director.timeline.model.TimelineModel;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import java.util.ArrayList;
import java.util.List;

/** A one-panel-pass overlay, with no temporary actors or timeline edits. */
public final class SequenceRoutePreview {
    public record Line(List<Vec3d> points,boolean blocked,int role,boolean mark) {
        Line(List<Vec3d> points,boolean blocked) { this(points,blocked,-1,false); }
    }
    private record Frame(TimelineModel owner,List<Line> lines,long created) {}
    private static volatile Frame frame;
    private SequenceRoutePreview() {}

    public static void clear() { frame=null; }

    public static List<Line> lines(TimelineModel model) {
        var current=frame;
        return current!=null && current.owner==model && System.nanoTime()-current.created<500_000_000L
                ?current.lines:List.of();
    }

    static void publish(TimelineModel model,List<Line> lines) {
        frame=new Frame(model,List.copyOf(lines),System.nanoTime());
    }

    static List<Vec3d> raised(List<Vector3f> points) {
        return points.stream().map(v->SequenceTerrain.vec(v).add(0,.09,0)).toList();
    }

    static void show(TimelineModel model,List<SequenceRoutes.Segment> routes,SequenceTerrain.Blocked failure) {
        var lines=new ArrayList<Line>();
        for (var route:routes) lines.add(new Line(raised(route.points()),false));
        if (failure!=null) {
            var prefix=raised(failure.reachable);
            if (prefix.size()>1) lines.add(new Line(prefix,false));
            lines.add(new Line(List.of(prefix.getLast(),SequenceTerrain.vec(failure.goal).add(0,.09,0)),true));
        }
        publish(model,lines);
    }
}
