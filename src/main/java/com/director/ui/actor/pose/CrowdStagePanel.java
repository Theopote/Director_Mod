package com.director.ui.actor.pose;

import com.director.actor.ActorRegistryManager;
import com.director.actor.path.*;
import com.director.actor.preview.ActorPreviewManager;
import com.director.timeline.model.TimelineModel;
import imgui.ImGui;
import imgui.type.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.resource.language.I18n;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;
import java.util.*;

final class CrowdStagePanel {
    private static final PerformanceCards cards=new PerformanceCards();
    static void resetProject() {
        cards.clear();
        shape.set(0);
        useActor.set(false);
        count[0]=8;
        seed[0]=actionSeed[0]=42;
        spacing[0]=2;
        clearance[0]=distance[0]=3;
        duration[0]=20;
        entrance[0]=exit[0]=stagger[0]=0;
        avoidance.set(true);
        theme.set(0);
        gaze.set(0);
        repeats[0]=2;
        speed[0]=delay[0]=1;
        loadWardrobe(CrowdWardrobe.DEFAULT);
    }
    private static final ImInt shape=new ImInt();
    private static final ImBoolean useActor=new ImBoolean(false);
    private static final int[] count={8},seed={42};
    private static final float[] spacing={2},clearance={3},duration={20};
    private static CrowdStage.Plan plan;
    private static final float[] entrance={0},exit={0},stagger={0},distance={3};
    private static final ImBoolean avoidance=new ImBoolean(true);
    private static CrowdScene plannedScene;
    private static List<com.director.timeline.model.entity.EntityTransformClip> moves=List.of();
    private static final ImInt cast=new ImInt(), gear=new ImInt();
    private static final ImBoolean skins=new ImBoolean(false);
    private static final int[] wardrobeSeed={42};
    private static final float[] spread={0};
    private static CrowdWardrobe wardrobe=CrowdWardrobe.DEFAULT;

    private static final ImInt theme=new ImInt(), gaze=new ImInt();
    private static final int[] actionSeed={42}, repeats={2};
    private static final float[] speed={1}, delay={1};

    static void load(CrowdScene.Template template) {
        var scene=template.scene();
        useActor.set(false);
        theme.set(scene.theme().ordinal()+1);
        var travel=scene.travel();
        entrance[0]=travel.entrance();
        exit[0]=travel.exit();
        stagger[0]=travel.stagger();
        avoidance.set(travel.avoidance());
        distance[0]=travel.distance();
        gaze.set(scene.focus().ordinal());
        actionSeed[0]=scene.seed();
        speed[0]=scene.speed();
        delay[0]=scene.delay();
        repeats[0]=scene.repeats();
        var layout=template.layout();
        shape.set(layout.shape().ordinal());
        count[0]=layout.count();
        spacing[0]=layout.spacing();
        clearance[0]=layout.clearance();
        duration[0]=layout.duration();
        seed[0]=layout.seed();
        loadWardrobe(template.wardrobe());
    }

    static void loadWardrobe(CrowdWardrobe value) {
        wardrobe=value;
        cast.set(wardrobe.cast().ordinal());
        gear.set(wardrobe.gear().ordinal());
        skins.set(wardrobe.skins());
        spread[0]=wardrobe.heightSpread();
        wardrobeSeed[0]=wardrobe.seed();
        reset();
    }

