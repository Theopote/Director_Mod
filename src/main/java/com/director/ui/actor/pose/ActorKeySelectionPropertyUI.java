package com.director.ui.actor.pose;

import com.director.timeline.model.TimelineModel;
import com.director.actor.animation.asset.*;
import imgui.ImGui;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import java.util.*;

/** Inspects authored keys, separately from the evaluated pose at the playhead. */
public final class ActorKeySelectionPropertyUI {
    private static final ActorKeyframeTimePanel timePanel=new ActorKeyframeTimePanel();
    private static final ActorKeyframeInterpolationPanel interpolationPanel = new ActorKeyframeInterpolationPanel();
    private static ActorAnimationEditContext editing;
    private static ActorAnimationAuthoringService.Key editingKey;
    private static Object original;
    private static final float[] value=new float[3];
    private static String message="";
    private ActorKeySelectionPropertyUI() {}
    public static boolean render(TimelineModel model) {
        if(model==null) return false;
        var state=ActorKeyframeSelection.getInstance().snapshot(model);
        if(state==null || !state.focused() || state.keys().isEmpty()) {editing=null;return false;}
        var context=ActorAnimationEditContext.capture(model,state.owner(),state.clip());
        ImGui.text(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.bone_title", state.keys().size()));
        ImGui.textWrapped(state.owner().getName()+" · "+state.asset().name());
        var keyDetail = state.keys().size() == 1
                ? List.of(state.keys().getFirst().boneId(), state.keys().getFirst().channel().name(),
                    String.format(Locale.ROOT, "%.3fs", state.keys().getFirst().time()))
                : List.of(com.director.i18n.ActorPropertyAdapterI18n.tr(
                        "gui.director.actor.key_inspector.crumb_keys", state.keys().size()));
        if (com.director.ui.properties.actor.ActorPropertyBreadcrumb.render(
                state.owner(), state.clip(), state.asset().id(), keyDetail)) return true;
        ImGui.textWrapped(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.bone_hint"));
        if(ImGui.button(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.back"))) {
            var wrapper = ActorEmbeddedAnimation.visibleOwner(state.owner(), state.clip());
            model.selectItem(wrapper, false);
            com.director.core.DirectorServices.get().uiSelection().setCurrentSelection(wrapper);
            ActorKeyframeSelection.getInstance().replace(model,state.owner(),state.clip(),state.asset(),state.keys(),false);
            editing=null;return true;
        }
        boolean writable=context!=null && context.isCurrent() && !ActorBonePropertiesPanel.hasNumericDraft()
                && !ActorBoneGizmoController.getInstance().isDragging();
        if(!writable) ImGui.textWrapped(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.bone_readonly"));
        Float delta=timePanel.render(context,state.keys(),writable);
        if(delta!=null) {
            var moved=state.keys().stream().map(k->new ActorAnimationAuthoringService.Key(k.boneId(),k.channel(),k.time()+delta)).toList();
            ActorKeyframeSelection.getInstance().replace(model,state.owner(),state.clip(),state.asset(),moved,true);
            return true;
        }
        interpolationPanel.render(context,state.keys(),writable);
        if(state.keys().size()==1) {
            var key=state.keys().getFirst();var track=state.asset().findBoneTrack(key.boneId()).orElseThrow();
            ChannelKeyframe<?> frame=switch(key.channel()) {
                case TRANSLATION->track.translation().findAt(key.time()).orElseThrow();
                case ROTATION->track.rotation().findAt(key.time()).orElseThrow();
                case SCALE->track.scale().findAt(key.time()).orElseThrow();
            };
            Object current=frame.value();
            if(!Objects.equals(editing,context)||!Objects.equals(editingKey,key)||!Objects.equals(original,current)) {
                editing=context;editingKey=key;original=current;
                var v=current instanceof Quaternionf q?q.getEulerAnglesXYZ(new Vector3f()).mul((float)(180/Math.PI)):new Vector3f((Vector3f)current);
                value[0]=v.x;value[1]=v.y;value[2]=v.z;message="";
            }
            ImGui.text(key.boneId()+" · "+key.channel());
            ImGui.beginDisabled(!writable);
            ImGui.inputFloat3(com.director.i18n.ActorPropertyAdapterI18n.tr(key.channel()==ActorAnimationAuthoringService.Channel.ROTATION
                    ? "gui.director.actor.key_inspector.local_rotation" : "gui.director.actor.key_inspector.local_xyz"), value);
            if(ImGui.button(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.bone_apply"))) {
                Object next=key.channel()==ActorAnimationAuthoringService.Channel.ROTATION
                    ?new Quaternionf().rotationXYZ((float)Math.toRadians(value[0]),(float)Math.toRadians(value[1]),(float)Math.toRadians(value[2]))
                    :new Vector3f(value);
                message=com.director.i18n.ActorPropertyAdapterI18n.tr(ActorAnimationAuthoringService.setValue(context,key,next)
                        ? "gui.director.actor.key_inspector.applied_undo" : "gui.director.actor.key_inspector.rejected_value");
            }
            ImGui.endDisabled();
        } else ImGui.textWrapped(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.multi_hint"));
        ImGui.beginDisabled(!writable);
        if(ImGui.button(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.key_inspector.bone_delete"))) {
            if(ActorAnimationAuthoringService.delete(context,state.keys()))
                ActorKeyframeSelection.getInstance().replace(model,state.owner(),state.clip(),state.asset(),List.of(),false);
        }
        ImGui.endDisabled();if(!message.isEmpty()) ImGui.textWrapped(message);
        return true;
    }
}
