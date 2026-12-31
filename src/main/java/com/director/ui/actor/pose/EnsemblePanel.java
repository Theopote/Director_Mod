package com.director.ui.actor.pose;

import com.director.actor.ActorRegistryManager;
import com.director.actor.animation.ActorPerformance;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.pack.*;
import com.director.actor.animation.pack.EnsembleTemplate.Role;
import com.director.actor.animation.pack.EnsembleTemplate.Point;
import com.director.actor.animation.pack.EnsembleTemplate.Link;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.rig.skeleton.*;
import com.director.timeline.model.*;
import imgui.ImGui;
import imgui.type.*;
import net.minecraft.client.resource.language.I18n;
import java.util.*;

final class EnsemblePanel {
    private final List<Role> roles=new ArrayList<>();
    private final UUID[] bindings=new UUID[8];
    private String code;
    private final Map<Integer,RoutePointEditor> routeEditors=new HashMap<>();
    void cancelRouting() { scenePreview.reset(); }
    private final EnsemblePreview scenePreview=new EnsemblePreview();
    private final EnsembleLayoutEditor layoutEditor=new EnsembleLayoutEditor();
    private EnsembleTemplate.Formation lastFormation;
    private String title;
    private String loadError;
    private EnsembleDraft source;
    private final ImBoolean editOriginal=new ImBoolean(false);
    private record Drag(int row,float x,float span,int marker,List<Role> original) {}
    private Drag drag;

