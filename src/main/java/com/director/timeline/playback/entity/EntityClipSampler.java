package com.director.timeline.playback.entity;

import com.director.actor.action.ActorActionType;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.entity.*;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * EntityClipSampler v1.0
 *
 * <p>根据当前时间 sampleTime，从 ActorTrack 中算出实体的最终状态。
 *
 * <p>流程：
 * <ol>
 *   <li>找到 sampleTime 覆盖到的所有 clips</li>
 *   <li>按类型分类处理（Spawn, Transform, Animation, Action, State, LookAt, Despawn）</li>
 *   <li>将结果叠加到 EntitySample</li>
 * </ol>
 *
 * <p>特点：
 * <ul>
 *   <li>支持多个 clips 同时覆盖（比如 Transform 和 Animation 可以重叠）</li>
 *   <li>不同类型的 clip 有不同的处理逻辑</li>
 *   <li>Transform Clip 支持插值（from/to）</li>
 *   <li>State Clip 可以叠加</li>
 * </ul>
 *
 * <p>演员时间数据的唯一采样入口：整体关键帧属于片段，骨骼关键帧属于片段引用的动画资产。
 * 由 ActorRuntimeController 驱动各演员轨道，不存在单一激活演员轨道或轨道级关键帧回退。
 *
 * @author Director
 * @version 1.0
 */
public class EntityClipSampler {

    /** 要采样的演员轨道 */
    private final ActorTrack track;
    private final boolean resolveStateEvents;

    // A sampler is thread-confined. Classification scratch is reused, never returned in a sample.
    private final List<EntityTransformClip> transformClips = new ArrayList<>();
    private final List<EntityAnimationClip> animationClips = new ArrayList<>();
    private final List<EntityActionClip> actionClips = new ArrayList<>();
    private final List<EntityStateClip> stateClips = new ArrayList<>();
    private final List<ActorActionClip> actorActionClips = new ArrayList<>();
    private final List<ActorPoseClip> actorPoseClips = new ArrayList<>();
    private final List<ActorRelationClip> actorRelationClips = new ArrayList<>();
    private final List<EntityAnimationClip> embedded = new ArrayList<>();

    private void clearScratch() {
        transformClips.clear(); animationClips.clear(); actionClips.clear();
        stateClips.clear(); actorActionClips.clear();
        actorPoseClips.clear(); actorRelationClips.clear(); embedded.clear();
    }

    /** 用于 Action Clip 的"已触发记录"（防止重复触发） */
    private final ActionTriggerCache actionCache = new ActionTriggerCache();

    /** 用于 AnimationEvent 的"已触发记录"（防止重复触发） */
    private float eventFrom=Float.NaN, lastEventSample=Float.NaN;
    private float lastPlaybackSample = Float.NaN;

    /**
     * 动作推断阈值（blocks/second）
     */
    private static final float WALK_THRESHOLD = 0.02f;
    private static final float RUN_THRESHOLD = 4.0f;

    /**
     * 构造函数（接受演员轨道）。
     *
     * @param track 演员轨道
     */
    public EntityClipSampler(ActorTrack track) {
        this(track, true);
    }

    EntityClipSampler(ActorTrack track, boolean resolveStateEvents) {
        this.track = track;
        this.resolveStateEvents = resolveStateEvents;
    }

    // ==========================================================
    // 主采样函数
    // ==========================================================

    /**
     * 在给定时间采样实体状态。
     *
     * @param time 时间（秒）
     * @return 实体采样结果
     */
    public EntitySample sample(float time) {
        return sampleAt(time);
    }

    /**
     * 在给定时间采样实体状态。
     *
     * @param timeSeconds 时间（秒）
     * @return 实体采样结果
     */
    public EntitySample sampleAt(float timeSeconds) { return sampleAt(timeSeconds,true); }

    public EntitySample samplePlayback(float time, List<ActorEventSources.PlaybackWindow> windows) {
        EntitySample result = sampleSnapshot(time);
        // Viewport samples may move the legacy cursor between contiguous playback windows.
        boolean continuesPlayback = !windows.isEmpty() && Float.isFinite(lastPlaybackSample)
                && Float.compare(windows.getFirst().from(), lastPlaybackSample) == 0;
        boolean firstSample = !continuesPlayback && (!Float.isFinite(lastEventSample)
                || (!windows.isEmpty() && Float.compare(windows.getFirst().from(), lastEventSample) != 0));
        for (var window : windows) {
            var interval = firstSample && !window.loopStart()
                    ? new ActorEventSources.PlaybackWindow(window.from(), window.to(), true) : window;
            firstSample = false;
            for (var occurrence : ActorEventSources.collectPlayback(track, interval)) {
                result.actionEvents.add(occurrence.action());
                result.actionOccurrences.add(occurrence);
            }
        }
        // Align the legacy cursor so subsequent non-playback samples cannot replay this interval.
        lastEventSample = time;
        lastPlaybackSample = time;
        actionCache.clear();
        if (track != null && ActorEventSources.present(track, time)) {
            for (var clip : track.findClipsAt(time)) {
                if (clip instanceof EntityActionClip action && !action.isMuted()) actionCache.enter(action);
            }
        }
        return result;
    }

    /** Pure pose query: neither emits events nor consumes the playback trigger caches. */
    public EntitySample sampleSnapshot(float timeSeconds) { return sampleAt(timeSeconds,false); }

    private EntitySample sampleAt(float timeSeconds,boolean emitEvents) {
        return sampleAt(timeSeconds,emitEvents,List.of(),List.of(),List.of(),java.util.Set.of());
    }

    public EntitySample sampleRehearsal(float seconds,List<ActorRouteClip> routes,List<EntityLookAtClip> looks,
                                         List<? extends EntityClip> stagedClips,java.util.Set<EntityClip> excluded) {
        return sampleAt(seconds,false,routes,looks,stagedClips,excluded);
    }

