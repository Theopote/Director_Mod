package com.director.ui.actor.placement;

import com.director.actor.Actor;
import com.director.actor.*;
import com.director.actor.query.ActorUsageQuery;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.actor.pose.*;
import com.director.ui.timeline.commands.*;
import org.joml.Vector3f;
import java.util.*;

/**
 * Actor placement commits.
 *
 * <ul>
 *   <li>{@link #create} — first-time actor + track + spawn (from "add actor" flow).</li>
 *   <li>{@link #place} — add appearance: always a <em>new</em> spawn; never moves existing clips.
 *       When the playhead overlaps an existing spawn, appends after it ({@link #nextFreeSpawnStart})
 *       and applies success feedback (seek + select + message).</li>
 *   <li>{@link #relocate} — rewrite TRS on the editable clip under the playhead (adjust position).</li>
 * </ul>
 */
public final class ActorPlacementEditing {
    private ActorPlacementEditing() {}
    private static UUID failedActor;
    private static String failure="";
    private static UUID successActor;
    private static String success="";
    public static void reportFailure(UUID actor, String message) {
        if (message == null || message.isBlank()) {
            if (Objects.equals(actor, failedActor)) { failedActor = null; failure = ""; }
            return;
        }
        failedActor = actor;
        failure = message;
        if (Objects.equals(actor, successActor)) { successActor = null; success = ""; }
    }
    public static String failure(UUID actor) {return Objects.equals(actor,failedActor)?failure:"";}
    public static void reportSuccess(UUID actor, String message) {
        successActor = actor;
        success = message == null ? "" : message;
        if (Objects.equals(actor, failedActor)) { failedActor = null; failure = ""; }
    }
    public static String success(UUID actor) { return Objects.equals(actor, successActor) ? success : ""; }
    private static void editable(TimelineModel model,ActorRegistry registry) {
        if(model==null || model.isPlaying() || model.isScrubbing() || registry!=ActorRegistryManager.getInstance()
                || !Float.isFinite(model.getCurrentTime()) || model.getCurrentTime()<0)
            throw new IllegalArgumentException("请先暂停播放并选择当前工程");
    }

    /** Placement orientation: yaw only (actors stay upright). Pitch/roll forced to 0. */
    static Vector3f upright(Vector3f rotation) {
        if (rotation == null || !rotation.isFinite()) throw new IllegalArgumentException("演员朝向无效");
        return new Vector3f(rotation.x, 0f, 0f);
    }

    public static TimelineTrack create(TimelineModel model,ActorRegistry registry,Actor actor,Vector3f position,Vector3f rotation) {
        editable(model,registry);
        if(registry.contains(actor.getActorId())) throw new IllegalArgumentException("演员已存在，请使用添加出场");
        float playhead = model.getCurrentTime();
        AttachResult attached = attach(model,registry,actor,position,upright(rotation),true);
        if (!attached.applied()) {
            clearSuccess(actor.getActorId());
            throw new IllegalStateException("放置演员失败");
        }
        applyAppearanceFeedback(model, attached.owner(), actor.getActorId(),
                attached.spawn(), attached.wrapper(), playhead);
        return attached.owner();
    }

    /**
     * Add a new spawn appearance. Does not modify existing spawn or transform clips.
     * Overlapping playhead times auto-append after the blocking range with explicit feedback.
     */
    public static TimelineTrack place(TimelineModel model, ActorRegistry registry, Actor actor,
                                      Vector3f position, Vector3f rotation) {
        try {
            editable(model, registry);
            if (registry.getActor(actor.getActorId()).orElse(null) != actor)
                throw new IllegalArgumentException("演员已变化");
            if (!position.isFinite()) throw new IllegalArgumentException("演员位置无效");
            Vector3f facing = upright(rotation);
            float playhead = model.getCurrentTime();
            if (ActorUsageQuery.findTimelineTracksUsingActor(model, actor.getActorId()).isEmpty()) {
                AttachResult attached = attach(model, registry, actor, position, facing, false);
                if (!attached.applied()) {
                    clearSuccess(actor.getActorId());
                    throw new IllegalStateException("添加出场失败");
                }
                applyAppearanceFeedback(model, attached.owner(), actor.getActorId(),
                        attached.spawn(), attached.wrapper(), playhead);
                return attached.owner();
            }
            return addSpawnAppearance(model, registry, actor, position, facing);
        } catch (RuntimeException failure) {
            clearSuccess(actor.getActorId());
            throw failure;
        }
    }