    private static CrowdScene sceneControls() {
        if (cards.draw("sceneCards",theme,new String[]{text("only"),text("market"),text("festivity"),
                text("audience"),text("worksite")},index->{
            if (index==0) return null;
            var preset=CrowdScene.Theme.values()[index-1];
            boolean selected=theme.get()==index;
            var demo=new CrowdScene(preset,CrowdScene.Focus.NONE,actionSeed[0],
                    selected?speed[0]:1,selected?delay[0]:1,selected?repeats[0]:2);
            return PerformanceCards.scene(demo,count[0],(selected?wardrobe.gear():preset.gear)==CrowdWardrobe.Gear.NONE);
        })) {
            reset();
            if (theme.get()!=0) {
                var preset=CrowdScene.Theme.values()[theme.get()-1];
                shape.set(preset.shape.ordinal());
                gear.set(preset.gear.ordinal());
                spread[0]=.1f;
                wardrobe=new CrowdWardrobe(CrowdWardrobe.Cast.values()[cast.get()],skins.get(),spread[0],
                        preset.gear,wardrobeSeed[0]);
                gaze.set(preset==CrowdScene.Theme.AUDIENCE ? 1:0);
                repeats[0]=2;
                speed[0]=1;
                delay[0]=1;
            }
        }
        if (theme.get()==0) return null;
        ImGui.setNextItemWidth(-1);
        ImGui.combo("##sceneGaze",gaze,new String[]{text("neutral"),text("center"),text("camera")});
        if (gaze.get()==1) ImGui.textWrapped(text("center_hint"));
        int flags=imgui.flag.ImGuiSliderFlags.AlwaysClamp;
        ImGui.sliderFloat(text("speed"),speed,.25f,4,"%.2fx",flags);
        ImGui.sliderFloat(text("delay"),delay,0,5,"%.2f s",flags);
        ImGui.sliderInt(text("repeats"),repeats,1,8);
        ImGui.sliderInt(text("action_seed"),actionSeed,0,9999);
        repeats[0]=Math.clamp(repeats[0],1,8);
        actionSeed[0]=Math.clamp(actionSeed[0],0,9999);
        ImGui.sliderFloat(text("entrance"),entrance,0,30,"%.2f s",flags);
        ImGui.sliderFloat(text("exit"),exit,0,30,"%.2f s",flags);
        var travel=CrowdScene.Travel.NONE;
        if (entrance[0]>0 || exit[0]>0) {
            ImGui.sliderFloat(text("distance"),distance,1,16,"%.1f",flags);
            ImGui.sliderFloat(text("stagger"),stagger,0,.75f,"%.2f",flags);
            ImGui.checkbox(text("avoidance"),avoidance);
            ImGui.textWrapped(text("travel_hint"));
            travel=new CrowdScene.Travel(entrance[0],exit[0],stagger[0],avoidance.get(),distance[0]);
        }
        return new CrowdScene(CrowdScene.Theme.values()[theme.get()-1],CrowdScene.Focus.values()[gaze.get()],
                actionSeed[0],speed[0],delay[0],repeats[0],travel);
    }

