package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance.*;
import com.director.actor.path.GroundRoute;
import net.minecraft.util.math.Vec3d;
import java.util.*;

/** Convert a world-space ground search into portable controls on a single move. */
final class SequenceDetour {
    private final CrowdTraffic.Search search;
    final int move;

    SequenceDetour(SequenceTerrain.Blocked block,GroundRoute.Terrain terrain,Recipe recipe) {
        int count=(int)recipe.sequence().stream().filter(s->s.destination()!=null).count();
        move=block.completed.size()%count;
        var start=SequenceTerrain.vec(block.from);
        var goal=SequenceTerrain.vec(block.goal);
        var y0=terrain.floor(start.x,start.z,start.y,.6,1.25);
        var y1=terrain.floor(goal.x,goal.z,goal.y,1.25,4);
        if (y0.isEmpty() || y1.isEmpty()) throw new IllegalArgumentException("请检查移动起点和终点的地面及净空");
        start=new Vec3d(start.x,y0.getAsDouble(),start.z);
        goal=new Vec3d(goal.x,y1.getAsDouble(),goal.z);
        search=new CrowdTraffic().new Search(start,goal,20*block.seconds);
    }

    boolean advance(GroundRoute.Terrain terrain) {
        long start=System.nanoTime();
        for (int i=0;i<24 && !search.done();i++) {
            search.advance(1,terrain);
            if (System.nanoTime()-start>=2_000_000L) break;
        }
        return search.done();
    }

    List<Via> controls() {
        if (search.result()==null) throw new IllegalArgumentException("未找到可通行的路线，请延长移动时间或拆分步骤");
        var path=search.result().points();
        var from=path.getFirst();
        var goal=path.getLast();
        double dx=goal.x-from.x,dz=goal.z-from.z,n=Math.hypot(dx,dz);
        if (n<.001) throw new IllegalArgumentException("移动距离过短");
        var controls=new ArrayList<Via>();
        for (int i=1;i+1<path.size();i++) {
            var p=path.get(i);
            var a=p.subtract(path.get(i-1));
            var b=path.get(i+1).subtract(p);
            if (Math.abs(a.x*b.z-a.z*b.x)<1e-7 && a.x*b.x+a.z*b.z>=0) continue;
            double x=p.x-from.x,z=p.z-from.z;
            controls.add(new Via((float)((x*dx+z*dz)/(n*n)),(float)((dx*z-dz*x)/n)));
        }
        if (controls.size()>32) throw new IllegalArgumentException("绕行转折过多，请拆分移动步骤");
        return List.copyOf(controls);
    }

    static Recipe replace(Recipe r,int move,java.util.function.UnaryOperator<Destination> change) {
        var steps=new ArrayList<>(r.sequence());
        for (int i=0;i<steps.size();i++) {
            var step=steps.get(i);
            if (step.destination()==null || move--!=0) continue;
            var dest=change.apply(step.destination());
            steps.set(i,Step.move(dest,step.hold(),step.transition()));
            return new Recipe(r.preset(),r.amplitude(),r.repeats(),r.mirror(),r.seed(),r.fadeIn(),r.fadeOut(),steps,r.clock());
        }
        throw new IllegalArgumentException("找不到要绕行的移动步骤");
    }
}
