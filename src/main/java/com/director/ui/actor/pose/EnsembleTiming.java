package com.director.ui.actor.pose;

import com.director.actor.animation.pack.EnsembleTemplate;
import com.director.actor.animation.pack.EnsembleTemplate.Link;
import com.director.actor.animation.pack.EnsembleTemplate.Role;
import java.util.ArrayList;
import java.util.List;

/** The two marker positions are actual scene times, including per-role playback rates. */
final class EnsembleTiming {
    record Edge(int leader,int follower,float trigger,float response) {}

    static List<Edge> edges(List<Role> roles) {
        var edges=new ArrayList<Edge>();
        for (int i=0;i<roles.size();i++) {
            var target=roles.get(i);
            var link=target.link();
            if (link==null) continue;
            var source=roles.get(link.leader());
            float trigger=source.delay()+source.recipe().cueTime(link.cue(),link.progress())/source.speed();
            float response=target.delay()+target.recipe().cueTime(link.response(),link.phase())/target.speed();
            edges.add(new Edge(link.leader(),i,trigger,response));
        }
        return edges;
    }

    // Work from the mouse-down snapshot. Reject the entire change if any downstream cue overflows.
    static List<Role> move(List<Role> original,int index,boolean marker,float delta) {
        var role=original.get(index);
        var copy=new ArrayList<>(original);
        if (marker) {
            var link=role.link();
            float offset=Math.round((link.offset()+delta)*100)/100f;
            copy.set(index,role.linked(new Link(link.leader(),link.cue(),link.progress(),
                    link.response(),link.phase(),offset)));
        } else {
            float delay=EnsemblePanel.draggedDelay(role.delay(),delta);
            copy.set(index,new Role(role.name(),role.recipe(),role.speed(),delay,role.gaze()));
        }
        return new EnsembleTemplate(copy).roles();
    }
}
