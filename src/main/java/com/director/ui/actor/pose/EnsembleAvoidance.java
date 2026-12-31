package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance.*;
import com.director.actor.animation.pack.EnsembleTemplate;
import com.director.actor.animation.pack.EnsembleTemplate.*;
import com.director.ui.actor.pose.CrowdTraffic.*;
import net.minecraft.util.math.Vec3d;
import java.util.*;

/** Bounded draft-only search. The winning candidate still needs a fresh terrain and timeline check. */
final class EnsembleAvoidance {
    record Conflict(int first,int second,Contact contact) {}
    record Adjustment(int index,float seconds,float dx,float dz,int move,float lateral) {}
    record Fix(List<Adjustment> changes,EnsembleTemplate template) {
        float seconds() { return changes.getFirst().seconds(); }
        float dx() { return changes.getFirst().dx(); }
    }

    static List<Conflict> conflicts(List<Reservation> cast) {
        var hits=new ArrayList<Conflict>();
        for (int i=0;i<cast.size();i++) for (int j=0;j<i;j++) {
            var hit=CrowdTraffic.contact(cast.get(j),cast.get(i));
            if (hit!=null) hits.add(new Conflict(j,i,hit));
        }
        hits.sort(Comparator.comparingDouble(c->c.contact.time()));
        return List.copyOf(hits);
    }

    private static Reservation shift(Reservation old,float delay,Vec3d offset,float end) {
        var keys=new ArrayList<Key>();
        float start=old.keys().getFirst().time();
        keys.add(new Key(start,old.keys().getFirst().point().add(offset),0));
        for (var key:old.keys()) {
            float t=key.time()+delay;
            if (t>keys.getLast().time()) keys.add(new Key(t,key.point().add(offset),0));
        }
        if (keys.getLast().time()<end) keys.add(new Key(end,keys.getLast().point(),0));
        return new Reservation(keys,old.size());
    }

    static Fix suggest(EnsembleTemplate template,List<Reservation> cast,float heading) {
        return suggest(template,cast,heading,candidate->true);
    }

    static Fix suggest(EnsembleTemplate template,List<Reservation> cast,float heading,
                       java.util.function.Predicate<EnsembleTemplate> valid) {
        for (var fix:options(template,cast,heading,false)) if (valid.test(fix.template)) return fix;
        return null;
    }

    private record Window(int move,float start,float end) {}

    private static List<Window> windows(Role role,float origin) {
        var result=new ArrayList<Window>();
        if (!role.recipe().hasMoves()) return result;
        int count=(int)role.recipe().sequence().stream().filter(s->s.destination()!=null).count();
        float start=origin+role.delay();
        role.recipe().forEachMove((s,t)->result.add(new Window(result.size()%count,
                start+role.recipe().mapped(t)/role.speed(),start+role.recipe().mapped(s.endAt(t))/role.speed())));
        return result;
    }

    static EnsembleTemplate bend(EnsembleTemplate template,int index,int move,float lateral) {
        return changePath(template,index,move,d->new Destination(d.relative(),d.x(),d.y(),d.z(),
                d.faceTravel(),d.turnSeconds(),d.ground(),lateral));
    }

    static EnsembleTemplate changePath(EnsembleTemplate template,int index,int move,
                                       java.util.function.UnaryOperator<Destination> change) {
        var roles=new ArrayList<>(template.roles());
        var role=roles.get(index);
        var recipe=SequenceDetour.replace(role.recipe(),move,change);
        roles.set(index,new Role(role.name(),recipe,role.speed(),role.delay(),role.gaze(),role.link()));
        return new EnsembleTemplate(roles,template.formation());
    }

    static List<Fix> blocked(EnsembleTemplate template,int index,int completed) {
        if (index<0 || index>=template.roles().size()) return List.of();
        var windows=windows(template.roles().get(index),0);
        if (completed>=windows.size()) return List.of();
        int move=windows.get(completed).move();
        var fixes=new ArrayList<Fix>();
        for (float side:new float[]{1,-1,2,-2,3,-3,4,-4,6,-6,8,-8}) {
            var next=bend(template,index,move,side);
            if (!next.equals(template)) fixes.add(new Fix(List.of(new Adjustment(index,0,0,0,move,side)),next));
        }
        return fixes;
    }

    // Approximate a bend for the cheap collision pass only. Re-project actual terrain before showing a fix.
    private static Reservation curved(Reservation old,List<Window> windows,int move,float lateral) {
        var keys=new ArrayList<Key>();
        int k=0;
        for (var w:windows) {
            if (w.move!=move) continue;
            while (k<old.keys().size() && old.keys().get(k).time()<=w.start) keys.add(old.keys().get(k++));
            if (keys.isEmpty()) return null;
            while (k<old.keys().size() && old.keys().get(k).time()<w.end) k++;
            if (k>=old.keys().size()) return null;
            var from=keys.getLast().point();
            var to=old.keys().get(k).point();
            var d=to.subtract(from);
            double n=Math.hypot(d.x,d.z);
            if (n<.001) return null;
            var mid=from.lerp(to,.5).add(-d.z*lateral/n,0,d.x*lateral/n);
            if (2*from.distanceTo(mid)>20*(w.end-w.start)+.001) return null;
            keys.add(new Key(w.start+(w.end-w.start)/2,mid,0));
        }
        keys.addAll(old.keys().subList(k,old.keys().size()));
        return new Reservation(keys,old.size());
    }

