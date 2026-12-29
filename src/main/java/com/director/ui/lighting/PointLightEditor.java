package com.director.ui.lighting;

import com.director.core.DirectorServices;
import com.director.lighting.LightEditContext;
import com.director.lighting.LightGroup;
import com.director.lighting.LightKeyframe;
import com.director.lighting.LightLifecycle;
import com.director.lighting.LightTimelineClip;
import com.director.lighting.PointLight;
import com.director.lighting.PointLightRuntime;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.selection.SelectionType;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** All edits share the timeline undo stack and the scene persistence transaction. */
public final class PointLightEditor {

    private static final LinkedHashSet<UUID> multiSelection = new LinkedHashSet<>();
    private static UUID selectionAnchor;
    private static TimelineModel selectionOwner;
    private static long selectionRevision = Long.MIN_VALUE;
    private static String activeSearchFilter = "";

    private PointLightEditor() {}

    public static TimelineModel model() {
        return DirectorServices.isInitialized() ? DirectorServices.get().containerTimeline().getTimelineModel() : null;
    }

    private static void syncSelectionOwner(TimelineModel model) {
        if (model == null) {
            multiSelection.clear();
            selectionAnchor = null;
            selectionOwner = null;
            selectionRevision = Long.MIN_VALUE;
            activeSearchFilter = "";
            return;
        }
        long rev = model.getActorEditContextRevision();
        if (selectionOwner != model || selectionRevision != rev) {
            multiSelection.clear();
            selectionAnchor = null;
            selectionOwner = model;
            selectionRevision = rev;
            activeSearchFilter = "";
        } else {
            multiSelection.removeIf(id -> model.getPointLight(id) == null);
            if (selectionAnchor != null && model.getPointLight(selectionAnchor) == null) {
                selectionAnchor = null;
            }
        }
    }

    public static void clearMultiSelection() {
        multiSelection.clear();
        selectionAnchor = null;
    }

    /** Phase 2.10-E.2 / E.3 (E2-R02): Editor-only active search query shared between LightsPanel and Properties panel. */
    public static void setSearchFilter(TimelineModel model, String rawQuery) {
        syncSelectionOwner(model);
        activeSearchFilter = rawQuery == null ? "" : rawQuery;
    }

    public static void clearSearchFilter() {
        activeSearchFilter = "";
    }

    public static String getSearchFilter(TimelineModel model) {
        syncSelectionOwner(model);
        return activeSearchFilter;
    }

    /**
     * Phase 2.10-E.2 (E2-03): Narrows the current selection to lights visible under the active search filter.
     * Pure selection-state operation — never mutates project data, Dirty state, or Undo history.
     */
    public static boolean keepOnlyVisibleSelection(TimelineModel model, String rawQuery) {
        if (model == null) return false;
        syncSelectionOwner(model);
        Set<UUID> currentIds = selectedIds(model);
        var scope = com.director.lighting.LightSelectionScope.resolve(model, currentIds, rawQuery);
        if (!scope.hasHiddenSelected()) return false;
        multiSelection.clear();
        multiSelection.addAll(scope.visibleSelectedIds());
        selectionAnchor = multiSelection.isEmpty() ? null : multiSelection.iterator().next();
        syncPrimarySelectionToUi(model);
        return true;
    }

    /**
     * Phase 2.10-E.2 (E2-04): Atomically enables or disables the base {@code enabled} flag on one or more lights.
     * <p>
     * Strictly edits base {@link PointLight#enabled()} (never track mute, group enabled, or keyframes).
     * Blocked cleanly if exporting or if any target light belongs to a locked group.
     * Produces zero Undo entries and zero Dirty mutations when no light's state actually changes.
     */
    public static boolean setLightsEnabled(TimelineModel model, Collection<UUID> ids, boolean enabled) {
        return setLightsEnabledInternal(model, ids, enabled,
                com.director.export.video.VideoExportManager.getInstance().isExporting());
    }

