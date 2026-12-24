package com.director.ui.properties.adapters;

import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.Card;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.properties.actor.ActorClipInspectorGesture;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.entity.EntityTransformClip;
import imgui.ImGui;
import imgui.type.ImInt;
import org.joml.Vector3f;

/** Selected clip endpoints; keyed transforms are edited at the playhead instead. */
public class EntityTransformClipPropertyAdapter implements IPropertyAdapter<EntityTransformClip> {
    private final ActorClipInspectorGesture gesture = new ActorClipInspectorGesture();
    @Override public Class<EntityTransformClip> getTargetType() { return EntityTransformClip.class; }
    @Override public boolean renderProperties(EntityTransformClip source) {
        var draft = gesture.begin(source);
        if (!(draft instanceof EntityTransformClip clip)) { gesture.end(); return false; }
        UITheme.title(Icons.SMILE + " " + ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.title"));
        ImGui.text(ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.range", source.getStartTime(), source.getEndTime()));
        boolean keyed = !source.getKeyframes().isEmpty();
        if (keyed) ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.keyed"));
        ImGui.beginDisabled(keyed);
        if (Card.begin("entity_transform_clip.interpolation_section", ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.interpolation_section"))) {
            var modes = TimelineInterpolation.values();
            var index = new ImInt(clip.getInterpolation().ordinal());
            String[] labels = java.util.Arrays.stream(modes).map(TimelineInterpolation::getDisplayName).toArray(String[]::new);
            PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.interpolation"));
            boolean changed = ImGui.combo("##transformInterpolation", index, labels);
            if (changed) clip.setInterpolation(modes[index.get()]);
            gesture.observe("interpolation", changed);
        }
        Card.end();
        if (Card.begin("entity_transform_clip.from", ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.from"))) {
            vector(ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.position") + "##transformFromPosition", clip.getFromPos(), clip::setFromPos, 0.1f);
            rotation("##transformFrom", clip.getFromRot(), clip::setFromRot);
            vector(ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.scale") + "##transformFromScale", clip.getFromScale(), clip::setFromScale, 0.01f, 1f);
        }
        Card.end();
        if (Card.begin("entity_transform_clip.to", ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.to"))) {
            vector(ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.position") + "##transformToPosition", clip.getToPos(), clip::setToPos, 0.1f);
            rotation("##transformTo", clip.getToRot(), clip::setToRot);
            vector(ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.scale") + "##transformToScale", clip.getToScale(), clip::setToScale, 0.01f, 1f);
        }
        Card.end();
        ImGui.endDisabled();
        // Legacy followPath metadata is not consumed by EntityClipSampler.
        ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.route_hint"));
        if (clip.isFollowPath() || clip.getPathId() != null)
            ImGui.textDisabled(ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.legacy_path", clip.getPathId()));
        gesture.end();
        com.director.ui.properties.actor.ActorRootKeyframePropertyUI.render(source);
        return false; // The transaction marks the model dirty exactly once.
    }
    private void vector(String label, Vector3f target, VectorSetter setter, float speed) {
        vector(label, target, setter, speed, null);
    }

    private void vector(String label, Vector3f target, VectorSetter setter, float speed, Float reset) {
        float[] values = {target.x, target.y, target.z};
        int id = label.indexOf("##");
        PropertyRow.field(label.substring(0, id));
        boolean changed = ImGui.dragFloat3(label.substring(id), values, speed, 0f, 0f, "%.2f");
        if (reset != null && com.director.ui.properties.NumericFieldReset.applyAll(values, reset)) changed = true;
        // dragFloat3 right-click restores the whole XYZ vector (not a single axis).
        if (reset != null) com.director.ui.properties.NumericFieldReset.hover(
                ActorPropertyAdapterI18n.tr("gui.director.actor.numeric.scale_vector_tip"), "1");
        if (changed) setter.set(values[0], values[1], values[2]);
        gesture.observe(label, changed);
    }

    private void rotation(String idPrefix, Vector3f target, VectorSetter setter) {
        float yaw = degree(DirectorLang.Properties.AdapterActor.LiveTransform.YAW, idPrefix + "Yaw", target.x, -180f, 180f);
        float pitch = degree(DirectorLang.Properties.AdapterActor.LiveTransform.PITCH, idPrefix + "Pitch", target.y, -90f, 90f);
        float roll = degree(DirectorLang.Properties.AdapterActor.LiveTransform.ROLL, idPrefix + "Roll", target.z, -180f, 180f);
        if (yaw != target.x || pitch != target.y || roll != target.z) setter.set(yaw, pitch, roll);
    }

    private float degree(String labelKey, String id, float current, float min, float max) {
        float[] value = {current};
        PropertyRow.field(ActorPropertyAdapterI18n.tr(labelKey));
        boolean changed = ImGui.sliderFloat(id, value, min, max, "%.1f°");
        if (com.director.ui.properties.NumericFieldReset.apply(value, 0f)) changed = true;
        com.director.ui.properties.NumericFieldReset.tip("0°");
        gesture.observe(id, changed);
        return changed && Float.isFinite(value[0]) ? value[0] : current;
    }

    @FunctionalInterface
    private interface VectorSetter {
        void set(float x, float y, float z);
    }
}
