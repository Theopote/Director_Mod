package com.director.ui.properties.adapters;
import com.director.lighting.*;
import com.director.ui.lighting.*;
import com.director.ui.panels.LightsPanel;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.timeline.commands.*;
import com.director.ui.selection.SelectionType;
import imgui.ImGui;
/** Clip interval plus scene defaults; keyframes have their own property target. */
public final class LightTimelineClipPropertyAdapter implements IPropertyAdapter<LightTimelineClip> {
    private final PointLightPropertyAdapter baseProperties=new PointLightPropertyAdapter();
    private LightEffectControls effects=new LightEffectControls();
    private LightTimelineClip effectOwner;
    private final LightRigControls rigControls=new LightRigControls();
    @Override public String getAdapterName() {return LightsPanel.tr("clip_properties");}
    @Override public Class<LightTimelineClip> getTargetType() {return LightTimelineClip.class;}
    @Override public boolean renderProperties(LightTimelineClip clip) {
        var model=PointLightEditor.model();if(model==null) return false;
        var track=model.findTrackForClip(clip);if(!LightLifecycle.containsClip(model,clip)) return false;
        var base=model.getPointLight(clip.lightId());if(base==null) return false;
        boolean locked=track.isLocked() || com.director.export.video.VideoExportManager.getInstance().isExporting();
        ImGui.beginDisabled(locked);
        if(effectOwner!=clip) {effectOwner=clip;effects=new LightEffectControls();}
        ImGui.pushID(System.identityHashCode(clip));
        var nextEffect=effects.render(clip.effect());
        if(ImGui.button(LightsPanel.tr("apply_effect")) && !nextEffect.equals(clip.effect())) {
            PointLightParameterEditing.finish();
            var beforeEffect=clip.effect();
            TimelineCommandBridge.execute(new StateChangeCommand(model,"Edit light effect",
                    () -> {clip.setEffect(beforeEffect);PointLightRuntime.update(model);},
                    () -> {clip.setEffect(nextEffect);PointLightRuntime.update(model);}));
        }
        ImGui.popID();
        float[] start={clip.getStartTime()},end={clip.getEndTime()};
        PropertyRow.field(LightsPanel.tr("start"));
        boolean changed=ImGui.dragFloat("##light_start",start,.01f);
        PropertyRow.field(LightsPanel.tr("end"));
        changed |= ImGui.dragFloat("##light_end",end,.01f);
        if(changed && Float.isFinite(start[0]) && Float.isFinite(end[0]) && start[0]>=0 && end[0]>=start[0]+.05f) {
            PointLightParameterEditing.finish();
            var before=clip.captureState();
            float newStart=start[0],newEnd=end[0];
            clip.setTimeRange(newStart,newEnd);var after=clip.captureState();
            TimelineCommandBridge.execute(new StateChangeCommand(model,"Resize light clip",
                () -> {clip.restoreState(before);PointLightRuntime.update(model);},
                () -> {clip.restoreState(after);PointLightRuntime.update(model);}));
        }
        if (clip.turnOn() != null) {
            ImGui.textWrapped(LightsPanel.tr("turn_on_time", clip.turnOn().start(), clip.turnOn().end()));
            if (ImGui.button(LightsPanel.tr("clear_clip_turn_on"))) {
                PointLightParameterEditing.finish();
                TimelineCommandBridge.execute(StaggerLightCommand.clear(model,
                        java.util.List.of(new StaggerLightCommand.Target(clip, base))));
            }
        }
        ImGui.endDisabled();
        float time=model.getCurrentTime();
        ImGui.beginDisabled(locked || time<clip.getStartTime() || time>clip.getEndTime());
        if(ImGui.button(LightsPanel.tr("add_key"))) {
            PointLightParameterEditing.finish();
            var key=clip.findKeyframeAt(time,1e-4f);
            if(key==null) {key=new LightKeyframe(time,clip.sample(base,time));TimelineCommandBridge.execute(new AddClipKeyframeCommand(model,track,clip,key));}
            model.setPlaying(false);model.selectItem(key,false);
            com.director.core.DirectorServices.get().uiSelection().setSelection(SelectionType.KEYFRAME,key);
        }
        ImGui.endDisabled();
        ImGui.separator();
        var keys=clip.getClipKeyframes();
        if(keys.isEmpty()) {
            ImGui.textWrapped(LightsPanel.tr("base_hint"));
            ImGui.beginDisabled(locked);
            baseProperties.renderProperties(base);
            ImGui.endDisabled();
        } else {
            rigControls.render(base,locked);
            ImGui.textWrapped(LightsPanel.tr("animation_hint"));
            for(var item:keys) {
                var key=(LightKeyframe)item;
                ImGui.pushID(key.getId().toString());
                String label=String.format(java.util.Locale.ROOT,"%.3f s · %s %.2f",key.getTime(),LightsPanel.tr("brightness"),key.value().brightness());
                if(ImGui.selectable(label,false)) {
                    PointLightParameterEditing.finish();model.setPlaying(false);model.setCurrentTime(key.getTime());model.selectItem(key,false);
                    com.director.core.DirectorServices.get().uiSelection().setSelection(SelectionType.KEYFRAME,key);
                    PointLightRuntime.update(model);
                }
                ImGui.popID();
            }
        }
        return false;
    }
}
