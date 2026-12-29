package com.director.ui.actor.selection;

import com.director.core.DirectorServices;
import com.director.actor.Actor;
import com.director.ui.actor.gizmo.ActorGizmoController;
import com.director.ui.selection.SelectionManager;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;

/**
 * ActorSelectionHub v2.0
 *
 * <p>统一的"演员选中"和"演员放置"入口。
 *
 * <p>任何地方（世界点击 / UI 点击 / 脚本）只要想选中一个 Actor：
 *     → 调用 ActorSelectionHub.selectActor(actorId)
 *
 * <p>任何地方想放置一个 Actor：
 *     → 调用 ActorSelectionHub.beginPlace(actor)
 *
 * <p>它会负责：
 * <ol>
 *   <li>在 Timeline 中找到对应的 ActorTrack</li>
 *   <li>选中该 Track（TimelineInteractionHandler）</li>
 *   <li>同步到 SelectionManager（属性面板 / 其他 UI）</li>
 *   <li>通知 Gizmo 目标更新（ActorGizmoController）</li>
 * </ol>
 *
 * <p>⚠️ 重要原则：
 * <ul>
 *   <li>ActorSelectionHub 只描述"意图"，不执行任何操作</li>
 *   <li>它只是把一次 selection/placement 行为广播到各系统</li>
 *   <li>严格遵守方案 C：Timeline 只通过 ActorRef 认识 Actor</li>
 * </ul>
 *
 * @author Director Team
 * @version 2.0
 */
public final class ActorSelectionHub {

    private static final Logger LOGGER = LoggerFactory.getLogger(ActorSelectionHub.class);

    /** 当前选中的 Actor ID（只读，供 Visualizer 使用） */
    private static UUID currentActorId = null;

    /** 放置模式状态 */
    private static ActorSelectionMode mode = ActorSelectionMode.NONE;

    /** 等待放置的 Actor（放置模式时） */
    private static Actor pendingActor = null;

    /**
     * Actor 选择模式
     */
    public enum ActorSelectionMode {
        /** 无选择 */
        NONE,
        /** 选择模式（点击世界中的 Actor） */
        SELECT,
        /** 放置模式（在世界中放置新 Actor） */
        PLACE
    }

    private ActorSelectionHub() {
        // 静态工具类
    }

    // =========================================================
    // Public API
    // =========================================================

    /**
     * 选中一个 Actor（唯一入口）
     * <p>把一次"选中 actorId"的动作扩散到全系统
     *
     * @param actorId Actor ID
     */
    public static void selectActor(UUID actorId) {
        if (actorId == null) {
            clearSelection();
            return;
        }

        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) {
            LOGGER.warn("[ActorSelectionHub] TimelineModel 未初始化，无法选中 Actor");
            clearSelection();
            return;
        }

        var actor=com.director.actor.ActorRegistryManager.getInstance().getActor(actorId).orElse(null);
        if(!com.director.actor.ActorCapabilities.of(actor).selectable()) { clearSelection(); return; }
        if(!java.util.Objects.equals(currentActorId,actorId))
            com.director.ui.actor.pose.ActorAnimationEditingLifecycle.cancelTransientWork();
        TimelineTrack track=ActorSelectionTarget.resolve(model,actorId);
        if(track==null) model.clearSelection();
        else {
            // Preserve an explicit reference when selecting a bone on the same actor.
            var clip=model.getSelectedClip();
            if(clip==null || clip.getParentTrack()!=track) model.selectItem(track,false);
        }

        // ⭐ 明确清除方块选区（Actor 选择不应该有方块选区）
        // 必须在 SelectionManager.selectActor() 之前清除，避免干扰
        try {
            DirectorServices.get().selection().clearSelection();
        } catch (Exception e) {
            LOGGER.debug("[ActorSelectionHub] 清除方块选区失败: {}", e.getMessage());
        }

