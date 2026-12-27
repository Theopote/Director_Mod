package com.director.ui.actor;

import com.director.actor.*;
import com.director.actor.rig.skeleton.LimbBendMode;
import com.director.timeline.model.TimelineModel;
import com.director.ui.timeline.commands.*;
import java.util.*;

/** Undoable project properties, independent of ImGui widgets. */
public final class ActorProjectEditing {
    private ActorProjectEditing() {}
    public record GroupState(String name,ActorGroup.FormationType formation,float spacing,
                             ActorGroup.DelayPolicy delay,float step,List<UUID> members,long seed) {
        public GroupState {
            if(name==null || name.isBlank() || !Float.isFinite(spacing) || spacing<.1f || !Float.isFinite(step) || step<0)
                throw new IllegalArgumentException("分组参数无效");
            name=name.strip();Objects.requireNonNull(formation);Objects.requireNonNull(delay);members=List.copyOf(members);
        }
        public static GroupState capture(ActorGroup g) {return new GroupState(g.getName(),g.getFormationType(),g.getFormationSpacing(),g.getDelayPolicy(),g.getDelayStepSeconds(),g.getActorIds(),g.getRandomSeed());}
        public GroupState withName(String v){return new GroupState(v,formation,spacing,delay,step,members,seed);}
        public GroupState withFormation(ActorGroup.FormationType v){return new GroupState(name,v,spacing,delay,step,members,seed);}
        public GroupState withSpacing(float v){return new GroupState(name,formation,v,delay,step,members,seed);}
        public GroupState withDelay(ActorGroup.DelayPolicy v){return new GroupState(name,formation,spacing,v,step,members,seed);}
        public GroupState withStep(float v){return new GroupState(name,formation,spacing,delay,v,members,seed);}
        public GroupState withMembers(List<UUID> v){return new GroupState(name,formation,spacing,delay,step,v,seed);}
        public GroupState withSeed(long value){return new GroupState(name,formation,spacing,delay,step,members,value);}
        private void apply(ActorGroup g) {
            g.setRandomSeed(seed);
            g.setName(name);g.setFormationType(formation);g.setFormationSpacing(spacing);g.setDelayPolicy(delay);g.setDelayStepSeconds(step);
            g.clearActors();members.forEach(g::addActor);
        }
    }
    public record Appearance(Actor.PlayerModel model,LimbBendMode bend,String skin) {
        public Appearance {Objects.requireNonNull(model);Objects.requireNonNull(bend);}
        public static Appearance capture(Actor a){return new Appearance(a.getPlayerModel(),a.getLimbBendMode(),a.getSkinFileName());}
        public Appearance withModel(Actor.PlayerModel v){return new Appearance(v,bend,skin);}
        public Appearance withBend(LimbBendMode v){return new Appearance(model,v,skin);}
        public Appearance withSkin(String v){return new Appearance(model,bend,v);}
        private void apply(Actor a){a.setPlayerModel(model);a.setLimbBendMode(bend);a.setSkinFileName(skin);}
    }
    public static void updateGroup(TimelineModel model,ActorRegistry registry,ActorGroup group,GroupState before,GroupState after) {
        editing(model,registry);requireGroup(registry,group);
        requireGroupUnlocked(model, group, "编辑演员组");
        if(!before.equals(GroupState.capture(group))) throw new IllegalArgumentException("分组已变化，请重新编辑");
        if(before.equals(after)) return;
        TimelineCommandBridge.execute(new StateChangeCommand(model,"Edit actor group",
                ()->applyGroup(registry,group,after,before),()->{
                    requireGroupUnlocked(model, group, "编辑演员组");
                    applyGroup(registry,group,before,after);
                }));
    }
    private static void applyGroup(ActorRegistry registry,ActorGroup group,GroupState expected,GroupState next) {
        requireGroup(registry,group);
        if(!expected.equals(GroupState.capture(group))) throw new IllegalArgumentException("分组状态已变化");
        next.apply(group);ActorRegistryManager.scheduleSave();
    }
    public static void setMembership(TimelineModel model,ActorRegistry registry,ActorGroup group,UUID actorId,boolean member) {
        if (!member) {
            var before=GroupState.capture(group);var members=new ArrayList<>(before.members());
            members.remove(actorId);
            updateGroup(model,registry,group,before,before.withMembers(members));
            return;
        }
        addMembers(model, registry, group, List.of(actorId));
    }

