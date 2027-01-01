package com.director.ui.actor.pose;

import com.director.actor.path.ActorCollisionDimensions;
import com.director.actor.path.GroundRoute;
import net.minecraft.util.math.Vec3d;

import java.util.*;

/** Deterministic planning for one cast. Entrance and exit have disjoint time windows. */
final class CrowdTraffic {
    record Key(float time,Vec3d point,float yaw) {}
    record Reservation(List<Key> keys,ActorCollisionDimensions size) {}
    private final List<Reservation> incoming=new ArrayList<>(),outgoing=new ArrayList<>();
    private int remaining=4096;

    boolean reserve(boolean entering,List<Key> keys,float start,float end,ActorCollisionDimensions size) {
        var path=new ArrayList<Key>();
        if (keys.getFirst().time()>start) path.add(new Key(start,keys.getFirst().point(),0));
        path.addAll(keys);
        if (keys.getLast().time()<end) path.add(new Key(end,keys.getLast().point(),0));
        var next=new Reservation(path,size);
        var others=entering?incoming:outgoing;
        for (var other:others) if (overlap(next,other)) return false;
        others.add(next);
        return true;
    }

    private static Vec3d at(Key a,Key b,float t) {
        float span=b.time-a.time;
        if (!Float.isFinite(span) || span<=1e-6f) return a.point;
        return a.point.lerp(b.point,Math.clamp((double)(t-a.time)/span,0.0,1.0));
    }

    // Relative displacement is linear between any two consecutive keys of either actor.
    static boolean overlap(Reservation a,Reservation b) { return contact(a,b)!=null; }

    record Contact(float time,Vec3d position) {}
    static Contact contact(Reservation a,Reservation b) {
        double half=(a.size.width()+b.size.width())*.5+.025;
        int i=1,j=1;
        while (i<a.keys.size() && j<b.keys.size()) {
            var a0=a.keys.get(i-1); var a1=a.keys.get(i);
            var b0=b.keys.get(j-1); var b1=b.keys.get(j);
            float lo=Math.max(a0.time,b0.time),hi=Math.min(a1.time,b1.time);
            if (hi>=lo) {
                var p=at(a0,a1,lo).subtract(at(b0,b1,lo));
                var q=at(a0,a1,hi).subtract(at(b0,b1,hi));
                // Swept AABB slab intersection, including stationary turns and waiting.
                double left=0,right=1;
                for (int axis=0;axis<3;axis++) {
                    double x=axis==0?p.x:axis==1?p.y:p.z;
                    double v=(axis==0?q.x:axis==1?q.y:q.z)-x;
                    double min=axis==1?-a.size.height():-half;
                    double max=axis==1?b.size.height():half;
                    if (Math.abs(v)<1e-9) {
                        if (x<=min || x>=max) { left=2; break; }
                    } else {
                        double u=(min-x)/v,w=(max-x)/v;
                        left=Math.max(left,Math.min(u,w));
                        right=Math.min(right,Math.max(u,w));
                    }
                }
                if (left<=right) {
                    float t=(float)(lo+(hi-lo)*left);
                    return new Contact(t,at(a0,a1,t).lerp(at(b0,b1,t),.5));
                }
            }
            if (a1.time<=b1.time) i++;
            if (b1.time<=a1.time) j++;
        }
        return null;
    }

    private record Cell(int x,int z,double y) {}
    private record Node(Cell cell,Vec3d point,Node parent,double distance,double score,int order) {}

    // Half-block lattice keeps fractional floor heights and uses the actual actor clearance.
    // Both limits are shared by all retries within their respective scope.
    GroundRoute detour(Vec3d start,Vec3d goal,GroundRoute.Terrain terrain,double limit) {
        var search=new Search(start,goal,limit);
        search.advance(Integer.MAX_VALUE,terrain);
        return search.result;
    }

    final class Search {
        private final PriorityQueue<Node> open=new PriorityQueue<>(Comparator.comparingDouble(Node::score).thenComparingInt(Node::order));
        private final Map<Cell,Double> best=new HashMap<>();
        private final Vec3d start,goal;
        private final double limit;
        private int order,expanded;
        private GroundRoute result;

        Search(Vec3d start,Vec3d goal,double limit) {
            this.start=start;
            this.goal=goal;
            this.limit=limit;
            var first=new Cell(0,0,start.y);
            open.add(new Node(first,start,null,0,0,0));
            best.put(first,0d);
        }

        boolean done() { return result!=null || open.isEmpty() || expanded>=768 || remaining<=0; }
        GroundRoute result() { return result; }

        void advance(int steps,GroundRoute.Terrain terrain) {
            if (done()) return;
            while (!open.isEmpty() && expanded<768 && remaining>0 && steps-->0) {
                var n=open.remove();
                if (n.distance>best.get(n.cell)) continue;
                remaining--;
                expanded++;
                if (Math.hypot(n.point.x-goal.x,n.point.z-goal.z)<=.72) {
                    var curve=new ArrayList<Vec3d>();
                    curve.add(goal);
                    for (var step=n;step!=null;step=step.parent) curve.add(step.point);
                    var route=GroundRoute.compile(curve.reversed(),terrain);
                    if (usable(route,start,goal) && route.length()<=limit) { result=route; return; }
                }
                for (int dx=-1;dx<=1;dx++) for (int dz=-1;dz<=1;dz++) {
                    if (dx==0 && dz==0) continue;
                    int ix=n.cell.x+dx,iz=n.cell.z+dz;
                    double x=start.x+ix*.5,z=start.z+iz*.5;
                    double distance=n.distance+.5*Math.hypot(dx,dz);
                    double h=Math.hypot(x-goal.x,z-goal.z);
                    if (distance+h>limit || distance>=best.getOrDefault(new Cell(ix,iz,n.point.y),Double.POSITIVE_INFINITY)) continue;
                    var floor=terrain.floor(x,z,n.point.y,.6,1.25);
                    if (floor.isEmpty()) continue;
                    var cell=new Cell(ix,iz,floor.getAsDouble());
                    if (distance>=best.getOrDefault(cell,Double.POSITIVE_INFINITY)) continue;
                    var point=new Vec3d(x,cell.y,z);
                    var edge=GroundRoute.compile(List.of(n.point,point),terrain);
                    if (!usable(edge,n.point,point)) continue;
                    best.put(cell,distance);
                    open.add(new Node(cell,point,n,distance,distance+1.15*h,++order));
                }
            }
        }
    }

    static boolean usable(GroundRoute path,Vec3d a,Vec3d b) {
        return path!=null && path.valid() && path.warning().isEmpty()
                && Math.abs(path.points().getFirst().y-a.y)<=.001
                && Math.abs(path.points().getLast().y-b.y)<=.001;
    }
}