    public static boolean setLightsEnabledInternal(
            TimelineModel model, Collection<UUID> ids, boolean enabled, boolean exporting) {
        if (model == null || ids == null || ids.isEmpty() || exporting) return false;
        PointLightParameterEditing.finish();
        List<PointLight> before = new ArrayList<>();
        for (UUID id : new LinkedHashSet<>(ids)) {
            if (id == null) continue;
            PointLight cur = model.getPointLight(id);
            if (cur == null) continue;
            if (LightEditContext.isLightGroupLocked(model, cur)) return false;
            if (cur.enabled() != enabled) {
                before.add(cur);
            }
        }
        if (before.isEmpty()) return false;
        List<PointLight> after = before.stream()
                .map(l -> l.settings(l.brightness(), l.range(), l.falloff(), enabled))
                .toList();
        String label = (enabled ? "Enable" : "Disable")
                + (before.size() == 1 ? " light" : " lights (" + before.size() + ")");
        TimelineCommandBridge.execute(new StateChangeCommand(model, label,
                () -> replaceLights(model, before),
                () -> replaceLights(model, after)));
        return true;
    }

    public static Set<UUID> selectedIds(TimelineModel model) {
        syncSelectionOwner(model);
        if (model == null) return Set.of();
        if (!multiSelection.isEmpty()) {
            return Collections.unmodifiableSet(new LinkedHashSet<>(multiSelection));
        }
        PointLight single = selected();
        return single != null ? Set.of(single.id()) : Set.of();
    }

    public static boolean isMultiSelected(TimelineModel model) {
        return selectedIds(model).size() > 1;
    }

    public static PointLight selected() {
        if (!DirectorServices.isInitialized()) return null;
        var model = model();
        if (model == null) return null;
        var selection = DirectorServices.get().uiSelection();
        Object payload = selection.getSelectionPayload();
        if (payload instanceof LightTimelineClip clip) {
            return !LightLifecycle.containsClip(model, clip) ? null : model.getPointLight(clip.lightId());
        }
        if (payload instanceof LightKeyframe key) {
            if (model.getPointLight(key.value().id()) == null) return null;
            return model.getTracks().stream().flatMap(t -> t.getClips().stream())
                    .anyMatch(c -> c instanceof LightTimelineClip && c.getClipKeyframes().contains(key)) ? key.value() : null;
        }
        return selection.getSelectionType() == SelectionType.LIGHT && payload instanceof UUID id
                ? model.getPointLight(id) : null;
    }

    public static void select(PointLight light) {
        if (light == null) return;
        PointLightParameterEditing.finish();
        TimelineModel m = model();
        syncSelectionOwner(m);
        multiSelection.clear();
        multiSelection.add(light.id());
        selectionAnchor = light.id();
        if (DirectorServices.isInitialized()) {
            DirectorServices.get().uiSelection().setSelection(SelectionType.LIGHT, light.id());
            PropertyContextService.get().onWorldSelectionChanged(light.id());
        }
    }

    public static void toggleMultiSelect(TimelineModel model, PointLight light) {
        if (model == null || light == null) return;
        PointLightParameterEditing.finish();
        syncSelectionOwner(model);
        // Seed from current single selection if multiSelection was empty
        if (multiSelection.isEmpty()) {
            PointLight prev = selected();
            if (prev != null && model.getPointLight(prev.id()) != null) {
                multiSelection.add(prev.id());
            }
        }
        if (multiSelection.contains(light.id())) {
            multiSelection.remove(light.id());
        } else {
            multiSelection.add(light.id());
            selectionAnchor = light.id();
        }
        syncPrimarySelectionToUi(model);
    }

    public static void selectRange(TimelineModel model, List<PointLight> orderedVisible, PointLight target) {
        if (model == null || orderedVisible == null || orderedVisible.isEmpty() || target == null) return;
        PointLightParameterEditing.finish();
        syncSelectionOwner(model);
        int targetIdx = -1;
        int anchorIdx = -1;
        for (int i = 0; i < orderedVisible.size(); i++) {
            UUID id = orderedVisible.get(i).id();
            if (id.equals(target.id())) targetIdx = i;
            if (selectionAnchor != null && id.equals(selectionAnchor)) anchorIdx = i;
        }
        if (targetIdx < 0) return;
        if (anchorIdx < 0) anchorIdx = targetIdx;
        int lo = Math.min(anchorIdx, targetIdx);
        int hi = Math.max(anchorIdx, targetIdx);
        multiSelection.clear();
        for (int i = lo; i <= hi; i++) {
            multiSelection.add(orderedVisible.get(i).id());
        }
        if (selectionAnchor == null) selectionAnchor = target.id();
        syncPrimarySelectionToUi(model);
    }

