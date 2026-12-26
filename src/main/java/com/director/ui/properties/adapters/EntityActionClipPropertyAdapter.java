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
    private EntityActionClip lastSource;
    private com.director.timeline.model.TimelineModel lastModel;
    private int lastFrame = -1;
    private String error = "";
    private boolean cancelledUntilRelease;
    private boolean hasLiveDrag;
    private boolean soundIdInputActive;
    private final SoundIdFieldSync soundIdSync = new SoundIdFieldSync();
    private final ImString propFilter = new ImString(64);
    private final ImString propCustomId = new ImString(96);
    private final ImString soundCustomId = new ImString(128);
    private final ImString soundSearch = new ImString(96);

    /**
     * Pure-Java synchronization state for the custom sound ID input field.
     * Prevents active typing from being overwritten each frame while guaranteeing that
     * Undo/Redo, preset changes, external edits, and failed commits stay consistent with the model.
     */
    public static final class SoundIdFieldSync {
        private String text = "";
        private String lastSyncedModelId = "";
        private boolean dirtyFromInvalid;
        private String validationError = "";

        public String text() { return text; }
        public String lastSyncedModelId() { return lastSyncedModelId; }
        public boolean isDirtyFromInvalid() { return dirtyFromInvalid; }
        public String validationError() { return validationError; }

        public void reset(String modelSoundId) {
            String normalized = modelSoundId == null ? "" : modelSoundId;
            text = normalized;
            lastSyncedModelId = normalized;
            dirtyFromInvalid = false;
            validationError = "";
        }

        /** Syncs buffer with model when the user is not actively typing in the input box. */
        public void syncFromModel(String modelSoundId, boolean inputActive) {
            if (inputActive) return;
            String normalized = modelSoundId == null ? "" : modelSoundId;
            if (!Objects.equals(normalized, lastSyncedModelId)) {
                text = normalized;
                lastSyncedModelId = normalized;
                dirtyFromInvalid = false;
                validationError = "";
            }
        }

        public void onPresetSelected(String presetSoundId) {
            reset(presetSoundId);
        }

        public void onUserInput(String currentText) {
            text = currentText == null ? "" : currentText;
        }

        /**
         * Validates and attempts to commit user-entered text. Returns the accepted normalized
         * sound ID (for {@code VALID} or {@code MISSING_RESOURCE}), or {@code null} when rejected
         * ({@code EMPTY} / {@code INVALID_FORMAT}).
         */
        public String commitText(String entered, String currentModelSoundId,
                                 java.util.function.Predicate<net.minecraft.util.Identifier> resourceExists) {
            String raw = entered == null ? "" : entered;
            var diag = SoundResourceDiagnostics.diagnose(raw, resourceExists);
            if (!diag.isSyntaxValid()) {
                text = raw;
                dirtyFromInvalid = true;
                validationError = diag.status() == SoundResourceDiagnostics.Status.EMPTY
                        ? ActorPropertyAdapterI18n.tr("gui.director.actor.prop_event.sound_diag_empty")
                        : ActorPropertyAdapterI18n.tr("gui.director.actor.prop_event.sound_diag_invalid");
                return null;
            }
            text = diag.normalizedId();
            lastSyncedModelId = diag.normalizedId();
            dirtyFromInvalid = false;
            validationError = "";
            return diag.normalizedId();
        }

        public void revertToModel(String currentModelSoundId) {
            reset(currentModelSoundId);
        }
    }
    private static final String[][] COMMON_SOUNDS = {
            {"minecraft:block.stone.break", "stone_break"},
            {"minecraft:block.wood.place", "wood_place"},
            {"minecraft:block.anvil.land", "anvil_land"},
            {"minecraft:entity.player.attack.sweep", "sword_sweep"},
            {"minecraft:block.grass.step", "footstep_grass"},
            {"minecraft:block.stone.step", "footstep_stone"},
            {"minecraft:entity.villager.ambient", "villager_talk"},
            {"minecraft:entity.generic.explode", "explode"},
            {"minecraft:block.bell.use", "bell_use"},
            {"minecraft:block.wooden_door.open", "door_open"},
            {"minecraft:entity.generic.splash", "splash"}
    };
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
            session.cancel(); session = null; hasLiveDrag = false; error = tr("cancelled");
            cancelledUntilRelease = true;
        }
        lastFrame = frame;
        if (ImGui.isKeyPressed(imgui.flag.ImGuiKey.Escape)) {
            if (session != null) session.cancel(); session = null; hasLiveDrag = false;
            cancelledUntilRelease = true;
            error = "";
        }
        if (source == null) return false;
        var ownerTrack = source.getTimelineClip() == null ? null : source.getTimelineClip().getParentTrack();
        if (lastSource != source || lastModel != model) {
            if (session != null) { session.cancel(); session = null; }
            lastSource = source;
            lastModel = model;
            hasLiveDrag = false;
            soundIdInputActive = false;
            propFilter.set("");
            propCustomId.set("");
            soundSearch.set("");
            com.director.ui.actor.sound.ActorSoundPreviewPlayer.getInstance().stop();
            String initialSound = source.getParams().get("soundId") instanceof String s ? s : "";
            soundIdSync.reset(initialSound);
            soundCustomId.set(soundIdSync.text());
            error = "";
        }
        if (competing) return renderReadOnly(source, ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.gizmo"));
        if (cancelledUntilRelease) {
            if (ImGui.isMouseDown(0) || ImGui.isAnyItemActive()) return renderReadOnly(source, tr("cancelled"));
            cancelledUntilRelease = false;
        }
        boolean isSoundCategory = source.getActionType() == EntityActionClip.ActionType.PLAY_SOUND;
        boolean isPropCategory = PropEventParameters.supports(source.getActionType());
        if (!isSoundCategory && !isPropCategory) {
            return renderReadOnly(source, tr("unavailable"));
        }
        if (session == null) {
            try { session = new ActorClipPropertyEditSession(model,source); }
            catch (RuntimeException unavailable) {
                return renderReadOnly(source, tr("unavailable"));
            }
        }
        var clip = (EntityActionClip)session.draft();
        Actor actor = resolveActor(source);
        boolean discreteEdit = false;
        boolean sliderDeactivated = false;
        var beforeType = clip.getActionType();
        boolean beforeOnce = clip.isTriggerOnce();
        float beforeStart = clip.getStartTime();
        var beforeParams = new java.util.LinkedHashMap<>(clip.getParams());
        var params = new java.util.LinkedHashMap<>(clip.getParams());
        var type = clip.getActionType();
        if (isSoundCategory) {
            ImGui.text(tr("sound_title"));
            ImGui.textWrapped(tr("sound_independent_hint"));
            var actorPayload = com.director.ui.actor.track.ActorEventTimeBounds.resolveActorTrack(ownerTrack);
            boolean withinSpawn = com.director.ui.actor.track.ActorEventTimeBounds
                    .isValidSoundTriggerTime(actorPayload, source.getStartTime());
            if (!withinSpawn) {
                com.director.ui.feedback.InlineNotice.draw(
                        com.director.ui.feedback.InlineNotice.Level.WARNING,
                        tr("sound_outside_spawn_warn"));
                var nearest = com.director.ui.actor.track.ActorEventTimeBounds
                        .findCoveringOrNearestSpawn(actorPayload, source.getStartTime());
                if (nearest != null && ImGui.button(tr("sound_snap_to_spawn") + "##snapSoundToSpawn")) {
                    float duration = Math.max(com.director.ui.actor.track.ActorEventTimeBounds.MIN_SOUND_DURATION_SECONDS,
                            clip.getEndTime() - clip.getStartTime());
                    float snapped = com.director.ui.actor.track.ActorEventTimeBounds
                            .clampTriggerTimeToNearestSpawn(actorPayload, source.getStartTime());
                    if (Float.isFinite(snapped)) {
                        clip.setTimeRange(snapped, snapped + duration);
                        discreteEdit = true;
                    }
                }
            }
            float duration = Math.max(com.director.ui.actor.track.ActorEventTimeBounds.MIN_SOUND_DURATION_SECONDS,
                    clip.getEndTime() - clip.getStartTime());
            float[] startArr = {clip.getStartTime()};
            PropertyRow.field(tr("sound_time"));
            if (ImGui.dragFloat("##soundEventTime", startArr, 0.05f, 0f, 3600f, "%.2f s")) {
                float nextStart = Math.max(0f, startArr[0]);
                if (Float.isFinite(nextStart)) {
                    clip.setTimeRange(nextStart, nextStart + duration);
                }
            }
            if (ImGui.isItemDeactivatedAfterEdit()) sliderDeactivated = true;

            String currentSound = params.get("soundId") instanceof String s ? s : "";
            soundIdSync.syncFromModel(currentSound, soundIdInputActive);
            if (!soundIdInputActive && !soundCustomId.get().equals(soundIdSync.text())) {
                soundCustomId.set(soundIdSync.text());
            }
            String presetLabel = currentSound.isEmpty() ? tr("sound_id_empty_label") : currentSound;
            for (String[] entry : COMMON_SOUNDS) {
                if (entry[0].equals(currentSound)) {
                    presetLabel = tr("sound_preset_" + entry[1]) + " (" + entry[0] + ")";
                    break;
                }
            }
            PropertyRow.field(tr("sound_preset"));
            if (ImGui.beginCombo("##soundPresetCombo", presetLabel)) {
                for (String[] entry : COMMON_SOUNDS) {
                    String row = tr("sound_preset_" + entry[1]) + "  (" + entry[0] + ")";
                    if (ImGui.selectable(row + "##snd_" + entry[1], entry[0].equals(currentSound))) {
                        params.put("soundId", entry[0]);
                        soundIdSync.onPresetSelected(entry[0]);
                        soundCustomId.set(entry[0]);
                        error = "";
                        discreteEdit = true;
                    }
                }
                ImGui.endCombo();
            }
            PropertyRow.field(tr("sound_id"));
            ImGui.setNextItemWidth(-1f);
            ImGui.inputText("##soundCustomId", soundCustomId);
            soundIdInputActive = ImGui.isItemActive();
            if (soundIdInputActive) {
                soundIdSync.onUserInput(soundCustomId.get());
            }
            if (ImGui.isItemDeactivatedAfterEdit()) {
                String accepted = soundIdSync.commitText(soundCustomId.get(), currentSound,
                        id -> SoundResourceDiagnostics.diagnose(id.toString()).status() == SoundResourceDiagnostics.Status.VALID);
                if (accepted != null) {
                    params.put("soundId", accepted);
                    soundCustomId.set(accepted);
                    error = "";
                    discreteEdit = true;
                } else {
                    error = soundIdSync.validationError();
                }
            }
            if (soundIdSync.isDirtyFromInvalid()) {
                com.director.ui.feedback.InlineNotice.draw(
                        com.director.ui.feedback.InlineNotice.Level.ERROR,
                        soundIdSync.validationError());
                if (ImGui.button(tr("sound_revert_id") + "##revertSoundId")) {
                    soundIdSync.revertToModel(currentSound);
                    soundCustomId.set(soundIdSync.text());
                    error = "";
                }
            } else {
                var diag = SoundResourceDiagnostics.diagnose(currentSound);
                switch (diag.status()) {
                    case EMPTY -> com.director.ui.feedback.InlineNotice.draw(
                            com.director.ui.feedback.InlineNotice.Level.ERROR, tr("sound_diag_empty"));
                    case INVALID_FORMAT -> com.director.ui.feedback.InlineNotice.draw(
                            com.director.ui.feedback.InlineNotice.Level.ERROR, tr("sound_diag_invalid"));
                    case MISSING_RESOURCE -> com.director.ui.feedback.InlineNotice.draw(
                            com.director.ui.feedback.InlineNotice.Level.WARNING, tr("sound_diag_missing"));
                    case VALID -> ImGui.textDisabled(tr("sound_diag_valid"));
                }
            }
            sliderDeactivated |= number(params, "volume", tr("sound_volume"), 0.8f, 0.02f, 0.0f, 4.0f, "%.2f");
            sliderDeactivated |= number(params, "pitch", tr("sound_pitch"), 1.0f, 0.02f, 0.1f, 4.0f, "%.2f");

            // F2-03: Non-destructive sound preview button using current volume & pitch
            float previewVol = value(params, "volume", 0.8f);
            float previewPitch = value(params, "pitch", 1.0f);
            var previewPlayer = com.director.ui.actor.sound.ActorSoundPreviewPlayer.getInstance();
            boolean previewing = previewPlayer.isPlayingPreview();
            if (ImGui.button(tr("sound_preview") + "##previewCurrentSound")) {
                previewPlayer.preview(currentSound, previewVol, previewPitch);
            }
            if (ImGui.isItemHovered()) ImGui.setTooltip(tr("sound_preview_tip"));
            if (previewing) {
                ImGui.sameLine();
                if (ImGui.button(tr("sound_preview_stop") + "##stopPreviewSound")) {
                    previewPlayer.stop();
                }
            }

            // F2-02: Cached sound resource search (vanilla + loaded resource packs), collapsed by default
            if (ImGui.treeNode(tr("sound_search_title") + "##soundResourceSearch")) {
                ImGui.setNextItemWidth(-1f);
                ImGui.inputTextWithHint("##soundSearchInput", tr("sound_search_hint"), soundSearch);
                var matches = SoundResourceSearchIndex.getInstance().search(soundSearch.get(), 40);
                ImGui.textDisabled(tr("sound_search_count", matches.size(),
                        SoundResourceSearchIndex.getInstance().catalogSize()));
                if (!matches.isEmpty()) {
                    float listH = Math.min(com.director.ui.theme.UITheme.scaled(140f),
                            matches.size() * (ImGui.getFrameHeightWithSpacing()) + 8f);
                    ImGui.beginChild("soundSearchResults", 0f, listH, true);
                    for (int idx = 0; idx < matches.size(); idx++) {
                        String candidateId = matches.get(idx);
                        ImGui.pushID(idx);
                        if (ImGui.button(com.director.ui.theme.Icons.PLAY + "##sndPrev")) {
                            previewPlayer.preview(candidateId, previewVol, previewPitch);
                        }
                        if (ImGui.isItemHovered()) ImGui.setTooltip(tr("sound_preview_tip"));
                        ImGui.sameLine();
                        if (ImGui.selectable(candidateId + "##sndPick", candidateId.equals(currentSound))) {
                            params.put("soundId", candidateId);
                            soundIdSync.onPresetSelected(candidateId);
                            soundCustomId.set(candidateId);
                            error = "";
                            discreteEdit = true;
                        }
                        ImGui.popID();
                    }
                    ImGui.endChild();
                } else {
                    ImGui.textDisabled(tr("sound_search_empty"));
                }
                ImGui.treePop();
            }
        } else {
            ImGui.text(tr("title")); ImGui.textWrapped(tr("preview_hint"));
            PropertyRow.field(tr("type"));
            if (ImGui.beginCombo("##propEventType", tr("type_" + clip.getActionType().name()))) {
                for (var candidate : EntityActionClip.ActionType.values()) {
                    if (!PropEventParameters.supports(candidate)) continue;
                    if (ImGui.selectable(tr("type_" + candidate.name()), candidate == clip.getActionType())) {
                        switchPropType(clip, candidate, params);
                        discreteEdit = true;
                    }
                }
                ImGui.endCombo();
            }
            ImGui.textWrapped(tr("trigger_hint"));
            if (!clip.isTriggerOnce() && ImGui.button(tr("normalize_trigger"))) {
                clip.setTriggerOnce(true);
                discreteEdit = true;
            }
            type = clip.getActionType();
            if (type == EntityActionClip.ActionType.SWITCH_PROP) {
                discreteEdit |= slot(actor, type, params, "oldSlot", true);
                discreteEdit |= slot(actor, type, params, "newSlot", false);
                discreteEdit |= prop(params, "newPropId", type);
            } else {
                discreteEdit |= slot(actor, type, params, "slot", false);
                if (type == EntityActionClip.ActionType.ATTACH_PROP) discreteEdit |= prop(params, "propId", type);
            }
            if (type == EntityActionClip.ActionType.ATTACH_PROP || type == EntityActionClip.ActionType.SWITCH_PROP) {
                ensureHoldDefaults(params, type);
                var hold = currentHoldPose(params, type);
                sliderDeactivated |= vector(params, "offset", tr("offset"), hold.offsetX(), hold.offsetY(), hold.offsetZ(), 0.02f, "%.2f");
                sliderDeactivated |= vector(params, "rotation", tr("rotation"), hold.rotationX(), hold.rotationY(), hold.rotationZ(), 1.0f, "%.1f°");
                sliderDeactivated |= number(params, "propScale", tr("scale"), hold.propScale(), 0.01f, 0.01f, 10.0f, "%.2fx");
                String pose = params.get("itemPose") instanceof String value ? value : hold.itemPose();
                com.director.ui.actor.pose.ActorGripControls.render(type, params);
                PropertyRow.field(tr("item_pose"));
                if (ImGui.beginCombo("##propItemPose", tr("pose_" + pose))) {
                    for (String choice : List.of("FIXED", "HAND", "HEAD")) {
                        if (ImGui.selectable(tr("pose_" + choice), choice.equals(pose))) {
                            params.put("itemPose", choice);
                            discreteEdit = true;
                        }
                    }
                    ImGui.endCombo();
                }
                PropertyRow.field(tr("hold_preset"));
                if (ImGui.beginCombo("##propHoldPreset", tr("hold_preset_pick"))) {
                    var activeSlot = currentSlot(params, type);
                    var activeDescriptor = currentDescriptor(params, type);
                    for (var preset : PropHoldDefaults.HoldPreset.values()) {
                        if (ImGui.selectable(tr("hold_preset_" + preset.name()) + "##preset_" + preset.name(), false)) {
                            PropHoldDefaults.applyPose(params,
                                    PropHoldDefaults.poseForPreset(preset, activeSlot, activeDescriptor));
                            discreteEdit = true;
                        }
                    }
                    ImGui.endCombo();
                }
                ImGui.textWrapped(tr("scale_hint"));
                if (ImGui.button(tr("apply_hold_defaults") + "##applyHoldDefaults")) {
                    applyHoldDefaults(params, type, true);
                    discreteEdit = true;
                }
                ImGui.sameLine();
                if (ImGui.button(tr("reset_visual") + "##resetPropVisual")) {
                    PropEventParameters.HOLD_VISUAL_KEYS.forEach(params::remove);
                    applyHoldDefaults(params, type, true);
                    discreteEdit = true;
                }
            }
            if (type == EntityActionClip.ActionType.THROW_PROP) {
                sliderDeactivated |= vector(params, "target", tr("target"), 0f, 1f, 3f, 0.1f, "%.2f");
                sliderDeactivated |= number(params, "arcHeight", tr("arc"), 1.5f, 0.05f, 0.0f, 64.0f, "%.2f m");
                sliderDeactivated |= number(params, "flightTime", tr("flight"), 0.8f, 0.05f, 0.05f, 60.0f, "%.2f s");
            }
        }
        if (Card.begin("entity_action_clip.extras", tr("extras"), false)) {
            params.entrySet().stream().filter(entry -> !PropEventParameters.KNOWN_KEYS.contains(entry.getKey()))
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> ImGui.text(entry.getKey()+": "+entry.getValue()));
        }
        Card.end();
        clip.setParams(params);
        boolean draftChanged = beforeType != clip.getActionType()
                || beforeOnce != clip.isTriggerOnce()
                || Math.abs(beforeStart - clip.getStartTime()) > 1e-5f
                || !beforeParams.equals(clip.getParams());
        if (draftChanged) {
            try {
                session.publishLive();
                error = "";
                if (!discreteEdit) hasLiveDrag = true;
            } catch (RuntimeException invalid) {
                error = invalid.getMessage();
            }
        }
        boolean finishDrag = sliderDeactivated || (hasLiveDrag && !ImGui.isAnyItemActive() && !ImGui.isMouseDown(0));
        if ((discreteEdit || finishDrag) && session != null) {
            var edit = session;
            try {
                error = edit.commit() ? "" : tr("cancelled");
                session = null;
                hasLiveDrag = false;
            } catch (RuntimeException invalid) {
                error = invalid.getMessage();
            }
        }
        if (session != null && ImGui.button(tr("apply")+"##propEventApply")) {
            var edit = session;
            try { error = edit.commit() ? "" : tr("cancelled"); session = null; hasLiveDrag = false; }
            catch (RuntimeException invalid) { error = invalid.getMessage(); }
        }
        if (session != null) {
            ImGui.sameLine();
            if (ImGui.button(tr("cancel")+"##propEventCancel")) {
                session.cancel(); session = null; hasLiveDrag = false; error = "";
                String currentModelSound = source.getParams().get("soundId") instanceof String s ? s : "";
                soundIdSync.revertToModel(currentModelSound);
                soundCustomId.set(soundIdSync.text());
            }
        }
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
    private boolean slot(Actor actor, EntityActionClip.ActionType type, Map<String, Object> params, String key, boolean optional) {
        boolean changed = false;
        String current = params.get(key) instanceof String s ? s : "";
        if (!optional && !params.containsKey(key)) {
            current = ActorPropSlot.MAIN_HAND.name();
            params.put(key, current);
            applyHoldDefaults(params, type, false);
        }
        String label = current.isEmpty() ? tr("none") : current;
        ActorPropSlot previousSlot = null;
        try {
            previousSlot = ActorPropSlot.valueOf(current);
            label = tr("slot_" + previousSlot.name());
        } catch (IllegalArgumentException ignored) {
        }
        PropertyRow.field(tr(key));
        if (ImGui.beginCombo("##propEvent" + key, label)) {
            if (optional && ImGui.selectable(tr("none"), current.isEmpty())) {
                params.remove(key);
                changed = true;
            }
            for (var slot : ActorPropSlot.values()) {
                ImGui.beginDisabled(!PropEventParameters.supportsSlot(actor, slot, type));
                if (ImGui.selectable(tr("slot_" + slot.name()), current.equals(slot.name()))) {
                    params.put(key, slot.name());
                    if (!optional) {
                        PropHoldDefaults.adaptForSlotChange(params, previousSlot, slot, currentDescriptor(params, type));
                    }
                    changed = true;
                }
                ImGui.endDisabled();
            }
            ImGui.endCombo();
        }
        return changed;
    }

    private boolean prop(Map<String, Object> params, String key, EntityActionClip.ActionType type) {
        boolean changed = false;
        if (!params.containsKey(key)) {
            var first = PropRegistry.getInstance().suggest("", 1);
            if (!first.isEmpty()) {
                params.put(key, first.getFirst().getId());
                applyHoldDefaults(params, type, false);
            }
        }
        String current = params.get(key) instanceof String s ? s : "";
        String label = PropRegistry.getInstance().get(current).map(PropDescriptor::getDisplayName).orElse(current);
        PropertyRow.field(tr("prop_search"));
        ImGui.setNextItemWidth(-1f);
        ImGui.inputText("##propFilter" + key, propFilter);
        String filter = propFilter.get().trim();
        var entries = PropRegistry.getInstance().suggest(filter, 48);
        PropertyRow.field(tr(key));
        if (ImGui.beginCombo("##propEvent" + key, label.isBlank() ? tr("prop_pick") : label)) {
            if (entries.isEmpty()) ImGui.textDisabled(tr("prop_empty"));
            for (var item : entries) {
                String row = item.getDisplayName() + "  (" + item.getId() + ")";
                if (ImGui.selectable(row + "##" + item.getId(), item.getId().equals(current)
                        || (item.getBlockStateId() != null && item.getBlockStateId().equals(current)))) {
                    boolean autoRecalibrate = PropHoldDefaults.matchesPose(params, currentHoldPose(params, type));
                    params.put(key, item.getId());
                    applyHoldDefaults(params, type, autoRecalibrate);
                    changed = true;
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
                boolean autoRecalibrate = PropHoldDefaults.matchesPose(params, currentHoldPose(params, type));
                params.put(key, resolved.get().getId());
                applyHoldDefaults(params, type, autoRecalibrate);
                error = "";
                changed = true;
            } else {
                error = tr("prop_unknown");
            }
        }
        if (!current.isBlank()) {
            ImGui.textDisabled(tr("prop_resolved", current,
                    PropRegistry.getInstance().get(current).map(d -> d.getVisualType().name()).orElse("?")));
        }
        return changed;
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

    private ActorPropSlot currentSlot(Map<String, Object> params, EntityActionClip.ActionType type) {
        String slotKey = type == EntityActionClip.ActionType.SWITCH_PROP ? "newSlot" : "slot";
        try {
            if (params.containsKey(slotKey)) return PropEventParameters.slot(params, slotKey);
        } catch (RuntimeException ignored) {
        }
        return ActorPropSlot.MAIN_HAND;
    }

    private PropDescriptor currentDescriptor(Map<String, Object> params, EntityActionClip.ActionType type) {
        String propKey = type == EntityActionClip.ActionType.SWITCH_PROP ? "newPropId" : "propId";
        return PropRegistry.getInstance().get(params.get(propKey) instanceof String id ? id : "").orElse(null);
    }

    private PropHoldDefaults.Pose currentHoldPose(Map<String, Object> params, EntityActionClip.ActionType type) {
        return PropHoldDefaults.forHold(currentSlot(params, type), currentDescriptor(params, type));
    }

    private static Actor resolveActor(EntityActionClip source) {
        if (source == null) return null;
        var wrapper = source.getTimelineClip();
        var track = wrapper == null ? null : wrapper.getParentTrack();
        var payload = track == null ? null : track.getActorTrackPayload();
        var ref = payload == null ? null : payload.getActorRef();
        return ref == null || ref.getActorId() == null ? null
                : ActorRegistryManager.getInstance().getActor(ref.getActorId()).orElse(null);
    }

    private boolean vector(Map<String, Object> params, String prefix, String label,
                        float fx, float fy, float fz, float speed, String format) {
        float[] values = {
                value(params, prefix + "X", fx),
                value(params, prefix + "Y", fy),
                value(params, prefix + "Z", fz)
        };
        float[] before = values.clone();
        PropertyRow.field(label);
        boolean changed = ImGui.dragFloat3("##propEvent" + prefix, values, speed, 0f, 0f, format);
        boolean deactivated = ImGui.isItemDeactivatedAfterEdit();
        if (com.director.ui.properties.NumericFieldReset.requested()) {
            values[0] = fx; values[1] = fy; values[2] = fz;
            changed = true;
            deactivated = true;
        }
        com.director.ui.properties.NumericFieldReset.tip(String.format(java.util.Locale.ROOT, "%.2f, %.2f, %.2f", fx, fy, fz));
        String[] axes = {"X", "Y", "Z"};
        for (int i = 0; i < 3; i++)
            if (changed && Float.compare(before[i], values[i]) != 0) params.put(prefix + axes[i], values[i]);
        if (prefix.equals("target"))
            for (int i = 0; i < 3; i++) params.putIfAbsent(prefix + axes[i], values[i]);
        return deactivated;
    }

    private boolean number(Map<String, Object> params, String key, String label,
                        float fallback, float speed, float min, float max, String format) {
        float[] values = {value(params, key, fallback)};
        PropertyRow.field(label);
        boolean changed = ImGui.dragFloat("##propEvent" + key, values, speed, min, max, format);
        boolean deactivated = ImGui.isItemDeactivatedAfterEdit();
        if (com.director.ui.properties.NumericFieldReset.apply(values, fallback)) {
            changed = true;
            deactivated = true;
        }
        com.director.ui.properties.NumericFieldReset.tip(String.format(java.util.Locale.ROOT, "%.2f", fallback));
        if (changed) params.put(key, Math.clamp(values[0], min, max));
        return deactivated;
    }

    private float value(Map<String, Object> params, String key, float fallback) {
        return params.get(key) instanceof Number number ? number.floatValue() : fallback;
    }

    /**
     * Switches a prop event draft to {@code nextType} and synchronizes the authoritative
     * {@code params} map in place so stale fields from the previous prop type can never be
     * written back onto {@code draft}.
     */
    public static void switchPropType(EntityActionClip draft, EntityActionClip.ActionType nextType,
                                      Map<String, Object> authoritativeParams) {
        Objects.requireNonNull(draft, "draft");
        Objects.requireNonNull(nextType, "nextType");
        Objects.requireNonNull(authoritativeParams, "authoritativeParams");
        if (!PropEventParameters.supports(nextType)) {
            throw new IllegalArgumentException("目标类型不是合法的道具事件: " + nextType);
        }
        var sanitized = PropEventParameters.sanitizeForTypeSwitch(nextType, authoritativeParams);
        draft.setActionType(nextType);
        draft.setParams(sanitized);
        authoritativeParams.clear();
        authoritativeParams.putAll(sanitized);
    }
}