    private EntitySample sampleAt(float timeSeconds,boolean emitEvents,List<ActorRouteClip> routes,
                                  List<EntityLookAtClip> looks,List<? extends EntityClip> stagedClips,java.util.Set<EntityClip> excluded) {
        if(emitEvents) {
            eventFrom=Float.isFinite(lastEventSample) && timeSeconds>=lastEventSample?lastEventSample:Math.nextDown(timeSeconds);
            if(!Float.isFinite(lastEventSample)) eventFrom=Float.NEGATIVE_INFINITY;
            lastEventSample=timeSeconds;
        }
        clearScratch();
        if (track == null || !track.isEnabled()) {
            if (emitEvents) actionCache.clear();
            return EntitySample.disabled();
        }

        // 找到覆盖该时间的所有 clips（并按通道/时间段合并所属演员组的继承片段，成员自身片段优先覆盖）
        var ownClips = track.findClipsAt(timeSeconds);
        if (!stagedClips.isEmpty() || !excluded.isEmpty()) {
            // Staged cues override inherited channels only during their own inclusive clip windows.
            ownClips = new ArrayList<>(ownClips);
            if (!excluded.isEmpty()) ownClips.removeIf(excluded::contains);
            for (var clip : stagedClips)
                if (clip.getStartTime() <= timeSeconds && timeSeconds <= clip.getEndTime()) ownClips.add(clip);
        }
        List<EntityClip> clipsAtTime = com.director.actor.group.ActorGroupClipInheritance
                .withInheritedClipsAt(track, timeSeconds, ownClips);
        if (clipsAtTime.isEmpty()) {
            if (emitEvents) actionCache.clear();
            var empty = EntitySample.disabled();
            if (emitEvents) appendWindowEvents(empty, timeSeconds);
            return empty;
        }

        // 创建初始采样（从 Spawn Clip 或默认值开始）
        EntitySample result = new EntitySample();
        result.enabled = true;
        result.motionLocalTime = Math.max(0f, timeSeconds);

        // 按类型分类处理 clips

        for (EntityClip clip : clipsAtTime) {
            if (clip.isMuted()) {
                continue; // 跳过静音的 clip
            }

            switch (clip.getClipType()) {
                case SPAWN:
                    // Spawn ownership is shared with the track and group editor.
                    break;
                case TRANSFORM:
                    if (clip instanceof EntityTransformClip transformClip) {
                        transformClips.add(transformClip);
                    }
                    break;
                case ANIMATION:
                    if (clip instanceof EntityAnimationClip animationClip) {
                        animationClips.add(animationClip);
                    }
                    break;
                case ACTION:
                    if (clip instanceof EntityActionClip actionClip) {
                        actionClips.add(actionClip);
                    }
                    break;
                case STATE:
                    if (clip instanceof EntityStateClip stateClip) {
                        stateClips.add(stateClip);
                    }
                    break;
                case LOOK_AT:
                    // Resolved with spawn-owned targets below.
                    break;
                case DESPAWN:
                    // Lifecycle effects are evaluated even after the clip ends.
                    break;
                case ACTOR_ACTION:
                    if (clip instanceof ActorActionClip actorActionClip) {
                        actorActionClips.add(actorActionClip);
                    }
                    break;
                case ACTOR_POSE:
                    // 已在上方从完整轨道收集，避免丢失刚结束的前一姿态。
                    break;
                case ACTOR_ROUTE:
                    // Route ownership is shared with the movement editor.
                    break;
                case ACTOR_RELATION:
                    if (clip instanceof ActorRelationClip actorRelationClip) {
                        actorRelationClips.add(actorRelationClip);
                    }
                    break;
            }
        }

        // Only a lifecycle clip can make an actor exist; action/path clips cannot respawn it.
        EntitySpawnClip presetOwner = track.findSpawnClipAt(timeSeconds);
        result.active = presetOwner != null
                && !track.hasCompletedDespawn(timeSeconds, presetOwner, EntityDespawnClip.DespawnMode.REMOVE);
        // ========== 处理 Spawn Clip（优先级最高，作为基础）==========
        if (presetOwner != null) {
            applySpawnClip(result, presetOwner, timeSeconds);
            result.rootControl = EntitySample.RootControl.SPAWN;
        }

        // ========== 处理 ActorRoute Clip（路线移动）==========
        // 规则：last-wins（取 startTime 最大的那个），Transform 仍可覆盖它；
        // 若路径已结束但出场片段仍在播放，演员停留在上一条路径的终点与最终朝向（IDLE），不再闪回出生点。
        ActorRouteClip activeRoute = track.findRouteClipAt(timeSeconds);
        if (activeRoute!=null && excluded.contains(activeRoute)) activeRoute=null;
        if (activeRoute == null) {
            for (EntityClip clip : clipsAtTime) {
                if (clip instanceof ActorRouteClip r && !r.isMuted()) {
                    activeRoute = r;
                }
            }
        }
        ActorRouteClip staged=null;
        for (var route:routes) if (route.getStartTime()<=timeSeconds) staged=route;
        ActorRouteClip driving=staged!=null?staged:activeRoute;
        if (staged!=null && timeSeconds>staged.getEndTime()) {
            applyCompletedActorRoute(result,staged);
            result.rootControl=EntitySample.RootControl.ROUTE;
        } else if (staged!=null || activeRoute != null) {
            applyActorRoute(result, staged!=null?staged:activeRoute, timeSeconds);
            result.rootControl = EntitySample.RootControl.ROUTE;
        } else if (presetOwner != null) {
            ActorRouteClip memberCompleted = track.findLastCompletedRouteClipInSpawn(timeSeconds, presetOwner,excluded);
            ActorRouteClip groupCompleted = com.director.actor.group.ActorGroupClipInheritance
                    .findLastCompletedGroupRoute(track, timeSeconds, presetOwner);
            ActorRouteClip completedRoute;
            if (memberCompleted != null && groupCompleted != null) {
                completedRoute = memberCompleted.getEndTime() >= groupCompleted.getEndTime()
                        ? memberCompleted : groupCompleted;
            } else {
                completedRoute = memberCompleted != null ? memberCompleted : groupCompleted;
            }
            if (completedRoute != null) {
                driving=completedRoute;
                applyCompletedActorRoute(result, completedRoute);
                result.rootControl = EntitySample.RootControl.ROUTE;
            }
        }

        // ========== 处理 Transform Clip（位置/旋转/缩放）==========
        // 规则：覆盖路径（最后一个生效，按时间排序）— Transform 赢于 Route。
        // Formation holds the opening mark only until this batch takes its first step.
        if (driving!=null) {
            for (int i=transformClips.size()-1;i>=0;i--) {
                var mark=transformClips.get(i);
                if (mark.getEnsemblePosition()!=null && java.util.Objects.equals(mark.getGroupBatchId(),driving.getGroupBatchId())
                        && (mark.getGroupBatchId()!=null || driving==staged)) {
                    if (!driving.isAlignRotationToRoute()) result.rotation.x=mark.getFromRot().x;
                    transformClips.remove(i);
                }
            }
        }
        applyTransform(result, transformClips, timeSeconds);

        // Presets form the base layer; explicit EntityAnimationClips override them during their active window (DIR-073-F10).
        if (presetOwner != null && presetOwner.getSecondaryPreset() != null) {
            var binding = presetOwner.getSecondaryPreset();
            float local = presetOwner.sourceTime(timeSeconds);
            result.secondaryPresetAnimation = new ActorAnimationLayerSample(binding.animationId(), local, binding.loop(),
                    binding.speed(), binding.blend(), binding.blend().envelopeAt(local, presetOwner.getSourceLength()));
        }
        if(presetOwner!=null && presetOwner.getPreset()!=null) {
            var binding=presetOwner.getPreset();
            result.animationIsPreset=true;
            result.animationId=binding.animationId();result.animationLoop=binding.loop();result.animationSpeed=binding.speed();
            result.animationBlendSettings=binding.blend();
            result.animationLocalTime=presetOwner.sourceTime(timeSeconds);
            result.animationBlendEnvelope=binding.blend().envelopeAt(result.animationLocalTime,presetOwner.getSourceLength());
        }
        applyAnimation(result, animationClips, timeSeconds,emitEvents);
        var preset = result.animationId == null ? null : ActorAnimationLayerSample.from(result);
        if (presetOwner != null && presetOwner.getBoneAnimation() != null && !presetOwner.getBoneAnimation().isMuted())
            embedded.add(presetOwner.getBoneAnimation());
        if (!embedded.isEmpty()) {
            applyAnimation(result, embedded, timeSeconds, emitEvents);
            result.presetAnimation = preset;
            result.animationIsPreset = false;
        }

        // ========== 处理 State Clip（状态）==========
        if (result.active && presetOwner != null) {
            for (var state : presetOwner.getStateIntervals()) {
                if (!state.isMuted() && timeSeconds >= state.getStartTime() && timeSeconds <= state.getEndTime())
                    stateClips.add(state);
            }
            stateClips.sort(EntityClip::compareTo);
        }
        applyState(result, stateClips);

        // ========== 处理 LookAt Clip（看向目标）==========
        // 规则：成员自身 LookAt 优先；若成员在当前时间未定义 LookAt，则继承所属演员组的 LookAt 片段。
        EntityLookAtClip activeLookAt = track.findLookAtClipAt(timeSeconds);
        if (activeLookAt != null && excluded.contains(activeLookAt)) activeLookAt = null;
        if (activeLookAt == null) {
            for (EntityClip clip : clipsAtTime) {
                if (clip instanceof EntityLookAtClip l && !l.isMuted()) {
                    activeLookAt = l;
                }
            }
        }
        for (var look:looks)
            if (look.getStartTime()<=timeSeconds && timeSeconds<=look.getEndTime()) activeLookAt=look;
        applyLookAt(result, activeLookAt, timeSeconds);

        // ========== 处理 Despawn Clip（离场）==========
        if (presetOwner != null && track.hasCompletedDespawn(timeSeconds, presetOwner, EntityDespawnClip.DespawnMode.HIDE))
            result.visibility = 0f;

        // ========== 处理 Action Clip（行为事件）==========
        // 规则：一次性触发（只在刚进入 Clip 时触发）
        if(emitEvents) applyActions(result, actionClips, timeSeconds);

        // ========== 处理 ActorAction Clip（动作语义）==========
        // 规则：last-wins（取 startTime 最大的那个）
        if (result.active && presetOwner != null) actorActionClips.addAll(presetOwner.getActionIntervals());
        applyActorAction(result, actorActionClips, timeSeconds);

        // ========== 处理 ActorPose Clip（局部姿态覆盖）==========
        // 规则：last-wins（取 startTime 最大的那个）
        var activePose = track.findPoseClipAt(timeSeconds);
        if (activePose != null) {
            collectPoseHistory(presetOwner);
            applyActorPose(result, actorPoseClips, activePose, timeSeconds);
        }

        // ========== 处理 ActorRelation Clip（多演员关系）==========
        // 规则：last-wins（取 startTime 最大的那个）
        applyActorRelation(result, actorRelationClips, timeSeconds);

        // ========== 自动动作推断（仅在未显式指定时生效）==========
        resolveAutoAction(result);

        if (emitEvents) appendWindowEvents(result, timeSeconds);
        return result;
    }