        // 3️⃣ SelectionManager：明确设置为 ACTOR 类型
        SelectionManager selectionManager = DirectorServices.get().uiSelection();
        // ⭐ 关键：使用 selectActor() 明确设置 SelectionType.ACTOR
        selectionManager.selectActor(actorId);

        // 4️⃣ Gizmo：设置目标 Actor
        ActorGizmoController gizmoController = ActorGizmoController.getInstance();
        com.director.ui.actor.lookat.ActorLookAtGizmoController lookAtController =
                com.director.ui.actor.lookat.ActorLookAtGizmoController.getInstance();
        com.director.ui.actor.pose.ActorBoneSelectionController boneSelection =
                com.director.ui.actor.pose.ActorBoneSelectionController.getInstance();
        if (track==null || !com.director.actor.ActorCapabilities.of(actor).editableBones()) {
            boneSelection.deactivate();
        }
        if (track==null) {
            gizmoController.clearTarget();
            lookAtController.clearTarget();
        } else if (boneSelection.isActive()) {
            boneSelection.synchronizeActor(actorId);
            gizmoController.clearTarget();
            lookAtController.clearTarget();
        } else if (com.director.ui.tools.ToolRegistry.isActorTransformGizmoToolId(
                com.director.ui.tools.ToolRegistry.get().getActiveNonSelectionToolId())
                || com.director.ui.tools.ToolRegistry.SCENE_SELECT_TOOL_ID.equals(
                com.director.ui.tools.ToolRegistry.get().getActiveNonSelectionToolId())) {
            gizmoController.setTargetActor(actorId);
            lookAtController.setTargetActor(actorId);
        } else {
            gizmoController.clearTarget();
            lookAtController.clearTarget();
        }

        // 6️⃣ 更新当前选中的 Actor ID（供 Visualizer 使用）
        currentActorId = actorId;

