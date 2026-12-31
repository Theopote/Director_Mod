package com.director.timeline.model.entity;

import com.director.actor.ActorRef;

import java.util.*;

/**
 * ActorTrack v1.0
 *
 * <p>一个"演员"（Actor）轨道。
 *
 * <p>设计理念：
 * <ul>
 *   <li>轨道级：演员是谁、如何绑定、轨道显示信息</li>
 *   <li>片段级：表演段落 EntityClip 列表</li>
 * </ul>
 *
 * <p>核心原则：
 * <ul>
 *   <li>Timeline 永远不直接持有 Actor，只持有 ActorRef</li>
 *   <li>Actor 由 ActorRegistry 管理（Project 层）</li>
 *   <li>ActorTrack 通过 ActorRef 引用 Actor</li>
 * </ul>
 *
 * <p>与 {@link com.director.timeline.model.TimelineTrack} 的关系：
 * <ul>
 *   <li>ActorTrack 是独立的演员轨道数据结构</li>
 *   <li>可以与 TimelineTrack 并存，用于不同的使用场景</li>
 *   <li>未来可以让 TimelineTrack (type=ACTOR) 的 payload 是 ActorTrack</li>
 * </ul>
 *
 * <p>使用方式：
 * <ul>
 *   <li>作为独立数据结构，先把 UI / 序列化 / 编辑跑通</li>
 *   <li>未来集成到 TimelineTrack 系统中</li>
 * </ul>
 *
 * @author Director Team
 * @version 1.0
 */
public class ActorTrack {

    /** Actor 引用（Timeline 只持有 ActorRef，不直接持有 Actor） */
    private ActorRef actorRef;

    /** UI 显示名：主角 Steve / 守卫A（如果 actorRef 为 null 时使用） */
    private String displayName = "Actor";

    /** 绑定信息：生成/绑定已有 */
    private EntityBinding binding = new EntityBinding();

    /** 轨道开关 */
    private boolean enabled = true;

    /** 演员片段默认色（ImGui ABGR：柔和靛紫色 rgba(116, 92, 168, 235)，与橙黄色选中高亮清晰区分） */
    public static final int DEFAULT_CLIP_COLOR_ABGR = 0xEBA85C74;

    /** 轨道颜色（可选，UI 用） */
    private int colorRgba = DEFAULT_CLIP_COLOR_ABGR;

    /** 是否强制贴合实体方块表面移动（自动穿过花草等无碰撞装饰，不飘空不钻地）。 */
    private boolean surfaceFollow = false;

    /** Identity is stable while clip start times are editable. */
    private final Map<UUID,EntityClip> clips = new LinkedHashMap<>();
    private List<EntityClip> sortedClips = List.of();
    private boolean orderDirty;
    private long samplingRevision;
    private static long globalSamplingRevision;

    public long samplingRevision() { return samplingRevision; }
    /** Any actor clip edit. Committed poses bake other actors' relations, so they watch this too. */
    public static long globalSamplingRevision() { return globalSamplingRevision; }
    void bumpSamplingRevision() { samplingRevision++; globalSamplingRevision++; }

    void clipTimingChanged(EntityClip clip) {
        if(clips.get(clip.getId())==clip) orderDirty=true;
    }

    /**
     * 默认构造函数
     */
    public ActorTrack() {
    }

    /**
     * 构造函数（带显示名称）
     *
     * @param displayName 显示名称
     */
    public ActorTrack(String displayName) {
        this.displayName = (com.director.util.DisplayNames.clean(displayName) == null || com.director.util.DisplayNames.clean(displayName).isBlank()) ? "Actor" : com.director.util.DisplayNames.clean(displayName);
    }

    // ========== 基础属性 ==========

    public boolean isSurfaceFollow() {
        return surfaceFollow;
    }

    public void setSurfaceFollow(boolean surfaceFollow) {
        if (this.surfaceFollow != surfaceFollow) {
            this.surfaceFollow = surfaceFollow;
            bumpSamplingRevision();
        }
    }

