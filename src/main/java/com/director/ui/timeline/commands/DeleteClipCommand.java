package com.director.ui.timeline.commands;

import com.director.core.DirectorServices;
import com.director.actor.Actor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.model.entity.EntityTimelineClip;
import com.director.timeline.model.entity.ActorTrack;

import java.util.List;

/**
 * 删除片段命令。
 * 
 * <p>优化：继承 BaseTimelineCommand 以确保模型更新和一致性。
 * 修复类型安全问题：使用 TimelineClip 而非 Object。
 */
public class DeleteClipCommand extends BaseTimelineCommand {
    private static final Logger LOGGER = LoggerFactory.getLogger(DeleteClipCommand.class);

    private final TimelineClip clip;
    private final List<TimelineClip> clipList;
    private int removedIndex = -1;
    private Runnable restoreAudio = () -> {};
    private Runnable deletedAudioState = () -> {};
    private TimelineTrack ownerTrack;
    private boolean applied;
    private boolean undoEntityAdded;
    private boolean undoLightsRestored;
    private List<com.director.lighting.PointLight> removedLights=List.of();
    private EntityClip linkedEntityClip;
    private ActorTrack linkedActorTrack;
    private List<CascadedPropEvent> removedPropEvents = List.of();
    private boolean undoPropsRestored;
    private Actor removedActor;
    private boolean removedActorFromRegistry;

    private record CascadedPropEvent(
            com.director.timeline.model.entity.EntityActionClip entityClip,
            EntityTimelineClip timelineClip) {}

    public DeleteClipCommand(TimelineModel model, TimelineClip clip, List<TimelineClip> clipList) {
        super(model, "clip_deleted");
        this.clip = clip;
        this.clipList = clipList;
    }

