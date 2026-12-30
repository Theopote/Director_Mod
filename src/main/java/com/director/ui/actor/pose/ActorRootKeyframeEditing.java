package com.director.ui.actor.pose;

import com.director.actor.ActorRegistryManager;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.ui.timeline.commands.*;
import java.util.*;

/** Explicit root-key authoring never creates a new clip or track. Times are scene seconds. */
public final class ActorRootKeyframeEditing {
    private ActorRootKeyframeEditing() {}
    /** Track-header keys use the same clip-owned data and undo path as the root rows. */
    public static EntityClipKeyframe insertAtPlayhead(TimelineModel model, TimelineTrack owner) {
        if (model == null || owner == null || owner.getType() != TrackType.ACTOR
                || owner.getActorTrackPayload() == null) return null;
        float time = model.getCurrentTime();
        EntityClip target = null;
        // Transform layers take precedence over the spawn base, just as in the sampler.
        for (var clip : owner.getActorTrackPayload().getClips()) {
            if (clip.isMuted() || time < clip.getStartTime() || time > clip.getEndTime()) continue;
            if (clip instanceof EntityTransformClip) {
                if (!(target instanceof EntityTransformClip) || clip.getStartTime() >= target.getStartTime()) target = clip;
            } else if (clip instanceof EntitySpawnClip && !(target instanceof EntityTransformClip)
                    && (target == null || clip.getStartTime() >= target.getStartTime())) target = clip;
        }
        return target == null ? null : insert(model, owner, target);
    }