    /**
     * 获取 Actor 引用
     *
     * @return ActorRef，如果未设置则返回 null
     */
    public ActorRef getActorRef() {
        return actorRef;
    }

    /**
     * 设置 Actor 引用
     *
     * @param actorRef ActorRef
     */
    public void setActorRef(ActorRef actorRef) {
        this.actorRef = actorRef;
        bumpSamplingRevision();
    }

    /**
     * 获取演员ID（从 ActorRef 获取，如果 ActorRef 为 null 则返回 null）
     *
     * @return 演员ID
     */
    public UUID getActorId() {
        return actorRef != null ? actorRef.getActorId() : null;
    }

    /**
     * 获取显示名称
     *
     * @return 显示名称
     */
    public String getDisplayName() {
        return displayName;
    }

    /**
     * 设置显示名称
     *
     * @param displayName 显示名称
     */
    public void setDisplayName(String displayName) {
        this.displayName = (com.director.util.DisplayNames.clean(displayName) == null || com.director.util.DisplayNames.clean(displayName).isBlank()) ? "Actor" : com.director.util.DisplayNames.clean(displayName);
    }

    /**
     * 获取绑定信息
     *
     * @return 绑定信息
     */
    public EntityBinding getBinding() {
        return binding;
    }

    /**
     * 设置绑定信息
     *
     * @param binding 绑定信息
     */
    public void setBinding(EntityBinding binding) {
        this.binding = (binding == null) ? new EntityBinding() : binding;
    }

    /**
     * 检查是否启用
     *
     * @return 如果启用则返回 true
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * 设置是否启用
     *
     * @param enabled 是否启用
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        bumpSamplingRevision();
    }

    /**
     * 获取轨道颜色
     *
     * @return 颜色（RGBA）
     */
    public int getColorRgba() {
        return colorRgba;
    }

    /**
     * 设置轨道颜色
     *
     * @param colorRgba 颜色（RGBA）
     */
    public void setColorRgba(int colorRgba) {
        this.colorRgba = colorRgba;
    }

    // ========== Clip 管理 ==========

    /**
     * 获取所有片段（按时间排序）
     *
     * @return 缓存的不可修改成员快照；片段对象仍可编辑，时间改变后下次读取重新排序
     */
    public List<EntityClip> getClips() {
        if(orderDirty) {
            var sorted=new ArrayList<>(clips.values());
            sorted.sort(Comparator.naturalOrder());
            sortedClips=List.copyOf(sorted);
            orderDirty=false;
        }
        return sortedClips;
    }

    /**
     * 添加片段
     *
     * @param clip 片段
     */
    public void addClip(EntityClip clip) {
        if (clip != null && clips.putIfAbsent(clip.getId(),clip)==null) {
            clip.attachTrack(this);
            orderDirty=true;
            bumpSamplingRevision();
        }
    }

    /**
     * 移除片段
     *
     * @param clipId 片段ID
     * @return 如果成功移除则返回 true
     */
    public boolean removeClip(UUID clipId) {
        if (clipId == null) {
            return false;
        }
        EntityClip target=clips.remove(clipId);
        if(target==null) return false;
        target.detachTrack(this);
        orderDirty=true;
        bumpSamplingRevision();
        return true;
    }

    /**
     * 清空所有片段
     */
    public void clearClips() {
        if(!clips.isEmpty()) bumpSamplingRevision();
        for(var clip:clips.values()) clip.detachTrack(this);
        clips.clear();
        sortedClips=List.of();
        orderDirty=false;
    }

