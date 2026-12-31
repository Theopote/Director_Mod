package com.director.ui.actor.pose;

import com.director.actor.animation.pack.EnsembleTemplate;
import com.director.actor.animation.pack.EnsembleTemplate.*;
import com.director.ui.actor.pose.CrowdTraffic.*;
import net.minecraft.util.math.Vec3d;
import java.util.*;

/** Bounded draft-only search. The winning candidate still needs a fresh terrain and timeline check. */
final class EnsembleAvoidance {
    record Conflict(int first,int second,Contact contact) {}
    record Fix(int index,float seconds,float dx,float dz,EnsembleTemplate template) {}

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

    private static boolean clear(List<Reservation> cast,int index,float delay,Vec3d offset) {
        float end=cast.getFirst().keys().getLast().time()+Math.max(0,delay);
        var moved=shift(cast.get(index),delay,offset,end);
        for (int i=0;i<cast.size();i++) if (i!=index) {
            var other=cast.get(i);
            if (delay>0) other=shift(other,0,Vec3d.ZERO,end);
            if (CrowdTraffic.overlap(moved,other)) return false;
        }
        return true;
    }

    static Fix suggest(EnsembleTemplate template,List<Reservation> cast,float heading) {
        return suggest(template,cast,heading,candidate->true);
    }

    static Fix suggest(EnsembleTemplate template,List<Reservation> cast,float heading,
                       java.util.function.Predicate<EnsembleTemplate> valid) {
        int remaining=6;
        var hits=conflicts(cast);
        if (hits.isEmpty() || cast.stream().mapToInt(r->r.keys().size()).sum()>4096) return null;
        var first=hits.getFirst();
        var choices=List.of(first.second,first.first).stream()
                .filter(i->hits.stream().allMatch(h->h.first==i || h.second==i)).toList();
        for (int step=1;step<=16;step++) for (var i:choices) {
            var role=template.roles().get(i);
            if (!role.recipe().hasMoves()) continue;
            for (float delta:new float[]{step*.25f,-step*.25f}) {
                float t=role.delay()+delta;
                if (t<0 || t>60 || !clear(cast,i,delta,Vec3d.ZERO)) continue;
                var roles=new ArrayList<>(template.roles());
                roles.set(i,new Role(role.name(),role.recipe(),role.speed(),t,role.gaze()));
                var candidate=new EnsembleTemplate(roles,template.formation());
                if (valid.test(candidate)) return new Fix(i,delta,0,0,candidate);
                if (--remaining==0) return null;
            }
        }
        var f=template.formation();
        var slots=EnsembleLayoutEditor.convert(f,cast.size());
        double angle=Math.toRadians(heading),sin=Math.sin(angle),cos=Math.cos(angle);
        for (int step=1;step<=8;step++) for (var i:choices) for (int direction=0;direction<4;direction++) {
            float distance=(direction%2==0?1:-1)*step*.5f;
            float dx=direction<2?distance:0,dz=direction>=2?distance:0;
            var slot=slots.get(i);
            if (Math.abs(slot.x()+dx)>128 || Math.abs(slot.z()+dz)>128) continue;
            if (!clear(cast,i,0,new Vec3d(dx*cos-dz*sin,0,dx*sin+dz*cos))) continue;
            var moved=new ArrayList<>(slots);
            moved.set(i,new Offset(slot.x()+dx,slot.z()+dz,slot.yaw()));
            var layout=new Formation(Shape.CUSTOM,f.spacing(),f.yaw(),false,moved,f.terrain());
            var candidate=new EnsembleTemplate(template.roles(),layout);
            if (valid.test(candidate)) return new Fix(i,0,dx,dz,candidate);
            if (--remaining==0) return null;
        }
        return null;
    }
}
