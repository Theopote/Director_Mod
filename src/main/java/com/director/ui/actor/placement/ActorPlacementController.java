package com.director.ui.actor.placement;

import com.director.core.DirectorServices;
import com.director.i18n.DirectorLang;
import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.preview.ActorPreviewManager;
import net.minecraft.entity.Entity;
import com.director.client.input.DirectorInputSystem;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.playback.camera.CameraAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;

/**
 * ActorPlacementController v1.0
 *
 * <p>Actor 放置控制器：处理 Actor 的鼠标附着预览和右键放置
 *
 * <p>职责：
 * <ul>
 *   <li>✅ 在鼠标位置显示 Actor 预览（创建时）</li>
 *   <li>✅ 监听右键点击放置 Actor</li>
 *   <li>✅ 创建 ActorTrack 和 EntitySpawnClip</li>
 *   <li>❌ 不直接操作 TimelineModel（通过命令系统）</li>
 * </ul>
 *
 * <p>工作流程：
 * <ol>
 *   <li>用户在 UI 中点击"增加演员"</li>
 *   <li>系统创建临时 Actor 并附着到鼠标</li>
 *   <li>用户右键点击世界中的位置</li>
 *   <li>系统创建 ActorTrack 和 EntitySpawnClip</li>
 *   <li>如果用户取消（ESC），则清理临时 Actor</li>
 * </ol>
 *
 * @author Director Team
 * @version 1.0
 */
public final class ActorPlacementController {

    private static final Logger LOGGER = LoggerFactory.getLogger(ActorPlacementController.class);
    private static final ActorPlacementController INSTANCE = new ActorPlacementController();

    public static ActorPlacementController getInstance() {
        return INSTANCE;
    }

    /** 是否正在放置模式 */
    private boolean isPlacing = false;

    /** 临时 Actor（正在放置的） */
    private Actor pendingActor = null;
    private TimelineModel placementModel;
    private long placementProjectRevision = -1L;
    private ActorRegistry placementRegistry;

    /** 临时 PreviewEntity（附着到鼠标的） */
    private Entity previewEntity = null;

    /** Last right-click state for edge trigger. */
    private boolean lastRightMouseDown = false;

    /** 默认片段长度（秒） */
    private static final float DEFAULT_CLIP_DURATION = 5.0f;

    private ActorPlacementController() {
    }

    // =========================================================
    // Public API
    // =========================================================

    /** 稳定的放置启动失败原因；文案由 UI 层按当前语言翻译。 */
    public enum StartFailure {
        CLIENT_OR_WORLD_NOT_READY(DirectorLang.Properties.AdapterActor.Selector.PLACEMENT_CLIENT_NOT_READY),
        TIMELINE_NOT_READY(DirectorLang.Properties.AdapterActor.Selector.PLACEMENT_TIMELINE_NOT_READY),
        PLAYBACK_ACTIVE(DirectorLang.Properties.AdapterActor.Selector.PLACEMENT_PLAYBACK_ACTIVE),
        SCRUBBING_ACTIVE(DirectorLang.Properties.AdapterActor.Selector.PLACEMENT_SCRUBBING_ACTIVE),
        PREVIEW_FAILED(DirectorLang.Properties.AdapterActor.Selector.PLACEMENT_PREVIEW_FAILED),
        INTERNAL_ERROR(DirectorLang.Properties.AdapterActor.Selector.PLACEMENT_INTERNAL_ERROR);

        private final String translationKey;

        StartFailure(String translationKey) {
            this.translationKey = translationKey;
        }

        public String translationKey() {
            return translationKey;
        }
    }

    /** 放置启动结果；cause 仅用于诊断，UI 使用稳定失败原因。 */
    public record StartResult(boolean success, StartFailure failure, RuntimeException cause) {
        private static final StartResult SUCCESS = new StartResult(true, null, null);

        public StartResult {
            if (success == (failure != null) || (success && cause != null)) {
                throw new IllegalArgumentException("放置结果的成功状态、失败原因和异常 cause 不一致");
            }
        }

        public static StartResult succeeded() {
            return SUCCESS;
        }

        public static StartResult failure(StartFailure failure) {
            return new StartResult(false, Objects.requireNonNull(failure, "failure"), null);
        }

