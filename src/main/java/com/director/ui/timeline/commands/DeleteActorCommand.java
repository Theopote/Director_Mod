package com.director.ui.timeline.commands;

import com.director.actor.*;
import com.director.actor.query.ActorUsageQuery;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.ActorRelationClip;
import com.director.timeline.model.entity.EntityLookAtClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.*;

/** Explicit project actor deletion. Keeps assets and object identity for undo. */
public final class DeleteActorCommand extends BaseTimelineCommand {
    private record TargetReference(Supplier<UUID> current, Consumer<UUID> set) {}

    private record TrackEntry(TimelineTrack track, int index) {}
    private final ActorRegistry registry;
    private final Actor actor;
    private final List<Actor> actorsBefore;
    private final List<TrackEntry> tracks;
    private final Map<ActorGroup, List<UUID>> groups = new LinkedHashMap<>();
    private final java.util.function.Consumer<Boolean> stateChanged;
    private boolean deleted;
    private List<TargetReference> clearedTargets = List.of();
    private final List<Object> selectionBefore;
    private final boolean ownsSelection;

    public DeleteActorCommand(TimelineModel model, ActorRegistry registry, UUID id) {
        this(model, registry, id, ignored -> {});
    }

    public DeleteActorCommand(TimelineModel model, ActorRegistry registry, UUID id,
                              java.util.function.Consumer<Boolean> stateChanged) {
        super(Objects.requireNonNull(model), "actor_deleted");
        this.registry = Objects.requireNonNull(registry);
        this.actor = registry.getActor(id).orElseThrow(() -> new IllegalArgumentException("演员不存在"));
        this.stateChanged = Objects.requireNonNull(stateChanged);
        actorsBefore = registry.getAllActors();
        tracks = ActorUsageQuery.findTimelineTracksUsingActor(model, id).stream()
                .map(track -> new TrackEntry(track, model.getTrackIndex(track))).toList();
        selectionBefore = List.copyOf(model.getSelectedItems());
        ownsSelection = selectionBefore.stream().anyMatch(item -> tracks.stream().anyMatch(entry ->
                item == entry.track() || item instanceof TimelineClip clip && clip.getParentTrack() == entry.track()));
        for (ActorGroup group : registry.getAllGroups()) {
            if (group.containsActor(id)) groups.put(group, group.getActorIds());
        }
    }

    @Override protected void doExecute() {
        if (deleted) throw new IllegalStateException("演员已经删除");
        if (registry.getActor(actor.getActorId()).orElse(null) != actor)
            throw new IllegalStateException("演员身份已变化");
        var currentTracks = ActorUsageQuery.findTimelineTracksUsingActor(model, actor.getActorId());
        if (currentTracks.size() != tracks.size()) throw new IllegalStateException("演员轨道已变化");
        for (int i = 0; i < tracks.size(); i++) {
            var entry = tracks.get(i);
            if (currentTracks.get(i) != entry.track() || model.getTrackIndex(entry.track()) != entry.index())
                throw new IllegalStateException("演员轨道已变化");
        }
        for (var group : registry.getAllGroups()) {
            if (group.containsActor(actor.getActorId()) != groups.containsKey(group))
                throw new IllegalStateException("演员分组已变化");
        }
        clearedTargets = findTargetReferences();
        // Precise multi-select: drop only this actor's track/clips; keep B / camera / light / etc.
        if (ownsSelection) dropOwnedSelectionItems();
        for (TrackEntry entry : tracks) model.removeTrack(entry.track());
        for (TargetReference target : clearedTargets) target.set().accept(null);
        registry.removeActor(actor.getActorId());
        deleted = true;
    }

    private void dropOwnedSelectionItems() {
        var keep = new ArrayList<Object>();
        for (Object item : model.getSelectedItems()) {
            if (!selectionOwnedByDeletedActor(item)) keep.add(item);
        }
        model.clearSelection();
        for (Object item : keep) model.selectItem(item, true);
    }

    private boolean selectionOwnedByDeletedActor(Object item) {
        for (TrackEntry entry : tracks) {
            if (item == entry.track()) return true;
            if (item instanceof TimelineClip clip && clip.getParentTrack() == entry.track()) return true;
        }
        return false;
    }

    @Override protected void doUndo() {
        if (!deleted) throw new IllegalStateException("演员未删除");
        if (registry.contains(actor.getActorId())) throw new IllegalStateException("演员 ID 已被占用");
        for (var entry : tracks) {
            if (model.getAllTracks().contains(entry.track())) throw new IllegalStateException("演员轨道已被重新挂载");
        }
        restoreActorState();
        deleted = false;
    }