    @Override
    protected void doExecute() {
        if (clip == null || clipList == null) {
            LOGGER.warn("[Timeline] 删除片段失败：clip 或 clipList 为 null");
            return;
        }
        removedLights=List.of();
        linkedEntityClip = null;
        linkedActorTrack = null;
        removedPropEvents = List.of();
        undoPropsRestored = false;
        removedActor = null;
        removedActorFromRegistry = false;
        applied = false;
        undoEntityAdded = false;
        undoLightsRestored = false;
        ownerTrack = clip.getParentTrack();
        if (ownerTrack == null && model != null) {
            ownerTrack = model.findTrackForClip(clip);
        }
        if (ownerTrack != null && ownerTrack.isLocked()) {
            LOGGER.warn("[Timeline] 删除片段被拒绝：轨道已锁定 ({})", ownerTrack.getName());
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        removedIndex = clipList.indexOf(clip);
        if (removedIndex >= 0) {
            // 记录容器ID（删除前）
            java.util.UUID containerId = clip.getBoundContainerId();
            
            restoreAudio = com.director.ui.timeline.audio.TimelineAudioService.getInstance().captureRemovalState(clip);
            // 移除片段关联的声音事件（在删除片段前）
            com.director.ui.timeline.audio.TimelineAudioService.getInstance()
                    .onClipRemoved(clip);

            if (clip instanceof EntityTimelineClip entityTimelineClip) {
                linkedEntityClip = entityTimelineClip.getEntityClip();
                TimelineTrack parentTrack = clip.getParentTrack();
                linkedActorTrack = parentTrack != null ? parentTrack.getActorTrackPayload() : null;
                if (linkedActorTrack != null) {
                    if (linkedEntityClip instanceof com.director.timeline.model.entity.EntitySpawnClip spawn) {
                        removedPropEvents = collectOwnedPropEvents(linkedActorTrack, spawn);
                    }
                    linkedActorTrack.removeClip(linkedEntityClip.getId());
                    for (CascadedPropEvent prop : removedPropEvents) {
                        linkedActorTrack.removeClip(prop.entityClip().getId());
                        if (prop.timelineClip() != null && ownerTrack != null) {
                            ownerTrack.removeClip(prop.timelineClip());
                        }
                    }
                }
            }

            if (ownerTrack != null) {
                ownerTrack.removeClip(clip);
            } else {
                clipList.remove(removedIndex);
            }
            // Option 1: Deleting the last timeline clip referencing a light removes the light object atomically (Undo restores both).
            if (clip instanceof com.director.lighting.LightTimelineClip light) {
                removedLights = com.director.lighting.LightLifecycle.removeUnreferenced(model, List.of(light.lightId()));
                com.director.lighting.PointLightRuntime.invalidateLogicCache();
                com.director.lighting.PointLightRuntime.update(model);
            }
            // Clip deletion removes animation data, not the project actor instance.
            LOGGER.debug("[Timeline] 删除片段，索引: {}", removedIndex);
            applied = true;
            
            // ★ 功能：删除片段后，如果这是该容器的最后一个片段，允许容器显示
            if (containerId != null) {
                var timelineService = DirectorServices.get().containerTimeline();
                boolean hasOtherClips = timelineService.isContainerOnTimeline(containerId);
                
                if (!hasOtherClips) {
                    // 这是该容器的最后一个片段，允许容器显示
                    com.director.core.container.Container container = 
                        DirectorServices.get().containers().getContainer(containerId);
                    if (container != null && container.getState() == com.director.core.container.ContainerState.HIDDEN) {
                        // 容器当前是隐藏状态，允许用户切换显示（但不在删除时自动显示）
                        LOGGER.info("[Timeline] 容器 {} 的所有片段已删除，现在可以切换显示状态", container.getName());
                    }
                }
            }
        } else {
            LOGGER.warn("[Timeline] 删除片段失败：片段不在列表中");
        }
    }

    @Override
    protected void doUndo() {
        if (!applied || clip == null || clipList == null) {
            return;
        }
        if (removedIndex < 0 || removedIndex > clipList.size()) {
            throw new IllegalStateException("Clip list no longer accepts restoration at the original index");
        }
        if (ownerTrack != null) {
            if (ownerTrack.isLocked()) {
                throw new IllegalStateException("Track is locked");
            }
            if (ownerTrack.getClips().contains(clip)) {
                throw new IllegalStateException("Clip is already attached to the track");
            }
        } else if (clipList.contains(clip)) {
            throw new IllegalStateException("Clip is already present in the clip list");
        }

        var audio = com.director.ui.timeline.audio.TimelineAudioService.getInstance();
        deletedAudioState = audio.captureRemovalState(clip);
        undoEntityAdded = false;
        undoLightsRestored = false;
        if (ownerTrack != null) {
            boolean previous = audio.isSuppressAutoCreate();
            audio.setSuppressAutoCreate(true);
            try {
                if (!ownerTrack.addClip(clip)) {
                    throw new IllegalStateException("Track rejected clip restoration: " + clip.getLabel());
                }
            } finally {
                audio.setSuppressAutoCreate(previous);
            }
        } else {
            clipList.add(removedIndex, clip);
        }
        if (linkedActorTrack != null && linkedEntityClip != null) {
            linkedActorTrack.addClip(linkedEntityClip);
            undoEntityAdded = true;
            if (!removedPropEvents.isEmpty()) {
                boolean previous = audio.isSuppressAutoCreate();
                audio.setSuppressAutoCreate(true);
                try {
                    for (CascadedPropEvent prop : removedPropEvents) {
                        linkedActorTrack.addClip(prop.entityClip());
                        if (prop.timelineClip() != null && ownerTrack != null
                                && !ownerTrack.getClips().contains(prop.timelineClip())) {
                            ownerTrack.addClip(prop.timelineClip());
                        }
                    }
                } finally {
                    audio.setSuppressAutoCreate(previous);
                }
                undoPropsRestored = true;
            }
        }
        if (!removedLights.isEmpty()) {
            com.director.lighting.LightLifecycle.restore(model, removedLights);
            undoLightsRestored = true;
        }
        restoreAudio.run();
        applied = false;
        LOGGER.debug("[Timeline] 恢复片段到索引: {}", removedIndex);
    }

    @Override
    protected void compensateExecute() {
        if (clip == null) {
            return;
        }
        var audio = com.director.ui.timeline.audio.TimelineAudioService.getInstance();
        boolean present = ownerTrack != null
                ? ownerTrack.getClips().contains(clip)
                : clipList != null && clipList.contains(clip);
        if (!present) {
            if (ownerTrack != null) {
                boolean previous = audio.isSuppressAutoCreate();
                audio.setSuppressAutoCreate(true);
                try {
                    if (!ownerTrack.addClip(clip)) {
                        throw new IllegalStateException("Track rejected delete rollback");
                    }
                } finally {
                    audio.setSuppressAutoCreate(previous);
                }
            } else if (removedIndex >= 0 && removedIndex <= clipList.size()) {
                clipList.add(removedIndex, clip);
            }
        }
        if (linkedActorTrack != null && linkedEntityClip != null) {
            linkedActorTrack.addClip(linkedEntityClip);
            for (CascadedPropEvent prop : removedPropEvents) {
                if (!linkedActorTrack.getClips().contains(prop.entityClip())) {
                    linkedActorTrack.addClip(prop.entityClip());
                }
                if (prop.timelineClip() != null && ownerTrack != null
                        && !ownerTrack.getClips().contains(prop.timelineClip())) {
                    ownerTrack.addClip(prop.timelineClip());
                }
            }
        }
        com.director.lighting.LightLifecycle.restore(model, removedLights);
        restoreAudio.run();
        applied = false;
    }

    @Override
    protected void compensateUndo() {
        if (clip == null) {
            return;
        }
        var audio = com.director.ui.timeline.audio.TimelineAudioService.getInstance();
        boolean present = ownerTrack != null
                ? ownerTrack.getClips().contains(clip)
                : clipList != null && clipList.contains(clip);
        if (present) {
            audio.onClipRemoved(clip);
            if (ownerTrack != null) {
                ownerTrack.removeClip(clip);
            } else {
                clipList.remove(clip);
            }
        }
        if (undoEntityAdded && linkedActorTrack != null && linkedEntityClip != null) {
            linkedActorTrack.removeClip(linkedEntityClip.getId());
        }
        if (undoPropsRestored && linkedActorTrack != null) {
            for (CascadedPropEvent prop : removedPropEvents) {
                linkedActorTrack.removeClip(prop.entityClip().getId());
                if (prop.timelineClip() != null && ownerTrack != null) {
                    ownerTrack.removeClip(prop.timelineClip());
                }
            }
        }
        if (undoLightsRestored) {
            com.director.lighting.LightLifecycle.removeUnreferenced(model,
                    removedLights.stream().map(com.director.lighting.PointLight::id).toList());
        }
        deletedAudioState.run();
        applied = true;
    }

    /**
     * 检查并删除孤立的演员
     * <p>如果删除片段后，该演员没有任何片段了，则从注册表中删除该演员
     */
    @Override
    public String getDescription() {
        return clip != null ? "删除片段: " + clip.getLabel() : "删除片段";
    }

    private static List<CascadedPropEvent> collectOwnedPropEvents(
            ActorTrack actorTrack,
            com.director.timeline.model.entity.EntitySpawnClip spawn) {
        java.util.ArrayList<CascadedPropEvent> out = new java.util.ArrayList<>();
        for (EntityClip candidate : actorTrack.getClips()) {
            if (!(candidate instanceof com.director.timeline.model.entity.EntityActionClip action)) continue;
            if (!com.director.actor.prop.PropEventParameters.supports(action.getActionType())) continue;
            float t = action.getStartTime();
            var owner = actorTrack.findSpawnClipAt(t);
            boolean belongs = owner == spawn
                    || (owner == null && spawn.isMuted() && t >= spawn.getStartTime() && t <= spawn.getEndTime());
            if (belongs) {
                out.add(new CascadedPropEvent(action, action.getTimelineClip()));
            }
        }
        return out.isEmpty() ? List.of() : List.copyOf(out);
    }

    @Override
    public boolean canUndo() {
        return applied;
    }
}