    private void appendWindowEvents(EntitySample result, float time) {
        for (var event : ActorEventSources.collect(track, eventFrom, time, type -> true, false))
            if (event.time() > eventFrom) {
                result.actionEvents.add(event.action());
                result.actionOccurrences.add(event);
            }
    }

    // ==========================================================
    // 各类型 Clip 的应用逻辑
    // ==========================================================

    /**
     * 应用 Spawn Clip（入场）。
     */
    private void applySpawnClip(EntitySample result, EntitySpawnClip clip, float time) {
        // Spawn Clip 只在开始时生效，但这里我们始终应用位置和旋转作为基础
        result.motionLocalTime=clip.sourceTime(time);
        result.position.set(clip.positionView());
        result.rotation.set(clip.getYawDeg(), clip.getPitchDeg(), clip.getRollDeg());
        result.scale.set(clip.scaleView());
        if (applyRootKeys(result, clip.getKeyframes(), time)) {
            var posKeys = clip.getKeyframes().stream().filter(k -> k.hasChannel(EntityClipKeyframe.POSITION)).toList();
            var prev = findPrevKeyframe(posKeys, time);
            var next = findNextKeyframe(posKeys, time);
            if (prev == null || next == null) {
                result.speed = 0;
            } else if (prev.getSegmentMotionMode() == EntityClipKeyframe.SegmentMotionMode.NAVIGATE
                    && prev.getNavigatedWaypoints().size() >= 2
                    && prev.getInterpolation() != TimelineInterpolation.STEP
                    && next.getTime() > prev.getTime()) {
                float dt = next.getTime() - prev.getTime();
                float u = Math.clamp((time - prev.getTime()) / dt, 0f, 1f);
                float deriv = prev.getInterpolation() == TimelineInterpolation.SMOOTH ? 6f * u * (1f - u) : 1f;
                result.speed = (float) (com.director.actor.path.ActorKeyframeNavigator.polylineLength(prev.getNavigatedWaypoints()) / dt) * deriv;
            } else {
                result.speed = segmentSpeed(prev.getPosition(), next.getPosition(),
                        prev.getTime(), next.getTime(), time, prev.getInterpolation());
            }
        }
        result.visibility = clip.isVisibleOnSpawn() ? 1.0f : 0.0f;
    }

