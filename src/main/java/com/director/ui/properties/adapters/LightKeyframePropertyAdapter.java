package com.director.ui.properties.adapters;
import com.director.lighting.*;
import com.director.ui.lighting.*;
import com.director.ui.panels.LightsPanel;
import com.director.ui.properties.Card;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.commands.*;
import com.director.timeline.model.TimelineInterpolation;
import imgui.ImGui;
import imgui.type.ImInt;
public final class LightKeyframePropertyAdapter implements IPropertyAdapter<LightKeyframe> {
    private final LightParameterControls controls=new LightParameterControls();
    private LightKeyframe dragKey;
    private float dragStartTime = Float.NaN;
    @Override public String getAdapterName() {return LightsPanel.tr("key_properties");}
    @Override public Class<LightKeyframe> getTargetType() {return LightKeyframe.class;}
    @Override public boolean renderProperties(LightKeyframe key) {
        var model=PointLightEditor.model();if(model==null) return false;
        LightTimelineClip owner=null;
        for(var track:model.getTracks()) for(var clip:track.getClips())
            if(clip instanceof LightTimelineClip light && light.getClipKeyframes().contains(key)) owner=light;
        if(owner==null) {PointLightParameterEditing.finish();dragKey=null;dragStartTime=Float.NaN;return false;}
        var clip=owner;var track=model.findTrackForClip(clip);
        if (track == null) { PointLightParameterEditing.finish(); return false; }
        if (dragKey != key) { dragKey = key; dragStartTime = Float.NaN; }
        boolean exporting = com.director.export.video.VideoExportManager.getInstance().isExporting();
        boolean gizmoDragging = com.director.client.gizmo.GizmoManager.get().isDraggingHandle();
        boolean locked=track.isLocked() || exporting || gizmoDragging;
        UITheme.title(Icons.LIGHTBULB + " " + getAdapterName());
        if (locked) {
            com.director.ui.feedback.InlineNotice.drawReason(track.isLocked() ? "灯光轨道已锁定，当前不可编辑"
                    : exporting ? "视频导出进行中，当前不可编辑" : "正在拖拽场景 Gizmo 手柄");
        }
        if (Card.begin("light.keyframe.timing", LightsPanel.tr("key_properties"))) {
            ImGui.textWrapped(LightsPanel.tr("key_hint"));
            ImGui.beginDisabled(locked);
            float[] time={key.getTime()};
            PropertyRow.field(LightsPanel.tr("time"));
            if(ImGui.dragFloat("##light_time",time,.01f,clip.getStartTime(),clip.getEndTime(),"%.2fs") && Float.isFinite(time[0])) {
                PointLightParameterEditing.finish();
                if (!Float.isFinite(dragStartTime)) {
                    dragStartTime = key.getTime();
                }
                float clamped = Math.max(clip.getStartTime(), Math.min(clip.getEndTime(), time[0]));
                key.setTime(clamped);
                PointLightRuntime.update(model);
            }
            if (ImGui.isItemDeactivatedAfterEdit() && Float.isFinite(dragStartTime)) {
                float fromTime = dragStartTime;
                float toTime = key.getTime();
                dragStartTime = Float.NaN;
                if (Math.abs(toTime - fromTime) > 1e-5f) {
                    key.setTime(fromTime);
                    TimelineCommandBridge.execute(new MoveClipKeyframeCommand(model, track, clip, key, fromTime, toTime));
                }
            }
            var modes=TimelineInterpolation.values();String[] labels=java.util.Arrays.stream(modes).map(TimelineInterpolation::getDisplayName).toArray(String[]::new);
            var mode=new ImInt(key.getInterpolation().ordinal());
            PropertyRow.field(LightsPanel.tr("interpolation"));
            if(ImGui.combo("##light_interpolation",mode,labels)) {
                PointLightParameterEditing.finish();TimelineCommandBridge.execute(new ChangeClipKeyframeInterpolationCommand(model,track,clip,key,modes[mode.get()]));
            }
            ImGui.textWrapped(LightsPanel.tr("transition_hint"));
            ImGui.endDisabled();
        }
        Card.end();
        var sceneLight=model.getPointLight(key.value().id());
        var editable=sceneLight==null?key.value():key.value().withRig(sceneLight.rig()).inGroup(sceneLight.group());
        if (Card.begin("light.keyframe.params", LightsPanel.tr("properties"))) {
            controls.render(editable,locked,value -> PointLightParameterEditing.previewKey(model,clip,key,value),PointLightParameterEditing::finish);
        }
        Card.end();
        return false;
    }
}
