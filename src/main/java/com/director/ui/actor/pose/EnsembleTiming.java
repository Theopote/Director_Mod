package com.director.ui.actor.pose;

import com.director.actor.animation.pack.EnsembleTemplate;
import com.director.actor.animation.pack.EnsembleTemplate.Point;
import com.director.actor.animation.pack.EnsembleTemplate.Role;
import java.util.ArrayList;
import java.util.List;

/** The two marker positions are actual scene times, including per-role playback rates. */
final class EnsembleTiming {
    record Edge(int leader,int follower,float trigger,float response,int number,float offset) {}

    static List<Edge> edges(List<Role> roles) {
        var edges=new ArrayList<Edge>();
        for (int i=0;i<roles.size();i++) {
            var target=roles.get(i);
            var link=target.link();
            if (link==null) continue;
            var source=roles.get(link.leader());
            for (int n=1;n<=(link.second()==null?1:2);n++) {
                var point=n==1?link.first():link.second();
                float trigger=source.delay()+point.trigger(source)/source.speed();
                float response=target.delay()+point.local(target)/target.speed();
                edges.add(new Edge(link.leader(),i,trigger,response,n,point.offset()));
            }
        }
        return edges;
    }

    // Work from the mouse-down snapshot. Reject the entire change if any downstream cue overflows.
    static List<Role> move(List<Role> original,int index,boolean marker,float delta) {
        return move(original,index,marker?1:0,delta);
    }

    static List<Role> move(List<Role> original,int index,int marker,float delta) {
        var role=original.get(index);
        var copy=new ArrayList<>(original);
        if (marker!=0) {
            var link=role.link();
            var p=marker==1?link.first():link.second();
            float offset=Math.round((p.offset()+delta)*100)/100f;
            var moved=new Point(p.cue(),p.progress(),p.response(),p.phase(),offset);
            copy.set(index,role.linked(marker==1?link.withPoints(moved,link.second()):link.withPoints(link.first(),moved)));
        } else {
            float delay=EnsemblePanel.draggedDelay(role.delay(),delta);
            copy.set(index,new Role(role.name(),role.recipe(),role.speed(),delay,role.gaze()));
        }
        return new EnsembleTemplate(copy).roles();
    }
}