    /**
     * 应用 Transform Clip（位移/旋转/缩放）。
     * 规则：覆盖（最后一个生效，按时间排序）
     */
    private void applyTransform(EntitySample result, List<EntityTransformClip> clips, float time) {
        EntityTransformClip active = null;

        // 找到最后一个（按开始时间排序）
        for (EntityTransformClip clip : clips) {
            if (!clip.isMuted()) {
                if (active == null || clip.compareTo(active) > 0) {
                    active = clip;
                }
            }
        }

        if (active == null) {
            return;
        }

        applyTransformClip(result, active, time);
        result.routeClip = null;
        result.rootControl = EntitySample.RootControl.TRANSFORM;
        result.speed = transformSpeed(active, time);
        result.motionLocalTime = active.sourceTime(time);
    }

    /**
     * 应用单个 Transform Clip（位移/旋转/缩放）。
     * <p>优先级：关键帧 > fromPos/toPos 插值
     */
    private boolean applyRootKeys(EntitySample result, List<EntityClipKeyframe> keyframes, float time) {
        boolean applied = false;
        result.segmentGroundFollow = false;
        result.segmentClimbing = false;
        for (int channel : new int[]{EntityClipKeyframe.POSITION, EntityClipKeyframe.ROTATION, EntityClipKeyframe.SCALE}) {
            var keys = keyframes.stream().filter(k -> k.hasChannel(channel)).toList();
            var prev = findPrevKeyframe(keys,time); var next = findNextKeyframe(keys,time);
            if (prev == null && next == null) continue;
            if (prev == null) prev = next;
            if (next == null) next = prev;
            float t = next.getTime() == prev.getTime() ? 0 : Math.clamp((time-prev.getTime())/(next.getTime()-prev.getTime()),0f,1f);
            if (prev.getInterpolation() == TimelineInterpolation.SMOOTH) t = t*t*(3-2*t);
            else if (prev.getInterpolation() == TimelineInterpolation.STEP) t = 0;
            if (channel == EntityClipKeyframe.POSITION && prev != next && prev.getInterpolation() != TimelineInterpolation.STEP) {
                var segMode = prev.getSegmentMotionMode();
                if (segMode == EntityClipKeyframe.SegmentMotionMode.NAVIGATE && prev.getNavigatedWaypoints().size() >= 2) {
                    result.segmentClimbing = com.director.actor.path.ActorKeyframeNavigator.samplePolyline(
                            prev.getNavigatedWaypoints(), t, result.position);
                    applied = true;
                    continue;
                }
                if (segMode == EntityClipKeyframe.SegmentMotionMode.GROUND_FOLLOW) {
                    result.segmentGroundFollow = true;
                }
            }
            Vector3f from = channel == 1 ? prev.getPosition() : channel == 2 ? prev.getRotation() : prev.getScale();
            Vector3f to = channel == 1 ? next.getPosition() : channel == 2 ? next.getRotation() : next.getScale();
            Vector3f out = channel == 1 ? result.position : channel == 2 ? result.rotation : result.scale;
            for (int axis=0; axis<3; axis++) out.setComponent(axis, channel == 2 ? EntitySample.lerpAngle(from.get(axis),to.get(axis),t) : lerp(from.get(axis),to.get(axis),t));
            applied = true;
        }
        return applied;
    }