        LOGGER.debug("[ActorSelectionHub] 已选中 Actor: {} (Track: {})", actorId, track==null ? "unbound or ambiguous" : track.getName());
    }
    /** Selects the whole actor while staying in the active tool and highlights its active timeline clip. */
    public static void selectWholeActorInCurrentTool(UUID actorId) {
        if (actorId == null) return;
        com.director.ui.actor.pose.ActorAnimationEditingLifecycle.cancelTransientWork();
        com.director.ui.actor.pose.ActorBoneSelectionController.getInstance().deactivate();
        com.director.ui.actor.pose.ActorKeyframeSelection.getInstance().clear();
        com.director.ui.timeline.render.ActorRootKeyPropertyUI.leave();
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        var track = ActorSelectionTarget.resolve(model, actorId);
        if (model != null && track != null) {
            com.director.timeline.model.TimelineClip highlightClip = null;
            float now = model.getCurrentTime();
            for (var c : track.getClips()) {
                if (c instanceof com.director.timeline.model.entity.EntityTimelineClip etc
                        && etc.getEntityClip() instanceof com.director.timeline.model.entity.EntitySpawnClip) {
                    if (highlightClip == null) highlightClip = c;
                    if (now >= c.getStartTime() && now <= c.getEndTime()) {
                        highlightClip = c;
                        break;
                    }
                }
            }
            model.selectItem(highlightClip != null ? highlightClip : track, false);
        }
        selectActor(actorId);
    }

    /** World clicks select the whole actor; bone selection deliberately uses selectActor instead. */
    public static void selectWholeActor(UUID actorId) {
        com.director.ui.actor.pose.ActorAnimationEditingLifecycle.cancelTransientWork();
        com.director.ui.actor.pose.ActorBoneSelectionController.getInstance().deactivate();
        com.director.ui.actor.pose.ActorKeyframeSelection.getInstance().clear();
        com.director.ui.timeline.render.ActorRootKeyPropertyUI.leave();
        var model=DirectorServices.get().containerTimeline().getTimelineModel();
        var track=ActorSelectionTarget.resolve(model,actorId);
        if(model!=null && track!=null) model.selectItem(track,false);
        var tools=com.director.ui.tools.ToolRegistry.get();tools.initializeIfNeeded();
        tools.activate(com.director.ui.tools.ToolRegistry.ACTOR_SELECT_TOOL_ID);
        selectActor(actorId);
    }

    /**
     * 获取当前选中的 Actor ID（只读）
     * <p>供 Visualizer 等只读组件使用
     *
     */
    public static void selectBone(UUID actorId, String boneId, boolean additive) {
        com.director.ui.actor.pose.ActorBonePropertiesPanel.cancelNumericDraft();
        if (actorId == null || boneId == null) return;
        var actor=com.director.actor.ActorRegistryManager.getInstance().getActor(actorId).orElse(null);
        if(!com.director.actor.ActorCapabilities.of(actor).editableBones()) return;
        var selection = com.director.ui.actor.pose.ActorBoneSelectionController.getInstance();
        com.director.ui.actor.pose.ActorBoneGizmoController.getInstance().deactivate();
        selectActor(actorId);
        if (!actorId.equals(currentActorId)) return;
        var tools = com.director.ui.tools.ToolRegistry.get();
        tools.initializeIfNeeded();
        if (!com.director.ui.tools.ToolRegistry.ACTOR_POSE_TOOL_ID.equals(tools.getActiveNonSelectionToolId()))
            tools.activate(com.director.ui.tools.ToolRegistry.ACTOR_POSE_TOOL_ID);
        if (!selection.isActive()) selection.activate(actorId);
        else selection.synchronizeActor(actorId);
        selection.selectBone(boneId, additive);
    }

    public static UUID getSelectedActorId() {
        return currentActorId;
    }

    /**
     * 清空当前 Actor / Track selection
     * <p>（比如点到空白区域）
     */
    public static void clearSelection() {
        cancelPlace();
        com.director.ui.actor.pose.ActorAnimationEditingLifecycle.cancelTransientWork();
        clearIdentitySelectionPreservingPlace();
    }

    /**
     * Clears actor identity / gizmo / bone selection without cancelling PLACE mode.
     * Used by {@link #clearSelection()} after {@link #cancelPlace()}.
     */
    public static void clearIdentitySelectionPreservingPlace() {
        com.director.ui.actor.pose.ActorKeyframeSelection.getInstance().clear();
        com.director.ui.actor.pose.ActorBonePropertiesPanel.cancelNumericDraft();
        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model != null) {
            model.clearSelection();
        }

        SelectionManager selectionManager = DirectorServices.get().uiSelection();
        selectionManager.clearSelection();

        try {
            DirectorServices.get().selection().clearSelection();
        } catch (Exception e) {
            LOGGER.debug("[ActorSelectionHub] 清除方块选区失败（可能不在客户端）: {}", e.getMessage());
        }

        ActorGizmoController.getInstance().clearTarget();
        com.director.ui.actor.lookat.ActorLookAtGizmoController.getInstance().clearTarget();
        com.director.ui.actor.pose.ActorBoneSelectionController.getInstance().deactivate();
        com.director.ui.actor.lookat.ActorLookAtSelectionContext.setActiveLookAtClip(null);
        currentActorId = null;
        LOGGER.debug("[ActorSelectionHub] 已清除 Actor 身份选择（保留 PLACE）");
    }

    /**
     * Drop Hub/SM identity for {@code actorId} only. Does not cancel PLACE for another pending actor,
     * does not clear unrelated timeline/block selection, and does not deactivate bone/gizmo owned by others.
     */
    public static void dropSelectedActorIf(UUID actorId) {
        if (actorId == null || !actorId.equals(currentActorId)) return;
        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model != null) {
            // Precise multi-select: drop only items owned by this actor; keep B/camera/light/etc.
            // Use clip/track payload identity — deleted tracks may already be off the model.
            dropTimelineSelectionOwnedBy(model, actorId);
        }
        SelectionManager sm = DirectorServices.get().uiSelection();
        if (actorId.equals(sm.getSelectedActorId())) sm.clearSelection();
        // Do not clear Minecraft block selection — unrelated to actor identity.
        ActorGizmoController gizmo = ActorGizmoController.getInstance();
        if (actorId.equals(gizmo.getTargetActorId())) gizmo.clearTarget();
        var lookAt = com.director.ui.actor.lookat.ActorLookAtGizmoController.getInstance();
        if (actorId.equals(lookAt.getTargetActorId())) lookAt.clearTarget();
        var boneSel = com.director.ui.actor.pose.ActorBoneSelectionController.getInstance();
        if (actorId.equals(boneSel.getActorId())) boneSel.deactivate();
        currentActorId = null;
    }

    /** Remove timeline selection items belonging to {@code actorId}; leave all others. */
    public static void dropTimelineSelectionOwnedBy(TimelineModel model, UUID actorId) {
        if (model == null || actorId == null) return;
        var before = model.getSelectedItems();
        if (before.isEmpty()) return;
        java.util.List<Object> keep = new java.util.ArrayList<>();
        boolean removed = false;
        for (Object item : before) {
            if (selectionItemOwnedByActor(item, actorId)) removed = true;
            else keep.add(item);
        }
        if (!removed) return;
        model.clearSelection();
        for (Object item : keep) model.selectItem(item, true);
    }

    static boolean selectionItemOwnedByActor(Object item, UUID actorId) {
        TimelineTrack track = null;
        if (item instanceof TimelineTrack t) track = t;
        else if (item instanceof com.director.timeline.model.TimelineClip clip) track = clip.getParentTrack();
        if (track == null) return false;
        var payload = track.getActorTrackPayload();
        return payload != null && payload.getActorRef() != null
                && actorId.equals(payload.getActorRef().getActorId());
    }

    // =========================================================
    // Placement API (v2.0 新增)
    // =========================================================

    /**
     * 开始放置 Actor（进入放置模式）
     * <p>告诉系统："我现在想放置这个 Actor"
     * <p>Hub 只描述"意图"，不执行任何操作
     *
     * @param actor 要放置的 Actor
     */
    public static void beginPlace(Actor actor) {
        if (actor == null) {
            LOGGER.warn("[ActorSelectionHub] beginPlace: actor is null");
            return;
        }

        mode = ActorSelectionMode.PLACE;
        pendingActor = actor;

        LOGGER.info("[ActorSelectionHub] 进入放置模式: {} ({})", actor.getName(), actor.getType());
    }

    /**
     * 取消放置（退出放置模式）
     */
    public static void cancelPlace() {
        mode = ActorSelectionMode.NONE;
        pendingActor = null;

        LOGGER.debug("[ActorSelectionHub] 已取消放置模式");
    }

    /**
     * 检查是否正在放置 Actor
     *
     * @return 如果正在放置则返回 true
     */
    public static boolean isPlacingActor() {
        return mode == ActorSelectionMode.PLACE && pendingActor != null;
    }

    /**
     * 获取等待放置的 Actor
     *
     * @return 等待放置的 Actor，如果不在放置模式则返回 null
     */
    public static Actor getPendingActor() {
        return pendingActor;
    }

    /**
     * 获取当前选择模式
     *
     * @return 当前选择模式
     */
    public static ActorSelectionMode getMode() {
        return mode;
    }

    // =========================================================
    // Internal helpers
    // =========================================================

    /**
     * 在 TimelineModel 中查找绑定了指定 Actor 的 ActorTrack
     * <p>Timeline 只通过 ActorRef 间接引用 Actor，这是方案 C 的核心约束。
     *
     * @param model TimelineModel
     * @param actorId Actor ID
     * @return TimelineTrack，如果未找到则返回 null
     */
}