    private static String tr(String key) { return I18n.translate("gui.director.actor.assets."+key); }
    private static Role preset(ActorPerformance p,float delay,int gaze) {
        return new Role(tr("performance_"+p.name().toLowerCase(Locale.ROOT)),
                new ActorPerformance.Recipe(p,1,1,false,0,.2f,.2f),1,delay,gaze);
    }
    static EnsembleTemplate example(java.util.function.Function<String,String> label) {
        return new EnsembleTemplate(List.of(new Role(label.apply("performance_briefing"),
                new ActorPerformance.Recipe(ActorPerformance.BRIEFING,1,1,false,0,.2f,.2f),1,0,1),
                new Role(label.apply("performance_greeting"),
                new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,.2f,.2f),1,1,0)));
    }
    void load(EnsembleTemplate template,String name) {
        roles.clear();
        roles.addAll(template.roles());
        Arrays.fill(bindings,null);
        title=name;
        scenePreview.reset();
        routeEditors.clear();
        layoutEditor.load(template.formation());
        loadError=null;
        source=null;
        editOriginal.set(false);
        drag=null;
        code=null;
    }

    static PerformanceCards.Demo preview(EnsembleTemplate template) {
        var cues=new ArrayList<PerformanceCards.Cue>();
        float end=0;
        for (var role:template.roles()) {
            cues.add(new PerformanceCards.Cue(cues.size(),role.delay(),role.end(),role.recipe(),null));
            end=Math.max(end,role.end());
        }
        return new PerformanceCards.Demo(cues.size(),1,cues,end);
    }

    static void insert(TimelineModel model,AnimationAssetLibrary library,EnsembleTemplate template,
                       List<TimelineTrack> tracks,float start) {
        var batch=new ActorMotionDrop.Batch();
        var cast=parts(template,tracks,"project:ensemble_"+batch.id+"_");
        batch.marks=EnsembleFormation.build(template,tracks,start,null);
        if (!batch.marks.isEmpty()) batch.checks.add(()->EnsembleFormation.unchanged(batch.marks,
                EnsembleFormation.build(template,tracks,start,null)));
        for (var part:cast) {
            ActorMotionDrop.stage(model,part.track(),start+part.role().delay(),library,part.asset(),part.role().speed(),null,
                    SoloStaging.Timing.PLAYHEAD,part.gaze(),false,batch);
        }
        batch.checks.add(()->EnsembleGround.check(tracks,batch.marks,batch.paths));
        batch.apply(model);
    }

    record Part(TimelineTrack track,Role role,com.director.actor.animation.asset.AnimationAsset asset,ActorCrowd.Gaze gaze) {}

    static List<Part> parts(EnsembleTemplate template,List<TimelineTrack> tracks,String prefix) {
        if (tracks.size()!=template.roles().size()) throw new IllegalArgumentException("请绑定所有角色");
        var ids=new ArrayList<UUID>();
        for (var track:tracks) {
            var payload=track.getActorTrackPayload();
            UUID id=payload==null?null:payload.getActorId();
            if (track.getType()!=TrackType.ACTOR || id==null || ids.contains(id))
                throw new IllegalArgumentException("请为每个角色绑定不同的演员");
            ids.add(id);
        }
        var parts=new ArrayList<Part>();
        for (int i=0;i<tracks.size();i++) {
            var role=template.roles().get(i);
            var actor=ActorRegistryManager.getInstance().getActor(ids.get(i))
                    .orElseThrow(()->new IllegalArgumentException("演员已不存在"));
            var rig=ActorRigCompatibility.resolveRig(actor).orElse(null);
            if (rig!=HumanoidRig.DEFINITION && rig!=ArticulatedPlayerRig.DEFINITION)
                throw new IllegalArgumentException(actor.getName()+" 需要人形骨骼");
            var asset=role.recipe().bake(prefix+i,role.name(),rig);
            asset.setEnsembleLink(role.link());
            var gaze=role.gaze()<0?null:new ActorCrowd.Gaze(ids.get(role.gaze()),.8f);
            parts.add(new Part(tracks.get(i),role,asset,gaze));
        }
        return List.copyOf(parts);
    }

    private void choose(int i,Role role) {
        if (!ImGui.beginCombo("##motion",role.name())) return;
        try {
            for (var item:PersonalTemplatePanel.store().items()) {
                var t=item.template();
                if (t.kind()==PerformanceTemplate.Kind.SOLO && ImGui.selectable(t.name()+"###"+item.id())) {
                    var solo=SoloTemplate.decode(t);
                    roles.set(i,new Role(t.name(),solo.recipe(),solo.speed(),role.delay(),role.gaze()));
                }
            }
            ImGui.separator();
            for (var p:ActorPerformance.values()) {
                var option=preset(p,role.delay(),role.gaze());
                if (ImGui.selectable(option.name())) roles.set(i,option);
            }
        } finally { ImGui.endCombo(); }
    }

    static float draggedDelay(float original,float delta) {
        return Math.clamp(Math.round((original+delta)*100)/100f,0,60);
    }

    private static int cue(String key,Role role,int current) {
        var steps=role.recipe().sequence();
        var labels=new String[steps.size()+(current>=steps.size()?1:0)];
        for (int j=0;j<steps.size();j++) labels[j]=(j+1)+" · "+steps.get(j).motion();
        if (current>=steps.size()) labels[steps.size()]=tr("sync_missing");
        var index=new ImInt(Math.min(current,steps.size()));
        ImGui.combo(tr(key),index,labels);
        return index.get()==steps.size()?current:index.get();
    }

    private Link timing(int i,Role role,Link link) {
        if (i==0) return null;
        var names=new String[i+1];
        names[0]=tr("sync_free");
        for (int j=0;j<i;j++) names[j+1]=(char)('A'+j)+" · "+roles.get(j).name();
        var driver=new ImInt(link==null?0:link.leader()+1);
        ImGui.combo(tr("sync_leader"),driver,names);
        if (driver.get()==0) return null;
        int leader=driver.get()-1;
        var source=roles.get(leader);
        if (link==null || leader!=link.leader()) link=new Link(leader,0,1,0,0,0);
        ImGui.textDisabled(tr("sync_first"));
        var first=point(source,role,link.first());
        var second=link.second();
        if (second==null) {
            if (ImGui.button(tr("sync_add_point"))) {
                int last=source.recipe().sequence().size()-1;
                int end=role.recipe().sequence().size()-1;
                var candidate=new Point(last,1,end,1,0);
                if (first.cue()<=last && first.response()<=end) {
                    float offset=first.offset()+(candidate.local(role)-first.local(role))/role.speed()
                            -(candidate.trigger(source)-first.trigger(source))/source.speed();
                    candidate=new Point(last,1,end,1,Math.clamp(offset,-60f,60f));
                }
                second=candidate;
            }
        } else {
            ImGui.pushID("secondCue");
            try {
                ImGui.textDisabled(tr("sync_second"));
                second=point(source,role,second);
                if (ImGui.button(tr("sync_remove_point"))) second=null;
            } finally { ImGui.popID(); }
        }
        ImGui.textWrapped(tr("sync_hint"));
        return link.withPoints(first,second);
    }

    private Point point(Role source,Role role,Point link) {
        int from=cue("sync_cue",source,link.cue());
        float[] progress={link.progress()},phase={link.phase()},offset={link.offset()};
        ImGui.sliderFloat(tr("sync_progress"),progress,0,1,"%.3f",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
        int to=cue("sync_response",role,link.response());
        ImGui.sliderFloat(tr("sync_phase"),phase,0,1,"%.3f",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
        ImGui.sliderFloat(tr("sync_offset"),offset,-60,60,"%.2f s",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
        if (!Float.isFinite(progress[0]+phase[0]+offset[0])) return link;
        return new Point(from,progress[0],to,phase[0],offset[0]);
    }

    private void bars(TimelineModel model) {
        if (!ImGui.isMouseDown(0)) drag=null;
        float span=5;
        if (drag!=null) span=drag.span();
        else for (var role:roles) span=Math.max(span,role.end()*1.15f);
        ImGui.textDisabled(String.format(Locale.ROOT,"0 – %.2f s",span));
        float bar=ImGui.getTextLineHeightWithSpacing();
        boolean linked=roles.stream().anyMatch(r->r.link()!=null);
        float row=bar+(linked?22:4);
        float x=ImGui.getCursorScreenPosX(),y=ImGui.getCursorScreenPosY();
        float width=Math.max(1,ImGui.getContentRegionAvailX()-bar);
        ImGui.invisibleButton("##ensembleBars",width+bar,row*roles.size());
        if (!ImGui.isItemActive()) drag=null;
        float left=x+bar;
        var draw=ImGui.getWindowDrawList();
        float mx=ImGui.getMousePosX(),my=ImGui.getMousePosY();
        boolean hovered=ImGui.isItemHovered();
        boolean blocked=false;
        if (drag!=null && ImGui.isMouseDragging(0)) {
            try {
                var moved=EnsembleTiming.move(drag.original(),drag.row(),drag.marker(),(mx-drag.x())*span/width);
                roles.clear();
                roles.addAll(moved);
                code=null;
            } catch (IllegalArgumentException invalid) { blocked=true; }
        }
        List<EnsembleTiming.Edge> edges;
        try {
            edges=EnsembleTiming.edges(new EnsembleTemplate(roles).roles());
        } catch (IllegalArgumentException invalid) {
            // The controls below remain available to repair a missing step or invalid delay.
            edges=List.of();
        }
        for (int i=0;i<roles.size();i++) {
            var r=roles.get(i);
            float top=y+i*row;
            float a=left+width*r.delay()/span,b=left+width*r.end()/span;
            boolean hover=hovered && my>=top && my<top+bar-2 && mx>=a && mx<=Math.max(a+5,b);
            if (hover && ImGui.isMouseClicked(0)) drag=new Drag(i,mx,span,0,List.copyOf(roles));
            boolean active=drag!=null && drag.row()==i;
            if (hover || active) ImGui.setTooltip(String.format(Locale.ROOT,"%s  %.2f – %.2f s",r.name(),r.delay(),r.end()));
            draw.addText(x,top+1,0xffeeeeee,String.valueOf((char)('A'+i)));
            draw.addRectFilled(left,top,left+width,top+bar-2,0xff393430,3);
            if (a<left+width) {
                float right=Math.min(left+width,Math.max(b,a+5));
                draw.addRectFilled(a,top,right,top+bar-2,active||hover?0xff997227:0xff775432,3);
                draw.pushClipRect(a,top,right,top+bar-2,true);
                try { draw.addText(a+3,top+1,0xffffffff,r.name()); }
                finally { draw.popClipRect(); }
            }
        }
        var hint=new StringBuilder();
        draw.pushClipRect(left,y,left+width,y+row*roles.size(),true);
        try {
            for (var edge:edges) {
                float sx=left+width*edge.trigger()/span,tx=left+width*edge.response()/span;
                float sy=y+edge.leader()*row+bar+5,ty=y+edge.follower()*row-6;
                boolean response=hovered && Math.abs(mx-tx)<=7 && Math.abs(my-ty)<=5;
                boolean trigger=hovered && Math.abs(mx-sx)<=7 && Math.abs(my-sy)<=5;
                if (response && ImGui.isMouseClicked(0))
                    drag=new Drag(edge.follower(),mx,span,edge.number(),List.copyOf(roles));
                boolean focus=drag==null?response||trigger:drag.row()==edge.follower()||drag.row()==edge.leader();
                if (focus) {
                    if (!hint.isEmpty()) hint.append("\n");
                    hint.append(String.format(Locale.ROOT,"#%d  %c  %.3f s → %c  %.3f s  (%+.3f s)",edge.number(),
                            'A'+edge.leader(),edge.trigger(),'A'+edge.follower(),edge.response(),
                            edge.offset()));
                }
                draw.addLine(sx,sy,tx,ty,focus?0xccffffff:0x809caeaa,focus?2:1);
            }
            for (var edge:edges) {
                float sx=left+width*edge.trigger()/span,tx=left+width*edge.response()/span;
                float sy=y+edge.leader()*row+bar+5,ty=y+edge.follower()*row-6;
                draw.addCircleFilled(sx,sy,4,edge.number()==1?0xff55cdff:0xffffbb77);
                draw.addTriangleFilled(tx-5,ty-4,tx+5,ty-4,tx,ty+5,edge.number()==1?0xffa4e775:0xffef94eb);
            }
        } finally { draw.popClipRect(); }
        if (blocked) ImGui.setTooltip(tr("sync_blocked"));
        else if (!hint.isEmpty()) ImGui.setTooltip(hint.toString());
        if (linked) ImGui.textWrapped(tr("sync_markers"));
        float cursor=SoloRehearsal.ensembleCursor(model);
        if (cursor>=0 && cursor<=span) {
            float px=left+width*cursor/span;
            draw.addLine(px,y,px,y+row*roles.size()-3,0xff55cdff,2);
        }
    }

    void draw(TimelineModel model,AnimationAssetLibrary library,boolean readOnly) {
        if (roles.isEmpty()) load(example(EnsemblePanel::tr),tr("ensemble_example"));
        ImGui.textWrapped(tr("ensemble_hint"));
        if (ImGui.button(tr("ensemble_reload"),-1,0)) {
            try {
                var draft=EnsembleDraft.selected(model,library);
                SoloRehearsal.stop();
                PersonalTemplatePanel.loaded(null);
                load(draft.template(),tr("template_ensemble"));
                for (int i=0;i<roles.size();i++) bindings[i]=draft.tracks().get(i).getId();
                source=draft;
                editOriginal.set(true);
            } catch (IllegalArgumentException invalid) { loadError=invalid.getMessage(); }
        }
        if (loadError!=null) ImGui.textWrapped(loadError);
        if (source!=null) {
            ImGui.checkbox(tr("ensemble_edit"),editOriginal);
            ImGui.textWrapped(tr(editOriginal.get()?"ensemble_edit_hint":"ensemble_copy"));
        }
        ImGui.textWrapped(tr("ensemble_drag"));
        var formation=layoutEditor.draw(roles.size());
        if (!Objects.equals(formation,lastFormation)) {
            lastFormation=formation;
            code=null;
        }
        bars(model);
        var tracks=model.getAllTracks().stream().filter(t->t.getType()==TrackType.ACTOR
                && t.getActorTrackPayload()!=null && t.getActorTrackPayload().getActorId()!=null).toList();
        var names=new String[tracks.size()+1];
        names[0]=tr("ensemble_bind");
        for (int i=0;i<tracks.size();i++) {
            var track=tracks.get(i);
            var actor=ActorRegistryManager.getInstance().getActor(track.getActorTrackPayload().getActorId());
            names[i+1]=(i+1)+" · "+actor.map(com.director.actor.Actor::getName).orElse("?")+" / "+track.getName();
        }
        var selected=new ArrayList<TimelineTrack>();
        var used=new HashSet<UUID>();
        for (int i=0;i<roles.size();i++) {
            ImGui.pushID(i);
            try {
                var old=roles.get(i);
                ImGui.separator();
                ImGui.text(String.format(Locale.ROOT,"%c   %.2f – %.2f s",'A'+i,old.delay(),old.end()));
                var index=new ImInt();
                for (int j=0;j<tracks.size();j++) if (tracks.get(j).getId().equals(bindings[i])) index.set(j+1);
                ImGui.setNextItemWidth(-1);
                ImGui.combo("##actor",index,names);
                var track=index.get()==0?null:tracks.get(index.get()-1);
                bindings[i]=track==null?null:track.getId();
                if (track!=null && used.add(track.getActorTrackPayload().getActorId())) selected.add(track);
                ImGui.setNextItemWidth(-1);
                choose(i,old);
                var role=roles.get(i);
                float[] delay={role.delay()},speed={role.speed()};
                var link=timing(i,role,old.link());
                if (link==null) ImGui.sliderFloat(tr("ensemble_delay"),delay,0,60,"%.2f s",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
                if (link!=null && link.second()!=null)
                    ImGui.textDisabled(tr("sync_auto_rate")+String.format(Locale.ROOT," %.3fx",role.speed()));
                else ImGui.sliderFloat(tr("rate"),speed,.25f,4,"%.2fx",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
                var gaze=new ImInt(role.gaze()<0?0:role.gaze()<i?role.gaze()+1:role.gaze());
                var targets=new String[roles.size()];
                targets[0]=tr("ensemble_none");
                for (int j=0;j<roles.size();j++) if (i!=j) targets[j<i?j+1:j]=tr("ensemble_gaze")+" "+(char)('A'+j);
                ImGui.setNextItemWidth(-1);
                ImGui.combo("##gaze",gaze,targets);
                int target=gaze.get()<=i?gaze.get()-1:gaze.get();
                if (!Float.isFinite(speed[0])) speed[0]=role.speed();
                if (!Float.isFinite(delay[0])) delay[0]=role.delay();
                var recipe=role.recipe();
                if (recipe.hasMoves()) {
                    int move=0;
                    for (var step:recipe.sequence()) {
                        if (step.destination()==null) continue;
                        var editor=routeEditors.computeIfAbsent(i*32+move,key->new RoutePointEditor());
                        var destination=editor.draw(step.destination(),move);
                        if (!destination.equals(step.destination()))
                            recipe=SequenceDetour.replace(recipe,move,oldPoint->destination);
                        move++;
                    }
                }
                var next=new Role(role.name(),recipe,speed[0],delay[0],target,link);
                if (!next.equals(old)) code=null;
                roles.set(i,next);
            } finally { ImGui.popID(); }
        }
        if (roles.size()<8 && ImGui.button(tr("ensemble_more"),-1,0)) {
            roles.add(preset(ActorPerformance.WATCH,0,-1));
            code=null;
            return;
        }
        if (roles.size()>2 && ImGui.button(tr("ensemble_less"),-1,0)) {
            roles.removeLast();
            bindings[roles.size()]=null;
            roles.replaceAll(r->r.gaze()<roles.size()?r:new Role(r.name(),r.recipe(),r.speed(),r.delay(),-1,r.link()));
            code=null;
            return;
        }
        EnsembleTemplate template;
        try {
            template=new EnsembleTemplate(roles,formation);
        } catch (IllegalArgumentException invalid) {
            SoloRehearsal.stop();
            ImGui.textWrapped(tr(switch (invalid.getMessage()) {
                case "Missing ensemble cue" -> "sync_missing";
                case "Reversed ensemble cues" -> "sync_order";
                case "Invalid linked speed" -> "sync_speed_limit";
                default -> "sync_invalid";
            }));
            return;
        }
        roles.clear();
        roles.addAll(template.roles());
        if (code==null) {
            try { code=template.encode(); }
            catch (IllegalArgumentException tooLarge) { code=""; }
        }
        if (!code.isEmpty()) PerformancePackPanel.addButton(title,code);
        else ImGui.textWrapped(tr("ensemble_limit"));
        if (selected.size()!=roles.size()) {
            ImGui.textWrapped(tr("ensemble_missing"));
            return;
        }
        if (editOriginal.get() && !selected.equals(source.tracks())) {
            ImGui.textWrapped(tr("ensemble_fixed"));
            return;
        }
        var update=editOriginal.get()?new EnsembleUpdate(source,library):null;
        var suggestion=scenePreview.draw(model,template,selected,update,readOnly);
        if (suggestion!=null) {
            SoloRehearsal.stop();
            roles.clear();
            roles.addAll(suggestion.roles());
            if (!Objects.equals(formation,suggestion.formation())) layoutEditor.load(suggestion.formation());
            code=null;
            return;
        }
        if (editOriginal.get()) {
            SoloRehearsal.ensemble(model,new EnsembleRehearsal.Custom(template,selected,update),readOnly);
            ImGui.beginDisabled(readOnly || template.equals(source.template()));
            boolean apply=ImGui.button(tr("ensemble_apply"),-1,0);
            ImGui.endDisabled();
            if (apply) ActorAnimationAssetPanel.run(()->{
                SoloRehearsal.stop();
                update.apply(model,template,selected);
                source=EnsembleDraft.resolve(model,library,source.batch());
                roles.clear();
                roles.addAll(source.template().roles());
                code=null;
            });
            return;
        }
        SoloRehearsal.ensemble(model,new EnsembleRehearsal.Custom(template,selected),readOnly);
        ImGui.beginDisabled(readOnly);
        boolean add=ImGui.button(tr("ensemble_insert"),-1,0);
        ImGui.endDisabled();
        if (add) ActorAnimationAssetPanel.run(()->{
            SoloRehearsal.stop();
            insert(model,library,template,selected,model.getCurrentTime());
        });
    }
}