    private void applyTransformClip(EntitySample result, EntityTransformClip clip, float time) {


        // 如果没有关键帧，使用原有的 fromPos/toPos 插值
        // 计算片段内的归一化时间 [0, 1]
        float clipLength = clip.getSourceLength();
        if (clipLength <= 0) {
            return;
        }

        float localTime = clip.sourceTime(time);
        float t = Math.clamp(localTime / clipLength, 0f, 1f);

        // 应用插值
        TimelineInterpolation interp = clip.getInterpolation();
        if (interp == TimelineInterpolation.STEP) {
            // 保持起始值，在结束时间切换；与关键帧 STEP 一致。
            result.position.set(t < 1f ? clip.getFromPos() : clip.getToPos());
            result.rotation.set(t < 1f ? clip.getFromRot() : clip.getToRot());
            result.scale.set(t < 1f ? clip.getFromScale() : clip.getToScale());
        } else {
            // 线性或平滑插值
            if (interp == TimelineInterpolation.SMOOTH) {
                // Smoothstep
                t = t * t * (3f - 2f * t);
            }

            // 位置插值
            var fromPos = clip.getFromPos();
            var toPos = clip.getToPos();
            result.position.x = lerp(fromPos.x, toPos.x, t);
            result.position.y = lerp(fromPos.y, toPos.y, t);
            result.position.z = lerp(fromPos.z, toPos.z, t);

            // 旋转插值（角度插值，处理 360° 环绕）
            var fromRot = clip.getFromRot();
            var toRot = clip.getToRot();
            result.rotation.x = EntitySample.lerpAngle(fromRot.x, toRot.x, t);
            result.rotation.y = EntitySample.lerpAngle(fromRot.y, toRot.y, t);
            result.rotation.z = EntitySample.lerpAngle(fromRot.z, toRot.z, t);

            // 缩放插值
            var fromScale = clip.getFromScale();
            var toScale = clip.getToScale();
            result.scale.x = lerp(fromScale.x, toScale.x, t);
            result.scale.y = lerp(fromScale.y, toScale.y, t);
            result.scale.z = lerp(fromScale.z, toScale.z, t);
        }

        applyRootKeys(result, clip.getKeyframes(), time);

        // TODO: 如果 followPath 为 true 且 pathId 不为 null，使用路径系统
        // 这里先使用简单的 from/to 插值
    }

    /**
     * 查找时间点之前的关键帧
     */
    private EntityClipKeyframe findPrevKeyframe(List<EntityClipKeyframe> keyframes, float time) {
        EntityClipKeyframe prev = null;
        for (EntityClipKeyframe kf : keyframes) {
            if (kf.getTime() <= time) {
                if (prev == null || kf.getTime() > prev.getTime()) {
                    prev = kf;
                }
            }
        }
        return prev;
    }

    /**
     * 查找时间点之后的关键帧
     */
    private EntityClipKeyframe findNextKeyframe(List<EntityClipKeyframe> keyframes, float time) {
        EntityClipKeyframe next = null;
        for (EntityClipKeyframe kf : keyframes) {
            if (kf.getTime() > time) {
                if (next == null || kf.getTime() < next.getTime()) {
                    next = kf;
                }
            }
        }
        return next;
    }

    /**
     * 应用 Animation Clip（动画）。
     * 规则：last-wins（最后一个生效，按时间排序）
     *
     * @param result EntitySample
     * @param clips Animation Clips
     * @param timeSeconds 当前时间（秒）
     */
    private void applyAnimation(EntitySample result, List<EntityAnimationClip> clips, float timeSeconds,boolean emitEvents) {
        EntityAnimationClip active = null;

        // 找到最后一个（按开始时间排序）
        for (EntityAnimationClip clip : clips) {
            if (!clip.isMuted() && clip.hasAnimation()) {
                if (active == null || clip.compareTo(active) > 0) {
                    active = clip;
                }
            }
        }

        if (active == null) {
            return;
        }

        // 应用动画信息
        result.animationId = active.getAnimationId();
        result.animationIsPreset = true;
        result.animationLoop = active.isLoop();
        result.animationSpeed = active.getSpeed();
        result.animationBlendSettings = active.getBlendSettings();
        result.animationLocalTime = active.sourceTime(timeSeconds);
        result.animationBlendEnvelope = result.animationBlendSettings.envelopeAt(result.animationLocalTime,active.getSourceLength());

        if (!active.hasEvents()) return;
        if (resolveStateEvents) {
            AnimationEventClock.Projection stateClock = null;
            EntityActionEvent lastVisibility = null;
            float lastVisibilityTime = Float.NEGATIVE_INFINITY;
            for (var event : active.getEvents()) {
                if (event.getAction().type() != EntityActionClip.ActionType.SET_VISIBILITY) continue;
                if (stateClock == null)
                    stateClock = AnimationEventClock.projection(track, active, active.getStartTime(), timeSeconds);
                var at = stateClock.latest(event);
                if (at.isPresent() && at.get() > lastVisibilityTime) {
                    lastVisibilityTime = at.get();
                    lastVisibility = event.getAction();
                }
            }
            if (lastVisibility != null)
                result.visibility = Boolean.TRUE.equals(lastVisibility.params().get("visible")) ? 1 : 0;
        }

    }

    /**
     * 应用 State Clip（状态）。
     * 按时间顺序应用每个片段明确设置的字段。
     */
    private void applyState(EntitySample result, List<EntityStateClip> clips) {
        for (EntityStateClip clip : clips) {
            if (clip.getSneakingOverride() != null) result.sneaking = clip.getSneakingOverride();
            if (clip.getSprintingOverride() != null) result.sprinting = clip.getSprintingOverride();
            if (clip.getGlowingOverride() != null) result.glowing = clip.getGlowingOverride();
            if (clip.getInvulnerableOverride() != null) result.invulnerable = clip.getInvulnerableOverride();
            if (clip.getVisibilityOverride() != null) result.visibility = clip.getVisibilityOverride();
        }
    }

    /**
     * 应用 LookAt Clip（看向目标）。
     * 规则：叠加（强度最大）
     */
    private void applyLookAt(EntitySample result, EntityLookAtClip best, float timeSeconds) {
        if (best == null) {
            return;
        }

        result.lookAtEnabled = true;
        result.lookAtMode = best.getMode().name();
        result.lookAtPoint.set(best.getWorldPoint());
        result.lookAtEntityUuid = best.getTargetEntityUuid();
        // Authored strength × timeline envelope (fade in/out); 0/0 fades → legacy instant.
        float effective = best.effectiveStrengthAt(timeSeconds);
        result.lookAtStrength = Float.isFinite(effective) ? Math.clamp(effective, 0f, 1f) : 0f;
        result.gazeSettings=best.getGazeSettings();
    }

