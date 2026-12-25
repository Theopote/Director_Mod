package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.actor.Actor;
import com.director.actor.ActorRegistryManager;
import com.director.actor.prop.*;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.ui.actor.edit.ActorClipPropertyEditSession;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.Card;
import com.director.timeline.model.entity.EntityActionClip;
import imgui.ImGui;
import imgui.type.ImFloat;
import imgui.type.ImString;
import java.util.*;

/** Multi-field event forms commit atomically with an explicit Apply button. */
public class EntityActionClipPropertyAdapter implements IPropertyAdapter<EntityActionClip> {
    private ActorClipPropertyEditSession session;
    private int lastFrame = -1;
    private String error = "";
    private boolean cancelledUntilRelease;
    private final ImString propFilter = new ImString(64);
    private final ImString propCustomId = new ImString(96);
    @Override public Class<EntityActionClip> getTargetType() { return EntityActionClip.class; }
    private String tr(String key) { return ActorPropertyAdapterI18n.tr("gui.director.actor.prop_event."+key); }
    private String tr(String key, Object... args) { return ActorPropertyAdapterI18n.tr("gui.director.actor.prop_event."+key, args); }
    @Override public boolean renderProperties(EntityActionClip source) {
        com.director.ui.properties.actor.ActorRuntimeDiagnosticsUI.render(source);
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        boolean competing = com.director.ui.actor.gizmo.ActorGizmoController.getInstance().isDragging()
                || com.director.ui.actor.pose.ActorBoneGizmoController.getInstance().isDragging();
        int frame = ImGui.getFrameCount();
        if (session != null && (frame != lastFrame+1 || competing || !session.isCurrent(model,source))) {
            session.cancel(); session = null; error = tr("cancelled");
            cancelledUntilRelease = true;
        }
        lastFrame = frame;
        if (ImGui.isKeyPressed(imgui.flag.ImGuiKey.Escape)) {
            if (session != null) session.cancel(); session = null;
            cancelledUntilRelease = true;
            error = "";
        }
        if (source == null) return false;
        if (competing) return renderReadOnly(source, ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.gizmo"));
        if (cancelledUntilRelease) {
            if (ImGui.isMouseDown(0) || ImGui.isAnyItemActive()) return renderReadOnly(source, tr("cancelled"));
            cancelledUntilRelease = false;
        }
        if (session == null) {
            try { session = new ActorClipPropertyEditSession(model,source); }
            catch (RuntimeException unavailable) {
                return renderReadOnly(source, tr("unavailable"));
            }
        }
        var clip = (EntityActionClip)session.draft();
        Actor actor = ActorRegistryManager.getInstance().getActor(source.getTimelineClip().getParentTrack()
                .getActorTrackPayload().getActorRef().getActorId()).orElse(null);
        ImGui.text(tr("title")); ImGui.textWrapped(tr("preview_hint"));
        PropertyRow.field(tr("type"));
        if (ImGui.beginCombo("##propEventType",tr("type_"+clip.getActionType().name()))) {
            for (var type : EntityActionClip.ActionType.values()) {
                ImGui.beginDisabled(!PropEventParameters.supports(type));
                if (ImGui.selectable(tr("type_"+type.name()),type == clip.getActionType())) {
                    clip.setActionType(type);
                    if (PropEventParameters.supports(type)) {
                        // Keep authored values; fill only missing required/default keys.
                        var merged = new LinkedHashMap<>(clip.getParams());
                        for (var entry : PropEventParameters.authoringDefaults(type).entrySet())
                            merged.putIfAbsent(entry.getKey(), entry.getValue());
                        clip.setParams(merged);
                    }
                }
                ImGui.endDisabled();
            }
            ImGui.endCombo();
        }
        ImGui.textWrapped(tr("trigger_hint"));
        if (!clip.isTriggerOnce() && ImGui.button(tr("normalize_trigger"))) clip.setTriggerOnce(true);
        var params = new java.util.LinkedHashMap<>(clip.getParams()); var type = clip.getActionType();
        if (PropEventParameters.supports(type)) {
            if (type == EntityActionClip.ActionType.SWITCH_PROP) {
                slot(actor, type, params, "oldSlot", true);
                slot(actor, type, params, "newSlot", false);
                prop(params, "newPropId", type);
            } else {
                slot(actor, type, params, "slot", false);
                if (type == EntityActionClip.ActionType.ATTACH_PROP) prop(params, "propId", type);
            }
            if (type == EntityActionClip.ActionType.ATTACH_PROP || type == EntityActionClip.ActionType.SWITCH_PROP) {
                ensureHoldDefaults(params, type);
                var hold = currentHoldPose(params, type);
                vector(params, "offset", tr("offset"), hold.offsetX(), hold.offsetY(), hold.offsetZ());
                vector(params, "rotation", tr("rotation"), hold.rotationX(), hold.rotationY(), hold.rotationZ());
                number(params, "propScale", tr("scale"), hold.propScale());
                String pose = params.get("itemPose") instanceof String value ? value : hold.itemPose();
                com.director.ui.actor.pose.ActorGripControls.render(params);
                PropertyRow.field(tr("item_pose"));
                if (ImGui.beginCombo("##propItemPose", tr("pose_" + pose))) {
                    for (String choice : List.of("FIXED", "HAND"))
                        if (ImGui.selectable(tr("pose_" + choice), choice.equals(pose))) params.put("itemPose", choice);
                    ImGui.endCombo();
                }
                ImGui.textWrapped(tr("scale_hint"));
                if (ImGui.button(tr("apply_hold_defaults") + "##applyHoldDefaults")) {
                    applyHoldDefaults(params, type, true);
                }
                ImGui.sameLine();
                if (ImGui.button(tr("reset_visual") + "##resetPropVisual")) {
                    for (String key : List.of("offsetX", "offsetY", "offsetZ",
                            "rotationX", "rotationY", "rotationZ", "propScale", "itemPose")) params.remove(key);
                    applyHoldDefaults(params, type, true);
                }
            }
            if (type == EntityActionClip.ActionType.THROW_PROP) {
                vector(params, "target", tr("target"), 0f, 0f, 0f);
                number(params,"arcHeight",tr("arc"),1.5f); number(params,"flightTime",tr("flight"),1);
            }
        }
        if (Card.begin("entity_action_clip.extras", tr("extras"), false)) {
            var known = Set.of("slot","oldSlot","newSlot","propId","newPropId","offsetX","offsetY","offsetZ",
                    "rotationX","rotationY","rotationZ","propScale","itemPose","targetX","targetY","targetZ","arcHeight","flightTime");
            params.entrySet().stream().filter(entry -> !known.contains(entry.getKey())).sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> ImGui.text(entry.getKey()+": "+entry.getValue()));
        }
        Card.end();
        clip.setParams(params);
        if (ImGui.button(tr("apply")+"##propEventApply")) {
            var edit = session;
            try { error = edit.commit() ? "" : tr("cancelled"); session = null; }
            catch (RuntimeException invalid) { error = invalid.getMessage(); }
        }
        ImGui.sameLine();
        if (ImGui.button(tr("cancel")+"##propEventCancel")) { if (session != null) session.cancel(); session = null; error = ""; }
        if (error != null && !error.isEmpty()) ImGui.textWrapped(error);
        return false;
    }
    private boolean renderReadOnly(EntityActionClip source, String reason) {
        ImGui.textDisabled(ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.readonly", reason));
        ImGui.text(tr("type_" + source.getActionType().name()));
        ImGui.text(ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.range", source.getStartTime(), source.getEndTime()));
        source.getParams().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(entry -> ImGui.textWrapped(entry.getKey() + " · " + entry.getValue()));
        return false;
    }
    private void slot(Actor actor, EntityActionClip.ActionType type, Map<String, Object> params, String key, boolean optional) {
        String current = params.get(key) instanceof String s ? s : "";
        if (!optional && !params.containsKey(key)) {
            current = ActorPropSlot.MAIN_HAND.name();
            params.put(key, current);
            applyHoldDefaults(params, type, false);
        }
        String label = current.isEmpty() ? tr("none") : current;
        try {
            label = tr("slot_" + ActorPropSlot.valueOf(current).name());
        } catch (IllegalArgumentException ignored) {
        }
        PropertyRow.field(tr(key));
        if (ImGui.beginCombo("##propEvent" + key, label)) {
            if (optional && ImGui.selectable(tr("none"), current.isEmpty())) params.remove(key);
            for (var slot : ActorPropSlot.values()) {
                ImGui.beginDisabled(!PropEventParameters.supportsSlot(actor, slot, type));
                if (ImGui.selectable(tr("slot_" + slot.name()), current.equals(slot.name()))) {
                    params.put(key, slot.name());
                    applyHoldDefaults(params, type, false);
                }
                ImGui.endDisabled();
            }
            ImGui.endCombo();
        }
    }

    private void prop(Map<String, Object> params, String key, EntityActionClip.ActionType type) {
        if (!params.containsKey(key)) {
            var first = PropRegistry.getInstance().suggest("", 1);
            if (!first.isEmpty()) {
                params.put(key, first.getFirst().getId());
                applyHoldDefaults(params, type, false);
            }
        }
        String current = params.get(key) instanceof String s ? s : "";
        String label = PropRegistry.getInstance().get(current).map(PropDescriptor::getDisplayName).orElse(current);
        PropertyRow.field(tr(key));
        PropertyRow.field(tr("prop_search"));
        ImGui.setNextItemWidth(-1f);
        ImGui.inputText("##propFilter" + key, propFilter);
        String filter = propFilter.get().trim();
        var entries = PropRegistry.getInstance().suggest(filter, 48);
        if (ImGui.beginCombo("##propEvent" + key, label.isBlank() ? tr("prop_pick") : label)) {
            if (entries.isEmpty()) ImGui.textDisabled(tr("prop_empty"));
            for (var item : entries) {
                String row = item.getDisplayName() + "  (" + item.getId() + ")";
                if (ImGui.selectable(row + "##" + item.getId(), item.getId().equals(current)
                        || (item.getBlockStateId() != null && item.getBlockStateId().equals(current)))) {
                    params.put(key, item.getId());
                    applyHoldDefaults(params, type, false);
                }
            }
            ImGui.endCombo();
        }
        PropertyRow.field(tr("prop_custom_id"));
        ImGui.setNextItemWidth(-1f);
        ImGui.inputText("##propCustom" + key, propCustomId);
        if (ImGui.button(tr("prop_use_custom") + "##useCustom" + key)) {
            String id = propCustomId.get().trim();
            var resolved = PropRegistry.getInstance().get(id);
            if (!id.isEmpty() && resolved.isPresent()) {
                params.put(key, resolved.get().getId());
                applyHoldDefaults(params, type, false);
                error = "";
            } else {
                error = tr("prop_unknown");
            }
        }
        if (!current.isBlank()) {
            ImGui.textDisabled(tr("prop_resolved", current,
                    PropRegistry.getInstance().get(current).map(d -> d.getVisualType().name()).orElse("?")));
        }
    }

    private void ensureHoldDefaults(Map<String, Object> params, EntityActionClip.ActionType type) {
        applyHoldDefaults(params, type, false);
    }

    private void applyHoldDefaults(Map<String, Object> params, EntityActionClip.ActionType type, boolean forced) {
        String slotKey = type == EntityActionClip.ActionType.SWITCH_PROP ? "newSlot" : "slot";
        String propKey = type == EntityActionClip.ActionType.SWITCH_PROP ? "newPropId" : "propId";
        ActorPropSlot slot;
        try {
            slot = params.containsKey(slotKey) ? PropEventParameters.slot(params, slotKey) : ActorPropSlot.MAIN_HAND;
        } catch (RuntimeException ignored) {
            slot = ActorPropSlot.MAIN_HAND;
        }
        var descriptor = PropRegistry.getInstance().get(params.get(propKey) instanceof String id ? id : "").orElse(null);
        if (forced) PropHoldDefaults.applyForced(params, slot, descriptor);
        else PropHoldDefaults.applyMissing(params, slot, descriptor);
    }

    private PropHoldDefaults.Pose currentHoldPose(Map<String, Object> params, EntityActionClip.ActionType type) {
        String slotKey = type == EntityActionClip.ActionType.SWITCH_PROP ? "newSlot" : "slot";
        String propKey = type == EntityActionClip.ActionType.SWITCH_PROP ? "newPropId" : "propId";
        ActorPropSlot slot = ActorPropSlot.MAIN_HAND;
        try {
            if (params.containsKey(slotKey)) slot = PropEventParameters.slot(params, slotKey);
        } catch (RuntimeException ignored) {
        }
        var descriptor = PropRegistry.getInstance().get(params.get(propKey) instanceof String id ? id : "").orElse(null);
        return PropHoldDefaults.forHold(slot, descriptor);
    }

    private void vector(Map<String, Object> params, String prefix, String label, float fx, float fy, float fz) {
        float[] values = {
                value(params, prefix + "X", fx),
                value(params, prefix + "Y", fy),
                value(params, prefix + "Z", fz)
        };
        float[] before = values.clone();
        PropertyRow.field(label);
        boolean changed = ImGui.inputFloat3("##propEvent" + prefix, values);
        String[] axes = {"X", "Y", "Z"};
        for (int i = 0; i < 3; i++)
            if (changed && Float.compare(before[i], values[i]) != 0) params.put(prefix + axes[i], values[i]);
        if (prefix.equals("target"))
            for (int i = 0; i < 3; i++) params.putIfAbsent(prefix + axes[i], values[i]);
    }

    private void number(Map<String, Object> params, String key, String label, float fallback) {
        var value = new ImFloat(value(params, key, fallback));
        PropertyRow.field(label);
        if (ImGui.inputFloat("##propEvent" + key, value)) params.put(key, value.get());
    }

    private float value(Map<String, Object> params, String key, float fallback) {
        return params.get(key) instanceof Number number ? number.floatValue() : fallback;
    }
}