    private static void wardrobeControls() {
        boolean scroll=PerformancePackPanel.revealWardrobe();
        if (!ImGui.treeNode(text("wardrobe")+"##wardrobe")) return;
        if (scroll) ImGui.setScrollHereY(.1f);
        try {
            ImGui.setNextItemWidth(-1);
            ImGui.combo("##types",cast,new String[]{text("players"),text("undead"),text("mixed")});
            if (cast.get()!=CrowdWardrobe.Cast.UNDEAD.ordinal()) {
                ImGui.checkbox(text("skins"),skins);
                if (skins.get()) ImGui.textWrapped(text("pool")+" · "+
                        CrowdWardrobe.pool(ActorRegistryManager.getInstance()).size());
            }
            ImGui.setNextItemWidth(-1);
            ImGui.combo("##gear",gear,new String[]{text("empty"),text("work"),text("guard"),text("torch")});
            ImGui.sliderFloat(text("spread"),spread,0,.2f,"±%.2fx",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
            ImGui.sliderInt(text("wardrobe_seed"),wardrobeSeed,0,9999);
            wardrobeSeed[0]=Math.clamp(wardrobeSeed[0],0,9999);
            var next=new CrowdWardrobe(CrowdWardrobe.Cast.values()[cast.get()],skins.get(),spread[0],
                    CrowdWardrobe.Gear.values()[gear.get()],wardrobeSeed[0]);
            PerformancePackPanel.addButton(text("wardrobe"),next.encode());
            if (ImGui.button(text("copy"),-1,0)) ImGui.setClipboardText(next.encode());
            if (ImGui.button(text("paste"),-1,0)) {
                try {
                    next=CrowdWardrobe.decode(ImGui.getClipboardText());
                    cast.set(next.cast().ordinal());
                    gear.set(next.gear().ordinal());
                    skins.set(next.skins());
                    spread[0]=next.heightSpread();
                    wardrobeSeed[0]=next.seed();
                    reset();
                } catch (IllegalArgumentException invalid) { error=text("invalid"); }
            }
            if (!next.equals(wardrobe)) { wardrobe=next; reset(); }
        } finally { ImGui.treePop(); }
    }
    private static UUID focus;
    private static long world;
    private static String error="";

    static boolean includesActions() { return theme.get()!=0; }
    static void reset() { plan=null; plannedScene=null; moves=List.of(); error=""; }
    private static String text(String key) { return I18n.translate("gui.director.actor.assets.stage_"+key); }
    private static Vec3d feet(Entity e) { return new Vec3d(e.getX(),e.getY(),e.getZ()); }

    private static CrowdStage.Plan preview(TimelineModel model,CrowdStage.Layout layout,UUID anchor) {
        var mc=MinecraftClient.getInstance();
        var previews=ActorPreviewManager.getInstance();
        if (mc.world==null || mc.player==null) throw new IllegalArgumentException(text("world"));
        var entity=anchor==null ? mc.player : previews.getPreview(anchor);
        if (entity==null || entity.isRemoved() || entity.getEntityWorld()!=mc.world)
            throw new IllegalArgumentException(text("missing"));
        var busy=new ArrayList<Vec3d>();
        busy.add(feet(mc.player));
        for (var other:previews.getPreviewEntities()) if (!other.isRemoved()) busy.add(feet(other));
        var looks=wardrobe.assign(layout.count(),CrowdWardrobe.pool(ActorRegistryManager.getInstance()));
        for (var look:looks) {
            if (look.skin()==null) continue;
            String path=look.skin().path();
            com.director.actor.persistence.ActorRegistryPersistence.requireSafeSkinReference(path);
            if (com.director.actor.asset.project.ProjectAssetViews.findSkinBytes(path).isPresent()) continue;
            var root=com.director.util.WorldIdentifier.getWorldSavePath();
            if (root==null || !java.nio.file.Files.isRegularFile(root.resolve("director").resolve(path)))
                throw new IllegalArgumentException(text("skin_missing")+" · "+path);
        }
        return CrowdStage.preview(layout,feet(entity),entity.getYaw(),model.getCurrentTime(),looks,look->{
            var dim=ActorPreviewManager.previewEntityType(look.type()).getDimensions();
            return new ActorGroundTerrain(mc.world,new ActorCollisionDimensions(
                    dim.width()*look.scale(),dim.height()*look.scale()));
        },busy);
    }

    private static List<com.director.timeline.model.entity.EntityTransformClip> paths(CrowdScene scene,CrowdStage.Plan stage) {
        var mc=MinecraftClient.getInstance();
        var busy=new ArrayList<Vec3d>();
        busy.add(feet(mc.player));
        for (var other:ActorPreviewManager.getInstance().getPreviewEntities()) if (!other.isRemoved()) busy.add(feet(other));
        return CrowdSceneTravel.plan(scene,stage,look->{
            var dim=ActorPreviewManager.previewEntityType(look.type()).getDimensions();
            return new ActorGroundTerrain(mc.world,new ActorCollisionDimensions(
                    dim.width()*look.scale(),dim.height()*look.scale()));
        },busy);
    }

    static UUID draw(TimelineModel model,UUID selected,boolean readOnly) {
        if (ImGui.button(text("paste_scene"),-1,0)) {
            try { load(CrowdScene.Template.decode(ImGui.getClipboardText())); }
            catch (IllegalArgumentException invalid) { reset(); error=text("invalid_scene"); }
        }
        var scene=sceneControls();
        ImGui.setNextItemWidth(-1);
        ImGui.combo("##shape",shape,new String[]{text("grid"),text("ring"),text("scatter")});
        ImGui.checkbox(text("actor"),useActor);
        ImGui.sliderInt(text("count"),count,2,64);
        count[0]=Math.clamp(count[0],2,64);
        int flags=imgui.flag.ImGuiSliderFlags.AlwaysClamp;
        ImGui.sliderFloat(text("spacing"),spacing,1,6,"%.1f",flags);
        ImGui.sliderFloat(text("clearance"),clearance,1,16,"%.1f",flags);
        ImGui.sliderFloat(text("duration"),duration,1,600,"%.1f s",flags);
        if (shape.get()==2) ImGui.sliderInt(text("seed"),seed,0,9999);
        seed[0]=Math.clamp(seed[0],0,9999);
        wardrobeControls();
        UUID anchor=useActor.get()?selected:null;
        if (useActor.get() && selected==null) { reset(); ImGui.textWrapped(text("missing")); return null; }
        var layout=new CrowdStage.Layout(CrowdStage.Shape.values()[shape.get()],count[0],spacing[0],
                clearance[0],seed[0],duration[0]);
        if (scene!=null && scene.travel().active()) {
            try {
                scene.schedule(layout.count(),0,layout.duration(),index->wardrobe.gear()==CrowdWardrobe.Gear.NONE);
            } catch (IllegalArgumentException invalid) {
                reset();
                ImGui.textWrapped(invalid.getMessage());
                return null;
            }
        }
        if (scene!=null) PerformancePackPanel.addButton(text(switch(scene.theme()) {
            case MARKET -> "market";
            case FESTIVITY -> "festivity";
            case AUDIENCE -> "audience";
            case WORK -> "worksite";
        }),new CrowdScene.Template(scene,layout,wardrobe).encode());
        if (scene!=null && ImGui.button(text("copy_scene"),-1,0))
            ImGui.setClipboardText(new CrowdScene.Template(scene,layout,wardrobe).encode());
        var previews=ActorPreviewManager.getInstance();
        if (plan!=null && (!Objects.equals(plannedScene,scene) || !layout.equals(plan.layout()) || !Objects.equals(focus,anchor)
                || plan.start()!=model.getCurrentTime() || previews.worldRevision()!=world)) reset();
        ImGui.beginDisabled(readOnly);
        try {
            if (ImGui.button(text("preview"),-1,0)) {
                reset();
                try {
                    var candidate=preview(model,layout,anchor);
                    moves=paths(scene,candidate);
                    plannedScene=scene;
                    plan=candidate;
                    focus=anchor;
                    world=previews.worldRevision();
                } catch (IllegalArgumentException e) { error=e.getMessage(); }
            }
            if (plan!=null) {
                diagram(plan,true,moves,scene==null?0:scene.travel().entrance());
                ImGui.textWrapped(text("legend"));
                List<CrowdScene.Cue> cues;
                try { cues=scene==null ? List.of() : scene.schedule(plan); }
                catch (IllegalArgumentException invalid) { ImGui.textWrapped(invalid.getMessage()); return null; }
                if (scene!=null) {
                    double end=cues.stream().mapToDouble(CrowdScene.Cue::end).max().orElse(plan.start());
                    ImGui.textUnformatted(String.format(Locale.ROOT,"%s · %.2f – %.2f s",text("scene_range"),
                            plan.start(),end+scene.travel().exit()));
                }
                if (ImGui.treeNode(text(scene==null?"roster":"schedule")+"##roster")) {
                    ImGui.beginChild("##appearances",0,144,true);
                    try {
                        int i=0;
                        for (var spot:plan.spots()) {
                            var look=spot.look();
                            String type=I18n.translate("entity.minecraft."+look.type().name().toLowerCase(Locale.ROOT));
                            String item=look.prop()==null?"": " · "+I18n.translate("item.minecraft."+look.prop());
                            if ("torch".equals(look.prop())) item=" · "+I18n.translate("block.minecraft.torch");
                            ImGui.textUnformatted(String.format(Locale.ROOT,"#%d · %s · %.2fx%s",++i,type,look.scale(),item));
                            if (scene!=null) {
                                var cue=cues.get(i-1);
                                String action=I18n.translate("gui.director.actor.assets.performance_"+
                                        cue.recipe().preset().name().toLowerCase(Locale.ROOT));
                                ImGui.textWrapped(String.format(Locale.ROOT,"%.2f – %.2f s · %s",cue.start(),cue.end(),action));
                            }
                            if (look.skin()!=null) ImGui.textUnformatted(look.skin().model()+" · "+look.skin().path());
                        }
                    } finally { ImGui.endChild(); ImGui.treePop(); }
                }
                if (ImGui.button(text(scene==null?"create":"create_scene"),-1,0)) {
                    try {
                        var current=preview(model,layout,anchor);
                        if (!plan.equals(current) || world!=previews.worldRevision() || !CrowdSceneTravel.same(moves,paths(scene,current)))
                            throw new IllegalArgumentException(text("changed"));
                        var group=CrowdStage.create(model,ActorRegistryManager.getInstance(),plan,text("group"),scene,anchor,moves);
                        reset();
                        return group.getGroupId();
                    } catch (RuntimeException e) { plan=null; error=e.getMessage(); }
                }
            }
            if (error!=null && !error.isEmpty()) ImGui.textWrapped(error);
            return null;
        } finally { ImGui.endDisabled(); }
    }

    static void diagram(CrowdStage.Plan p,boolean inward,CrowdFormation formation) {
        diagram(p,inward,formation.clips().values(),formation.settings().entrance());
    }

    private static void diagram(CrowdStage.Plan p,boolean inward,
            Collection<com.director.timeline.model.entity.EntityTransformClip> routes,float entry) {
        float w=Math.max(1,ImGui.getContentRegionAvailX()),h=Math.min(w,180);
        float x=ImGui.getCursorScreenPosX(),y=ImGui.getCursorScreenPosY();
        ImGui.dummy(w,h);
        var draw=ImGui.getWindowDrawList();
        draw.addRectFilled(x,y,x+w,y+h,0xff282321);
        double extent=1;
        for (var s:p.spots()) extent=Math.max(extent,Math.max(Math.abs(s.x()-p.center().x),Math.abs(s.z()-p.center().z)));
        var paths=new ArrayList<List<com.director.timeline.model.entity.EntityClipKeyframe>>();
        for (var clip:routes) {
            var keys=clip.getKeyframes();
            if (keys.isEmpty()) continue;
            paths.add(keys);
            for (var key:keys) {
                var point=key.getPosition();
                extent=Math.max(extent,Math.max(Math.abs(point.x-p.center().x),Math.abs(point.z-p.center().z)));
            }
        }
        float scale=(float)(h*.43/extent);
        x+=w/2; y+=h/2;
        for (var keys:paths) {
            for (int i=1;i<keys.size();i++) {
                var a=keys.get(i-1).getPosition();
                var b=keys.get(i).getPosition();
                if (a.equals(b)) continue;
                draw.addLine(x+(float)(a.x-p.center().x)*scale,y+(float)(a.z-p.center().z)*scale,
                        x+(float)(b.x-p.center().x)*scale,y+(float)(b.z-p.center().z)*scale,
                        keys.get(i).getTime()<=routes.iterator().next().getStartTime()+entry?0xaae6a466:0xaabc80da,1);
            }
            var home=(entry>0?keys.getFirst():keys.getLast()).getPosition();
            draw.addCircleFilled(x+(float)(home.x-p.center().x)*scale,y+(float)(home.z-p.center().z)*scale,2,0xffe6a466);
        }
        draw.addCircleFilled(x,y,4,0xff42bafa);
        for (var s:p.spots()) {
            float px=x+(float)(s.x()-p.center().x)*scale;
            float py=y+(float)(s.z()-p.center().z)*scale;
            double heading=Math.toRadians(inward?s.yaw():p.yaw());
            draw.addLine(px,py,px-7*(float)Math.sin(heading),py+7*(float)Math.cos(heading),0xffbddf52,1.5f);
            draw.addCircleFilled(px,py,3,0xffbddf52);
        }
    }
}