    /**
     * 应用 Despawn Clip（离场）。
     */
    // ==========================================================
    // 工具方法
    // ==========================================================

    /**
     * 线性插值
     */
    private float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    /**
     * 应用 Action Clip（行为事件）。
     * 规则：一次性触发（只在刚进入 Clip 时触发）
     */
    private void applyActions(EntitySample result, List<EntityActionClip> clips, float time) {
        if (!ActorEventSources.present(track,time)) { actionCache.clear(); return; }
        actionCache.retainActive(clips);
        for (EntityActionClip clip : clips) {
            if (actionCache.enter(clip)) {
                var event = new EntityActionEvent(clip.getActionType(), clip.getParams());
                result.actionEvents.add(event);
                result.actionOccurrences.add(new ActorEventSources.Occurrence(clip.getId().toString(),clip.getStartTime(),event));
            }
        }
    }

    /**
     * 应用 ActorAction Clip（动作语义）。
     * 规则：在时间 t，取 startTime ≤ t ≤ endTime 的 ActorActionClip 中，startTime 最大的那个
     *
     * @param result EntitySample
     * @param clips ActorAction Clips
     * @param timeSeconds 当前时间（秒）
     */
    private void sampleAction(EntitySample result, List<ActorActionClip> clips, float timeSeconds) {
        ActorActionClip active = null;

        for (ActorActionClip clip : clips) {
            if (clip.isMuted()) {
                continue;
            }

            if (timeSeconds >= clip.getStartTime() && timeSeconds <= clip.getEndTime()) {
                if (active == null || clip.compareTo(active) > 0) {
                    active = clip;
                }
            }
        }

        if (active != null) {
            result.actionExplicit = true;
            result.actionLocalTime = active.sourceTime(timeSeconds);
            result.action = active.getActionType();
            result.actionIntensity = active.getIntensity();
        }
    }

    /**
     * 应用 ActorAction Clip（动作语义）。
     * 这是对外的公共方法名，内部调用 sampleAction。
     */
    private void applyActorAction(EntitySample result, List<ActorActionClip> clips, float timeSeconds) {
        sampleAction(result, clips, timeSeconds);
    }

    /** A new performance starts with fresh pose history. Fully trimmed poses contribute nothing. */
    private void collectPoseHistory(EntitySpawnClip spawn) {
        for (var clip : track.getClips()) {
            if (!(clip instanceof ActorPoseClip pose) || pose.isMuted()) continue;
            float start = pose.getStartTime();
            if (spawn == null || (start >= spawn.getStartTime() && start <= spawn.getEndTime()
                    && track.findSpawnClipAt(start) == spawn)) actorPoseClips.add(pose);
        }
        if (spawn == null) return;
        for (var pose : spawn.getPoseIntervals()) {
            if (!pose.isMuted() && pose.getEndTime() > spawn.getStartTime()
                    && pose.getStartTime() < spawn.getEndTime()) actorPoseClips.add(pose);
        }
    }

    private void applyActorPose(EntitySample result, List<ActorPoseClip> clips, ActorPoseClip active, float timeSeconds) {
        if (active == null) {
            return;
        }

        ActorPoseClip previous = null;
        for (ActorPoseClip clip : clips) {
            if (clip != active && !clip.isMuted() && clip.getStartTime() < active.getStartTime()
                && (previous == null || clip.compareTo(previous) > 0)) {
                previous = clip;
            }
        }

        result.poseOverrideEnabled = true;
        result.poseOverrideBody = active.isOverrideBody();
        result.poseOverrideHead = active.isOverrideHead();
        result.poseOverrideArms = active.isOverrideArms();
        result.poseOverrideLegs = active.isOverrideLegs();
        float blend = 1f;
        if (previous != null) {
            float duration = active.getEndTime() - active.getStartTime();
            if (duration > 1.0e-5f) {
                blend = clamp01((timeSeconds - active.getStartTime()) / duration);
            }
        }

        result.poseBodyPitch = blend(previous != null && previous.isOverrideBody(), previous == null ? 0f : previous.getBodyPitch(), active.getBodyPitch(), blend);
        result.poseBodyYaw = blend(previous != null && previous.isOverrideBody(), previous == null ? 0f : previous.getBodyYaw(), active.getBodyYaw(), blend);
        result.poseBodyRoll = blend(previous != null && previous.isOverrideBody(), previous == null ? 0f : previous.getBodyRoll(), active.getBodyRoll(), blend);
        result.poseHeadPitch = blend(previous != null && previous.isOverrideHead(), previous == null ? 0f : previous.getHeadPitch(), active.getHeadPitch(), blend);
        result.poseHeadYaw = blend(previous != null && previous.isOverrideHead(), previous == null ? 0f : previous.getHeadYaw(), active.getHeadYaw(), blend);
        result.poseLeftArmPitch = blend(previous != null && previous.isOverrideArms(), previous == null ? 0f : previous.getLeftArmPitch(), active.getLeftArmPitch(), blend);
        result.poseLeftArmYaw = blend(previous != null && previous.isOverrideArms(), previous == null ? 0f : previous.getLeftArmYaw(), active.getLeftArmYaw(), blend);
        result.poseLeftArmRoll = blend(previous != null && previous.isOverrideArms(), previous == null ? 0f : previous.getLeftArmRoll(), active.getLeftArmRoll(), blend);
        result.poseRightArmPitch = blend(previous != null && previous.isOverrideArms(), previous == null ? 0f : previous.getRightArmPitch(), active.getRightArmPitch(), blend);
        result.poseRightArmYaw = blend(previous != null && previous.isOverrideArms(), previous == null ? 0f : previous.getRightArmYaw(), active.getRightArmYaw(), blend);
        result.poseRightArmRoll = blend(previous != null && previous.isOverrideArms(), previous == null ? 0f : previous.getRightArmRoll(), active.getRightArmRoll(), blend);
        result.poseLeftLegPitch = blend(previous != null && previous.isOverrideLegs(), previous == null ? 0f : previous.getLeftLegPitch(), active.getLeftLegPitch(), blend);
        result.poseRightLegPitch = blend(previous != null && previous.isOverrideLegs(), previous == null ? 0f : previous.getRightLegPitch(), active.getRightLegPitch(), blend);
    }