    private static void clearSuccess(UUID actorId) {
        if (Objects.equals(actorId, successActor)) {
            successActor = null;
            success = "";
        }
    }

    /**
     * Seek playhead, select the spawn created by this command, and record success (Scheme A).
     * Must receive the actual {@link EntitySpawnClip} — never guess by max startTime.
     */
    static void applyAppearanceFeedback(TimelineModel model, TimelineTrack owner, UUID actorId,
                                        EntitySpawnClip spawn, EntityTimelineClip wrapper,
                                        float requestedPlayhead) {
        if (model == null || owner == null || actorId == null || spawn == null) return;
        float start = spawn.getStartTime();
        model.setCurrentTime(start);
        if (wrapper != null && owner.getClips().contains(wrapper)) model.selectItem(wrapper, false);
        int totalSec = Math.max(0, (int) Math.floor(start));
        String time = String.format("%02d:%02d", totalSec / 60, totalSec % 60);
        boolean appended = Float.isFinite(requestedPlayhead) && Math.abs(start - requestedPlayhead) > 1e-3f;
        String msg = placementNotice(appended
                        ? "gui.director.actor.placement.success_appended"
                        : "gui.director.actor.placement.success",
                appended ? "已在 %s 添加演员出场（播放头占用，已自动追加）" : "已在 %s 添加演员出场",
                time);
        reportSuccess(actorId, msg);
    }

    private static String placementNotice(String key, String fallbackFormat, Object... args) {
        String translated = com.director.i18n.DirectorI18n.translate(key, args);
        if (translated == null || translated.isBlank() || translated.equals(key) || translated.startsWith("gui.director."))
            return String.format(java.util.Locale.ROOT, fallbackFormat, args);
        return translated;
    }

    private record AttachResult(TimelineTrack owner, EntitySpawnClip spawn, EntityTimelineClip wrapper, boolean applied) {}

    private static AttachResult attach(TimelineModel model,ActorRegistry registry,Actor actor,Vector3f position,Vector3f rotation,boolean createActor) {
        if(!position.isFinite() || !rotation.isFinite()) throw new IllegalArgumentException("演员位置无效");
        var owner=new TimelineTrack(actor.getName(),TrackType.ACTOR);
        var payload=new ActorTrack();payload.setActorRef(new ActorRef(actor.getActorId()));payload.setDisplayName(actor.getName());owner.setActorTrackPayload(payload);
        float time = model.getCurrentTime();
        var spawn = new EntitySpawnClip("Spawn", time, time + EntitySpawnClip.DEFAULT_DURATION_SECONDS);
        spawn.setPosition(position.x,position.y,position.z);spawn.setYawDeg(rotation.x);spawn.setPitchDeg(rotation.y);spawn.setRollDeg(rotation.z);
        var wrapper = new EntityTimelineClip(spawn,payload.getColorRgba());
        payload.addClip(spawn);owner.addClip(wrapper);
        var result = TimelineCommandBridge.execute(new StateChangeCommand(model,"Place actor",()->{
            editable(model,registry);
            if(registry.getActor(actor.getActorId()).orElse(null)!=actor || !model.getAllTracks().contains(owner)
                    || ActorUsageQuery.findTimelineTracksUsingActor(model,actor.getActorId()).stream().anyMatch(t->t!=owner))
                throw new IllegalArgumentException("演员引用已变化，无法撤销放置");
            model.removeTrack(owner);if(createActor) registry.removeActor(actor.getActorId());ActorRegistryManager.saveImmediately();
        },()->{
            editable(model,registry);
            if(createActor) {
                if(registry.contains(actor.getActorId())) throw new IllegalArgumentException("演员身份已变化");
            } else if(registry.getActor(actor.getActorId()).orElse(null)!=actor) {
                throw new IllegalArgumentException("演员身份已变化");
            }
            if(!ActorUsageQuery.findTimelineTracksUsingActor(model,actor.getActorId()).isEmpty())
                throw new IllegalArgumentException("演员已有轨道");
            boolean insertedActor = false;
            if(createActor) {
                if(!registry.addActorIfAbsent(actor)) throw new IllegalArgumentException("演员身份已变化");
                insertedActor = true;
            }
            try {
                model.addTrack(owner);
            } catch(RuntimeException failure) {
                if(insertedActor) registry.removeActor(actor.getActorId());
                throw failure;
            }
            ActorRegistryManager.saveImmediately();
        }));
        reportFailure(actor.getActorId(),"");
        return new AttachResult(owner, spawn, wrapper, result == TimelineCommand.Result.APPLIED);
    }