        public static StartResult failure(StartFailure failure, RuntimeException cause) {
            return new StartResult(false, Objects.requireNonNull(failure, "failure"), cause);
        }
    }

    /**
     * 开始放置 Actor
     * <p>创建临时 Actor 并附着到鼠标
     *
     * @param actorName Actor 名称
     * @param actorType Actor 类型
     * @return 包含成功状态、稳定失败原因和可选异常 cause 的结构化结果
     */
    public StartResult startPlacement(String actorName, ActorType actorType) {
        try {
            if (isPlacing) {
                LOGGER.warn("[ActorPlacement] 已经在放置模式，取消之前的放置");
                cancelPlacement();
            }

            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.world == null) {
                return logFailure(StartFailure.CLIENT_OR_WORLD_NOT_READY, actorName, null);
            }

            var model = DirectorServices.get().containerTimeline().getTimelineModel();
            if (model == null) {
                return logFailure(StartFailure.TIMELINE_NOT_READY, actorName, null);
            }
            if (com.director.export.video.VideoExportManager.getInstance().isExporting()) {
                return logFailure(StartFailure.PLAYBACK_ACTIVE, actorName, null);
            }
            if (model.isPlaying()) {
                return logFailure(StartFailure.PLAYBACK_ACTIVE, actorName, null);
            }
            if (model.isScrubbing()) {
                return logFailure(StartFailure.SCRUBBING_ACTIVE, actorName, null);
            }
            placementModel = model;
            placementProjectRevision = model.getProjectRevision();
            placementRegistry = ActorRegistryManager.getInstance();

            // 1. 创建临时 Actor（不保存到 Registry，只是预览）
            pendingActor = new Actor(actorName.trim(), actorType);

            // 2. 使用 ActorPreviewManager 创建临时 PreviewEntity（避免渲染系统类型错误）
            ActorPreviewManager previewManager = ActorPreviewManager.getInstance();
            previewEntity = previewManager.ensurePreview(pendingActor);
            if (previewEntity == null) {
                cancelPlacement();
                return logFailure(StartFailure.PREVIEW_FAILED, actorName, null);
            }
            previewEntity.setInvisible(false);
            // Move off world origin immediately so the ghost is visible before the next Director tick.
            updatePreviewPosition(client);

            isPlacing = true;
            lastRightMouseDown = false;
            LOGGER.info("[ActorPlacement] 开始放置 Actor: {} ({})", actorName, actorType);
            return StartResult.succeeded();

        } catch (RuntimeException e) {
            try {
                cancelPlacement();
            } catch (RuntimeException cleanupFailure) {
                e.addSuppressed(cleanupFailure);
            }
            return logFailure(StartFailure.INTERNAL_ERROR, actorName, e);
        }
    }

    private StartResult logFailure(StartFailure failure, String actorName, RuntimeException cause) {
        if (cause == null) {
            LOGGER.warn("[ActorPlacement] 无法开始放置: reason={}, actor={}", failure, actorName);
            return StartResult.failure(failure);
        }
        LOGGER.error("[ActorPlacement] 无法开始放置: reason={}, actor={}", failure, actorName, cause);
        return StartResult.failure(failure, cause);
    }

    /**
     * 取消放置
     * <p>清理临时 Actor 和 PreviewEntity
     */
    public void cancelPlacement() {
        if (previewEntity != null && pendingActor != null) {
            // 使用 ActorPreviewManager 清理（确保正确清理映射）
            ActorPreviewManager previewManager = ActorPreviewManager.getInstance();
            previewManager.removePreview(pendingActor.getActorId());
            previewEntity = null;
        }

        pendingActor = null;placementModel=null;placementProjectRevision=-1L;placementRegistry=null;
        isPlacing = false;
        lastRightMouseDown = false;
        LOGGER.debug("[ActorPlacement] 取消放置");
    }

    /**
     * 检查是否正在放置
     *
     * @return 如果正在放置则返回 true
     */
    public boolean isPlacing() {
        return isPlacing;
    }

    /**
     * 更新（每帧调用）
     * <p>更新鼠标附着位置，监听右键点击
     */
    public void update() {
        if (!isPlacing || previewEntity == null) {
            return;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.player == null) {
            return;
        }

        if(com.director.export.video.VideoExportManager.getInstance().isExporting()
                || DirectorServices.get().containerTimeline().getTimelineModel()!=placementModel
                || placementModel.getProjectRevision()!=placementProjectRevision
                || ActorRegistryManager.getInstance()!=placementRegistry || placementModel.isPlaying() || placementModel.isScrubbing()) {
            cancelPlacement();return;
        }
        // 1. Update preview position from mouse raycast.
        updatePreviewPosition(client);

        // 2. Cancel on ESC.
        if (GLFW.glfwGetKey(client.getWindow().getHandle(), GLFW.GLFW_KEY_ESCAPE) == GLFW.GLFW_PRESS) {
            cancelPlacement();
            return;
        }

        // 3. Check right-click placement.
        checkRightClick(client);
    }

    // =========================================================
    // Private Methods
    // =========================================================

    private boolean isRightMouseDown(MinecraftClient client) {
        return GLFW.glfwGetMouseButton(
                client.getWindow().getHandle(),
                GLFW.GLFW_MOUSE_BUTTON_RIGHT
        ) == GLFW.GLFW_PRESS;
    }

    private boolean isMouseOverUi() {
        var imgui = DirectorServices.get().imgui();
        if (imgui == null) return false;
        return imgui.isPointerOverDirectorPanels();
    }

    private BlockHitResult resolvePlacementHit(MinecraftClient client) {
        // 始终使用当前鼠标坐标的实时射线，避免读取到未刷新的陈旧 cachedRay（例如非选择工具下的 MISS）
        BlockHitResult hit = DirectorInputSystem.raycastFromImGui();
        if (hit != null && hit.getType() == HitResult.Type.BLOCK) {
            return hit;
        }
        if (client.crosshairTarget instanceof BlockHitResult crosshairHit
                && crosshairHit.getType() == HitResult.Type.BLOCK) {
            return crosshairHit;
        }
        return null;
    }

    /**
     * Update preview position based on mouse raycast.
     */
    private void updatePreviewPosition(MinecraftClient client) {
        if (previewEntity == null) {
            return;
        }

        // Sample camera state.
        var cameraSample = CameraAccessor.sampleFromGameCamera(client);
        if (cameraSample == null) {
            return;
        }

        Vec3d previewPos;
        BlockHitResult blockHit = resolvePlacementHit(client);
        if (blockHit != null) {
            previewPos = blockHit.getPos();
        } else {
            Vec3d cameraPos = cameraSample.position();
            Vec3d cameraDir = getCameraDirection(cameraSample.yaw(), cameraSample.pitch());

            previewPos = cameraPos.add(cameraDir.multiply(3.0));

            if (client.world != null) {
                double groundY = client.world.getTopY(
                        net.minecraft.world.Heightmap.Type.WORLD_SURFACE,
                        (int) previewPos.x,
                        (int) previewPos.z
                );
                if (previewPos.y < groundY + 1.0) {
                    previewPos = new Vec3d(previewPos.x, groundY + 1.0, previewPos.z);
                }
            }
        }
        // Horizontal facing may follow camera yaw; never apply camera pitch (keep upright).
        float yaw = cameraSample.yaw();
        previewEntity.refreshPositionAndAngles(
                previewPos.x,
                previewPos.y,
                previewPos.z,
                yaw,
                0f
        );
        previewEntity.setBodyYaw(yaw); previewEntity.setHeadYaw(yaw);
        previewEntity.lastYaw=previewEntity.getYaw(); previewEntity.lastPitch=0f;
        if(previewEntity instanceof net.minecraft.entity.LivingEntity living) {
            living.lastBodyYaw=living.bodyYaw; living.lastHeadYaw=living.headYaw;
        }

    }

    /**
     * Build camera forward direction.
     */
    private Vec3d getCameraDirection(float yaw, float pitch) {
        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);

        double x = -Math.sin(yawRad) * Math.cos(pitchRad);
        double y = -Math.sin(pitchRad);
        double z = Math.cos(yawRad) * Math.cos(pitchRad);

        return new Vec3d(x, y, z).normalize();
    }

    /**
     * Handle right-click placement.
     */
    private void checkRightClick(MinecraftClient client) {
        if (client.getWindow() == null) {
            return;
        }

        boolean rightDown = isRightMouseDown(client);
        if (isMouseOverUi()) {
            lastRightMouseDown = rightDown;
            return;
        }

        if (rightDown && !lastRightMouseDown) {
            BlockHitResult blockHit = resolvePlacementHit(client);
            if (blockHit != null) {
                placeActorAt(blockHit.getPos());
            }
        }

        lastRightMouseDown = rightDown;
    }

    private void placeActorAt(Vec3d position) {
        if (pendingActor == null || previewEntity == null) {
            return;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null) {
            return;
        }

        ActorRegistry actorRegistry = ActorRegistryManager.getInstance();
        TimelineModel timelineModel = DirectorServices.get().containerTimeline().getTimelineModel();
        
        if (timelineModel == null) {
            LOGGER.warn("[ActorPlacement] ActorRegistry 或 TimelineModel 未初始化");
            cancelPlacement();
            return;
        }

        try {
            String uniqueName=generateUniqueActorName(pendingActor.getName(),actorRegistry,timelineModel);
            pendingActor.setName(uniqueName);
            Actor actor=pendingActor;
            // Commit yaw from camera (horizontal only); pitch/roll stay 0 so the actor remains upright.
            float yaw = 0f;
            var cameraSample = CameraAccessor.sampleFromGameCamera(client);
            if (cameraSample != null && Float.isFinite(cameraSample.yaw())) {
                yaw = cameraSample.yaw();
            }
            var owner=ActorPlacementEditing.create(timelineModel,actorRegistry,actor,
                    new org.joml.Vector3f((float)position.x,(float)position.y,(float)position.z),
                    new org.joml.Vector3f(yaw, 0f, 0f));
            timelineModel.selectItem(owner,false);
            // Keep the placement ghost as the runtime preview — discarding it here caused a visible
            // gap (and sometimes a permanently missing actor) until the next successful ensurePreview.
            previewEntity.setInvisible(false);
            previewEntity.refreshPositionAndAngles(position.x, position.y, position.z, yaw, 0f);
            previewEntity.setBodyYaw(yaw);
            previewEntity.setHeadYaw(yaw);
            previewEntity = null;
            pendingActor = null;placementModel=null;placementProjectRevision=-1L;placementRegistry=null;
            isPlacing = false;

            LOGGER.info("[ActorPlacement] 成功放置 Actor: {} 在位置 ({}, {}, {})",
                    actor.getName(), position.x, position.y, position.z);

        } catch (RuntimeException e) {
            LOGGER.error("[ActorPlacement] 放置 Actor 失败", e);
            cancelPlacement();
        }
    }

    /**
     * 生成唯一的演员名称（检查演员和轨道名称）
     *
     * @param baseName 基础名称
     * @param actorRegistry ActorRegistry
     * @param timelineModel TimelineModel
     * @return 唯一的名称
     */
    private String generateUniqueActorName(String baseName, ActorRegistry actorRegistry, TimelineModel timelineModel) {
        if (baseName == null || baseName.isBlank()) {
            baseName = "Actor";
        }
        String trimmed = baseName.trim();
        String candidate = trimmed;
        int index = 1;

        // 检查名称是否已存在（检查演员和轨道）
        while (isNameTaken(candidate, actorRegistry, timelineModel)) {
            candidate = trimmed + index;
            index++;
        }

        return candidate;
    }

    /**
     * 检查名称是否已被使用（检查演员和轨道）
     *
     * @param name 名称
     * @param actorRegistry ActorRegistry
     * @param timelineModel TimelineModel
     * @return 如果名称已被使用则返回 true
     */
    private boolean isNameTaken(String name, ActorRegistry actorRegistry, TimelineModel timelineModel) {
        // 检查演员名称
        if (actorRegistry.hasActorWithName(name)) {
            return true;
        }

        // 检查轨道名称（特别是演员轨道）
        if (timelineModel != null) {
            for (TimelineTrack track : timelineModel.getTracks()) {
                if (track != null && name.equals(track.getName())) {
                    return true;
                }
            }
        }

        return false;
    }

}