    private static float blend(boolean hasPreviousOverride, float previous, float current, float amount) {
        return hasPreviousOverride ? previous + (current - previous) * amount : current;
    }

    private static float clamp01(float value) {
        return Math.clamp(value, 0f, 1f);
    }

    private void applyCompletedActorRoute(EntitySample result, ActorRouteClip completed) {
        if (completed == null) return;
        applyActorRoute(result, completed, completed.getEndTime());
        result.routeClip = null;
        result.speed = 0f;
    }

    private void applyActorRoute(EntitySample result, ActorRouteClip active, float timeSeconds) {
        if (active == null) return;
        var perf = com.director.actor.runtime.ActorPerformanceMetrics.get();
        long pathT0 = perf.isEnabled() ? System.nanoTime() : 0L;
        try {
            applyActorRouteBody(result, active, timeSeconds);
        } finally {
            if (pathT0 != 0L) {
                perf.pathSampleCount.incrementAndGet();
                perf.pathSampleNanos.addAndGet(System.nanoTime() - pathT0);
            }
        }
    }

    private void applyActorRouteBody(EntitySample result, ActorRouteClip active, float timeSeconds) {

        result.routeClip = active;

        List<Vector3f> points = active.getWaypoints();
        if (points.size() == 1) {
            result.position.set(points.getFirst());
            return;
        }

        float sourceLength = Math.max(0.0001f, active.getSourceLength());
        float localTime = active.sourceTime(timeSeconds);
        float curveLength = ActorRouteSampler.lengthOf(active);
        boolean fit = active.getLoopMode() == ActorRouteClip.LoopMode.ONCE;
        float effectiveSpeed = fit ? curveLength / sourceLength : Math.max(0.05f, active.getSpeed());
        float routeDuration = fit ? sourceLength : computeRouteDuration(active);
        float duration = routeDuration > 0.0f ? routeDuration : sourceLength;
        float travelTime = resolveRouteTime(active, localTime, duration);
        var onceMotion = ActorRouteMotion.once(active, localTime);
        var turnMotion=active.hasEndpointTurns()?ActorRouteMotion.stopTurn(active,localTime):null;
        float distance = turnMotion!=null?turnMotion.curveDistance():fit ? onceMotion.distance() : travelTime * effectiveSpeed;

        ActorRouteSampler.RouteSample sample = ActorRouteSampler.sampleAtDistance(active,distance);
        result.position.set(sample.position());
        result.routeLocalTime = localTime;
        result.motionLocalTime = localTime;
        result.speed = curveLength <= 1e-6f || routeDuration <= 0f || (active.getLoopMode() == ActorRouteClip.LoopMode.ONCE
                && localTime >= routeDuration) ? 0f : fit ? onceMotion.speed() : effectiveSpeed;
        if(turnMotion!=null) result.speed=turnMotion.speed();
        Vector3f direction = turnMotion!=null?ActorRouteMotion.stopTurnFacing(active,turnMotion):
                active.isAlignRotationToRoute()?ActorRouteSampler.facingAtDistance(active,distance):sample.direction();
        if (turnMotion==null && active.getLoopMode() == ActorRouteClip.LoopMode.PING_PONG && duration > 0f
                && localTime % (2f * duration) >= duration) direction.negate();
        if (active.isAlignRotationToRoute() && curveLength > 1.0e-6f && direction.lengthSquared() > 1.0e-6f) {
            applyRouteFacing(result, direction);
            float turn=Math.min(active.getEntryTurnSeconds(),sourceLength);
            if (turn>0 && localTime<turn) {
                float t=Math.clamp(localTime/turn,0f,1f);
                result.rotation.x=EntitySample.lerpAngle(active.getEntryYaw(),result.rotation.x,t*t*(3-2*t));
            }
        }
    }

    /**
     * Humanoid / villager ground locomotion stays upright (yaw from XZ only).
     * Quadruped / custom / unknown keep full 3D tangent pitch for flight-style paths.
     * Pitch capability is preserved — not deleted — for non-upright families.
     */
    private void applyRouteFacing(EntitySample result, Vector3f direction) {
        result.rotation.x = (float) Math.toDegrees(Math.atan2(-direction.x, direction.z));
        if (preferUprightRouteFacing()) {
            result.rotation.y = 0f;
            return;
        }
        double horizontal = Math.sqrt(direction.x * direction.x + direction.z * direction.z);
        result.rotation.y = (float) Math.toDegrees(Math.atan2(-direction.y, horizontal));
    }

    private boolean preferUprightRouteFacing() {
        if (track == null || track.getActorRef() == null) return true;
        var actor = com.director.actor.ActorRegistryManager.getInstance()
                .getActor(track.getActorRef().getActorId()).orElse(null);
        if (actor == null) return true;
        var family = com.director.actor.rig.ActorRigCompatibility.family(actor.getType());
        return family == com.director.actor.rig.ActorRigCompatibility.Family.HUMANOID
                || family == com.director.actor.rig.ActorRigCompatibility.Family.VILLAGER;
    }

