package com.director.ui.timeline.render;

import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.actor.pose.ActorRootKeyframeEditing;
import imgui.ImGui;
import imgui.type.ImInt;
import java.util.List;
import org.joml.Vector3f;

/** Selected root keys are distinct from the playhead and from bone-local keys. */
public final class ActorRootKeyPropertyUI {
    public static void leave(){ActorRootTimelineRows.leaveInspection();}
    /** True when the properties panel would draw the root-key inspector first. */
    public static boolean isInspecting(TimelineModel model) {
        return model != null && ActorRootTimelineRows.inspection(model) != null;
    }
    record Selection(TimelineTrack owner,EntityClip clip,List<EntityClipKeyframe> keys,int mask) {}
    private static EntityClipKeyframe editing,snapshot;
    private static final float[][] values=new float[3][3];
    private static int interpolation;
    private static String message="";
    public static boolean render(TimelineModel model) {
        if(model==null) return false;
        var selection=ActorRootTimelineRows.inspection(model);
        if(selection==null) return false;
        render(model,selection);return true;
    }
    public static void renderExisting(TimelineModel model,TimelineTrack owner,EntityClip clip,EntityClipKeyframe key) {
        render(model,new Selection(owner,clip,List.of(key),key.getChannels()));
    }
    private static void render(TimelineModel model,Selection s) {
        ImGui.text(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.root_title", s.keys().size()));ImGui.textWrapped(s.owner().getName()+" · "+s.clip().getName());
        if (com.director.ui.properties.actor.ActorPropertyBreadcrumb.render(s.owner(), s.clip(), null,
                List.of(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.crumb_root"),
                        s.keys().size() == 1
                        ? String.format(java.util.Locale.ROOT, "%.3fs", s.keys().getFirst().getTime())
                        : com.director.i18n.ActorPropertyAdapterI18n.tr(
                                "gui.director.actor.key_inspector.crumb_keys", s.keys().size())))) return;
        ImGui.textWrapped(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.root_hint"));
        if(ImGui.button(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.back"))) {
            ActorRootTimelineRows.leaveInspection();model.selectItem(s.clip().getTimelineClip(),false);
            com.director.core.DirectorServices.get().uiSelection().setCurrentSelection(s.clip().getTimelineClip());return;
        }
        boolean writable=ActorRootKeyframeEditing.editable(model,s.owner(),s.clip())
                && !com.director.ui.actor.gizmo.ActorGizmoController.getInstance().isDragging()
                && !com.director.ui.actor.pose.ActorBoneGizmoController.getInstance().isDragging();
        if(!writable) ImGui.textWrapped(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.root_readonly"));
        if(s.keys().size()==1) {
            var key=s.keys().getFirst();
            if(editing!=key || snapshot==null || !snapshot.getPosition().equals(key.getPosition()) || !snapshot.getRotation().equals(key.getRotation())
                    || !snapshot.getScale().equals(key.getScale()) || snapshot.getTime()!=key.getTime() || snapshot.getInterpolation()!=key.getInterpolation()) {
                editing=key;snapshot=key.copy();interpolation=key.getInterpolation().ordinal();
                var v=List.of(key.getPosition(),key.getRotation(),key.getScale());
                for(int i=0;i<3;i++){values[i][0]=v.get(i).x;values[i][1]=v.get(i).y;values[i][2]=v.get(i).z;}message="";
            }
            ImGui.text(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.selected_time", key.getTime()));
            int mask=s.mask()&key.getChannels();
            ImGui.beginDisabled(!writable);
            String[] labels={
                    com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.world_position"),
                    com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.body_rotation"),
                    com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.body_scale")};
            boolean route=com.director.ui.actor.pose.ActorMovementSource.routeOwnsInterval(model,s.owner());
            for(int i=0;i<3;i++) if((mask&(1<<i))!=0) {ImGui.beginDisabled(route&&i<2);ImGui.inputFloat3(labels[i],values[i]);ImGui.endDisabled();}
            if (route) ImGui.textWrapped(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.movement.route_protected"));
            ImGui.beginDisabled(mask!=key.getChannels());
            var mode=new ImInt(interpolation);if(ImGui.combo(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.outgoing"),mode,java.util.Arrays.stream(TimelineInterpolation.values()).map(item -> com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.keys.mode." + item.name().toLowerCase(java.util.Locale.ROOT))).toArray(String[]::new))) interpolation=mode.get();
            ImGui.endDisabled();
            if(ImGui.button(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.root_apply"))) {
                int allowed=route?mask&4:mask;
                message=ActorRootKeyframeEditing.updateExisting(model,s.owner(),s.clip(),key,snapshot,allowed,new Vector3f(values[0]),new Vector3f(values[1]),new Vector3f(values[2]),TimelineInterpolation.values()[interpolation])
                        ? com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.applied")
                        : com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.rejected");
            }
            if (!route && (mask & EntityClipKeyframe.POSITION) != 0) {
                ImGui.separator();
                var nextPosKey = ActorRootKeyframeEditing.findNextPositionKeyframe(s.clip(), key);
                String[] motionLabels = { "自由插值 (直线/平滑)", "贴地行走 (强制贴合地面)", "智能寻路绕障 (自动绕墙/爬墙)" };
                var segMode = new ImInt(key.getSegmentMotionMode().ordinal());
                if (ImGui.combo("出段运动##actorSegMotion", segMode, motionLabels)) {
                    var chosen = EntityClipKeyframe.SegmentMotionMode.values()[segMode.get()];
                    if (chosen == EntityClipKeyframe.SegmentMotionMode.NAVIGATE && nextPosKey != null) {
                        var client = net.minecraft.client.MinecraftClient.getInstance();
                        var grid = client != null ? com.director.actor.path.ActorKeyframeNavigator.TerrainGrid.fromWorld(client.world) : null;
                        var res = com.director.actor.path.ActorKeyframeNavigator.solve(key.getPosition(), nextPosKey.getPosition(), grid);
                        if (res.found()) {
                            ActorRootKeyframeEditing.updateSegmentMotion(model, s.owner(), s.clip(), key, chosen, res.waypoints(), res.usedClimb());
                            message = res.message();
                        } else {
                            ActorRootKeyframeEditing.updateSegmentMotion(model, s.owner(), s.clip(), key, chosen, List.of(), false);
                            message = res.message();
                        }
                    } else {
                        ActorRootKeyframeEditing.updateSegmentMotion(model, s.owner(), s.clip(), key, chosen, key.getNavigatedWaypoints(), key.isNavigatedHasClimb());
                        message = chosen == EntityClipKeyframe.SegmentMotionMode.NAVIGATE && nextPosKey == null
                                ? "已设为智能寻路（请在后续时间点添加下一个位置关键帧后烘焙）"
                                : "已更新出段运动模式";
                    }
                }
                if (key.getSegmentMotionMode() == EntityClipKeyframe.SegmentMotionMode.NAVIGATE) {
                    if (nextPosKey == null) {
                        ImGui.textDisabled("需在后续时间点存在下一个位置关键帧才可烘焙寻路。");
                    } else {
                        if (ImGui.button("重新烘焙寻路路径##bakeActorNav")) {
                            var client = net.minecraft.client.MinecraftClient.getInstance();
                            var grid = client != null ? com.director.actor.path.ActorKeyframeNavigator.TerrainGrid.fromWorld(client.world) : null;
                            var res = com.director.actor.path.ActorKeyframeNavigator.solve(key.getPosition(), nextPosKey.getPosition(), grid);
                            if (res.found()) {
                                ActorRootKeyframeEditing.updateSegmentMotion(model, s.owner(), s.clip(), key,
                                        EntityClipKeyframe.SegmentMotionMode.NAVIGATE, res.waypoints(), res.usedClimb());
                            }
                            message = res.message();
                        }
                        int wpCount = key.getNavigatedWaypoints().size();
                        if (wpCount >= 2) {
                            ImGui.textDisabled(key.isNavigatedHasClimb()
                                    ? "当前已烘焙 " + wpCount + " 个航点（含爬墙翻越段）"
                                    : "当前已烘焙 " + wpCount + " 个航点（地面绕障）");
                        } else {
                            ImGui.textDisabled("尚未烘焙航点，当前回退为直线插值。");
                        }
                    }
                }
            }
            ImGui.endDisabled();
        } else ImGui.textWrapped(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.batch"));
        ImGui.beginDisabled(!writable);
        if(ImGui.button(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.root_delete"))) {
            ActorRootKeyframeEditing.deleteChannels(model,s.owner(),s.clip(),s.keys(),s.mask());ActorRootTimelineRows.leaveInspection();
        }
        ImGui.endDisabled();if(!message.isEmpty()) ImGui.textWrapped(message);
    }
}