    private static TimelineTrack addSpawnAppearance(TimelineModel model, ActorRegistry registry, Actor actor,
                                                    Vector3f position, Vector3f rotation) {
        var owner = ActorAnimationAssetEditing.resolveActorTrack(model, actor.getActorId());
        if (owner.isLocked() || owner.isMuted()) throw new IllegalArgumentException("演员轨道不可编辑");
        var payload = owner.getActorTrackPayload();
        if (payload == null) throw new IllegalArgumentException("演员轨道无效");
        float duration = EntitySpawnClip.DEFAULT_DURATION_SECONDS;
        float playhead = model.getCurrentTime();
        float start = nextFreeSpawnStart(payload, playhead, duration);
        float end = start + duration;
        var spawn = new EntitySpawnClip("Spawn", start, end);
        spawn.setPosition(position.x, position.y, position.z);
        spawn.setYawDeg(rotation.x); spawn.setPitchDeg(rotation.y); spawn.setRollDeg(rotation.z);
        var previousWrapper = spawn.getTimelineClip();
        var wrapper = new EntityTimelineClip(spawn, payload.getColorRgba());
        spawn.setTimelineClip(previousWrapper);
        var result = TimelineCommandBridge.execute(new StateChangeCommand(model, "Place actor appearance", () -> {
            editable(model, registry);
            if (registry.getActor(actor.getActorId()).orElse(null) != actor)
                throw new IllegalArgumentException("演员引用已变化，无法撤销放置");
            payload.removeClip(spawn.getId());
            owner.removeClip(wrapper);
            spawn.setTimelineClip(null);
        }, () -> {
            editable(model, registry);
            if (registry.getActor(actor.getActorId()).orElse(null) != actor)
                throw new IllegalArgumentException("演员已变化");
            if (owner.isLocked() || owner.isMuted()) throw new IllegalArgumentException("演员轨道不可编辑");
            if (spawnRangeOverlaps(payload, spawn.getStartTime(), spawn.getEndTime(), spawn))
                throw new IllegalArgumentException("无法在重叠时间创建出场片段");
            spawn.setTimelineClip(wrapper);
            if (!payload.getClips().contains(spawn)) payload.addClip(spawn);
            if (!owner.getClips().contains(wrapper)) owner.addClip(wrapper);
        }));
        if (result != TimelineCommand.Result.APPLIED) {
            clearSuccess(actor.getActorId());
            throw new IllegalStateException("添加出场失败");
        }
        applyAppearanceFeedback(model, owner, actor.getActorId(), spawn, wrapper, playhead);
        return owner;
    }

