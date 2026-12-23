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
        TimelineTrack track = attach(model,registry,actor,position,upright(rotation),true);
        applyAppearanceFeedback(model, track, actor.getActorId(), model.getCurrentTime());
        return track;
    }

    /**
     * Add a new spawn appearance. Does not modify existing spawn or transform clips.
     * Overlapping playhead times auto-append after the blocking range with explicit feedback.
     */
    public static TimelineTrack place(TimelineModel model, ActorRegistry registry, Actor actor,
                                      Vector3f position, Vector3f rotation) {
        editable(model, registry);
        if (registry.getActor(actor.getActorId()).orElse(null) != actor)
            throw new IllegalArgumentException("演员已变化");
        if (!position.isFinite()) throw new IllegalArgumentException("演员位置无效");
        Vector3f facing = upright(rotation);
        float playhead = model.getCurrentTime();
        TimelineTrack track;
        if (ActorUsageQuery.findTimelineTracksUsingActor(model, actor.getActorId()).isEmpty()) {
            track = attach(model, registry, actor, position, facing, false);
            applyAppearanceFeedback(model, track, actor.getActorId(), playhead);
            return track;
        }
        return addSpawnAppearance(model, registry, actor, position, facing);
    }

    /** Seek playhead, select new spawn wrapper, and record a success notice (Scheme A). */
    static void applyAppearanceFeedback(TimelineModel model, TimelineTrack owner, UUID actorId, float requestedPlayhead) {
        if (model == null || owner == null || actorId == null) return;
        var payload = owner.getActorTrackPayload();
        if (payload == null || payload.getClips().isEmpty()) return;
        EntitySpawnClip newest = null;
        for (var clip : payload.getClips()) {
            if (clip instanceof EntitySpawnClip spawn) {
                if (newest == null || spawn.getStartTime() >= newest.getStartTime()) newest = spawn;
            }
        }
        if (newest == null) return;
        float start = newest.getStartTime();
        model.setCurrentTime(start);
        var wrapper = newest.getTimelineClip();
        if (wrapper != null && owner.getClips().contains(wrapper)) model.selectItem(wrapper, false);
        int totalSec = Math.max(0, (int) Math.floor(start));
        String msg = String.format("已在 %02d:%02d 添加演员出场", totalSec / 60, totalSec % 60);
        if (Float.isFinite(requestedPlayhead) && Math.abs(start - requestedPlayhead) > 1e-3f) {
            msg = String.format("已在 %02d:%02d 添加演员出场（播放头占用，已自动追加）", totalSec / 60, totalSec % 60);
        }
        reportSuccess(actorId, msg);
    }

    private static TimelineTrack attach(TimelineModel model,ActorRegistry registry,Actor actor,Vector3f position,Vector3f rotation,boolean createActor) {
        if(!position.isFinite() || !rotation.isFinite()) throw new IllegalArgumentException("演员位置无效");
        var owner=new TimelineTrack(actor.getName(),TrackType.ACTOR);
        var payload=new ActorTrack();payload.setActorRef(new ActorRef(actor.getActorId()));payload.setDisplayName(actor.getName());owner.setActorTrackPayload(payload);
        float time = model.getCurrentTime();
        var spawn = new EntitySpawnClip("Spawn", time, time + EntitySpawnClip.DEFAULT_DURATION_SECONDS);
        spawn.setPosition(position.x,position.y,position.z);spawn.setYawDeg(rotation.x);spawn.setPitchDeg(rotation.y);spawn.setRollDeg(rotation.z);
        payload.addClip(spawn);owner.addClip(new EntityTimelineClip(spawn,payload.getColorRgba()));
        TimelineCommandBridge.execute(new StateChangeCommand(model,"Place actor",()->{
            editable(model,registry);
            if(registry.getActor(actor.getActorId()).orElse(null)!=actor || !model.getAllTracks().contains(owner)
                    || ActorUsageQuery.findTimelineTracksUsingActor(model,actor.getActorId()).stream().anyMatch(t->t!=owner))
                throw new IllegalArgumentException("演员引用已变化，无法撤销放置");
            model.removeTrack(owner);if(createActor) registry.removeActor(actor.getActorId());ActorRegistryManager.saveImmediately();
        },()->{
            editable(model,registry);
            // Validate identity and track conflicts before mutating the registry.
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
        return owner;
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
        // Staging must not bind wrapper onto the clip until redo applies.
        var previousWrapper = spawn.getTimelineClip();
        var wrapper = new EntityTimelineClip(spawn, payload.getColorRgba());
        spawn.setTimelineClip(previousWrapper);
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Place actor appearance", () -> {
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
        applyAppearanceFeedback(model, owner, actor.getActorId(), playhead);
        return owner;
    }

    /** Half-open style: adjacent [a,b] then [b,c] is allowed; interior overlap is not.
     * Muted spawns still occupy time so mute cannot bypass conflict detection. */
    static boolean spawnRangeOverlaps(ActorTrack payload, float start, float end, EntitySpawnClip excluded) {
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

    /** Rewrite TRS on the editable clip under the playhead. Does not create a new appearance. */
    public static void relocate(TimelineModel model,ActorRegistry registry,Actor actor,Vector3f position,Vector3f rotation) {
        editable(model,registry);
        if(registry.getActor(actor.getActorId()).orElse(null)!=actor) throw new IllegalArgumentException("演员已变化");
        if(ActorUsageQuery.findTimelineTracksUsingActor(model,actor.getActorId()).isEmpty()) {attach(model,registry,actor,position,upright(rotation),false);return;}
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
}
