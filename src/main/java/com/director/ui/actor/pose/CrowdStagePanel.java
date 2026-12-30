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
    private static final ImInt shape=new ImInt();
    private static final ImBoolean useActor=new ImBoolean(false);
    private static final int[] count={8},seed={42};
    private static final float[] spacing={2},clearance={3},duration={20};
    private static CrowdStage.Plan plan;
    private static UUID focus;
    private static long world;
    private static String error="";

    static void reset() { plan=null; error=""; }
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
        var terrain=new ActorGroundTerrain(mc.world,new ActorCollisionDimensions(.6,1.8));
        return CrowdStage.preview(layout,feet(entity),entity.getYaw(),model.getCurrentTime(),terrain,busy);
    }

    static UUID draw(TimelineModel model,UUID selected,boolean readOnly) {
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
        UUID anchor=useActor.get()?selected:null;
        if (useActor.get() && selected==null) { reset(); ImGui.textWrapped(text("missing")); return null; }
        var layout=new CrowdStage.Layout(CrowdStage.Shape.values()[shape.get()],count[0],spacing[0],
                clearance[0],seed[0],duration[0]);
        var previews=ActorPreviewManager.getInstance();
        if (plan!=null && (!layout.equals(plan.layout()) || !Objects.equals(focus,anchor)
                || plan.start()!=model.getCurrentTime() || previews.worldRevision()!=world)) reset();
        ImGui.beginDisabled(readOnly);
        try {
            if (ImGui.button(text("preview"),-1,0)) {
                reset();
                try {
                    plan=preview(model,layout,anchor);
                    focus=anchor;
                    world=previews.worldRevision();
                } catch (IllegalArgumentException e) { error=e.getMessage(); }
            }
            if (plan!=null) {
                diagram(plan);
                ImGui.textWrapped(text("legend"));
                if (ImGui.button(text("create"),-1,0)) {
                    try {
                        var current=preview(model,layout,anchor);
                        if (!plan.equals(current) || world!=previews.worldRevision())
                            throw new IllegalArgumentException(text("changed"));
                        var group=CrowdStage.create(model,ActorRegistryManager.getInstance(),plan,text("group"));
                        reset();
                        return group.getGroupId();
                    } catch (RuntimeException e) { plan=null; error=e.getMessage(); }
                }
            }
            if (error!=null && !error.isEmpty()) ImGui.textWrapped(error);
            return null;
        } finally { ImGui.endDisabled(); }
    }

    private static void diagram(CrowdStage.Plan p) {
        float w=Math.max(1,ImGui.getContentRegionAvailX()),h=Math.min(w,180);
        float x=ImGui.getCursorScreenPosX(),y=ImGui.getCursorScreenPosY();
        ImGui.dummy(w,h);
        var draw=ImGui.getWindowDrawList();
        draw.addRectFilled(x,y,x+w,y+h,0xff282321);
        double extent=1;
        for (var s:p.spots()) extent=Math.max(extent,Math.max(Math.abs(s.x()-p.center().x),Math.abs(s.z()-p.center().z)));
        float scale=(float)(h*.43/extent);
        x+=w/2; y+=h/2;
        draw.addCircleFilled(x,y,4,0xff42bafa);
        for (var s:p.spots()) draw.addCircleFilled(x+(float)(s.x()-p.center().x)*scale,
                y+(float)(s.z()-p.center().z)*scale,3,0xffbddf52);
    }
}