    /**
     * 查找片段
     *
     * @param clipId 片段ID
     * @return 片段，如果未找到则返回 empty
     */
    public Optional<EntityClip> findClip(UUID clipId) {
        if (clipId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(clips.get(clipId));
    }

    /**
     * 找到 timeSeconds 覆盖到的 clip（可能有多个；比如 Action 与 Transform 重叠）
     *
     * @param timeSeconds 时间（秒）
     * @return 覆盖该时间的片段列表
     */
    public List<EntityClip> findClipsAt(float timeSeconds) {
        if (clips.isEmpty()) {
            return List.of();
        }
        List<EntityClip> out = new ArrayList<>();
        for (EntityClip c : getClips()) {
            // Sorted starts allow skipping future clips; earlier long clips still need inspection.
            if(c.getStartTime()>timeSeconds) break;
            if (timeSeconds >= c.getStartTime() && timeSeconds <= c.getEndTime()) {
                out.add(c);
            }
        }
        return out;
    }

    /**
     * 检查是否有片段
     *
     * @return 如果有片段则返回 true
     */
    public boolean hasClips() {
        return !clips.isEmpty();
    }

    /**
     * 获取片段数量
     *
     * @return 片段数量
     */
    public int getClipCount() {
        return clips.size();
    }

    /**
     * 添加默认的 SpawnClip（在当前时间点）
     * <p>这是一个便利方法，用于快速创建演员的入场片段
     *
     * @param time 时间（秒）
     */
    public boolean isPresentAt(float time) {
        if (!enabled) return false;
        EntitySpawnClip spawn = findSpawnClipAt(time);
        return spawn != null && !hasCompletedDespawn(time, spawn, EntityDespawnClip.DespawnMode.REMOVE);
    }

    /** Select the last covering, unmuted spawn in the track's start-time and ID order. */
    @org.jetbrains.annotations.Nullable
    public EntitySpawnClip findSpawnClipAt(float time) {
        if (!Float.isFinite(time)) return null;
        EntitySpawnClip active=null;
        for(var clip:getClips()) {
            if(clip.getStartTime()>time) break;
            if(clip instanceof EntitySpawnClip spawn && !spawn.isMuted() && time<=spawn.getEndTime()) active=spawn;
        }
        return active;
    }

    public ActorPoseClip findPoseClipAt(float time) {
        ActorPoseClip best = null;
        for (var clip : getClips()) {
            if (clip instanceof ActorPoseClip pose) best = preferredPose(best, pose, time);
        }
        var spawn = findSpawnClipAt(time);
        if (spawn != null && isPresentAt(time)) {
            for (var pose : spawn.getPoseIntervals()) best = preferredPose(best, pose, time);
        }
        return best;
    }

    static ActorPoseClip preferredPose(ActorPoseClip best, ActorPoseClip candidate, float time) {
        return !candidate.isMuted() && time >= candidate.getStartTime() && time <= candidate.getEndTime()
                && (best == null || candidate.compareTo(best) > 0) ? candidate : best;
    }

    public boolean hasActionOverlap(EntitySpawnClip spawn, EntityClip excluded, float start, float end) {
        for (var clip : getClips()) {
            if (clip instanceof ActorActionClip action && action != excluded && overlapsAction(action, start, end))
                return true;
            if (spawn == null && clip instanceof EntitySpawnClip owner && !owner.isMuted()
                    && owner.getActionIntervals().stream().anyMatch(action -> action != excluded && overlapsAction(action,
                            Math.max(start, owner.getStartTime()), Math.min(end, owner.getEndTime())))) return true;
        }
        return spawn != null && spawn.getActionIntervals().stream()
                .anyMatch(action -> action != excluded && overlapsAction(action, start, end));
    }

    private static boolean overlapsAction(ActorActionClip action, float start, float end) {
        return !action.isMuted() && start < end && action.getEndTime() > start && action.getStartTime() < end;
    }

    public EntityLookAtClip findLookAtClipAt(float time) {
        EntityLookAtClip best = null;
        for (var clip : getClips()) {
            if (clip instanceof EntityLookAtClip target) best = preferredLookTarget(best, target, time);
        }
        var spawn = findSpawnClipAt(time);
        if (spawn != null && !hasCompletedDespawn(time, spawn, EntityDespawnClip.DespawnMode.REMOVE)) {
            var owned = spawn.findLookTargetAt(time);
            if (owned != null) best = preferredLookTarget(best, owned, time);
        }
        return best;
    }

    static EntityLookAtClip preferredLookTarget(EntityLookAtClip best, EntityLookAtClip candidate, float time) {
        if (candidate.isMuted() || !(time >= candidate.getStartTime() && time <= candidate.getEndTime())) return best;
        if (best == null || candidate.getStrength() > best.getStrength()
                || (candidate.getStrength() == best.getStrength() && candidate.compareTo(best) > 0)) return candidate;
        return best;
    }

    /** Select the last covering route that can actually supply a position. */
    @org.jetbrains.annotations.Nullable
    public ActorRouteClip findRouteClipAt(float time) {
        if (!Float.isFinite(time)) return null;
        ActorRouteClip active = null;
        for (var clip : getClips()) {
            if (clip.getStartTime() > time) break;
            if (clip instanceof ActorRouteClip route && !route.isMuted()
                    && time <= route.getEndTime() && !route.getWaypoints().isEmpty()) active = route;
        }
        return active;
    }

    /**
     * 查找同一出场片段内最近刚结束的路径片段：路径比演员出场片段短时，
     * 路径结束后演员应停留在终点站立，而不是闪回初始出生坐标导致从画面中消失。
     */
    @org.jetbrains.annotations.Nullable
    public ActorRouteClip findLastCompletedRouteClipInSpawn(float time, EntitySpawnClip spawn) {
        return findLastCompletedRouteClipInSpawn(time,spawn,Set.of());
    }

    public ActorRouteClip findLastCompletedRouteClipInSpawn(float time,EntitySpawnClip spawn,Set<EntityClip> excluded) {
        if (!Float.isFinite(time) || spawn == null) return null;
        ActorRouteClip latest = null;
        for (var clip : getClips()) {
            if (clip.getStartTime() > time) break;
            if (clip instanceof ActorRouteClip route && !route.isMuted() && !excluded.contains(route)
                    && !route.getWaypoints().isEmpty()
                    && route.getEndTime() < time
                    && route.getEndTime() >= spawn.getStartTime()
                    && route.getStartTime() <= spawn.getEndTime()) {
                if (latest == null || route.getEndTime() >= latest.getEndTime()) {
                    latest = route;
                }
            }
        }
        return latest;
    }

    /** A completed departure applies to the active spawn until another spawn takes over. */
    public boolean hasCompletedDespawn(float time, EntitySpawnClip spawn, EntityDespawnClip.DespawnMode mode) {
        for(var clip:getClips()) {
            if(clip.getStartTime()>time) break;
            if(clip instanceof EntityDespawnClip despawn && !despawn.isMuted()
                    && despawn.getMode()==mode && despawn.getStartTime()>=spawn.getStartTime()
                    && time>=despawn.getEndTime()) return true;
        }
        return false;
    }

    public void addDefaultSpawnClip(float time) {
        EntitySpawnClip clip = new EntitySpawnClip(
                "Spawn",
                time,
                time + EntitySpawnClip.DEFAULT_DURATION_SECONDS
        );
        // 默认位置在原点（0, 0, 0），导演可以在属性面板中调整
        clip.setPosition(0f, 0f, 0f);
        clip.setYawDeg(0f);
        clip.setPitchDeg(0f);
        clip.setVisibleOnSpawn(true);
        addClip(clip);
    }

    /**
     * 获取所有 ActorActionClip（用于涂抹式编辑）
     *
     * @return ActorActionClip 列表（按时间排序）
     */
    public List<ActorActionClip> getActionClips() {
        List<ActorActionClip> result = new ArrayList<>();
        for (EntityClip clip : getClips()) {
            if (clip instanceof ActorActionClip actionClip) {
                result.add(actionClip);
            }
        }
        return result;
    }

    /**
     * 替换 ActionClips（用于涂抹式编辑）
     * <p>移除所有现有的 ActorActionClip，然后添加新的
     *
     * @param newClips 新的 ActionClips 列表
     */
    public void replaceActionClips(List<ActorActionClip> newClips) {
        // 移除所有现有的 ActorActionClip
        for(var clip:getActionClips()) removeClip(clip.getId());

        // 添加新的 ActionClips
        for (ActorActionClip clip : newClips) {
            if (clip != null) {
                addClip(clip);
            }
        }
    }
}