    private final List<Fix> results=new ArrayList<>();
    private int budget;
    private final float heading;
    private final boolean keepTiming;

    private EnsembleAvoidance(float heading,boolean keepTiming,int keys) {
        this.heading=heading;
        this.keepTiming=keepTiming;
        budget=Math.min(768,Math.max(96,400000/Math.max(1,keys)));
    }

    static List<Fix> options(EnsembleTemplate template,List<Reservation> cast,float heading,boolean keepTiming) {
        int keys=cast.stream().mapToInt(r->r.keys().size()).sum();
        if (keys>4096 || template.formation()==null || cast.size()!=template.roles().size()) return List.of();
        var search=new EnsembleAvoidance(heading,keepTiming,keys);
        search.solve(template,cast,List.of());
        return List.copyOf(search.results);
    }

    private boolean done() { return budget<=0 || results.size()>=8; }

    private void tryChange(List<Reservation> cast,Reservation moved,Adjustment change,List<Adjustment> prior,
                           java.util.function.Supplier<EnsembleTemplate> candidate) {
        budget--;
        var next=new ArrayList<>(cast);
        float end=cast.getFirst().keys().getLast().time()+Math.max(0,change.seconds);
        for (int i=0;i<cast.size();i++) {
            if (i==change.index) continue;
            var other=cast.get(i);
            if (change.seconds>0) other=shift(other,0,Vec3d.ZERO,end);
            if (CrowdTraffic.overlap(moved,other)) return;
            next.set(i,other);
        }
        next.set(change.index,moved);
        var changes=new ArrayList<>(prior);
        changes.add(change);
        solve(candidate.get(),next,List.copyOf(changes));
    }

    private void solve(EnsembleTemplate template,List<Reservation> cast,List<Adjustment> prior) {
        var hits=conflicts(cast);
        if (hits.isEmpty()) {
            if (!prior.isEmpty()) results.add(new Fix(prior,template));
            return;
        }
        var first=hits.getFirst();
        var choices=List.of(first.second,first.first);
        float end=cast.getFirst().keys().getLast().time();
        if (!keepTiming) for (int step=1;step<=16;step++) for (var i:choices) {
            var role=template.roles().get(i);
            if (!role.recipe().hasMoves() || role.link()!=null
                    || template.roles().stream().anyMatch(r->r.link()!=null && r.link().leader()==i)) continue;
            for (float delta:new float[]{step*.25f,-step*.25f}) {
                if (done()) return;
                float t=role.delay()+delta;
                if (t<0 || t>60) continue;
                var moved=shift(cast.get(i),delta,Vec3d.ZERO,end+Math.max(0,delta));
                tryChange(cast,moved,new Adjustment(i,delta,0,0,-1,0),prior,()->{
                    var roles=new ArrayList<>(template.roles());
                    roles.set(i,new Role(role.name(),role.recipe(),role.speed(),t,role.gaze()));
                    return new EnsembleTemplate(roles,template.formation());
                });
            }
        }
        for (var i:choices) {
            var old=cast.get(i);
            var windows=windows(template.roles().get(i),old.keys().getFirst().time());
            for (var w:windows) {
                if (first.contact.time()<w.start || first.contact.time()>w.end) continue;
                var dest=template.roles().get(i).recipe().sequence().stream().map(Step::destination)
                        .filter(Objects::nonNull).skip(w.move).findFirst().orElseThrow();
                if (dest.via()!=null) continue;
                for (int step=1;step<=12;step++) for (float side:new float[]{step*.5f,-step*.5f}) {
                    if (done()) return;
                    var moved=curved(old,windows,w.move,side);
                    if (moved!=null) tryChange(cast,moved,new Adjustment(i,0,0,0,w.move,side),prior,
                            ()->bend(template,i,w.move,side));
                }
            }
        }
        if (keepTiming) return;
        var f=template.formation();
        var slots=EnsembleLayoutEditor.convert(f,cast.size());
        double angle=Math.toRadians(heading),sin=Math.sin(angle),cos=Math.cos(angle);
        for (int step=1;step<=8;step++) for (var i:choices) for (int direction=0;direction<4;direction++) {
            if (done()) return;
            float distance=(direction%2==0?1:-1)*step*.5f;
            float dx=direction<2?distance:0,dz=direction>=2?distance:0;
            var slot=slots.get(i);
            if (Math.abs(slot.x()+dx)>128 || Math.abs(slot.z()+dz)>128) continue;
            var moved=shift(cast.get(i),0,new Vec3d(dx*cos-dz*sin,0,dx*sin+dz*cos),end);
            tryChange(cast,moved,new Adjustment(i,0,dx,dz,-1,0),prior,()->{
                var offsets=new ArrayList<>(slots);
                offsets.set(i,new Offset(slot.x()+dx,slot.z()+dz,slot.yaw()));
                var layout=new Formation(Shape.CUSTOM,f.spacing(),f.yaw(),false,offsets,f.terrain());
                return new EnsembleTemplate(template.roles(),layout);
            });
        }
    }
}
