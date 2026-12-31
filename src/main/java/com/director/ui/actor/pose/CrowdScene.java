package com.director.ui.actor.pose;

import com.director.actor.Actor;
import com.director.actor.animation.ActorPerformance;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.*;
import java.util.*;
import static com.director.actor.animation.ActorPerformance.*;

/** Stable slot-based cues: preview and commit do not depend on newly allocated actor IDs. */
record CrowdScene(Theme theme,Focus focus,int seed,float speed,float delay,int repeats,Travel travel) {
    record Travel(float entrance,float exit,float stagger,boolean avoidance,float distance) {
        static final Travel NONE=new Travel(0,0,0,true,3);
        Travel {
            if (!(entrance>=0 && entrance<=30 && exit>=0 && exit<=30 && stagger>=0 && stagger<=.75f
                    && distance>=1 && distance<=16)) throw new IllegalArgumentException("进退场参数无效");
        }
        boolean active() { return entrance>0 || exit>0; }
    }
    CrowdScene(Theme theme,Focus focus,int seed,float speed,float delay,int repeats) {
        this(theme,focus,seed,speed,delay,repeats,Travel.NONE);
    }
    enum Theme {
        MARKET(CrowdStage.Shape.SCATTER,CrowdWardrobe.Gear.NONE,GREETING,BRIEFING,REACT,WATCH),
        FESTIVITY(CrowdStage.Shape.RING,CrowdWardrobe.Gear.TORCH,FESTIVAL,APPLAUSE,CELEBRATION),
        AUDIENCE(CrowdStage.Shape.RING,CrowdWardrobe.Gear.NONE,WATCH,REACT),
        WORK(CrowdStage.Shape.GRID,CrowdWardrobe.Gear.WORK,LABOR,DIG);
        final CrowdStage.Shape shape;
        final CrowdWardrobe.Gear gear;
        final List<ActorPerformance> actions;
        Theme(CrowdStage.Shape shape,CrowdWardrobe.Gear gear,ActorPerformance... actions) {
            this.shape=shape;
            this.gear=gear;
            this.actions=List.of(actions);
        }
    }
    enum Focus { NONE, CENTER, CAMERA }
    record Template(CrowdScene scene,CrowdStage.Layout layout,CrowdWardrobe wardrobe) {
        String encode() {
            var t=scene.travel;
            boolean extended=!t.equals(Travel.NONE);
            String base=String.join("|",extended?"director:crowd:2":"director:crowd:1",scene.theme.name(),scene.focus.name(),
                    ""+scene.seed,""+scene.speed,""+scene.delay,""+scene.repeats,layout.shape().name(),
                    ""+layout.count(),""+layout.spacing(),""+layout.clearance(),""+layout.seed(),""+layout.duration(),
                    wardrobe.encode());
            return !extended?base:base+"|"+t.entrance+"|"+t.exit+"|"+t.stagger+"|"+(t.avoidance?1:0)+"|"+t.distance;
        }
        static Template decode(String input) {
            if (input==null || input.length()>384) throw new IllegalArgumentException();
            var template=new com.director.actor.animation.pack.PerformanceTemplate("Scene",input.strip());
            if (template.kind()!=com.director.actor.animation.pack.PerformanceTemplate.Kind.CROWD)
                throw new IllegalArgumentException();
            String[] f=template.code().split("[|]",-1);
            var travel=f.length==19?Travel.NONE:new Travel(Float.parseFloat(f[19]),Float.parseFloat(f[20]),
                    Float.parseFloat(f[21]),f[22].equals("1"),Float.parseFloat(f[23]));
            var scene=new CrowdScene(Theme.valueOf(f[1]),Focus.valueOf(f[2]),Integer.parseInt(f[3]),
                    Float.parseFloat(f[4]),Float.parseFloat(f[5]),Integer.parseInt(f[6]),travel);
            var layout=new CrowdStage.Layout(CrowdStage.Shape.valueOf(f[7]),Integer.parseInt(f[8]),
                    Float.parseFloat(f[9]),Float.parseFloat(f[10]),Integer.parseInt(f[11]),Float.parseFloat(f[12]));
            if (layout.seed()<0 || layout.seed()>9999) throw new IllegalArgumentException();
            return new Template(scene,layout,CrowdWardrobe.decode(String.join("|",Arrays.copyOfRange(f,13,19))));
        }
    }
    record Cue(Recipe recipe,float start,float end) {}
    CrowdScene {
        if (theme==null || focus==null || !(speed>=.25f && speed<=4 && delay>=0 && delay<=5)
                || repeats<1 || repeats>8 || seed<0 || seed>9999) throw new IllegalArgumentException("场景参数无效");
    }

    List<Cue> schedule(CrowdStage.Plan stage) {
        return schedule(stage.spots().size(),stage.start(),stage.layout().duration(),
                index->stage.spots().get(index).look().prop()==null);
    }

    List<Cue> schedule(int count,float base,float duration,java.util.function.IntPredicate unarmed) {
        var cues=new ArrayList<Cue>();
        var bag=new ArrayList<>(theme.actions);
        var shuffle=new Random(seed*1000003L);
        var random=new SplittableRandom(seed);
        for (int i=0;i<count;i++) {
            if (i%bag.size()==0) Collections.shuffle(bag,shuffle);
            boolean free=unarmed.test(i);
            var action=bag.get(i%bag.size());
            if (!free && action==APPLAUSE) action=FESTIVAL;
            var recipe=new Recipe(action,.8f+.35f*random.nextFloat(),repeats,
                    free && random.nextBoolean(),0,.2f,.2f);
            float start=base+travel.entrance+delay*random.nextFloat();
            float end=start+recipe.duration()/speed;
            if (!(end>start && end+travel.exit<=base+duration))
                throw new IllegalArgumentException("登场时长不足，请延长登场或减少表演次数");
            cues.add(new Cue(recipe,start,end));
        }
        return List.copyOf(cues);
    }

    ActorCrowd.Part prepare(CrowdStage.Plan plan,Cue cue,Actor actor,TimelineTrack track,UUID anchor,
                            UUID batch,List<AnimationAsset> assets) {
        var rig=ActorRigCompatibility.resolveRig(actor).orElseThrow();
        var motion=cue.recipe.bake("project:scene_"+batch+"_"+assets.size(),actor.getName(),rig);
        assets.add(motion);
        var clip=new EntityAnimationClip(actor.getName(),cue.start,cue.end);
        clip.setSource(EntityAnimationClip.AnimationSource.CUSTOM);
        clip.setAnimationId(motion.id());
        clip.setSpeed(speed);
        clip.setLoop(false);
        append(track,batch,clip);
        var part=new ActorCrowd.Part(track,track.getActorTrackPayload(),actor.getActorId(),actor.getName(),
                rig,cue.recipe,cue.start,cue.end,speed);
        if (focus!=Focus.NONE) {
            var look=new ActorCrowd.Gaze(focus==Focus.CENTER ? anchor:null,.75f).create(part);
            if (focus==Focus.CENTER && anchor==null) {
                look.setMode(EntityLookAtClip.TargetMode.WORLD_POINT);
                look.setWorldPoint((float)plan.center().x,(float)plan.center().y+1.6f,(float)plan.center().z);
            }
            append(track,batch,look);
        }
        return part;
    }

    private static void append(TimelineTrack track,UUID batch,EntityClip clip) {
        var payload=track.getActorTrackPayload();
        clip.setGroupBatchId(batch);
        payload.addClip(clip);
        if (!track.addClip(new EntityTimelineClip(clip,payload.getColorRgba())))
            throw new IllegalArgumentException("无法准备场景片段");
    }
}
