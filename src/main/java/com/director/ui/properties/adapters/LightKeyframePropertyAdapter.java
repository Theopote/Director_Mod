package com.director.ui.properties.adapters;
import com.director.lighting.*;
import com.director.ui.lighting.*;
import com.director.ui.panels.LightsPanel;
import com.director.ui.properties.Card;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.selection.SelectionType;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.commands.*;
import com.director.timeline.model.TimelineInterpolation;
import imgui.ImGui;
import imgui.type.ImInt;
import java.util.Comparator;
import java.util.List;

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

            // Prev / Next keyframe navigation + Delete keyframe
            List<LightKeyframe> sortedKeys = clip.getClipKeyframes().stream()
                    .filter(k -> k instanceof LightKeyframe)
                    .map(k -> (LightKeyframe) k)
                    .sorted(Comparator.comparing(LightKeyframe::getTime))
                    .toList();
            int curIdx = sortedKeys.indexOf(key);
            float spx = ImGui.getStyle().getItemSpacing().x;
            float btnW = Math.max(UITheme.scaled(48f), (ImGui.getContentRegionAvailX() - spx * 2f) / 3f);
            float btnH = UITheme.Spacing.BUTTON_HEIGHT;

            ImGui.beginDisabled(curIdx <= 0);
            if (ImGui.button("上一帧##light_kf_prev", btnW, btnH) && curIdx > 0) {
                selectKeyframe(model, sortedKeys.get(curIdx - 1));
            }
            ImGui.endDisabled();
            ImGui.sameLine();
            ImGui.beginDisabled(curIdx < 0 || curIdx >= sortedKeys.size() - 1);
            if (ImGui.button("下一帧##light_kf_next", btnW, btnH) && curIdx >= 0 && curIdx < sortedKeys.size() - 1) {
                selectKeyframe(model, sortedKeys.get(curIdx + 1));
            }
            ImGui.endDisabled();
            ImGui.sameLine();
            ImGui.beginDisabled(locked);
            if (ImGui.button("删除帧##light_kf_del", btnW, btnH)) {
                PointLightParameterEditing.finish();
                TimelineCommandBridge.execute(new RemoveClipKeyframeCommand(model, track, clip, key));
                PointLightRuntime.invalidateLogicCache();
                PointLightRuntime.update(model);
                model.selectItem(clip, false);
                com.director.core.DirectorServices.get().uiSelection().setSelection(SelectionType.CLIP, clip);
                ImGui.endDisabled();
                Card.end();
                return false;
            }
            ImGui.endDisabled();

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
                PointLightRuntime.invalidateLogicCache();
                PointLightRuntime.update(model);
            }
            if (ImGui.isItemDeactivatedAfterEdit() && Float.isFinite(dragStartTime)) {
                float fromTime = dragStartTime;
                float toTime = key.getTime();
                dragStartTime = Float.NaN;
                if (Math.abs(toTime - fromTime) > 1e-5f) {
                    key.setTime(fromTime);
                    TimelineCommandBridge.execute(new MoveClipKeyframeCommand(model, track, clip, key, fromTime, toTime));
                    PointLightRuntime.invalidateLogicCache();
                    PointLightRuntime.update(model);
                }
            }
            var modes=TimelineInterpolation.values();String[] labels=java.util.Arrays.stream(modes).map(TimelineInterpolation::getDisplayName).toArray(String[]::new);
            var mode=new ImInt(key.getInterpolation().ordinal());
            PropertyRow.field(LightsPanel.tr("interpolation"));
            if(ImGui.combo("##light_interpolation",mode,labels)) {
                PointLightParameterEditing.finish();
                TimelineCommandBridge.execute(new ChangeClipKeyframeInterpolationCommand(model,track,clip,key,modes[mode.get()]));
                PointLightRuntime.invalidateLogicCache();
                PointLightRuntime.update(model);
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

    private static void selectKeyframe(com.director.timeline.model.TimelineModel model, LightKeyframe target) {
        PointLightParameterEditing.finish();
        model.setPlaying(false);
        model.setCurrentTime(target.getTime());
        model.selectItem(target, false);
        com.director.core.DirectorServices.get().uiSelection().setSelection(SelectionType.KEYFRAME, target);
        PointLightRuntime.update(model);
    }
}