    public static void selectGroup(TimelineModel model, String groupName) {
        if (model == null || groupName == null) return;
        PointLightParameterEditing.finish();
        syncSelectionOwner(model);
        multiSelection.clear();
        for (PointLight light : model.getPointLights()) {
            if (groupName.equals(light.group())) {
                multiSelection.add(light.id());
            }
        }
        selectionAnchor = multiSelection.isEmpty() ? null : multiSelection.iterator().next();
        syncPrimarySelectionToUi(model);
    }

    private static void syncPrimarySelectionToUi(TimelineModel model) {
        if (!DirectorServices.isInitialized()) return;
        if (multiSelection.isEmpty()) {
            DirectorServices.get().uiSelection().clearSelection();
            return;
        }
        UUID primary = multiSelection.iterator().next();
        if (model.getPointLight(primary) != null) {
            DirectorServices.get().uiSelection().setSelection(SelectionType.LIGHT, primary);
            PropertyContextService.get().onWorldSelectionChanged(primary);
        }
    }

    /**
     * Schedules an existing project light onto a new LIGHT timeline track at the current playhead
     * (used for duplicated lights or lights whose previous clips were deleted). Single atomic Undo.
     */
    public static LightTimelineClip scheduleLightOnTimeline(TimelineModel model, PointLight source) {
        if (model == null || source == null) return null;
        PointLight current = model.getPointLight(source.id());
        if (current == null) return null;
        PointLightParameterEditing.finish();
        float start = Math.max(0f, model.getCurrentTime());
        float end = Math.max(start + 5f, model.getDuration());
        TimelineTrack track = new TimelineTrack(current.name(), com.director.timeline.model.TrackType.LIGHT);
        LightTimelineClip clip = new LightTimelineClip(current.name(), start, end, current.id());
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Add light to timeline",
                () -> {
                    model.removeTrack(track);
                    track.removeClip(clip);
                    PointLightRuntime.invalidateLogicCache();
                    PointLightRuntime.update(model);
                },
                () -> {
                    if (!track.getClips().contains(clip)) track.addClip(clip);
                    if (!model.getTracks().contains(track)) model.addTrack(track);
                    PointLightRuntime.invalidateLogicCache();
                    PointLightRuntime.update(model);
                }));
        return clip;
    }

    /**
     * Option 1: Duplicates a light object with a new unique UUID, independent parameters/rig/group,
     * AND creates a corresponding LIGHT timeline track + clip so the copy emits immediately and appears on the timeline.
     * Single atomic Undo removes both track/clip and light object.
     */
    public static PointLight duplicateLight(TimelineModel model, PointLight source, String copySuffix) {
        if (model == null || source == null) return null;
        PointLight current = model.getPointLight(source.id());
        if (current == null) return null;
        PointLightParameterEditing.finish();
        String suffix = (copySuffix == null || copySuffix.isBlank()) ? "Copy" : copySuffix.strip();
        PointLight copy = new PointLight(
                UUID.randomUUID(),
                current.name() + " " + suffix,
                current.x() + 1.0, current.y(), current.z(),
                current.brightness(), current.range(), current.falloff(), current.enabled(),
                current.type(), current.anchors(),
                current.width(), current.height(), current.yaw(), current.pitch(),
                current.group(), current.rig());

        // Inherit interval & effect/fade from source's primary clip if present, otherwise use playhead..duration
        var refs = LightEditContext.findReferencingClips(model, current.id());
        float start = refs.isEmpty() ? Math.max(0f, model.getCurrentTime()) : refs.getFirst().clip().getStartTime();
        float end = refs.isEmpty() ? Math.max(start + 5f, model.getDuration()) : refs.getFirst().clip().getEndTime();
        TimelineTrack newTrack = new TimelineTrack(copy.name(), com.director.timeline.model.TrackType.LIGHT);
        LightTimelineClip newClip = new LightTimelineClip(copy.name(), start, end, copy.id());
        if (!refs.isEmpty()) {
            LightTimelineClip srcClip = refs.getFirst().clip();
            newClip.setEffect(srcClip.effect());
            newClip.setFadeIn(srcClip.fadeIn());
            newClip.setFadeOut(srcClip.fadeOut());
        }

        TimelineCommandBridge.execute(new StateChangeCommand(model, "Duplicate light",
                () -> {
                    model.removeTrack(newTrack);
                    newTrack.removeClip(newClip);
                    model.replacePointLight(copy.id(), null);
                    multiSelection.remove(copy.id());
                    PointLightRuntime.invalidateLogicCache();
                    PointLightRuntime.update(model);
                },
                () -> {
                    model.replacePointLight(copy.id(), copy);
                    if (!newTrack.getClips().contains(newClip)) newTrack.addClip(newClip);
                    if (!model.getTracks().contains(newTrack)) model.addTrack(newTrack);
                    PointLightRuntime.invalidateLogicCache();
                    PointLightRuntime.update(model);
                }));
        select(copy);
        return copy;
    }

    /** Renames a light without changing its UUID or clip references. Blocked if its group is locked. */
    public static boolean renameLight(TimelineModel model, UUID lightId, String newName) {
        if (model == null || lightId == null || newName == null || newName.isBlank()) return false;
        PointLight before = model.getPointLight(lightId);
        if (before == null || LightEditContext.isLightGroupLocked(model, before)) return false;
        String trimmed = newName.strip();
        if (trimmed.equals(before.name())) return false;
        PointLight after = before.named(trimmed);
        change(model, before, after);
        return true;
    }

    /**
     * Atomically deletes one or more light objects and all referencing timeline clips.
     * Blocked cleanly if any target light is protected by a locked referencing track or locked group.
     * Preserves unrelated valid selections.
     */
    public static boolean deleteLights(TimelineModel model, Collection<UUID> ids) {
        if (model == null || ids == null || ids.isEmpty()) return false;
        PointLightParameterEditing.finish();
        List<PointLight> toDelete = new ArrayList<>();
        for (UUID id : new LinkedHashSet<>(ids)) {
            PointLight light = model.getPointLight(id);
            if (light == null) continue;
            if (LightEditContext.isDeletionBlocked(model, id)) {
                return false;
            }
            toDelete.add(light);
        }
        if (toDelete.isEmpty()) return false;

        Map<TimelineTrack, List<TimelineClip>> schedules = new LinkedHashMap<>();
        Set<UUID> deleteIdSet = new LinkedHashSet<>();
        for (PointLight l : toDelete) deleteIdSet.add(l.id());
        for (TimelineTrack track : model.getTracks()) {
            List<TimelineClip> clips = track.getClips().stream()
                    .filter(c -> c instanceof LightTimelineClip lc && deleteIdSet.contains(lc.lightId()))
                    .toList();
            if (!clips.isEmpty()) schedules.put(track, clips);
        }
        // Prune LightGroup configs for any group whose last member is being deleted (restored on Undo)
        Map<String, LightGroup> prunedGroups = findGroupsEmptiedBy(model, deleteIdSet, "");

        TimelineCommandBridge.execute(new StateChangeCommand(model,
                toDelete.size() == 1 ? "Delete light" : "Delete lights (" + toDelete.size() + ")",
                () -> {
                    for (PointLight l : toDelete) model.replacePointLight(l.id(), l);
                    prunedGroups.forEach(model::setLightGroup);
                    schedules.forEach((track, clips) -> clips.forEach(track::addClip));
                    PointLightRuntime.invalidateLogicCache();
                    PointLightRuntime.update(model);
                },
                () -> {
                    schedules.forEach((track, clips) -> clips.forEach(track::removeClip));
                    for (PointLight l : toDelete) {
                        model.replacePointLight(l.id(), null);
                        multiSelection.remove(l.id());
                        if (l.id().equals(selectionAnchor)) selectionAnchor = null;
                    }
                    prunedGroups.keySet().forEach(g -> model.setLightGroup(g, null));
                    syncPrimarySelectionAfterDeletion(model, deleteIdSet);
                    PointLightRuntime.invalidateLogicCache();
                    PointLightRuntime.update(model);
                }));
        return true;
    }

    private static void syncPrimarySelectionAfterDeletion(TimelineModel model, Set<UUID> deletedIds) {
        if (!DirectorServices.isInitialized()) return;
        var uiSel = DirectorServices.get().uiSelection();
        Object payload = uiSel.getSelectionPayload();
        boolean invalidated = false;
        if (payload instanceof UUID id && deletedIds.contains(id)) invalidated = true;
        else if (payload instanceof LightTimelineClip clip && deletedIds.contains(clip.lightId())) invalidated = true;
        else if (payload instanceof LightKeyframe kf && deletedIds.contains(kf.value().id())) invalidated = true;

        if (invalidated) {
            if (!multiSelection.isEmpty()) {
                syncPrimarySelectionToUi(model);
            } else {
                uiSel.clearSelection();
            }
        }
    }

    /** Generates a unique default group name ("灯光组 1", "灯光组 2", ...) when user clicks Group without typing a name. */
    public static String nextDefaultGroupName(TimelineModel model) {
        Set<String> existing = new LinkedHashSet<>();
        if (model != null) {
            for (PointLight l : model.getPointLights()) {
                if (!l.group().isEmpty()) existing.add(l.group());
            }
            existing.addAll(model.getLightGroups().keySet());
        }
        for (int i = 1; i < 10000; i++) {
            String candidate = "灯光组 " + i;
            if (!existing.contains(candidate)) return candidate;
        }
        return "灯光组";
    }

    /** Assigns lights to {@code group} (empty string removes from group). Respects group lock on source & target. */
    public static boolean assignGroup(TimelineModel model, List<PointLight> lights, String group) {
        if (model == null || lights == null || lights.isEmpty()) return false;
        PointLightParameterEditing.finish();
        String targetGroup = group == null ? "" : group.strip();
        if (LightEditContext.isGroupLocked(model, targetGroup)) return false;

        List<PointLight> before = new ArrayList<>();
        for (PointLight light : lights) {
            PointLight cur = model.getPointLight(light.id());
            if (cur == null || cur.group().equals(targetGroup)) continue;
            if (LightEditContext.isLightGroupLocked(model, cur)) return false;
            before.add(cur);
        }
        if (before.isEmpty()) return false;
        Set<UUID> movedIds = new LinkedHashSet<>();
        for (PointLight l : before) movedIds.add(l.id());
        Map<String, LightGroup> prunedGroups = findGroupsEmptiedBy(model, movedIds, targetGroup);
        List<PointLight> after = before.stream().map(light -> light.inGroup(targetGroup)).toList();
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Assign light group",
                () -> {
                    replaceLights(model, before);
                    prunedGroups.forEach(model::setLightGroup);
                },
                () -> {
                    replaceLights(model, after);
                    prunedGroups.keySet().forEach(g -> model.setLightGroup(g, null));
                }));
        return true;
    }

    private static Map<String, LightGroup> findGroupsEmptiedBy(
            TimelineModel model, Set<UUID> affectedIds, String targetGroup) {
        Set<String> touchedGroups = new LinkedHashSet<>();
        for (PointLight l : model.getPointLights()) {
            if (affectedIds.contains(l.id()) && !l.group().isEmpty() && !l.group().equals(targetGroup)) {
                touchedGroups.add(l.group());
            }
        }
        Map<String, LightGroup> emptied = new LinkedHashMap<>();
        for (String g : touchedGroups) {
            boolean anyRemaining = model.getPointLights().stream()
                    .anyMatch(l -> !affectedIds.contains(l.id()) && g.equals(l.group()));
            if (!anyRemaining) {
                LightGroup cfg = model.getLightGroup(g);
                if (!cfg.equals(LightGroup.DEFAULT)) {
                    emptied.put(g, cfg);
                }
            }
        }
        return emptied;
    }

    /** Renames a light group (updates all members and migrates LightGroup settings). Blocked if locked or name already exists. */
    public static boolean renameGroup(TimelineModel model, String oldName, String newName) {
        if (model == null || oldName == null || oldName.isBlank() || newName == null || newName.isBlank()) return false;
        String src = oldName.strip();
        String dst = newName.strip();
        if (src.equals(dst) || LightEditContext.isGroupLocked(model, src) || LightEditContext.isGroupLocked(model, dst)) {
            return false;
        }
        // Reject collision with an existing group so we never silently merge or overwrite its config
        boolean dstExists = model.getPointLights().stream().anyMatch(l -> dst.equals(l.group()));
        if (dstExists) return false;
        List<PointLight> beforeMembers = model.getPointLights().stream()
                .filter(l -> src.equals(l.group())).toList();
        if (beforeMembers.isEmpty()) return false;
        List<PointLight> afterMembers = beforeMembers.stream().map(l -> l.inGroup(dst)).toList();
        LightGroup oldCfg = model.getLightGroup(src);
        LightGroup prevDstCfg = model.getLightGroup(dst);

        PointLightParameterEditing.finish();
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Rename light group",
                () -> {
                    replaceLights(model, beforeMembers);
                    model.setLightGroup(src, oldCfg);
                    model.setLightGroup(dst, prevDstCfg);
                    PointLightRuntime.invalidateLogicCache();
                    PointLightRuntime.update(model);
                },
                () -> {
                    replaceLights(model, afterMembers);
                    model.setLightGroup(src, null);
                    model.setLightGroup(dst, oldCfg);
                    PointLightRuntime.invalidateLogicCache();
                    PointLightRuntime.update(model);
                }));
        return true;
    }

    /** Deletes (ungroups) a light group while preserving all member light objects intact. Blocked if locked. */
    public static boolean deleteGroup(TimelineModel model, String groupName) {
        if (model == null || groupName == null || groupName.isBlank()) return false;
        String src = groupName.strip();
        if (LightEditContext.isGroupLocked(model, src)) return false;
        List<PointLight> beforeMembers = model.getPointLights().stream()
                .filter(l -> src.equals(l.group())).toList();
        LightGroup oldCfg = model.getLightGroup(src);
        if (beforeMembers.isEmpty() && oldCfg.equals(LightGroup.DEFAULT)) return false;
        List<PointLight> afterMembers = beforeMembers.stream().map(l -> l.inGroup("")).toList();

        PointLightParameterEditing.finish();
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Delete light group",
                () -> {
                    replaceLights(model, beforeMembers);
                    model.setLightGroup(src, oldCfg);
                    PointLightRuntime.invalidateLogicCache();
                    PointLightRuntime.update(model);
                },
                () -> {
                    replaceLights(model, afterMembers);
                    model.setLightGroup(src, null);
                    PointLightRuntime.invalidateLogicCache();
                    PointLightRuntime.update(model);
                }));
        return true;
    }

    /** Toggles group lock (lock restricts editing, never affects playback/export). */
    public static boolean toggleGroupLock(TimelineModel model, String groupName) {
        if (model == null || groupName == null || groupName.isBlank()) return false;
        String g = groupName.strip();
        LightGroup before = model.getLightGroup(g);
        LightGroup after = before.withLocked(!before.locked());
        PointLightParameterEditing.finish();
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Toggle light group lock",
                () -> model.setLightGroup(g, before),
                () -> model.setLightGroup(g, after)));
        return true;
    }

    private static void replaceLights(TimelineModel model, List<PointLight> lights) {
        lights.forEach(light -> model.replacePointLight(light.id(), light));
        if (model() == model) {
            PointLightRuntime.invalidateLogicCache();
            PointLightRuntime.update(model);
        }
    }

    public static void change(TimelineModel model, PointLight before, PointLight after) {
        PointLightParameterEditing.finish();
        if (model == null || Objects.equals(before, after)) return;
        if (before == null && after != null) {
            TimelineCommandBridge.execute(new CreateLightCommand(model, after));
            PointLightRuntime.invalidateLogicCache();
            PointLightRuntime.update(model);
            return;
        }
        if (after == null) {
            deleteLights(model, List.of(before.id()));
            return;
        }
        UUID id = after.id();
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Edit point light",
                () -> apply(model, id, before), () -> apply(model, id, after)));
    }

    private static void apply(TimelineModel model, UUID id, PointLight light) {
        model.replacePointLight(id, light);
        if (model() == model) {
            PointLightRuntime.invalidateLogicCache();
            PointLightRuntime.update(model);
        }
    }
}
