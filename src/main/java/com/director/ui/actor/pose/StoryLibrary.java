package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance;
import com.director.actor.animation.ActorPerformance.*;
import com.director.actor.animation.pack.EnsembleTemplate;
import com.director.actor.animation.pack.EnsembleTemplate.*;
import java.util.List;
import java.util.function.Function;
import static com.director.actor.animation.ActorPerformance.*;

/** Ready-to-edit scenes built only from ordinary portable steps and role assignments. */
final class StoryLibrary {
    enum Theme { MEETING, WORK, ADVENTURE, CELEBRATION, ACTION }
    record Story(String key,Theme theme,String code) {}
    private final Function<String,String> tr;
    StoryLibrary(Function<String,String> tr) { this.tr=tr; }

    private static Step act(String id) { return new Step(id); }
    private static Step beat(String id,float speed,float hold) { return new Step(id,speed,1,hold,.18f); }
    private static Step breath(float seconds) {
        return new Step("breathe",act("breathe").duration()/seconds,.25f,0,.1f);
    }
    private static Step waitFor(float seconds) { return Step.pause(seconds,.1f); }
    private static Step walk(float x,float z,float seconds) {
        return Step.move(new Destination(true,x,0,z,true,.28f),seconds,.15f);
    }
    private static Recipe recipe(ActorPerformance base,Step... steps) {
        return new Recipe(base,1,1,false,0,.15f,.25f,List.of(steps));
    }
    private static Story solo(String key,Theme theme,Recipe recipe) {
        return new Story(key,theme,new SoloTemplate(recipe,1).encode());
    }
    private Role role(String key,Recipe recipe,float delay,int gaze) {
        return new Role(tr.apply("role_"+key),recipe,1,delay,gaze);
    }
    private Role answer(String name,Recipe response,int step,float progress,float offset,int gaze) {
        return role(name,response,0,gaze).linked(new Link(0,step,progress,0,0,offset));
    }
    private static Story scene(String key,Theme theme,Formation formation,Role... roles) {
        return new Story(key,theme,new EnsembleTemplate(List.of(roles),formation).encode());
    }
    private static Formation line(float gap,boolean inward) { return new Formation(Shape.LINE,gap,0,inward); }

    List<Story> stories() {
        var arrival=recipe(GREETING,walk(0,3,1.6f),act("look_around"),beat("wave",1.1f,.2f),act("nod"));
        var labor=recipe(LABOR,act("inspect"),beat("hammer",1.15f,.1f),act("hammer"),breath(1.25f),act("wipe_brow"));
        var clue=recipe(REACT,walk(0,2,1.3f),act("inspect"),act("startle"),beat("point",1,.55f),act("beckon"));
        var encore=recipe(CELEBRATION,act("wave"),beat("bow",.85f,0),breath(1.1f),act("cheer"));
        var lookout=recipe(SENTRY,walk(0,3,1.75f),act("look_around"),act("startle"),beat("halt",1,.5f),act("salute"));
        var leader=recipe(BRIEFING,act("point"),act("explain"),waitFor(.25f),act("nod"));
        var presenter=recipe(CELEBRATION,act("welcome"),breath(1.35f),act("wave"),act("bow"));
        var visitor=recipe(REUNION,walk(2.5f,0,1.6f),act("wave"),act("laugh"));
        var guard=recipe(SENTRY,beat("halt",.95f,.4f),act("guard"),act("dodge"),act("jab"));
        // Dodge at the swing's contact pose. Leave room for the counter before recoil.
        var attack=recipe(RETALIATE,act("angry"),act("power_swing"));
        float delay=guard.cueTime(2,.25f)-attack.cueTime(1,4f/6);
        float recovery=guard.cueTime(3,.5f)-delay-attack.cueTime(1,1);
        var rival=recipe(RETALIATE,act("angry"),new Step("power_swing",1,1,0,recovery),
                act("recoil"),act("guard"));
        return List.of(
            solo("arrival",Theme.MEETING,arrival),
            scene("reunion",Theme.MEETING,line(5,true),
                    role("visitor",visitor,0,1),
                    answer("host",recipe(GREETING,act("nod"),beat("welcome",.9f,.4f),act("wave")),1,.2f,0,0)),
            solo("repair",Theme.WORK,labor),
            scene("briefing",Theme.WORK,new Formation(Shape.RING,3,0,true),
                    role("foreman",leader,0,1),
                    answer("builder",recipe(LABOR,act("listen"),act("nod"),act("hammer"),act("wipe_brow")),1,.4f,0,0),
                    answer("porter",recipe(DELIVERY,act("nod"),act("lift_box"),waitFor(.45f),act("set_down")),1,1,.22f,-1)),
            solo("clue",Theme.ADVENTURE,clue),
            scene("expedition",Theme.ADVENTURE,line(2,false),
                    role("scout",clue,0,-1),
                    answer("guide",recipe(GUIDE,act("look_around"),act("nod"),act("show_way")),2,.4f,0,0),
                    answer("traveler",recipe(PUZZLED,act("scratch_head"),act("shrug"),act("nod")),3,.3f,0,1)),
            solo("encore",Theme.CELEBRATION,encore),
            scene("curtain",Theme.CELEBRATION,new Formation(Shape.CUSTOM,2,0,false,List.of(
                    new Offset(0,0,0),new Offset(-2,3,-145),new Offset(0,3,180),new Offset(2,3,145)),null),
                    role("performer",presenter,0,-1),
                    role("fan",recipe(APPLAUSE,act("clap"),act("cheer"),act("clap")),0,0)
                            .linked(new Link(0,0,.5f,0,0,.18f,new Point(2,.5f,1,.43f,0),
                                    List.of(new Point(3,.85f,2,.45f,.1f)))),
                    answer("guest",recipe(CELEBRATION,act("wave"),act("clap"),act("cheer")),0,.5f,.42f,0),
                    answer("friend",recipe(FESTIVAL,beat("cheer",.9f,.2f),act("wave"),act("clap")),0,.5f,.73f,0)),
            solo("lookout",Theme.ACTION,lookout),
            scene("challenge",Theme.ACTION,line(3,true),
                    role("guard",guard,0,1),
                    role("rival",rival,delay,0).linked(new Link(0,2,.25f,1,4f/6,0,new Point(3,.5f,2,0,0))))
        );
    }
}