    /** Half-open style: adjacent [a,b] then [b,c] is allowed; interior overlap is not.
     * Muted spawns still occupy time so mute cannot bypass conflict detection. */
    public static boolean spawnRangeOverlaps(ActorTrack payload, float start, float end, EntitySpawnClip excluded) {
        for (var clip : payload.getClips()) {
            if (!(clip instanceof EntitySpawnClip spawn) || spawn == excluded) continue;
            if (start < spawn.getEndTime() && spawn.getStartTime() < end) return true;
        }
        return false;
    }

    /** If playhead sits inside/over an existing spawn (including muted), append after the blocking range(s). */
    static float nextFreeSpawnStart(ActorTrack payload, float playhead, float duration) {
        float start = playhead;
        for (int i = 0; i < 64; i++) {
            float end = start + duration;
            EntitySpawnClip blocker = null;
            for (var clip : payload.getClips()) {
                if (!(clip instanceof EntitySpawnClip spawn)) continue;
                if (start < spawn.getEndTime() && spawn.getStartTime() < end) {
                    if (blocker == null || spawn.getEndTime() > blocker.getEndTime()) blocker = spawn;
                }
            }
            if (blocker == null) return start;
            start = blocker.getEndTime();
        }
        throw new IllegalArgumentException("无法找到可用的出场时间，请整理时间线上的出场片段");
    }

    /**
     * Shared free start for every payload so group members stay synchronized.
     * Null payloads (no track yet) impose no blockers.
     */
    public static float commonFreeSpawnStart(List<ActorTrack> payloads, float playhead, float duration) {
        float start = playhead;
        for (int i = 0; i < 64; i++) {
            float next = start;
            for (ActorTrack payload : payloads) {
                if (payload == null) continue;
                next = Math.max(next, nextFreeSpawnStart(payload, start, duration));
            }
            if (Math.abs(next - start) < 1e-5f) return start;
            start = next;
        }
        throw new IllegalArgumentException("无法找到可用的出场时间，请整理时间线上的出场片段");
    }

    /**
     * Rewrite TRS on the editable clip under the playhead.
     * Never creates a track or Spawn — caller must add appearance first.
     */
    public static void relocate(TimelineModel model,ActorRegistry registry,Actor actor,Vector3f position,Vector3f rotation) {
        editable(model,registry);
        if(registry.getActor(actor.getActorId()).orElse(null)!=actor) throw new IllegalArgumentException("演员已变化");
        if(ActorUsageQuery.findTimelineTracksUsingActor(model,actor.getActorId()).isEmpty())
            throw new IllegalArgumentException("请先添加出场");
        var owner=ActorAnimationAssetEditing.resolveActorTrack(model,actor.getActorId());
        if(owner.isLocked() || owner.isMuted() || !position.isFinite() || !rotation.isFinite()) throw new IllegalArgumentException("演员轨道不可编辑");
        var sample=new com.director.timeline.playback.entity.EntityClipSampler(owner.getActorTrackPayload()).sampleSnapshot(model.getCurrentTime());
        if(sample.relationEnabled) throw new IllegalArgumentException("演员关系正在控制位置，请先停用关系再重新放置");
        if(ActorMovementSource.routeOwnsInterval(model,owner)) throw new IllegalArgumentException("路径正在控制演员位置，请先解除路径再重新放置");
        EntityClip source=com.director.ui.actor.gizmo.ActorTransformEditSession.resolveSource(model,owner);
        if(source==null) source=ActorEmbeddedAnimation.target(model,owner);
        if(source==null) throw new IllegalArgumentException("请将播放头移到演员的可编辑片段内");
        if(ActorRootKeyframeEditing.writeChannels(model,owner,source,3,position,rotation,new Vector3f(1))==null)
            throw new IllegalArgumentException("当前整体位置不可编辑，请先完成片段转换");
        reportFailure(actor.getActorId(),"");
    }

    /** Clear stale success when project/world context changes (UX.3 notification lifecycle). */
    public static void clearAllFeedback() {
        successActor = null;
        success = "";
        failedActor = null;
        failure = "";
    }
}