    private void applyActorRelation(EntitySample result, List<ActorRelationClip> clips, float timeSeconds) {
        ActorRelationClip active = null;
        for (ActorRelationClip clip : clips) {
            if (clip.isMuted()) {
                continue;
            }
            if (timeSeconds >= clip.getStartTime() && timeSeconds <= clip.getEndTime()) {
                if (active == null || clip.compareTo(active) > 0) {
                    active = clip;
                }
            }
        }
        if (active == null || active.getTargetActorId() == null) {
            return;
        }

        result.relationEnabled = true;
        result.relationType = active.getRelationType().name();
        result.relationTargetActorId = active.getTargetActorId();
        result.relationDistance = active.getDistance();
        result.relationAngle = active.getAngle();
        result.relationAngularSpeed = active.getAngularSpeed();
        result.relationLocalTime = active.sourceTime(timeSeconds);
        result.relationHeightOffset = active.getHeightOffset();
        result.relationMaintainLookAt = active.isMaintainLookAt();
        result.relationFacingOffset = active.getFacingYawOffset();
        result.relationLookAtHeightFactor = active.getLookAtPart().eyeHeightFactor();
    }

    private float computeRouteDuration(ActorRouteClip clip) {
        float distance = ActorRouteSampler.lengthOf(clip);
        return distance / Math.max(0.05f, clip.getSpeed());
    }

    private float resolveRouteTime(ActorRouteClip clip, float localTime, float duration) {
        if (duration <= 0.0f) {
            return 0.0f;
        }
        return switch (clip.getLoopMode()) {
            case ONCE -> Math.min(localTime, duration);
            case LOOP -> localTime % duration;
            case PING_PONG -> {
                float cycle = duration * 2.0f;
                float t = localTime % cycle;
                yield t <= duration ? t : cycle - t;
            }
        };
    }

    /** Derivative of the selected transform segment; never samples events or previous frames. */
    private float transformSpeed(EntityTransformClip clip, float time) {
        var keys = clip.getKeyframes().stream().filter(k -> k.hasChannel(EntityClipKeyframe.POSITION)).toList();
        if (!keys.isEmpty()) {
            var previous = findPrevKeyframe(keys, time);
            var next = findNextKeyframe(keys, time);
            if (previous == null || next == null) return 0f;
            return segmentSpeed(previous.getPosition(), next.getPosition(), previous.getTime(),
                    next.getTime(), time, previous.getInterpolation());
        }
        return segmentSpeed(clip.getFromPos(), clip.getToPos(), clip.getStartTime(),
                clip.getEndTime(), time, clip.getInterpolation());
    }

    private float segmentSpeed(Vector3f from, Vector3f to, float start, float end,
                               float time, TimelineInterpolation interpolation) {
        if (end <= start || time < start || time >= end || interpolation == TimelineInterpolation.STEP) return 0f;
        float t = (time - start) / (end - start);
        float derivative = interpolation == TimelineInterpolation.SMOOTH ? 6f * t * (1f - t) : 1f;
        return from.distance(to) / (end - start) * derivative;
    }

    /**
     * 自动动作推断（仅在未显式指定 ActorActionClip 时生效）。
     *
     * <p>优先级规则：
     * <ol>
     *   <li>ActorActionClip（导演显式指定）→ 完全尊重，不自动推断</li>
     *   <li>位移速度自动推断（WALK / RUN）</li>
     *   <li>默认 IDLE</li>
     * </ol>
     *
     * @param result 采样结果
     */
    public static void resolveAutoAction(EntitySample result) {
        // 1️⃣ 如果导演明确指定了 ActionClip，完全尊重，不自动推断
        if (result.actionExplicit) {
            return;
        }

        // 2️⃣ 否则根据速度判断
        float v = result.speed;

        if (v >= RUN_THRESHOLD) {
            // 跑步
            result.action = ActorActionType.RUN;
            // 强度：基于速度超过阈值的程度
            float excess = v - RUN_THRESHOLD;
            result.actionIntensity = clamp(
                    (excess / RUN_THRESHOLD) * 0.5f + 0.5f, // 0.5 ~ 1.0
                    0.5f,
                    1.0f
            );
        } else if (v >= WALK_THRESHOLD) {
            // 行走
            result.action = ActorActionType.WALK;
            // 强度：基于速度在 WALK 和 RUN 之间的比例
            float ratio = (v - WALK_THRESHOLD) / (RUN_THRESHOLD - WALK_THRESHOLD);
            result.actionIntensity = clamp(
                    ratio * 0.5f + 0.3f, // 0.3 ~ 0.8
                    0.3f,
                    0.8f
            );
        } else {
            // 静止
            result.action = ActorActionType.IDLE;
            result.actionIntensity = 1.0f;
        }
    }

    /**
     * 限制值在指定范围内。
     */
    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    /**
     * 清除 Action 触发缓存（用于重置/跳转时间）。
     */
    public void clearActionCache() {
        actionCache.clear();
        lastEventSample = Float.NaN;
        lastPlaybackSample = Float.NaN;
    }

    /**
     * 清除 AnimationEvent 触发缓存（用于重置/跳转时间）。
     */
    public void clearAnimationEventCache() {
        lastEventSample = Float.NaN;
        lastPlaybackSample = Float.NaN;
    }

    /**
     * 清除所有触发缓存（用于重置/跳转时间）。
     */
    public void clearAllCaches() {
        actionCache.clear();
        lastEventSample = Float.NaN;
        lastPlaybackSample = Float.NaN;
    }

    /**
     * 检查是否为空。
     *
     * @return 如果轨道为空或没有 clips 则返回 true
     */
    public boolean isEmpty() {
        return track == null || !track.hasClips();
    }

    /**
     * 获取所有 clips（用于调试）。
     *
     * @return clips 列表
     */
    public List<EntityClip> getClips() {
        if (track == null) {
            return Collections.emptyList();
        }
        return track.getClips();
    }
}