    public static boolean editable(TimelineModel model, TimelineTrack owner, EntityClip clip) {
        return model != null && owner != null && clip != null && !model.isPlaying() && !model.isScrubbing()
                && Float.isFinite(model.getCurrentTime()) && model.getAllTracks().contains(owner)
                && owner.getType() == TrackType.ACTOR && !owner.isLocked() && !owner.isMuted() && !clip.isMuted()
                && (clip instanceof EntitySpawnClip || clip instanceof EntityTransformClip)
                && owner.getActorTrackPayload() != null && owner.getActorTrackPayload().getActorRef() != null
                && ActorRegistryManager.getInstance().contains(owner.getActorTrackPayload().getActorRef().getActorId())
                && owner.getActorTrackPayload().getClips().contains(clip)
                && clip.getTimelineClip() != null && owner.getClips().contains(clip.getTimelineClip())
                && model.getCurrentTime() >= clip.getStartTime() && model.getCurrentTime() <= clip.getEndTime();
    }
    public static boolean requiresLinearConversion(TimelineModel model, EntityClip clip) {
        return clip instanceof EntityTransformClip transform && transform.getKeyframes().isEmpty()
                && transform.getInterpolation() == TimelineInterpolation.SMOOTH
                && model.getCurrentTime() > clip.getStartTime() + 1e-4f
                && model.getCurrentTime() < clip.getEndTime() - 1e-4f;
    }
    public static EntityClipKeyframe insert(TimelineModel model, TimelineTrack owner, EntityClip clip) {
        if (!editable(model, owner, clip) || ActorMovementSource.routeOwnsInterval(model, owner)) return null;
        float time = model.getCurrentTime();
        if (requiresLinearConversion(model, clip)) return null;
        var matching = clip.getKeyframes().stream().filter(k -> Math.abs(k.getTime() - time) <= 1e-4f).toList();
        if (!matching.isEmpty()) return matching.size() == 1 ? matching.getFirst() : null;
        List<EntityClipKeyframe> added = new ArrayList<>();
        // Keep the endpoint animation when converting an endpoint transform to keyframes.
        if (clip instanceof EntityTransformClip && clip.getKeyframes().isEmpty()) {
            added.add(sample(clip, clip.getStartTime()));
            if (clip.getEndTime() > clip.getStartTime()) added.add(sample(clip, clip.getEndTime()));
        }
        var key = added.stream().filter(k -> Math.abs(k.getTime() - time) <= 1e-4f).findFirst().orElse(null);
        if (key == null) { key = sample(clip, time); added.add(key); }
        for (var value : added) if (!valid(value)) return null;
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Insert actor root keyframe",
                () -> added.forEach(k -> clip.removeKeyframe(k.getId())),
                () -> added.forEach(k -> { if (!clip.getKeyframes().contains(k)) clip.addKeyframe(k); })));
        return key;
    }
    public static EntityClipKeyframe write(TimelineModel model, TimelineTrack owner, EntityClip clip,
                                          org.joml.Vector3f position, org.joml.Vector3f rotation, org.joml.Vector3f scale) {
        if (!editable(model, owner, clip) || ActorMovementSource.routeOwnsInterval(model, owner) || !position.isFinite() || !rotation.isFinite() || !scale.isFinite()
                || scale.x <= 0 || scale.y <= 0 || scale.z <= 0) return null;
        var matches = clip.getKeyframes().stream().filter(k -> Math.abs(k.getTime() - model.getCurrentTime()) <= 1e-4f).toList();
        if (matches.size() > 1) return null;
        var existing = matches.isEmpty() ? null : matches.getFirst();
        var key = existing == null ? sample(clip, model.getCurrentTime()) : existing;
        var oldPosition = new org.joml.Vector3f(key.getPosition());
        var oldRotation = new org.joml.Vector3f(key.getRotation());
        var oldScale = new org.joml.Vector3f(key.getScale());
        var newPosition = new org.joml.Vector3f(position); var newRotation = new org.joml.Vector3f(rotation);
        var newScale = new org.joml.Vector3f(scale);
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Edit actor root keyframe", () -> {
            if (existing == null) clip.removeKeyframe(key.getId());
            else set(key, oldPosition, oldRotation, oldScale);
        }, () -> {
            set(key, newPosition, newRotation, newScale);
            if (existing == null && !clip.getKeyframes().contains(key)) clip.addKeyframe(key);
        }));
        return key;
    }
    public static EntityClipKeyframe writeScale(TimelineModel model, TimelineTrack owner, EntitySpawnClip clip, org.joml.Vector3f scale) {
        return writeChannel(model,owner,clip,EntityClipKeyframe.SCALE,scale);
    }
    /** Preserve endpoint motion when the live inspector authors its first current-frame key. */
    public static boolean writeCurrentTransform(TimelineModel model,TimelineTrack owner,EntityTransformClip clip,
            org.joml.Vector3f position,org.joml.Vector3f rotation,org.joml.Vector3f scale) {
        if(!editable(model,owner,clip) || !clip.getKeyframes().isEmpty() || ActorMovementSource.routeOwnsInterval(model,owner)
                || !position.isFinite() || !rotation.isFinite() || !scale.isFinite()
                || scale.x<=0 || scale.y<=0 || scale.z<=0) return false;
        if(requiresLinearConversion(model,clip)) throw new IllegalArgumentException("此片段使用平滑端点曲线，请先在片段属性中选择线性插值，或编辑起止值。");
        var added=new ArrayList<EntityClipKeyframe>();
        added.add(sample(clip,clip.getStartTime()));
        if(clip.getEndTime()>clip.getStartTime()) added.add(sample(clip,clip.getEndTime()));
        float time=model.getCurrentTime();
        var target=added.stream().filter(k->Math.abs(k.getTime()-time)<=1e-4f).findFirst().orElse(null);
        if(target==null) {target=sample(clip,time);added.add(target);}
        set(target,position,rotation,scale);
        var expected=added.stream().map(EntityClipKeyframe::copy).toList();
        TimelineCommandBridge.execute(new StateChangeCommand(model,"Key actor current transform",()->{
            if(!clip.getKeyframes().equals(added.stream().sorted(java.util.Comparator.comparing(EntityClipKeyframe::getTime)).toList())
                    || java.util.stream.IntStream.range(0,added.size()).anyMatch(i->!matches(added.get(i),expected.get(i))))
                throw new IllegalArgumentException("整体关键帧已变化，无法撤销");
            added.forEach(k->clip.removeKeyframe(k.getId()));
        },()->{
            if(!clip.getKeyframes().isEmpty()) throw new IllegalArgumentException("片段已新增关键帧，请重新编辑");
            added.forEach(clip::addKeyframe);
        }));
        return true;
    }
    public static EntityClipKeyframe writeChannel(TimelineModel model, TimelineTrack owner, EntityClip clip, int channel, org.joml.Vector3f value) {
        if (channel != 1 && channel != 2 && channel != 4) return null;
        return writeChannels(model,owner,clip,channel,value,value,value);
    }
    public static EntityClipKeyframe writeChannels(TimelineModel model, TimelineTrack owner, EntityClip clip, int mask,
            org.joml.Vector3f position,org.joml.Vector3f rotation,org.joml.Vector3f scale) {
        if (!editable(model,owner,clip) || mask == 0 || (mask & ~7) != 0
                || (mask&1)!=0 && !position.isFinite() || (mask&2)!=0 && !rotation.isFinite()
                || (mask&4)!=0 && (!scale.isFinite() || scale.x<=0 || scale.y<=0 || scale.z<=0)
                || (mask&3)!=0 && ActorMovementSource.routeOwnsInterval(model,owner)
                || requiresLinearConversion(model,clip)) return null;
        var matches=clip.getKeyframes().stream().filter(k -> Math.abs(k.getTime()-model.getCurrentTime())<=1e-4f).toList();
        if(matches.size()>1) return null;
        var existing=matches.isEmpty()?null:matches.getFirst();
        var key=existing==null?sample(clip,model.getCurrentTime()):existing;
        int beforeMask=existing==null?0:key.getChannels();
        var before=key.copy();
        var after=key.copy(); after.setChannels(beforeMask|mask);
        if((mask&1)!=0) channelValue(after,1,position);
        if((mask&2)!=0) channelValue(after,2,rotation);
        if((mask&4)!=0) channelValue(after,4,scale);
        TimelineCommandBridge.execute(new StateChangeCommand(model,"Key actor channels",()->{
            key.setChannels(beforeMask); set(key,before.getPosition(),before.getRotation(),before.getScale());
            if(existing==null) clip.removeKeyframe(key.getId());
        },()->{
            key.setChannels(after.getChannels()); set(key,after.getPosition(),after.getRotation(),after.getScale());
            if(existing==null && !clip.getKeyframes().contains(key)) clip.addKeyframe(key);
        }));
        return key;
    }
    public static boolean deleteChannels(TimelineModel model,TimelineTrack owner,EntityClip clip,
            java.util.Collection<EntityClipKeyframe> keys,int mask) {
        if(!editable(model,owner,clip) || keys.isEmpty() || !clip.getKeyframes().containsAll(keys)) return false;
        var before=new java.util.LinkedHashMap<EntityClipKeyframe,Integer>();
        keys.forEach(k -> before.put(k,k.getChannels()));
        TimelineCommandBridge.execute(new StateChangeCommand(model,"Delete actor channel keys",()-> before.forEach((k, m)->{k.setChannels(m);if(!clip.getKeyframes().contains(k))clip.addKeyframe(k);}),()-> before.forEach((k, m)->{k.setChannels(m&~mask);if(k.getChannels()==0)clip.removeKeyframe(k.getId());}))); return true;
    }
    public static boolean updateExisting(TimelineModel model,TimelineTrack owner,EntityClip clip,EntityClipKeyframe key,
            EntityClipKeyframe expected,int mask,org.joml.Vector3f position,org.joml.Vector3f rotation,org.joml.Vector3f scale,TimelineInterpolation interpolation) {
        if(!editable(model,owner,clip)||!clip.getKeyframes().contains(key)||mask==0||(mask&~key.getChannels())!=0||interpolation==null
                ||!matches(key,expected)||(mask&3)!=0&&ActorMovementSource.routeOwnsInterval(model,owner)) return false;
        var after=key.copy();
        if((mask&1)!=0) after.setPosition(position.x,position.y,position.z);
        if((mask&2)!=0) after.setRotation(rotation.x,rotation.y,rotation.z);
        if((mask&4)!=0) after.setScale(scale.x,scale.y,scale.z);
        if(mask==key.getChannels()) after.setInterpolation(interpolation);
        if(!valid(after)) return false;
        TimelineCommandBridge.execute(new StateChangeCommand(model,"Edit actor root key",()->replaceExisting(clip,key,after,expected),()->replaceExisting(clip,key,expected,after)));
        return true;
    }

    /** Finds the immediate next POSITION keyframe after {@code key} on {@code clip}, or {@code null}. */
    public static EntityClipKeyframe findNextPositionKeyframe(EntityClip clip, EntityClipKeyframe key) {
        if (clip == null || key == null) return null;
        EntityClipKeyframe best = null;
        for (var k : clip.getKeyframes()) {
            if (k == key || !k.hasChannel(EntityClipKeyframe.POSITION)) continue;
            if (k.getTime() > key.getTime() + 1e-4f && (best == null || k.getTime() < best.getTime())) {
                best = k;
            }
        }
        return best;
    }

    /** Atomically updates a POSITION keyframe's outgoing segment motion mode and optional baked path with Undo/Redo. */
    public static boolean updateSegmentMotion(TimelineModel model, TimelineTrack owner, EntityClip clip,
                                              EntityClipKeyframe key,
                                              EntityClipKeyframe.SegmentMotionMode mode,
                                              List<org.joml.Vector3f> waypoints,
                                              boolean hasClimb) {
        if (!editable(model, owner, clip) || !clip.getKeyframes().contains(key)
                || !key.hasChannel(EntityClipKeyframe.POSITION)
                || ActorMovementSource.routeOwnsInterval(model, owner)) {
            return false;
        }
        var nextMode = mode != null ? mode : EntityClipKeyframe.SegmentMotionMode.FREE;
        var beforeMode = key.getSegmentMotionMode();
        var beforeWaypoints = new ArrayList<org.joml.Vector3f>(key.getNavigatedWaypoints().size());
        for (var wp : key.getNavigatedWaypoints()) beforeWaypoints.add(new org.joml.Vector3f(wp));
        boolean beforeClimb = key.isNavigatedHasClimb();

        var afterWaypoints = new ArrayList<org.joml.Vector3f>();
        if (waypoints != null) {
            for (var wp : waypoints) {
                if (wp != null && wp.isFinite()) afterWaypoints.add(new org.joml.Vector3f(wp));
            }
        }
        boolean afterClimb = !afterWaypoints.isEmpty() && hasClimb;
        if (beforeMode == nextMode && beforeClimb == afterClimb && beforeWaypoints.equals(afterWaypoints)) {
            return true;
        }
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Edit actor segment motion",
                () -> {
                    key.setSegmentMotionMode(beforeMode);
                    key.setNavigatedPath(beforeWaypoints, beforeClimb);
                },
                () -> {
                    key.setSegmentMotionMode(nextMode);
                    key.setNavigatedPath(afterWaypoints, afterClimb);
                }));
        return true;
    }
    private static boolean matches(EntityClipKeyframe a,EntityClipKeyframe b) {
        return a.getTime()==b.getTime()&&a.getChannels()==b.getChannels()&&a.getInterpolation()==b.getInterpolation()
                &&a.getPosition().equals(b.getPosition())&&a.getRotation().equals(b.getRotation())&&a.getScale().equals(b.getScale());
    }
    private static void replaceExisting(EntityClip clip,EntityClipKeyframe key,EntityClipKeyframe expected,EntityClipKeyframe next) {
        if(!clip.getKeyframes().contains(key)||!matches(key,expected)) throw new IllegalArgumentException("整体键已变化，请重新编辑");
        set(key,next.getPosition(),next.getRotation(),next.getScale());key.setInterpolation(next.getInterpolation());
    }

    private static void channelValue(EntityClipKeyframe key,int channel,org.joml.Vector3f value) {
        if(channel==1) key.setPosition(value.x,value.y,value.z);
        else if(channel==2) key.setRotation(value.x,value.y,value.z);
        else key.setScale(value.x,value.y,value.z);
    }

    private static void set(EntityClipKeyframe key, org.joml.Vector3f pos, org.joml.Vector3f rot, org.joml.Vector3f scale) {
        key.setPosition(pos.x, pos.y, pos.z); key.setRotation(rot.x, rot.y, rot.z); key.setScale(scale.x, scale.y, scale.z);
    }
    private static EntityClipKeyframe sample(EntityClip clip, float time) {
        var payload = new ActorTrack();
        payload.addClip(clip);
        try {
            var value = new EntityClipSampler(payload).sampleSnapshot(time);
            var key = new EntityClipKeyframe(time, clip instanceof EntityTransformClip transform ? transform.getInterpolation() : TimelineInterpolation.LINEAR);
            key.setPosition(value.position.x, value.position.y, value.position.z);
            key.setRotation(value.rotation.x, value.rotation.y, value.rotation.z);
            key.setScale(value.scale.x, value.scale.y, value.scale.z);
            return key;
        } finally {
            payload.removeClip(clip.getId());
        }
    }
    private static boolean valid(EntityClipKeyframe key) {
        return key.getPosition().isFinite() && key.getRotation().isFinite() && key.getScale().isFinite()
                && key.getScale().x > 0 && key.getScale().y > 0 && key.getScale().z > 0;
    }
    public static boolean remove(TimelineModel model, TimelineTrack owner, EntityClip clip) {
        if (!editable(model, owner, clip) || ActorMovementSource.routeOwnsInterval(model, owner)) return false;
        var matching = clip.getKeyframes().stream().filter(k -> Math.abs(k.getTime() - model.getCurrentTime()) <= 1e-4f).toList();
        if (matching.size() != 1) return false;
        var key = matching.getFirst();
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Remove actor root keyframe",
                () -> clip.addKeyframe(key), () -> clip.removeKeyframe(key.getId())));
        return true;
    }
}