    /**
     * Removes {@code actorId} from {@code group} and also removes its timeline track(s) from {@code model}
     * (unless {@code actorId} is still shared with another group), while keeping the {@link Actor} intact in
     * the project's Actors panel ({@link ActorRegistry}). Atomic and fully undoable/redoable, restoring
     * exact original track indices on Undo.
     */
    public static void removeMemberAndTimelineTracks(TimelineModel model, ActorRegistry registry, ActorGroup group, UUID actorId) {
        editing(model, registry);
        requireGroup(registry, group);
        requireGroupUnlocked(model, group, "移出成员");
        if (actorId == null || !group.containsActor(actorId)) return;

        var before = GroupState.capture(group);
        var nextMembers = new ArrayList<>(before.members());
        nextMembers.remove(actorId);
        var after = before.withMembers(nextMembers);

        record TrackSlot(int index, com.director.timeline.model.TimelineTrack track) {}
        boolean sharedWithOtherGroup = sharedActorIdsOutside(registry, group).contains(actorId);
        List<TrackSlot> tracksToRemove = new ArrayList<>();
        Set<com.director.timeline.model.TimelineTrack> removedTrackSet = Collections.newSetFromMap(new IdentityHashMap<>());
        if (model != null && !sharedWithOtherGroup) {
            var allTracks = model.getAllTracks();
            for (int i = 0; i < allTracks.size(); i++) {
                var track = allTracks.get(i);
                var payload = track != null ? track.getActorTrackPayload() : null;
                if (payload != null && payload.getActorRef() != null
                        && actorId.equals(payload.getActorRef().getActorId())) {
                    if (track.isLocked()) {
                        throw new IllegalArgumentException("成员轨道已锁定（" + track.getName() + "），无法从组中移出");
                    }
                    tracksToRemove.add(new TrackSlot(i, track));
                    removedTrackSet.add(track);
                }
            }
        }
        if (tracksToRemove.isEmpty()) {
            updateGroup(model, registry, group, before, after);
            return;
        }
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Remove actor from group", () -> {
            applyGroup(registry, group, after, before);
            if (model != null) {
                for (TrackSlot slot : tracksToRemove) {
                    if (!model.getAllTracks().contains(slot.track())) {
                        model.insertTrack(Math.min(slot.index(), model.getAllTracks().size()), slot.track());
                    }
                }
                model.invalidateActorEditContext();
            }
        }, () -> {
            for (TrackSlot slot : tracksToRemove) {
                if (slot.track().isLocked()) {
                    throw new IllegalArgumentException("成员轨道已锁定（" + slot.track().getName() + "），无法从组中移出");
                }
            }
            applyGroup(registry, group, before, after);
            com.director.actor.runtime.ActorEditorOverrides.get().clearTransientPreviews();
            if (model != null) {
                var currentSel = model.getSelectedItems();
                if (!currentSel.isEmpty()) {
                    List<Object> keep = new ArrayList<>();
                    boolean pruned = false;
                    for (Object item : currentSel) {
                        boolean owned = removedTrackSet.contains(item)
                                || (item instanceof com.director.timeline.model.TimelineClip clip
                                && removedTrackSet.contains(clip.getParentTrack()));
                        if (owned) pruned = true;
                        else keep.add(item);
                    }
                    if (pruned) {
                        model.clearSelection();
                        for (Object item : keep) model.selectItem(item, true);
                    }
                }
                for (TrackSlot slot : tracksToRemove) {
                    model.removeTrack(slot.track());
                }
                model.invalidateActorEditContext();
            }
        }));
    }
    public static void addMembers(TimelineModel model, ActorRegistry registry, ActorGroup group, List<UUID> actorIds) {
        editing(model, registry); requireGroup(registry, group);
        requireGroupUnlocked(model, group, "添加成员");
        var before = GroupState.capture(group);
        var members = new LinkedHashSet<>(before.members());
        List<Actor> newlyAdded = new ArrayList<>();
        for (UUID id : List.copyOf(actorIds)) {
            Actor a = registry.getActor(id).orElse(null);
            if (a == null) throw new IllegalArgumentException("演员不存在，请刷新成员列表");
            if (members.add(id)) {
                newlyAdded.add(a);
            }
        }
        var after = before.withMembers(List.copyOf(members));
        if (before.equals(after)) return;
        List<com.director.timeline.model.TimelineTrack> autoTracks =
                buildAutoStageTracksForNewMembers(model, registry, group, newlyAdded, after.members());
        if (autoTracks.isEmpty()) {
            updateGroup(model, registry, group, before, after);
            return;
        }
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Add group members", () -> {
            applyGroup(registry, group, after, before);
            if (model != null) {
                for (var t : autoTracks) model.removeTrack(t);
                model.invalidateActorEditContext();
            }
        }, () -> {
            applyGroup(registry, group, before, after);
            if (model != null) {
                for (var t : autoTracks) {
                    if (!model.getAllTracks().contains(t)) model.addTrack(t);
                }
                model.invalidateActorEditContext();
                refreshActorRuntimeSafely();
            }
        }));
    }
    public static void moveMember(TimelineModel model, ActorRegistry registry, ActorGroup group, UUID actorId, int offset) {
        editing(model, registry); requireGroup(registry, group);
        requireGroupUnlocked(model, group, "调整成员顺序");
        if (offset != -1 && offset != 1) throw new IllegalArgumentException("成员只能向前或向后移动一位");
        var before = GroupState.capture(group);
        var members = new ArrayList<>(before.members());
        int index = members.indexOf(actorId);
        if (index < 0) throw new IllegalArgumentException("成员已不在分组中");
        int next = index + offset;
        if (next < 0 || next >= members.size()) return;
        Collections.swap(members, index, next);
        updateGroup(model, registry, group, before, before.withMembers(members));
    }
    public static ActorGroup createGroup(TimelineModel model,ActorRegistry registry,String name) {
        editing(model,registry);var group=new ActorGroup(name);
        TimelineCommandBridge.execute(new StateChangeCommand(model,"Create actor group",()->{
            requireGroup(registry,group);registry.removeGroup(group.getGroupId());ActorRegistryManager.saveImmediately();
        },()->{
            current(registry);
            if(!registry.addGroupIfAbsent(group)) throw new IllegalArgumentException("分组已存在");
            ActorRegistryManager.saveImmediately();
        }));return group;
    }
    public static void deleteGroup(TimelineModel model,ActorRegistry registry,ActorGroup group,Runnable clearInspection) {
        editing(model,registry);requireGroup(registry,group);
        requireGroupUnlocked(model, group, "解组或删除演员组");
        TimelineCommandBridge.execute(new StateChangeCommand(model,"Delete actor group",()->{
            current(registry);if(registry.getGroup(group.getGroupId()).isPresent()) throw new IllegalArgumentException("分组 ID 已占用");
            registry.registerGroup(group);ActorRegistryManager.saveImmediately();
        },()->{
            requireGroup(registry,group);
            requireGroupUnlocked(model, group, "解组或删除演员组");
            registry.removeGroup(group.getGroupId());
            if (clearInspection != null) clearInspection.run();
            ActorRegistryManager.saveImmediately();
        }));
    }

    /**
     * Returns {@code true} if ANY timeline track belonging to any member actor of {@code group}
     * (exclusive or shared) is currently locked. Muted tracks are NOT considered locked.
     */
    public static boolean hasAnyLockedMemberTrack(TimelineModel model, ActorGroup group) {
        if (model == null || group == null || group.getActorIds().isEmpty()) return false;
        Set<UUID> memberIds = new HashSet<>(group.getActorIds());
        for (var track : model.getAllTracks()) {
            var payload = track != null ? track.getActorTrackPayload() : null;
            if (payload != null && payload.getActorRef() != null
                    && memberIds.contains(payload.getActorRef().getActorId())
                    && track.isLocked()) {
                return true;
            }
        }
        return false;
    }

    private static void requireGroupUnlocked(TimelineModel model, ActorGroup group, String actionLabel) {
        if (hasAnyLockedMemberTrack(model, group)) {
            throw new IllegalArgumentException("演员组已锁定（包含已锁定的成员轨道），请先解锁后再" + actionLabel);
        }
    }

    /**
     * Returns {@code true} if any timeline track belonging to a group-exclusive member actor
     * of {@code group} is currently locked. Muted tracks are NOT considered locked.
     */
    public static boolean hasLockedMemberTrack(TimelineModel model, ActorRegistry registry, ActorGroup group) {
        if (model == null || registry == null || group == null) return false;
        Set<UUID> shared = sharedActorIdsOutside(registry, group);
        Set<UUID> exclusive = new HashSet<>();
        for (UUID memberId : group.getActorIds()) {
            if (!shared.contains(memberId) && registry.contains(memberId)) {
                exclusive.add(memberId);
            }
        }
        if (exclusive.isEmpty()) return false;
        for (var track : model.getAllTracks()) {
            var payload = track != null ? track.getActorTrackPayload() : null;
            if (payload != null && payload.getActorRef() != null
                    && exclusive.contains(payload.getActorRef().getActorId())
                    && track.isLocked()) {
                return true;
            }
        }
        return false;
    }

    private static Set<UUID> sharedActorIdsOutside(ActorRegistry registry, ActorGroup group) {
        Set<UUID> shared = new HashSet<>();
        for (ActorGroup other : registry.getAllGroups()) {
            if (other != null && other != group) {
                shared.addAll(other.getActorIds());
            }
        }
        return shared;
    }

    /**
     * Deletes {@code group} AND removes group-exclusive member actors (along with their timeline tracks
     * and dangling cross-actor relation/look-at references) in a single atomic undoable command.
     *
     * <p>Phase 2.8-G.3.1 safety guarantees:
     * <ul>
     *   <li>Blocked during playback, scrubbing, or active video export.</li>
     *   <li>Blocked atomically if any group-exclusive member track is locked (no partial delete, no Undo record).</li>
     *   <li>Muted tracks are NOT locked and may be deleted normally.</li>
     *   <li>Actors shared with another group and shared animation/skin/model assets are preserved.</li>
     *   <li>Surviving tracks' relation/look-at references to deleted members are cleared and restored on Undo.</li>
     * </ul>
     *
     * @return number of member actors deleted
     */
    public static int deleteGroupWithMembers(TimelineModel model, ActorRegistry registry, ActorGroup group, Runnable clearInspection) {
        editing(model, registry);
        requireGroup(registry, group);
        Set<UUID> sharedWithOtherGroups = sharedActorIdsOutside(registry, group);
        List<Actor> actorsToDelete = new ArrayList<>();
        Set<UUID> actorIdsToDelete = new HashSet<>();
        for (UUID memberId : group.getActorIds()) {
            if (sharedWithOtherGroups.contains(memberId)) continue;
            registry.getActor(memberId).ifPresent(actor -> {
                actorsToDelete.add(actor);
                actorIdsToDelete.add(memberId);
            });
        }
        record TrackSlot(int index, com.director.timeline.model.TimelineTrack track) {}
        record TargetRef(UUID oldTarget, java.util.function.Consumer<UUID> setter) {}
        List<TrackSlot> tracksToRemove = new ArrayList<>();
        Set<com.director.timeline.model.TimelineTrack> removedTrackSet = Collections.newSetFromMap(new IdentityHashMap<>());
        if (model != null && !actorIdsToDelete.isEmpty()) {
            var allTracks = model.getAllTracks();
            for (int i = 0; i < allTracks.size(); i++) {
                var track = allTracks.get(i);
                var payload = track != null ? track.getActorTrackPayload() : null;
                if (payload != null && payload.getActorRef() != null
                        && actorIdsToDelete.contains(payload.getActorRef().getActorId())) {
                    if (track.isLocked()) {
                        throw new IllegalArgumentException("分组内存在已锁定的成员轨道（" + track.getName() + "），无法连带删除成员");
                    }
                    tracksToRemove.add(new TrackSlot(i, track));
                    removedTrackSet.add(track);
                }
            }
        }
        // Capture cross-actor relation / look-at references on surviving tracks pointing to deleted members.
        List<TargetRef> danglingRefs = new ArrayList<>();
        if (model != null && !actorIdsToDelete.isEmpty()) {
            for (var track : model.getAllTracks()) {
                if (track == null || removedTrackSet.contains(track)) continue;
                var payload = track.getActorTrackPayload();
                if (payload == null) continue;
                for (var clip : payload.getClips()) {
                    if (clip instanceof com.director.timeline.model.entity.ActorRelationClip rel
                            && actorIdsToDelete.contains(rel.getTargetActorId())) {
                        danglingRefs.add(new TargetRef(rel.getTargetActorId(), rel::setTargetActorId));
                    } else if (clip instanceof com.director.timeline.model.entity.EntityLookAtClip look
                            && actorIdsToDelete.contains(look.getTargetEntityUuid())) {
                        danglingRefs.add(new TargetRef(look.getTargetEntityUuid(), look::setTargetEntityUuid));
                    }
                }
            }
        }
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Delete actor group and members", () -> {
            current(registry);
            if (registry.getGroup(group.getGroupId()).isPresent()) {
                throw new IllegalArgumentException("分组 ID 已占用");
            }
            for (Actor actor : actorsToDelete) {
                registry.addActorIfAbsent(actor);
            }
            if (model != null) {
                for (TrackSlot slot : tracksToRemove) {
                    if (!model.getAllTracks().contains(slot.track())) {
                        model.insertTrack(Math.min(slot.index(), model.getAllTracks().size()), slot.track());
                    }
                }
                for (TargetRef ref : danglingRefs) {
                    ref.setter().accept(ref.oldTarget());
                }
                model.invalidateActorEditContext();
            }
            registry.registerGroup(group);
            ActorRegistryManager.saveImmediately();
        }, () -> {
            requireGroup(registry, group);
            // Re-validate lock state on redo as well so locked tracks cannot be bypassed via Redo.
            for (TrackSlot slot : tracksToRemove) {
                if (slot.track().isLocked()) {
                    throw new IllegalArgumentException("分组内存在已锁定的成员轨道（" + slot.track().getName() + "），无法连带删除成员");
                }
            }
            registry.removeGroup(group.getGroupId());
            if (model != null) {
                // Prune selection items belonging to tracks being removed
                var currentSel = model.getSelectedItems();
                if (!currentSel.isEmpty()) {
                    List<Object> keep = new ArrayList<>();
                    boolean pruned = false;
                    for (Object item : currentSel) {
                        boolean owned = removedTrackSet.contains(item)
                                || (item instanceof com.director.timeline.model.TimelineClip clip
                                && removedTrackSet.contains(clip.getParentTrack()));
                        if (owned) pruned = true;
                        else keep.add(item);
                    }
                    if (pruned) {
                        model.clearSelection();
                        for (Object item : keep) model.selectItem(item, true);
                    }
                }
                for (int i = tracksToRemove.size() - 1; i >= 0; i--) {
                    model.removeTrack(tracksToRemove.get(i).track());
                }
                for (TargetRef ref : danglingRefs) {
                    ref.setter().accept(null);
                }
                model.invalidateActorEditContext();
            }
            for (Actor actor : actorsToDelete) {
                UUID id = actor.getActorId();
                com.director.actor.preview.ActorPreviewManager.getInstance().removePreview(id);
                com.director.actor.skin.ActorSkinTextureManager.invalidate(id);
                ActorDeletionService.cancelEditingSideEffectsOwnedBy(id);
                ActorDeletionService.clearUiStateForDeletedActor(id);
                registry.removeActor(id);
            }
            if (clearInspection != null) clearInspection.run();
            ActorRegistryManager.saveImmediately();
        }));
        return actorsToDelete.size();
    }

    /**
     * Batch-creates {@code count} new actors of {@code type} and appends them to {@code group}
     * in a single undoable command.
     */
    public static List<Actor> createAndAddMembers(TimelineModel model, ActorRegistry registry,
                                                  ActorGroup group, ActorType type, int count) {
        editing(model, registry);
        requireGroup(registry, group);
        if (type == null || count < 1 || count > 32) {
            throw new IllegalArgumentException("批量数量需在 1～32 之间");
        }
        String basePrefix = (group.getName() == null || group.getName().isBlank()) ? "Actor" : group.getName().strip() + "_";
        requireGroupUnlocked(model, group, "批量新建成员");
        Set<String> reservedNames = new HashSet<>();
        List<Actor> created = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String name = uniqueActorNameWithReserved(basePrefix, registry, model, reservedNames);
            reservedNames.add(name);
            created.add(new Actor(name, type));
        }
        List<UUID> beforeMembers = List.copyOf(group.getActorIds());
        List<UUID> afterMembers = new ArrayList<>(beforeMembers);
        created.forEach(a -> afterMembers.add(a.getActorId()));
        List<com.director.timeline.model.TimelineTrack> autoTracks =
                buildAutoStageTracksForNewMembers(model, registry, group, created, afterMembers);

        TimelineCommandBridge.execute(new StateChangeCommand(model, "Batch create group members", () -> {
            requireGroup(registry, group);
            group.clearActors();
            beforeMembers.forEach(group::addActor);
            if (model != null) {
                for (var t : autoTracks) model.removeTrack(t);
                model.invalidateActorEditContext();
            }
            for (Actor actor : created) {
                registry.removeActor(actor.getActorId());
            }
            if (!ActorRegistryManager.saveImmediately()) ActorRegistryManager.scheduleSave();
        }, () -> {
            requireGroup(registry, group);
            for (Actor actor : created) {
                if (!registry.addActorIfAbsent(actor)) {
                    throw new IllegalArgumentException("批量创建演员身份冲突");
                }
            }
            group.clearActors();
            afterMembers.forEach(group::addActor);
            if (model != null && !autoTracks.isEmpty()) {
                for (var t : autoTracks) {
                    if (!model.getAllTracks().contains(t)) model.addTrack(t);
                }
                model.invalidateActorEditContext();
                refreshActorRuntimeSafely();
            }
            if (!ActorRegistryManager.saveImmediately()) ActorRegistryManager.scheduleSave();
        }));
        return List.copyOf(created);
    }

    /**
     * Deep-clones {@code template} {@code count} times (copying type, skin, custom rig/model, and
     * rig style) and adds them to {@code group} in a single undoable command.
     */
    public static List<Actor> cloneAndAddMembers(TimelineModel model, ActorRegistry registry,
                                                 ActorGroup group, Actor template, int count,
                                                 boolean includeTemplateIfAbsent) {
        editing(model, registry);
        requireGroup(registry, group);
        requireGroupUnlocked(model, group, "克隆成员");
        if (template == null || registry.getActor(template.getActorId()).orElse(null) != template) {
            throw new IllegalArgumentException("模板演员不存在或已变化");
        }
        if (count < 1 || count > 32) {
            throw new IllegalArgumentException("克隆数量需在 1～32 之间");
        }
        String basePrefix = template.getName() + "_";
        Set<String> reservedNames = new HashSet<>();
        List<Actor> clones = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String name = uniqueActorNameWithReserved(basePrefix, registry, model, reservedNames);
            reservedNames.add(name);
            clones.add(template.cloneWithNewIdentity(name));
        }
        List<UUID> beforeMembers = List.copyOf(group.getActorIds());
        List<UUID> afterMembers = new ArrayList<>(beforeMembers);
        List<Actor> actorsToStage = new ArrayList<>(clones.size() + 1);
        if (includeTemplateIfAbsent && !afterMembers.contains(template.getActorId())) {
            afterMembers.add(template.getActorId());
            actorsToStage.add(template);
        }
        clones.forEach(a -> {
            afterMembers.add(a.getActorId());
            actorsToStage.add(a);
        });
        List<com.director.timeline.model.TimelineTrack> autoTracks =
                buildAutoStageTracksForNewMembers(model, registry, group, actorsToStage, afterMembers);

        TimelineCommandBridge.execute(new StateChangeCommand(model, "Clone template into actor group", () -> {
            requireGroup(registry, group);
            group.clearActors();
            beforeMembers.forEach(group::addActor);
            if (model != null) {
                for (var t : autoTracks) model.removeTrack(t);
                model.invalidateActorEditContext();
            }
            for (Actor clone : clones) {
                registry.removeActor(clone.getActorId());
            }
            if (!ActorRegistryManager.saveImmediately()) ActorRegistryManager.scheduleSave();
        }, () -> {
            requireGroup(registry, group);
            for (Actor clone : clones) {
                if (!registry.addActorIfAbsent(clone)) {
                    throw new IllegalArgumentException("克隆演员身份冲突");
                }
            }
            group.clearActors();
            afterMembers.forEach(group::addActor);
            if (model != null && !autoTracks.isEmpty()) {
                for (var t : autoTracks) {
                    if (!model.getAllTracks().contains(t)) model.addTrack(t);
                }
                model.invalidateActorEditContext();
                refreshActorRuntimeSafely();
            }
            if (!ActorRegistryManager.saveImmediately()) ActorRegistryManager.scheduleSave();
        }));
        return List.copyOf(clones);
    }

    /**
     * When {@code group} is already staged on {@code model} (at least one existing member has a spawn clip),
     * automatically prepares tracks &amp; formation-aligned spawns for {@code newActors} that do not yet have
     * tracks in {@code model}, so adding members updates the live Minecraft world immediately.
     */
    private static List<com.director.timeline.model.TimelineTrack> buildAutoStageTracksForNewMembers(
            TimelineModel model, ActorRegistry registry, ActorGroup group,
            List<Actor> newActors, List<UUID> afterMembers) {
        if (model == null || group == null || newActors == null || newActors.isEmpty()) return List.of();

        Set<UUID> existingTrackActors = new HashSet<>();
        com.director.timeline.model.entity.EntitySpawnClip refSpawn = null;
        boolean inheritSurfaceFollow = false;
        float minStart = Float.POSITIVE_INFINITY;
        float maxEnd = Float.NEGATIVE_INFINITY;
        double maxExistingX = Double.NEGATIVE_INFINITY;

        for (var track : model.getAllTracks()) {
            var payload = track != null ? track.getActorTrackPayload() : null;
            if (payload == null || payload.getActorRef() == null) continue;
            UUID tid = payload.getActorRef().getActorId();
            existingTrackActors.add(tid);
            if (!group.containsActor(tid)) continue;
            if (payload.isSurfaceFollow()) inheritSurfaceFollow = true;
            for (var clip : payload.getClips()) {
                if (clip instanceof com.director.timeline.model.entity.EntitySpawnClip sp) {
                    if (refSpawn == null) refSpawn = sp;
                    minStart = Math.min(minStart, sp.getStartTime());
                    maxEnd = Math.max(maxEnd, sp.getEndTime());
                    maxExistingX = Math.max(maxExistingX, sp.getPosition().x);
                }
            }
        }
        // Only auto-stage if the group is ALREADY placed in the timeline/world.
        if (refSpawn == null || !Float.isFinite(minStart) || !Float.isFinite(maxEnd)) {
            return List.of();
        }

        org.joml.Vector3f anchorPos = new org.joml.Vector3f(refSpawn.getPosition());
        float anchorYaw = refSpawn.getYawDeg();
        float spawnStart = minStart;
        float spawnEnd = Math.max(minStart + 1.0f, maxEnd);

        // Compute formation positions for the expanded member list
        ActorGroup tempGroup = new ActorGroup(group.getName());
        tempGroup.setFormationType(group.getFormationType());
        tempGroup.setFormationSpacing(group.getFormationSpacing());
        afterMembers.forEach(tempGroup::addActor);
        var formations = com.director.actor.group.ActorGroupController.getInstance().calculateFormation(
                tempGroup, new net.minecraft.util.math.Vec3d(anchorPos.x, anchorPos.y, anchorPos.z), anchorYaw);
        Map<UUID, net.minecraft.util.math.Vec3d> formMap = new HashMap<>();
        for (var fp : formations) {
            formMap.put(fp.actorId(), fp.position());
        }

        net.minecraft.world.World liveWorld = null;
        try {
            var client = net.minecraft.client.MinecraftClient.getInstance();
            if (client != null) liveWorld = client.world;
        } catch (Throwable ignored) {
        }
        var surfaceQuery = liveWorld != null ? com.director.actor.path.ActorSurfaceFollowEvaluator.worldQuery(liveWorld) : null;

        List<com.director.timeline.model.TimelineTrack> result = new ArrayList<>();
        int freeOffsetIndex = 0;
        for (Actor actor : newActors) {
            if (actor == null || existingTrackActors.contains(actor.getActorId())) continue;
            net.minecraft.util.math.Vec3d pos = formMap.get(actor.getActorId());
            if (pos == null || group.getFormationType() == ActorGroup.FormationType.FREE) {
                freeOffsetIndex++;
                double baseEdgeX = Double.isFinite(maxExistingX) ? maxExistingX : anchorPos.x;
                pos = new net.minecraft.util.math.Vec3d(
                        baseEdgeX + freeOffsetIndex * Math.max(1.0f, group.getFormationSpacing()),
                        anchorPos.y, anchorPos.z);
            }
            if (surfaceQuery != null) {
                double sy = com.director.actor.path.ActorSurfaceFollowEvaluator.evaluateSurfaceY(
                        pos.x, pos.z, pos.y, surfaceQuery);
                if (Double.isFinite(sy)) {
                    pos = new net.minecraft.util.math.Vec3d(pos.x, sy, pos.z);
                }
            }

            var track = new com.director.timeline.model.TimelineTrack(actor.getName(), com.director.timeline.model.TrackType.ACTOR);
            var payload = new com.director.timeline.model.entity.ActorTrack(actor.getName());
            payload.setActorRef(new ActorRef(actor.getActorId()));
            payload.setSurfaceFollow(inheritSurfaceFollow);
            var spawn = new com.director.timeline.model.entity.EntitySpawnClip("Spawn", spawnStart, spawnEnd);
            spawn.setPosition((float) pos.x, (float) pos.y, (float) pos.z);
            spawn.setYawDeg(anchorYaw);
            payload.addClip(spawn);
            var wrapper = new com.director.timeline.model.entity.EntityTimelineClip(spawn, payload.getColorRgba());
            track.setActorTrackPayload(payload);
            track.addClip(wrapper);
            result.add(track);
            existingTrackActors.add(actor.getActorId());
        }
        return result;
    }

    private static void refreshActorRuntimeSafely() {
        try {
            com.director.actor.runtime.ActorRuntimeController.getInstance().update();
        } catch (Throwable ignored) {
        }
    }

    private static String uniqueActorNameWithReserved(String prefix, ActorRegistry registry,
                                                      TimelineModel model, Set<String> reserved) {
        String trimmed = (prefix == null || prefix.isBlank()) ? "Actor_" : prefix.trim();
        int index = 1;
        while (true) {
            String candidate = trimmed + index;
            if (!reserved.contains(candidate) && !isNameTaken(candidate, registry, model)) {
                return candidate;
            }
            index++;
        }
    }
    public static void appearance(TimelineModel model,ActorRegistry registry,Actor actor,Appearance after,Runnable refresh) {
        editing(model,registry);var before=Appearance.capture(actor);if(before.equals(after)) return;
        TimelineCommandBridge.execute(new StateChangeCommand(model,"Edit actor appearance",
                ()->applyAppearance(model,registry,actor,after,before,refresh),()->applyAppearance(model,registry,actor,before,after,refresh)));
    }

    /**
     * Create actor identity in the registry only — no timeline track or spawn.
     * Use {@link com.director.ui.actor.placement.ActorPlacementEditing#place} / create+place for staging.
     */
    public static Actor createIdentity(TimelineModel model, ActorRegistry registry, Actor actor) {
        editing(model, registry);
        if (actor == null) throw new IllegalArgumentException("演员无效");
        if (registry.contains(actor.getActorId())) throw new IllegalArgumentException("演员已存在");
        com.director.ui.timeline.commands.TimelineCommand.Result result;
        try {
            result = TimelineCommandBridge.execute(new StateChangeCommand(model, "Create actor identity", () -> {
                current(registry);
                if (registry.getActor(actor.getActorId()).orElse(null) != actor) {
                    throw new IllegalArgumentException("演员身份已变化");
                }
                registry.removeActor(actor.getActorId());
                ActorRegistryManager.saveImmediately();
            }, () -> {
                current(registry);
                if (!registry.addActorIfAbsent(actor)) throw new IllegalArgumentException("演员身份冲突");
                if (!ActorRegistryManager.saveImmediately()) ActorRegistryManager.scheduleSave();
            }));
        } catch (RuntimeException failure) {
            if (registry.getActor(actor.getActorId()).orElse(null) == actor) {
                registry.removeActor(actor.getActorId());
            }
            throw failure;
        }
        if (result != com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED
                || registry.getActor(actor.getActorId()).orElse(null) != actor) {
            if (registry.getActor(actor.getActorId()).orElse(null) == actor) {
                registry.removeActor(actor.getActorId());
            }
            throw new IllegalStateException("创建演员身份失败");
        }
        return actor;
    }

    /**
     * Clone {@code source} into a new registry Actor (new UUID). Does not create a timeline track;
     * the caller can place the clone separately so two identical-looking people can coexist.
     */
    public static Actor cloneActor(TimelineModel model, ActorRegistry registry, Actor source) {
        editing(model, registry);
        if (registry.getActor(source.getActorId()).orElse(null) != source) {
            throw new IllegalArgumentException("演员已变化");
        }
        String uniqueName = uniqueActorName(source.getName(), registry, model);
        Actor clone = source.cloneWithNewIdentity(uniqueName);
        com.director.ui.timeline.commands.TimelineCommand.Result result;
        try {
            result = TimelineCommandBridge.execute(new StateChangeCommand(model, "Clone actor", () -> {
                current(registry);
                if (registry.getActor(clone.getActorId()).orElse(null) != clone) {
                    throw new IllegalArgumentException("克隆演员已变化");
                }
                registry.removeActor(clone.getActorId());
                ActorRegistryManager.saveImmediately();
            }, () -> {
                current(registry);
                if (registry.getActor(source.getActorId()).orElse(null) != source) {
                    throw new IllegalArgumentException("源演员已变化");
                }
                if (!registry.addActorIfAbsent(clone)) {
                    throw new IllegalArgumentException("克隆演员身份冲突");
                }
                // Save failure must not roll back the in-memory clone: keep Dirty/retry via scheduleSave.
                if (!ActorRegistryManager.saveImmediately()) {
                    ActorRegistryManager.scheduleSave();
                }
            }));
        } catch (RuntimeException failure) {
            discardFailedClone(registry, clone);
            throw failure;
        }
        if (result != com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED
                || registry.getActor(clone.getActorId()).orElse(null) != clone) {
            discardFailedClone(registry, clone);
            throw new IllegalStateException("克隆演员失败");
        }
        return clone;
    }

    private static void discardFailedClone(ActorRegistry registry, Actor clone) {
        if (registry != null && clone != null
                && registry.getActor(clone.getActorId()).orElse(null) == clone) {
            registry.removeActor(clone.getActorId());
        }
    }

    /** Generate a registry-unique display name (also avoids colliding timeline track names). */
    public static String uniqueActorName(String baseName, ActorRegistry registry, TimelineModel model) {
        String trimmed = (baseName == null || baseName.isBlank()) ? "Actor" : baseName.trim();
        String candidate = trimmed;
        int index = 1;
        while (isNameTaken(candidate, registry, model)) {
            candidate = trimmed + index;
            index++;
        }
        return candidate;
    }

    private static boolean isNameTaken(String name, ActorRegistry registry, TimelineModel model) {
        if (registry != null && registry.hasActorWithName(name)) return true;
        if (model == null) return false;
        for (var track : model.getTracks()) {
            if (track != null && name.equals(track.getName())) return true;
        }
        return false;
    }
    private static void applyAppearance(TimelineModel model,ActorRegistry registry,Actor actor,Appearance expected,Appearance value,Runnable refresh) {
        current(registry);if(registry.getActor(actor.getActorId()).orElse(null)!=actor || !expected.equals(Appearance.capture(actor)))
            throw new IllegalArgumentException("演员外观已变化，请重新选择");
        value.apply(actor);model.invalidateActorEditContext();refresh.run();ActorRegistryManager.scheduleSave();
    }
    private static void requireGroup(ActorRegistry registry,ActorGroup group) {
        current(registry);if(registry.getGroup(group.getGroupId()).orElse(null)!=group) throw new IllegalArgumentException("分组已删除或替换");
    }
    private static void current(ActorRegistry registry){if(ActorRegistryManager.getInstance()!=registry) throw new IllegalArgumentException("工程已切换");}
    private static void editing(TimelineModel model, ActorRegistry registry) {
        current(registry);
        if (com.director.export.video.VideoExportManager.getInstance().isExporting()) {
            throw new IllegalArgumentException("视频导出期间禁止编辑演员分组");
        }
        if (model == null || model.isPlaying() || model.isScrubbing()) {
            throw new IllegalArgumentException("请先暂停播放或拖动再编辑");
        }
    }
}
