package com.director.ui.actor.pose;

import com.director.actor.ActorRegistryManager;
import com.director.actor.animation.ActorPerformance;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.pack.*;
import com.director.actor.animation.pack.EnsembleTemplate.Role;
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
    private final ImInt shape=new ImInt();
    private final float[] spacing={2},heading={0};
    private final ImBoolean inward=new ImBoolean(false);

    private void layout(EnsembleTemplate template) {
        var f=template.formation();
        shape.set(f==null?0:f.shape().ordinal()+1);
        spacing[0]=f==null?2:f.spacing();
        heading[0]=f==null?0:f.yaw();
        inward.set(f!=null && f.faceCenter());
    }

    private EnsembleTemplate.Formation formation() {
        ImGui.setNextItemWidth(-1);
        if (ImGui.combo("##ensembleFormation",shape,new String[]{tr("ensemble_keep"),tr("ensemble_line"),
                tr("ensemble_column"),tr("ensemble_ring")})) code=null;
        if (shape.get()==0) return null;
        ImGui.textWrapped(tr("ensemble_anchor"));
        if (ImGui.sliderFloat(tr("ensemble_spacing"),spacing,1,12,"%.2f",imgui.flag.ImGuiSliderFlags.AlwaysClamp)) code=null;
        if (ImGui.sliderFloat(tr("ensemble_heading"),heading,-180,180,"%.1f°",imgui.flag.ImGuiSliderFlags.AlwaysClamp)) code=null;
        if (ImGui.checkbox(tr("ensemble_inward"),inward)) code=null;
        if (!Float.isFinite(spacing[0])) spacing[0]=2;
        if (!Float.isFinite(heading[0])) heading[0]=0;
        var layout=new EnsembleTemplate.Formation(EnsembleTemplate.Shape.values()[shape.get()-1],spacing[0],heading[0],inward.get());
        drawLayout(layout);
        return layout;
    }

    private void drawLayout(EnsembleTemplate.Formation layout) {
        var slots=new EnsembleFormation.Slot[roles.size()];
        float minX=0,maxX=0,minZ=0,maxZ=0;
        for (int i=0;i<slots.length;i++) {
            var spot=EnsembleFormation.slot(layout,slots.length,i,layout.yaw());
            slots[i]=spot;
            minX=Math.min(minX,spot.x());
            maxX=Math.max(maxX,spot.x());
            minZ=Math.min(minZ,spot.z());
            maxZ=Math.max(maxZ,spot.z());
        }
        float unit=ImGui.getTextLineHeight(),w=ImGui.getContentRegionAvailX();
        if (w<unit*4) return;
        float h=unit*(4+1.8f*(maxZ-minZ)/layout.spacing());
        float x=ImGui.getCursorScreenPosX(),y=ImGui.getCursorScreenPosY();
        ImGui.dummy(w,h);
        var draw=ImGui.getWindowDrawList();
        draw.addRectFilled(x,y,x+w,y+h,0xff302b25,4);
        float scale=Math.min((w-3*unit)/Math.max(.01f,maxX-minX),(h-3*unit)/Math.max(.01f,maxZ-minZ));
        float radius=Math.min(unit*.62f,scale*layout.spacing()*.35f);
        for (int i=0;i<slots.length;i++) {
            var spot=slots[i];
            float cx=x+w/2+(spot.x()-(minX+maxX)/2)*scale;
            float cy=y+h/2+(spot.z()-(minZ+maxZ)/2)*scale;
            double radians=Math.toRadians(spot.yaw());
            float dx=-(float)Math.sin(radians)*radius,dz=(float)Math.cos(radians)*radius;
            int color=i==0?0xff55cdff:0xffc8c765;
            draw.addTriangleFilled(cx+dx*1.75f,cy+dz*1.75f,cx+dx*.85f-dz*.44f,cy+dz*.85f+dx*.44f,
                    cx+dx*.85f+dz*.44f,cy+dz*.85f-dx*.44f,color);
            draw.addCircleFilled(cx,cy,radius,color);
            String label=String.valueOf((char)('A'+i));
            draw.addText(cx-ImGui.calcTextSize(label).x/2,cy-unit/2,0xff201b15,label);
        }
    }
    private String title;
    private String loadError;
    private EnsembleDraft source;
    private final ImBoolean editOriginal=new ImBoolean(false);
    private record Drag(int row,float x,float span,float delay) {}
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
        layout(template);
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

    private void bars(TimelineModel model) {
        if (!ImGui.isMouseDown(0)) drag=null;
        float span=5;
        if (drag!=null) span=drag.span();
        else for (var role:roles) span=Math.max(span,role.end()*1.15f);
        ImGui.textDisabled(String.format(Locale.ROOT,"0 – %.2f s",span));
        float row=ImGui.getTextLineHeightWithSpacing()+4;
        float x=ImGui.getCursorScreenPosX(),y=ImGui.getCursorScreenPosY();
        float width=Math.max(1,ImGui.getContentRegionAvailX()-row);
        ImGui.invisibleButton("##ensembleBars",width+row,row*roles.size());
        if (!ImGui.isItemActive()) drag=null;
        float left=x+row;
        var draw=ImGui.getWindowDrawList();
        for (int i=0;i<roles.size();i++) {
            var r=roles.get(i);
            float top=y+i*row;
            float a=left+width*r.delay()/span,b=left+width*r.end()/span;
            boolean hover=ImGui.isItemHovered() && ImGui.getMousePosY()>=top && ImGui.getMousePosY()<top+row
                    && ImGui.getMousePosX()>=a && ImGui.getMousePosX()<=Math.max(a+5,b);
            if (hover && ImGui.isMouseClicked(0)) drag=new Drag(i,ImGui.getMousePosX(),span,r.delay());
            boolean active=drag!=null && drag.row()==i;
            if (active && ImGui.isMouseDragging(0)) {
                float delay=draggedDelay(drag.delay(),(ImGui.getMousePosX()-drag.x())*span/width);
                if (delay!=r.delay()) {
                    r=new Role(r.name(),r.recipe(),r.speed(),delay,r.gaze());
                    roles.set(i,r);
                    code=null;
                    a=left+width*delay/span;
                    b=left+width*r.end()/span;
                }
            }
            if (hover || active) ImGui.setTooltip(String.format(Locale.ROOT,"%s  %.2f – %.2f s",r.name(),r.delay(),r.end()));
            draw.addText(x,top+1,0xffeeeeee,String.valueOf((char)('A'+i)));
            draw.addRectFilled(left,top,left+width,top+row-3,0xff393430,3);
            if (a<left+width) {
                float right=Math.min(left+width,Math.max(b,a+5));
                draw.addRectFilled(a,top,right,top+row-3,active||hover?0xff997227:0xff775432,3);
                draw.pushClipRect(a,top,right,top+row-3,true);
                try { draw.addText(a+3,top+1,0xffffffff,r.name()); }
                finally { draw.popClipRect(); }
            }
        }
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
        var formation=formation();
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
                ImGui.sliderFloat(tr("ensemble_delay"),delay,0,60,"%.2f s",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
                ImGui.sliderFloat(tr("rate"),speed,.25f,4,"%.2fx",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
                var gaze=new ImInt(role.gaze()<0?0:role.gaze()<i?role.gaze()+1:role.gaze());
                var targets=new String[roles.size()];
                targets[0]=tr("ensemble_none");
                for (int j=0;j<roles.size();j++) if (i!=j) targets[j<i?j+1:j]=tr("ensemble_gaze")+" "+(char)('A'+j);
                ImGui.setNextItemWidth(-1);
                ImGui.combo("##gaze",gaze,targets);
                int target=gaze.get()<=i?gaze.get()-1:gaze.get();
                if (!Float.isFinite(speed[0])) speed[0]=role.speed();
                if (!Float.isFinite(delay[0])) delay[0]=role.delay();
                var next=new Role(role.name(),role.recipe(),speed[0],delay[0],target);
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
            roles.replaceAll(r->r.gaze()<roles.size()?r:new Role(r.name(),r.recipe(),r.speed(),r.delay(),-1));
            code=null;
            return;
        }
        var template=new EnsembleTemplate(roles,formation);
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
        if (editOriginal.get()) {
            if (!selected.equals(source.tracks())) {
                ImGui.textWrapped(tr("ensemble_fixed"));
                return;
            }
            var update=new EnsembleUpdate(source,library);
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