    @Override
    protected void compensateExecute() {
        boolean tracksIntact = tracks.stream().allMatch(entry -> model.getAllTracks().contains(entry.track()));
        boolean actorPresent = registry.getActor(actor.getActorId()).orElse(null) == actor;
        if (!deleted && tracksIntact && actorPresent) {
            // Selection may have been partially pruned before track removal; restore full prior set.
            if (ownsSelection) {
                model.clearSelection();
                for (Object item : selectionBefore) model.selectItem(item, true);
            }
            for (TargetReference target : clearedTargets) {
                if (target.current().get() == null) target.set().accept(actor.getActorId());
            }
            return;
        }
        restoreActorState();
        deleted = false;
    }

    private void restoreActorState() {
        if (registry.getActor(actor.getActorId()).orElse(null) != actor) {
            if (registry.contains(actor.getActorId())) {
                throw new IllegalStateException("演员 ID 已被占用");
            }
            // Restore browser ordering without removing groups or replacing other actors.
            List<Actor> current = registry.getAllActors();
            registry.registerActor(actor);
            List<Actor> ordered = new ArrayList<>();
            for (Actor value : actorsBefore)
                if (registry.getActor(value.getActorId()).orElse(null) == value) ordered.add(value);
            for (Actor value : current) if (!ordered.contains(value)) ordered.add(value);
            registry.reorderActors(ordered);
        }
        for (var entry : groups.entrySet()) {
            if (registry.getGroup(entry.getKey().getGroupId()).orElse(null) == entry.getKey()) {
                List<UUID> members = entry.getKey().getActorIds();
                entry.getKey().clearActors();
                for (UUID id : entry.getValue())
                    if (id.equals(actor.getActorId()) || members.contains(id)) entry.getKey().addActor(id);
                for (UUID id : members) entry.getKey().addActor(id);
            }
        }
        for (TrackEntry entry : tracks) {
            if (!model.getAllTracks().contains(entry.track())) {
                model.addTrack(entry.track());
                model.moveTrack(model.getTrackIndex(entry.track()),
                        Math.min(entry.index(), model.getAllTracks().size() - 1));
            }
        }
        for (TargetReference target : clearedTargets) {
            if (target.current().get() == null) target.set().accept(actor.getActorId());
        }
        if (ownsSelection) {
            model.clearSelection();
            for (Object item : selectionBefore) model.selectItem(item, true);
        }
    }

    private List<TargetReference> findTargetReferences() {
        var references = new ArrayList<TargetReference>();
        for (TimelineTrack track : model.getAllTracks()) {
            if (tracks.stream().anyMatch(entry -> entry.track() == track)) continue;
            if (track.getType() == com.director.timeline.model.TrackType.DIALOGUE) {
                for (var clip : track.getClips()) {
                    if (clip instanceof com.director.dialogue.DialogueClip dc) {
                        captureReference(references,
                                () -> dc.getConfig().actorId(),
                                nextId -> dc.setConfig(dc.getConfig().withActorId(nextId)));
                    }
                }
            }
            for (var path : track.getCameraPathClips()) {
                captureReference(references, path::getLookAtActorId, path::setLookAtActorId);
                if (path instanceof com.director.timeline.model.camera.path.FollowPathClip follow)
                    captureReference(references, follow::aimActorId, follow::setAimActorId);
            }
            var payload = track.getActorTrackPayload();
            if (payload == null) continue;
            for (var clip : payload.getClips()) {
                if (clip instanceof ActorRelationClip relation) {
                    captureReference(references, relation::getTargetActorId, relation::setTargetActorId);
                } else if (clip instanceof EntityLookAtClip lookAt) {
                    captureReference(references, lookAt::getTargetEntityUuid, lookAt::setTargetEntityUuid);
                } else if (clip instanceof EntitySpawnClip spawn) {
                    for (var lookAt : spawn.getLookTargets()) {
                        captureReference(references, lookAt::getTargetEntityUuid, lookAt::setTargetEntityUuid);
                    }
                }
            }
        }
        for (var light : model.getPointLights()) {
            if (light != null && actor.getActorId().equals(light.rig().actorId())) {
                UUID lightId = light.id();
                references.add(new TargetReference(
                        () -> {
                            var current = model.getPointLight(lightId);
                            return current != null ? current.rig().actorId() : null;
                        },
                        nextActorId -> {
                            var current = model.getPointLight(lightId);
                            if (current != null) {
                                var r = current.rig();
                                model.replacePointLight(lightId, current.withRig(r.withActorId(nextActorId)));
                            }
                        }
                ));
            }
        }
        return references;
    }

    private void captureReference(List<TargetReference> references, Supplier<UUID> current, Consumer<UUID> set) {
        if (actor.getActorId().equals(current.get())) references.add(new TargetReference(current, set));
    }

    @Override protected void notifyModelChanged() {
        super.notifyModelChanged();
        stateChanged.accept(deleted);
    }
    @Override public boolean canUndo() { return deleted; }
    @Override public String getDescription() { return "删除演员: " + actor.getName(); }
}
