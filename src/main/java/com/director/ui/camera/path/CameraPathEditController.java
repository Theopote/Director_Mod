package com.director.ui.camera.path;

import com.director.core.DirectorServices;
import com.director.client.gizmo.GizmoInteractionController;
import com.director.client.gizmo.GizmoManager;
import com.director.client.gizmo.GizmoType;
import com.director.client.input.DirectorInputSystem;
import com.director.client.renderer.CameraPathRenderer;
import com.director.i18n.DirectorI18n;
import com.director.mixin.accessor.GameRendererAccessor;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineSelectable;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.model.camera.path.OrthoPathClip;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.timeline.playback.camera.TimelineCameraPathManager;
import com.director.ui.timeline.commands.AddCameraPathKeyframeCommand;
import com.director.ui.timeline.commands.BatchDeleteSelectionCommand;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.flag.ImGuiWindowFlags;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.jetbrains.annotations.NotNull;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;

public final class CameraPathEditController {
    private static final Logger LOGGER = LoggerFactory.getLogger(CameraPathEditController.class);
    private static final CameraPathEditController INSTANCE = new CameraPathEditController();

    private static final double ORBIT_CENTER_PICK_BASE_RADIUS = 0.45;
    private static final double ORBIT_CENTER_PICK_DISTANCE_SCALE = 0.008;
    private static final double ORBIT_PATH_PICK_BASE_RADIUS = 0.55;
    private static final double ORBIT_PATH_PICK_DISTANCE_SCALE = 0.006;
    private static final double LINEAR_ENDPOINT_PICK_BASE_RADIUS = 0.45;
    private static final double LINEAR_ENDPOINT_PICK_DISTANCE_SCALE = 0.008;
    private static final double LINEAR_PATH_PICK_BASE_RADIUS = 0.55;
    private static final double LINEAR_PATH_PICK_DISTANCE_SCALE = 0.006;
    private static final double ANCHOR_PICK_BASE_RADIUS = 0.35;
    private static final double ANCHOR_PICK_DISTANCE_SCALE = 0.006;
    private static final double CURVE_PICK_BASE_RADIUS = 0.28;
    private static final double CURVE_PICK_DISTANCE_SCALE = 0.004;
    private static final double ANCHOR_BOX_HALF_SIZE = 0.12;
    private static final double BOX_DRAG_THRESHOLD_PX = 5.0;
    private static final double DOUBLE_CLICK_MAX_INTERVAL_MS = 350.0;
    private static final double DOUBLE_CLICK_MAX_DISTANCE_PX = 16.0;
    private static final double GIZMO_SYNC_EPSILON_SQ = 1.0e-8;
    private static final int BOX_FILL_COLOR = 0x3345A9FF;
    private static final int BOX_BORDER_COLOR = 0x6645A9FF;

    private boolean active = false;
    private boolean lastLeftMouseDown = false;
    private boolean previousPathRendererEnabled = false;
    private CameraKeyframe selectedKeyframe = null;
    private OrbitPathClip selectedOrbitClip = null;
    private CameraPathClip selectedLinearClip = null;
    private LinearEndpoint selectedLinearEndpoint = null;
    private OrthoPathClip selectedOrthoClip = null;
    private OrthoPathClip.OrthoKeyframe selectedOrthoKeyframe = null;
    private OrthoGizmoAnchor selectedOrthoAnchor = OrthoGizmoAnchor.TARGET;
    private Vec3d lastGizmoPosition = null;
    private boolean pendingWorldMouseDown = false;
    private boolean boxDragging = false;
    private boolean gizmoMouseCaptured = false;
    private boolean wasGizmoDragging = false;
    private boolean lastGizmoCommitHadChange = false;
    private Runnable pendingGizmoUndo;
    private Supplier<Runnable> pendingGizmoRedo;
    private BooleanSupplier pendingGizmoChanged;
    private String pendingGizmoDescription;
    private double dragStartX = 0.0;
    private double dragStartY = 0.0;
    private double dragCurrentX = 0.0;
    private double dragCurrentY = 0.0;
    private PendingKeyframeDeletion pendingKeyframeDeletion;
    private boolean openDeleteConfirmation;
    private long lastClickTimeMs = 0L;
    private double lastClickX = 0.0;
    private double lastClickY = 0.0;

    private CameraPathEditController() {
    }

    public enum LinearEndpoint {
        START,
        END
    }

    private record LinearPathHit(CameraPathClip clip, LinearEndpoint endpoint, double distance) {
    }

    public enum OrthoGizmoAnchor {
        TARGET,
        CAMERA
    }

    public record OrthoPathHit(OrthoPathClip clip, OrthoPathClip.OrthoKeyframe keyframe,
                               OrthoGizmoAnchor anchor, double distance) {
    }

    public static CameraPathEditController getInstance() {
        return INSTANCE;
    }

    public void activate() {
        active = true;
        lastLeftMouseDown = false;
        pendingWorldMouseDown = false;
        boxDragging = false;
        gizmoMouseCaptured = false;
        wasGizmoDragging = false;
        lastGizmoPosition = null;
        lastClickTimeMs = 0L;
        previousPathRendererEnabled = CameraPathRenderer.getInstance().isEnabled();
        CameraPathRenderer.getInstance().setEnabled(true);
        selectedKeyframe = findSelectedCameraKeyframe();
        selectedOrbitClip = findSelectedOrbitClip();
        selectedLinearClip = findSelectedLinearPathClip();
        selectedLinearEndpoint = selectedLinearClip != null ? LinearEndpoint.START : null;
        OrthoPathHit initialOrtho = findSelectedOrthoTarget();
        selectedOrthoClip = initialOrtho != null ? initialOrtho.clip() : null;
        selectedOrthoKeyframe = initialOrtho != null ? initialOrtho.keyframe() : null;
        selectedOrthoAnchor = initialOrtho != null ? initialOrtho.anchor() : OrthoGizmoAnchor.TARGET;
        if (selectedOrbitClip != null) {
            showGizmoForOrbitCenter(selectedOrbitClip);
        } else if (selectedLinearClip != null) {
            showGizmoForLinearEndpoint(selectedLinearClip, selectedLinearEndpoint);
        } else if (selectedOrthoClip != null) {
            showGizmoForOrthoTarget(selectedOrthoClip, selectedOrthoKeyframe, selectedOrthoAnchor);
        } else if (selectedKeyframe != null) {
            showGizmoFor(selectedKeyframe);
        }
        LOGGER.info("[CameraPathEdit] Activated");
    }

    public void deactivate() {
        active = false;
        pendingKeyframeDeletion = null;
        openDeleteConfirmation = false;
        lastLeftMouseDown = false;
        pendingWorldMouseDown = false;
        boxDragging = false;
        gizmoMouseCaptured = false;
        wasGizmoDragging = false;
        lastGizmoPosition = null;
        lastClickTimeMs = 0L;
        selectedKeyframe = null;
        selectedOrbitClip = null;
        selectedLinearClip = null;
        selectedLinearEndpoint = null;
        clearPendingGizmoTransaction();
        CameraPathRenderer.getInstance().setEnabled(previousPathRendererEnabled);
        if (GizmoManager.get().isActive()) {
            GizmoManager.get().deactivate();
        }
        LOGGER.info("[CameraPathEdit] Deactivated");
    }

    public boolean isActive() {
        return active;
    }

    CameraKeyframe getSelectedKeyframe() {
        return selectedKeyframe;
    }

    OrbitPathClip getSelectedOrbitClip() {
        return selectedOrbitClip;
    }

    public OrthoPathClip getSelectedOrthoClip() {
        return selectedOrthoClip;
    }

    public OrthoPathClip.OrthoKeyframe getSelectedOrthoKeyframe() {
        return selectedOrthoKeyframe;
    }

    public OrthoGizmoAnchor getSelectedOrthoAnchor() {
        return selectedOrthoAnchor;
    }

    CameraPathClip getSelectedLinearClip() {
        return selectedLinearClip;
    }

    LinearEndpoint getSelectedLinearEndpoint() {
        return selectedLinearEndpoint;
    }

    Vec3d getLinearEndpointPosition(CameraPathClip clip, LinearEndpoint endpoint) {
        if (clip == null || endpoint == null) {
            return null;
        }
        ensureLinearClipInitialized(clip);
        if (clip instanceof DollyPathClip dolly) {
            return endpoint == LinearEndpoint.START ? dolly.getStartPosition() : dolly.getEndPosition();
        }
        if (clip instanceof CranePathClip crane) {
            return endpoint == LinearEndpoint.START ? crane.getStartPosition() : crane.getEndPosition();
        }
        return null;
    }

    static boolean isLookAtSameAsCenter(Vec3d center, Vec3d lookAt) {
        if (center == null || lookAt == null) {
            return false;
        }
        return center.squaredDistanceTo(lookAt) < 1.0e-8;
    }

    TimelineModel getTimelineModel() {
        return DirectorServices.get().containerTimeline().getTimelineModel();
    }

    public void update() {
        if (!active) {
            return;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.getWindow() == null) {
            return;
        }

        updateFullCameraPathEdit(client);
    }

    boolean isActiveTrackLocked() {
        TimelineTrack track = resolveEditableCameraTrack();
        return track != null && track.isLocked();
    }

    /**
     * 解析当前可编辑的摄像机轨道（遵循 Phase 2.9 规则：激活轨道决定输出，但未激活的已选摄像机轨道仍可编辑）。
     */
    private TimelineTrack resolveEditableCameraTrack() {
        TimelineTrack overlay = CameraPathRenderer.getInstance().resolveOverlayTargetTrack();
        if (overlay != null && overlay.getType() == TrackType.CAMERA) {
            return overlay;
        }
        return TimelineCameraController.getInstance().getActiveCameraTrack();
    }

    private void clearLocalGizmoSelection() {
        selectedKeyframe = null;
        selectedOrbitClip = null;
        selectedLinearClip = null;
        selectedLinearEndpoint = null;
        selectedOrthoClip = null;
        selectedOrthoKeyframe = null;
        lastGizmoPosition = null;
        clearPendingGizmoTransaction();
        if (GizmoManager.get().isActive()) {
            GizmoManager.get().deactivate();
        }
    }

    private void updateFullCameraPathEdit(MinecraftClient client) {
        if (selectedKeyframe != null && !containsActiveTrackKeyframe(selectedKeyframe)) {
            clearLocalGizmoSelection();
        }
        if (selectedOrbitClip != null && !containsActiveTrackOrbitClip(selectedOrbitClip)) {
            clearLocalGizmoSelection();
        }
        if (selectedLinearClip != null && !containsActiveTrackLinearClip(selectedLinearClip)) {
            clearLocalGizmoSelection();
        }
        if (selectedOrthoClip != null && !containsEditableTrackOrthoClip(selectedOrthoClip)) {
            clearLocalGizmoSelection();
        }
        if (selectedOrthoKeyframe != null) {
            OrthoPathClip.OrthoKeyframe liveKf = selectedOrthoClip != null
                    ? selectedOrthoClip.findKeyframeById(selectedOrthoKeyframe.getId())
                    : null;
            if (liveKf == null) {
                // C-R04: 关键帧被删除后直接清理 Gizmo，避免静默退回修改基础目标中心
                clearLocalGizmoSelection();
            } else if (liveKf != selectedOrthoKeyframe) {
                // Undo/Redo 替换关键帧实例后刷新为最新存活引用
                selectedOrthoKeyframe = liveKf;
            }
        }

        boolean draggingNow = GizmoManager.get().isDraggingHandle();

        // Phase 2.9-C.2: ESC or right-click during an active gizmo drag cancels and restores pre-drag state
        // with zero Undo entry and zero Dirty flag.
        if (draggingNow && client.getWindow() != null) {
            long handle = client.getWindow().getHandle();
            boolean cancelKey = org.lwjgl.glfw.GLFW.glfwGetKey(handle, org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE)
                    == org.lwjgl.glfw.GLFW.GLFW_PRESS
                    || org.lwjgl.glfw.GLFW.glfwGetMouseButton(handle, org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_RIGHT)
                    == org.lwjgl.glfw.GLFW.GLFW_PRESS;
            if (cancelKey) {
                discardUncommittedGizmoEdit();
                pendingWorldMouseDown = false;
                boxDragging = false;
                lastLeftMouseDown = isLeftMouseDown(client);
                return;
            }
        }

        if (!draggingNow && !GizmoManager.get().isHot()) {
            syncSelectionFromTimeline();
        }

        boolean leftDown = isLeftMouseDown(client);

        if (selectedOrbitClip != null && !draggingNow) {
            syncGizmoToSelectedOrbitCenter();
        } else if (selectedLinearClip != null && selectedLinearEndpoint != null && !draggingNow) {
            syncGizmoToSelectedLinearEndpoint();
        } else if (selectedOrthoClip != null && !draggingNow) {
            syncGizmoToSelectedOrthoTarget();
        } else if (selectedKeyframe != null && !draggingNow) {
            syncGizmoToSelectedKeyframe();
        }

        if (wasGizmoDragging && !draggingNow) {
            if (lastGizmoCommitHadChange) {
                TimelineModel model = getTimelineModel();
                if (selectedOrbitClip != null || selectedLinearClip != null || selectedOrthoClip != null) {
                    if (model != null) {
                        model.markDirty();
                    }
                } else if (selectedKeyframe != null) {
                    TimelineCameraController.getInstance().onKeyframeChanged();
                    if (model != null) {
                        model.markDirty();
                    }
                }
                lastGizmoCommitHadChange = false;
            }
        }
        wasGizmoDragging = draggingNow;

        if (leftDown && !lastLeftMouseDown && GizmoManager.get().isHot()) {
            gizmoMouseCaptured = true;
        }
        if (!leftDown) {
            gizmoMouseCaptured = false;
        }
        if (draggingNow || (leftDown && gizmoMouseCaptured)) {
            pendingWorldMouseDown = false;
            boxDragging = false;
            lastLeftMouseDown = true;
            return;
        }

        if (!pendingWorldMouseDown && isMouseOverDirectorUi()) {
            lastLeftMouseDown = leftDown;
            return;
        }

        if (leftDown && !lastLeftMouseDown) {
            pendingWorldMouseDown = true;
            boxDragging = false;
            dragStartX = client.mouse.getX();
            dragStartY = client.mouse.getY();
            dragCurrentX = dragStartX;
            dragCurrentY = dragStartY;
        } else if (leftDown && pendingWorldMouseDown) {
            dragCurrentX = client.mouse.getX();
            dragCurrentY = client.mouse.getY();
            double dx = client.mouse.getX() - dragStartX;
            double dy = client.mouse.getY() - dragStartY;
            if ((dx * dx + dy * dy) >= BOX_DRAG_THRESHOLD_PX * BOX_DRAG_THRESHOLD_PX) {
                boxDragging = true;
            }
        } else if (!leftDown && lastLeftMouseDown && pendingWorldMouseDown) {
            if (boxDragging) {
                handleBoxSelect(client, dragStartX, dragStartY, client.mouse.getX(), client.mouse.getY());
            } else {
                boolean doubleClick = isDoubleClick(client);
                if (doubleClick && handleDoubleClickInsert()) {
                    lastClickTimeMs = 0L;
                } else {
                    handleAnchorPick();
                    rememberClick(client);
                }
            }
            pendingWorldMouseDown = false;
            boxDragging = false;
        }
        lastLeftMouseDown = leftDown;
    }

    void beginGizmoUndoTransaction() {
        clearPendingGizmoTransaction();
        if (selectedKeyframe != null) {
            CameraKeyframe keyframe = selectedKeyframe;
            Vector3f before = new Vector3f(keyframe.getPosition());
            pendingGizmoUndo = () -> keyframe.setPosition(new Vector3f(before));
            pendingGizmoRedo = () -> {
                Vector3f after = new Vector3f(keyframe.getPosition());
                return () -> keyframe.setPosition(new Vector3f(after));
            };
            pendingGizmoChanged = () -> !before.equals(keyframe.getPosition());
            pendingGizmoDescription = "Move camera path keyframe";
        } else if (selectedOrbitClip != null) {
            OrbitPathClip clip = selectedOrbitClip;
            // Snapshot values (Vec3d is immutable; keep locals so history cannot alias live fields).
            Vec3d beforeCenter = clip.getCenter();
            Vec3d beforeLookAt = clip.getLookAt();
            pendingGizmoUndo = () -> { clip.setCenter(beforeCenter); clip.setLookAt(beforeLookAt); };
            pendingGizmoRedo = () -> {
                Vec3d afterCenter = clip.getCenter();
                Vec3d afterLookAt = clip.getLookAt();
                return () -> { clip.setCenter(afterCenter); clip.setLookAt(afterLookAt); };
            };
            pendingGizmoChanged = () -> !beforeCenter.equals(clip.getCenter()) || !beforeLookAt.equals(clip.getLookAt());
            pendingGizmoDescription = "Move orbit center";
        } else if (selectedLinearClip instanceof DollyPathClip dolly) {
            Vec3d beforeStart = dolly.getStartPosition();
            Vec3d beforeDir = dolly.getDollyDirection();
            float beforeDist = dolly.getDistance();
            Vec3d beforeFixedDir = dolly.getFixedDirection();
            boolean beforeAlign = dolly.isAlignStartToCurrentPosition();
            pendingGizmoUndo = () -> {
                dolly.setStartPosition(beforeStart);
                dolly.setDollyDirection(beforeDir);
                dolly.setDistance(beforeDist);
                dolly.setFixedDirection(beforeFixedDir);
                dolly.setAlignStartToCurrentPosition(beforeAlign);
            };
            pendingGizmoRedo = () -> {
                Vec3d afterStart = dolly.getStartPosition();
                Vec3d afterDir = dolly.getDollyDirection();
                float afterDist = dolly.getDistance();
                Vec3d afterFixedDir = dolly.getFixedDirection();
                boolean afterAlign = dolly.isAlignStartToCurrentPosition();
                return () -> {
                    dolly.setStartPosition(afterStart);
                    dolly.setDollyDirection(afterDir);
                    dolly.setDistance(afterDist);
                    dolly.setFixedDirection(afterFixedDir);
                    dolly.setAlignStartToCurrentPosition(afterAlign);
                };
            };
            pendingGizmoChanged = () -> !java.util.Objects.equals(beforeStart, dolly.getStartPosition())
                    || !java.util.Objects.equals(beforeDir, dolly.getDollyDirection())
                    || Float.compare(beforeDist, dolly.getDistance()) != 0
                    || beforeAlign != dolly.isAlignStartToCurrentPosition();
            pendingGizmoDescription = "Move camera path endpoint";
        } else if (selectedLinearClip instanceof CranePathClip crane) {
            Vec3d beforeStart = crane.getStartPosition();
            float beforeHeightDelta = crane.getHeightDelta();
            boolean beforeAlign = crane.isAlignStartToCurrentPosition();
            pendingGizmoUndo = () -> {
                crane.setStartPosition(beforeStart);
                crane.setHeightDelta(beforeHeightDelta);
                crane.setAlignStartToCurrentPosition(beforeAlign);
            };
            pendingGizmoRedo = () -> {
                Vec3d afterStart = crane.getStartPosition();
                float afterHeightDelta = crane.getHeightDelta();
                boolean afterAlign = crane.isAlignStartToCurrentPosition();
                return () -> {
                    crane.setStartPosition(afterStart);
                    crane.setHeightDelta(afterHeightDelta);
                    crane.setAlignStartToCurrentPosition(afterAlign);
                };
            };
            pendingGizmoChanged = () -> !java.util.Objects.equals(beforeStart, crane.getStartPosition())
                    || Float.compare(beforeHeightDelta, crane.getHeightDelta()) != 0
                    || beforeAlign != crane.isAlignStartToCurrentPosition();
            pendingGizmoDescription = "Move camera path endpoint";
        } else if (selectedOrthoClip != null) {
            OrthoPathClip ortho = selectedOrthoClip;
            OrthoPathClip.OrthoKeyframe kf = selectedOrthoKeyframe;
            if (kf != null) {
                UUID kfId = kf.getId();
                OrthoPathClip.OrthoKeyframe liveKf = ortho.findKeyframeById(kfId);
                Vec3d beforeCenter = liveKf != null ? liveKf.getTargetCenter() : kf.getTargetCenter();
                float beforeYaw = liveKf != null ? liveKf.getYaw() : kf.getYaw();
                float beforePitch = liveKf != null ? liveKf.getPitch() : kf.getPitch();
                pendingGizmoUndo = () -> {
                    OrthoPathClip.OrthoKeyframe cur = ortho.findKeyframeById(kfId);
                    if (cur != null) {
                        cur.setTargetCenter(beforeCenter);
                        cur.setYaw(beforeYaw);
                        cur.setPitch(beforePitch);
                    }
                    TimelineCameraController.getInstance().onKeyframeChanged();
                };
                pendingGizmoRedo = () -> {
                    OrthoPathClip.OrthoKeyframe cur = ortho.findKeyframeById(kfId);
                    Vec3d afterCenter = cur != null ? cur.getTargetCenter() : beforeCenter;
                    float afterYaw = cur != null ? cur.getYaw() : beforeYaw;
                    float afterPitch = cur != null ? cur.getPitch() : beforePitch;
                    return () -> {
                        OrthoPathClip.OrthoKeyframe target = ortho.findKeyframeById(kfId);
                        if (target != null) {
                            target.setTargetCenter(afterCenter);
                            target.setYaw(afterYaw);
                            target.setPitch(afterPitch);
                        }
                        TimelineCameraController.getInstance().onKeyframeChanged();
                    };
                };
                pendingGizmoChanged = () -> {
                    OrthoPathClip.OrthoKeyframe cur = ortho.findKeyframeById(kfId);
                    return cur != null && (!java.util.Objects.equals(beforeCenter, cur.getTargetCenter())
                            || Float.compare(beforeYaw, cur.getYaw()) != 0
                            || Float.compare(beforePitch, cur.getPitch()) != 0);
                };
                pendingGizmoDescription = DirectorI18n.translate("gui.director.camera.ortho.undo.move_keyframe_target");
            } else {
                Vec3d beforeCenter = ortho.getTargetCenter();
                float beforeYaw = ortho.getYaw();
                float beforePitch = ortho.getPitch();
                float beforePullback = ortho.getPullbackDistance();
                java.util.Map<UUID, Vec3d> beforeKfCenters = new java.util.LinkedHashMap<>();
                for (OrthoPathClip.OrthoKeyframe item : ortho.getKeyframes()) {
                    beforeKfCenters.put(item.getId(), item.getTargetCenter());
                }
                pendingGizmoUndo = () -> {
                    ortho.setTargetCenter(beforeCenter);
                    ortho.setYaw(beforeYaw);
                    ortho.setPitch(beforePitch);
                    ortho.setPullbackDistance(beforePullback);
                    for (OrthoPathClip.OrthoKeyframe item : ortho.getKeyframes()) {
                        Vec3d prev = beforeKfCenters.get(item.getId());
                        if (prev != null) item.setTargetCenter(prev);
                    }
                    TimelineCameraController.getInstance().onKeyframeChanged();
                };
                pendingGizmoRedo = () -> {
                    Vec3d afterCenter = ortho.getTargetCenter();
                    float afterYaw = ortho.getYaw();
                    float afterPitch = ortho.getPitch();
                    float afterPullback = ortho.getPullbackDistance();
                    java.util.Map<UUID, Vec3d> afterKfCenters = new java.util.LinkedHashMap<>();
                    for (OrthoPathClip.OrthoKeyframe item : ortho.getKeyframes()) {
                        afterKfCenters.put(item.getId(), item.getTargetCenter());
                    }
                    return () -> {
                        ortho.setTargetCenter(afterCenter);
                        ortho.setYaw(afterYaw);
                        ortho.setPitch(afterPitch);
                        ortho.setPullbackDistance(afterPullback);
                        for (OrthoPathClip.OrthoKeyframe item : ortho.getKeyframes()) {
                            Vec3d next = afterKfCenters.get(item.getId());
                            if (next != null) item.setTargetCenter(next);
                        }
                        TimelineCameraController.getInstance().onKeyframeChanged();
                    };
                };
                pendingGizmoChanged = () -> {
                    if (!java.util.Objects.equals(beforeCenter, ortho.getTargetCenter())
                            || Float.compare(beforeYaw, ortho.getYaw()) != 0
                            || Float.compare(beforePitch, ortho.getPitch()) != 0
                            || Float.compare(beforePullback, ortho.getPullbackDistance()) != 0) {
                        return true;
                    }
                    for (OrthoPathClip.OrthoKeyframe item : ortho.getKeyframes()) {
                        if (!java.util.Objects.equals(beforeKfCenters.get(item.getId()), item.getTargetCenter())) return true;
                    }
                    return false;
                };
                pendingGizmoDescription = DirectorI18n.translate("gui.director.camera.ortho.undo.move_path");
            }
        }
    }

    public void commitGizmoUndoTransaction() {
        commitGizmoUndoTransaction(getTimelineModel());
    }

    /** Commits the pending gizmo gesture against an explicit model (production uses getTimelineModel()). */
    public void commitGizmoUndoTransaction(TimelineModel model) {
        lastGizmoCommitHadChange = false;
        if (model != null && pendingGizmoUndo != null && pendingGizmoRedo != null
            && pendingGizmoChanged != null && pendingGizmoChanged.getAsBoolean()) {
            Runnable undo = pendingGizmoUndo;
            Runnable redo = pendingGizmoRedo.get();
            TimelineCommandBridge.execute(new StateChangeCommand(model, pendingGizmoDescription,
                () -> { undo.run(); refreshCameraPathAfterUndo(); },
                () -> { redo.run(); refreshCameraPathAfterUndo(); }));
            lastGizmoCommitHadChange = true;
        }
        clearPendingGizmoTransaction();
    }

    private void refreshCameraPathAfterUndo() {
        TimelineCameraController.getInstance().onKeyframeChanged();
        lastGizmoPosition = null;
        if (active) {
            if (selectedKeyframe != null && !containsActiveTrackKeyframe(selectedKeyframe)) {
                selectedKeyframe = null;
                GizmoManager.get().deactivate();
            }
            syncSelectionFromTimeline();
        }
    }

    private void clearPendingGizmoTransaction() {
        pendingGizmoUndo = null;
        pendingGizmoRedo = null;
        pendingGizmoChanged = null;
        pendingGizmoDescription = null;
    }

    /**
     * Production-path test helper: arms the same pending gizmo undo transaction used during drag.
     */
    public void armPendingKeyframeGizmoForTests(CameraKeyframe keyframe) {
        selectedKeyframe = Objects.requireNonNull(keyframe);
        selectedOrbitClip = null;
        selectedLinearClip = null;
        beginGizmoUndoTransaction();
    }

    /** Package-visible: whether a pending gizmo undo restore is armed. */
    public boolean hasPendingGizmoUndoForTests() {
        return pendingGizmoUndo != null;
    }

    /**
     * Discards an in-progress camera gizmo gesture without committing history.
     * Restores the pre-drag snapshot when present so Undo/Redo is not overwritten.
     */
    public void discardUncommittedGizmoEdit() {
        boolean dragging = GizmoManager.get().isDraggingHandle() || wasGizmoDragging;
        if (pendingGizmoUndo != null) {
            try {
                pendingGizmoUndo.run();
            } finally {
                clearPendingGizmoTransaction();
            }
            TimelineCameraController.getInstance().onKeyframeChanged();
            lastGizmoPosition = null;
        } else {
            clearPendingGizmoTransaction();
        }
        if (dragging && GizmoManager.get().isActive()) {
            GizmoManager.get().deactivate();
        }
        wasGizmoDragging = false;
        gizmoMouseCaptured = false;
        lastGizmoCommitHadChange = false;
    }

    private void setLinearEndpointPosition(CameraPathClip clip, LinearEndpoint endpoint, Vec3d target) {
        Vec3d current = getLinearEndpointPosition(clip, endpoint);
        if (current == null || target == null) return;
        Vec3d delta = target.subtract(current);
        if (clip instanceof DollyPathClip dolly) {
            if (endpoint == LinearEndpoint.START) dolly.applyStartEndpointDelta(delta);
            else dolly.applyEndEndpointDelta(delta);
        } else if (clip instanceof CranePathClip crane) {
            if (endpoint == LinearEndpoint.START) crane.applyStartEndpointDelta(delta);
            else crane.applyEndEndpointDelta(delta);
        }
    }


    public void renderHudOverlay(DrawContext context) {
        if (!active || !pendingWorldMouseDown || !boxDragging) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.getWindow() == null) {
            return;
        }

        int windowW = Math.max(1, client.getWindow().getWidth());
        int windowH = Math.max(1, client.getWindow().getHeight());
        int guiW = Math.max(1, client.getWindow().getScaledWidth());
        int guiH = Math.max(1, client.getWindow().getScaledHeight());

        double scaleX = guiW / (double) windowW;
        double scaleY = guiH / (double) windowH;

        int minX = (int) Math.floor(Math.min(dragStartX, dragCurrentX) * scaleX);
        int maxX = (int) Math.ceil(Math.max(dragStartX, dragCurrentX) * scaleX);
        int minY = (int) Math.floor(Math.min(dragStartY, dragCurrentY) * scaleY);
        int maxY = (int) Math.ceil(Math.max(dragStartY, dragCurrentY) * scaleY);

        minX = Math.max(0, Math.min(guiW, minX));
        maxX = Math.max(0, Math.min(guiW, maxX));
        minY = Math.max(0, Math.min(guiH, minY));
        maxY = Math.max(0, Math.min(guiH, maxY));

        if (maxX <= minX || maxY <= minY) {
            return;
        }

        context.fill(minX, minY, maxX, maxY, BOX_FILL_COLOR);
        drawRectOutline(context, minX, minY, maxX, maxY, BOX_BORDER_COLOR, 1);
    }

    private static void drawRectOutline(DrawContext context, int x1, int y1, int x2, int y2, int color, int thickness) {
        int t = Math.max(1, thickness);
        context.fill(x1, y1, x2, y1 + t, color);
        context.fill(x1, y2 - t, x2, y2, color);
        context.fill(x1, y1 + t, x1 + t, y2 - t, color);
        context.fill(x2 - t, y1 + t, x2, y2 - t, color);
    }

    public boolean isKeyframeSelected(CameraKeyframe keyframe) {
        if (keyframe == null) {
            return false;
        }
        TimelineModel model = getTimelineModel();
        if (model == null) {
            return selectedKeyframe != null && keyframe.getId().equals(selectedKeyframe.getId());
        }
        for (Object item : model.getSelectedItems()) {
            if (item instanceof CameraKeyframe cameraKeyframe
                    && cameraKeyframe.getId().equals(keyframe.getId())
                    && containsActiveTrackKeyframe(cameraKeyframe)) {
                return true;
            }
        }
        return false;
    }

    public boolean isOrbitCenterSelected(OrbitPathClip clip) {
        if (!active || clip == null) {
            return false;
        }
        TimelineModel model = getTimelineModel();
        if (model == null) {
            return selectedOrbitClip == clip;
        }
        for (Object item : model.getSelectedItems()) {
            if (item == clip && containsActiveTrackOrbitClip(clip)) {
                return true;
            }
        }
        return false;
    }

    public boolean isLinearEndpointSelected(CameraPathClip clip, LinearEndpoint endpoint) {
        if (!active || clip == null || endpoint == null) {
            return false;
        }
        if (selectedLinearClip != clip || selectedLinearEndpoint != endpoint) {
            return false;
        }
        TimelineModel model = getTimelineModel();
        if (model == null) {
            return true;
        }
        for (Object item : model.getSelectedItems()) {
            if (item == clip && containsActiveTrackLinearClip(clip)) {
                return true;
            }
        }
        return false;
    }

    private boolean isMouseOverDirectorUi() {
        return DirectorServices.get().imgui().isPointerOverDirectorUi();
    }

    private boolean isLeftMouseDown(MinecraftClient client) {
        return GLFW.glfwGetMouseButton(client.getWindow().getHandle(), GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
    }

    public void requestDeleteSelectedKeyframes() {
        TimelineModel model = getTimelineModel();
        TimelineTrack track = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (!canDeleteKeyframes(model, track) || pendingKeyframeDeletion != null) {
            return;
        }
        Set<UUID> selectedIds = getSelectedCameraKeyframes().stream()
                .map(CameraKeyframe::getId)
                .collect(Collectors.toSet());
        if (selectedIds.size() > 1) {
            pendingKeyframeDeletion = new PendingKeyframeDeletion(model, track, selectedIds);
            openDeleteConfirmation = true;
        } else if (!selectedIds.isEmpty()) {
            deleteKeyframes(model, track, selectedIds);
        }
    }

    private boolean canDeleteKeyframes(TimelineModel model, TimelineTrack track) {
        return active && model != null && model == getTimelineModel() && track != null
                && track == TimelineCameraController.getInstance().getActiveCameraTrack()
                && !track.isLocked() && !model.isPlaying() && !model.isScrubbing()
                && !com.director.export.video.VideoExportManager.getInstance().isExporting()
                && !GizmoManager.get().isDraggingHandle();
    }

    public void renderDeleteConfirmation() {
        String prefix = "gui.director.camera_path.delete.";
        String popup = DirectorI18n.translate(prefix + "title") + "###CameraPathDeleteConfirmation";
        if (openDeleteConfirmation) {
            ImGui.openPopup(popup);
            openDeleteConfirmation = false;
        }
        if (!ImGui.beginPopupModal(popup, ImGuiWindowFlags.AlwaysAutoResize)) {
            pendingKeyframeDeletion = null;
            return;
        }
        try {
            PendingKeyframeDeletion pending = pendingKeyframeDeletion;
            if (pending == null || !canDeleteKeyframes(pending.model(), pending.track())) {
                pendingKeyframeDeletion = null;
                ImGui.closeCurrentPopup();
                return;
            }
            ImGui.text(DirectorI18n.translate(prefix + "message", pending.ids().size()));
            if (ImGui.button(DirectorI18n.translate(prefix + "confirm"))) {
                pendingKeyframeDeletion = null;
                ImGui.closeCurrentPopup();
                deleteKeyframes(pending.model(), pending.track(), pending.ids());
                return;
            }
            ImGui.sameLine();
            if (ImGui.button(DirectorI18n.translate(prefix + "cancel"))) {
                pendingKeyframeDeletion = null;
                ImGui.closeCurrentPopup();
            }
        } finally {
            ImGui.endPopup();
        }
    }

    private void deleteKeyframes(TimelineModel model, TimelineTrack track, Set<UUID> selectedIds) {
        List<Object> keyframes = new ArrayList<>();
        track.getAutomationKeyframes().stream()
                .filter(keyframe -> keyframe != null && selectedIds.contains(keyframe.getId()))
                .forEach(keyframes::add);
        for (CameraPathClip path : track.getCameraPathClips()) {
            if (path instanceof CustomPathClip custom) {
                custom.getKeyframes().stream()
                        .filter(keyframe -> selectedIds.contains(keyframe.getId()))
                        .forEach(keyframes::add);
            }
        }
        if (keyframes.isEmpty()) {
            return;
        }

        List<Object> previousSelection = model.getSelectedItems();
        TimelineCommandBridge.execute(new BatchDeleteSelectionCommand(model, keyframes) {
            @Override
            protected void doExecute() {
                super.doExecute();
                model.clearSelection();
                refreshCameraPathAfterUndo();
            }

            @Override
            protected void doUndo() {
                super.doUndo();
                model.addItemsToSelection(previousSelection, true);
                refreshCameraPathAfterUndo();
            }
        });
    }

    private record PendingKeyframeDeletion(TimelineModel model, TimelineTrack track, Set<UUID> ids) {}

    private List<CameraKeyframe> getSelectedCameraKeyframes() {
        TimelineModel model = getTimelineModel();
        if (model == null) {
            return List.of();
        }
        List<CameraKeyframe> selected = new ArrayList<>();
        for (Object item : model.getSelectedItems()) {
            if (item instanceof CameraKeyframe keyframe && containsActiveTrackKeyframe(keyframe)) {
                selected.add(keyframe);
            }
        }
        return selected;
    }

    public enum PickWinner {
        NONE,
        ORBIT,
        LINEAR,
        ORTHO,
        KEYFRAME
    }

    /**
     * C-R03: 跨路径类型统一候选竞争比较（关键帧点优先于路径线；同层级按射线几何距离最近胜出）。
     */
    public static PickWinner chooseWinningPick(
            Double orbitDist, Double linearDist, OrthoPathHit orthoHit,
            Double keyframeDist, boolean keyframeDirectPoint) {
        PickWinner winner = PickWinner.NONE;
        int bestTier = Integer.MAX_VALUE;
        double bestDist = Double.POSITIVE_INFINITY;

        if (keyframeDist != null && Double.isFinite(keyframeDist)) {
            int tier = keyframeDirectPoint ? 0 : 1;
            if (tier < bestTier || (tier == bestTier && keyframeDist < bestDist)) {
                bestTier = tier;
                bestDist = keyframeDist;
                winner = PickWinner.KEYFRAME;
            }
        }
        if (orthoHit != null && Double.isFinite(orthoHit.distance())) {
            int tier = orthoHit.keyframe() != null ? 0 : 1;
            if (tier < bestTier || (tier == bestTier && orthoHit.distance() < bestDist)) {
                bestTier = tier;
                bestDist = orthoHit.distance();
                winner = PickWinner.ORTHO;
            }
        }
        if (linearDist != null && Double.isFinite(linearDist)) {
            int tier = 1;
            if (tier < bestTier || (tier == bestTier && linearDist < bestDist)) {
                bestTier = tier;
                bestDist = linearDist;
                winner = PickWinner.LINEAR;
            }
        }
        if (orbitDist != null && Double.isFinite(orbitDist)) {
            int tier = 1;
            if (tier < bestTier || (tier == bestTier && orbitDist < bestDist)) {
                bestTier = tier;
                bestDist = orbitDist;
                winner = PickWinner.ORBIT;
            }
        }
        return winner;
    }

    private void handleAnchorPick() {
        DirectorInputSystem.ImGuiRay ray = DirectorInputSystem.computeImGuiRay();
        if (ray == null) {
            return;
        }

        OrbitPathClip orbitPicked = pickNearestOrbitInteraction(ray.origin(), ray.direction());
        Double orbitDist = orbitPicked != null
                ? Math.min(
                        pickOrbitHitDistance(ray.origin(), ray.direction(), orbitPicked, true),
                        pickOrbitHitDistance(ray.origin(), ray.direction(), orbitPicked, false))
                : null;

        LinearPathHit linearPicked = pickNearestLinearInteraction(ray.origin(), ray.direction());
        Double linearDist = linearPicked != null ? linearPicked.distance() : null;

        OrthoPathHit orthoPicked = pickNearestOrthoInteraction(ray.origin(), ray.direction());

        CameraKeyframe directKf = pickNearestKeyframe(ray.origin(), ray.direction());
        boolean kfDirectPoint = directKf != null;
        CameraKeyframe pickedKf = directKf != null ? directKf : pickNearestKeyframeFromCurve(ray.origin(), ray.direction());
        Double kfDist = null;
        if (pickedKf != null) {
            kfDist = distanceRayToPointStatic(ray.origin(), ray.direction(), toVec(pickedKf.getPosition()));
            if (!Double.isFinite(kfDist)) {
                kfDist = 0.5;
            }
        }

        PickWinner winner = chooseWinningPick(orbitDist, linearDist, orthoPicked, kfDist, kfDirectPoint);
        switch (winner) {
            case ORBIT -> selectOrbitCenter(orbitPicked);
            case LINEAR -> selectLinearEndpoint(linearPicked.clip(), linearPicked.endpoint());
            case ORTHO -> selectOrthoTarget(orthoPicked.clip(), orthoPicked.keyframe(), orthoPicked.anchor());
            case KEYFRAME -> {
                selectedOrbitClip = null;
                selectedLinearClip = null;
                selectedLinearEndpoint = null;
                selectedOrthoClip = null;
                selectedOrthoKeyframe = null;
                selectedKeyframe = pickedKf;
                TimelineModel model = getTimelineModel();
                if (model != null) {
                    model.selectItem(pickedKf, false);
                }
                showGizmoFor(pickedKf);
            }
            case NONE -> clearSelectionAndGizmo();
        }
    }

    private void selectOrbitCenter(OrbitPathClip clip) {
        selectedKeyframe = null;
        selectedLinearClip = null;
        selectedLinearEndpoint = null;
        selectedOrthoClip = null;
        selectedOrthoKeyframe = null;
        selectedOrbitClip = clip;
        TimelineModel model = getTimelineModel();
        if (model != null) {
            model.selectItem(clip, false);
        }
        showGizmoForOrbitCenter(clip);
    }

    private void selectLinearEndpoint(CameraPathClip clip, LinearEndpoint endpoint) {
        selectedKeyframe = null;
        selectedOrbitClip = null;
        selectedOrthoClip = null;
        selectedOrthoKeyframe = null;
        selectedLinearClip = clip;
        selectedLinearEndpoint = endpoint;
        TimelineModel model = getTimelineModel();
        if (model != null) {
            model.selectItem(clip, false);
        }
        showGizmoForLinearEndpoint(clip, endpoint);
    }

    private void selectOrthoTarget(OrthoPathClip clip, OrthoPathClip.OrthoKeyframe keyframe, OrthoGizmoAnchor anchor) {
        selectedKeyframe = null;
        selectedOrbitClip = null;
        selectedLinearClip = null;
        selectedLinearEndpoint = null;
        selectedOrthoClip = clip;
        selectedOrthoKeyframe = keyframe;
        selectedOrthoAnchor = anchor != null ? anchor : OrthoGizmoAnchor.TARGET;
        TimelineModel model = getTimelineModel();
        if (model != null) {
            model.selectItem(keyframe != null ? keyframe : clip, false);
        }
        showGizmoForOrthoTarget(clip, keyframe, selectedOrthoAnchor);
    }

    private void syncSelectionFromTimeline() {
        OrbitPathClip orbit = findSelectedOrbitClip();
        CameraPathClip linear = findSelectedLinearPathClip();
        OrthoPathHit orthoSel = findSelectedOrthoTarget();
        CameraKeyframe keyframe = findSelectedCameraKeyframe();
        if (orbit != null && orbit != selectedOrbitClip) {
            selectedKeyframe = null;
            selectedLinearClip = null;
            selectedLinearEndpoint = null;
            selectedOrthoClip = null;
            selectedOrthoKeyframe = null;
            selectedOrbitClip = orbit;
            showGizmoForOrbitCenter(orbit);
        } else if (linear != null && (linear != selectedLinearClip || selectedLinearEndpoint == null)) {
            selectedKeyframe = null;
            selectedOrbitClip = null;
            selectedOrthoClip = null;
            selectedOrthoKeyframe = null;
            selectedLinearClip = linear;
            selectedLinearEndpoint = LinearEndpoint.START;
            showGizmoForLinearEndpoint(linear, LinearEndpoint.START);
        } else if (orthoSel != null && (orthoSel.clip() != selectedOrthoClip || orthoSel.keyframe() != selectedOrthoKeyframe)) {
            selectedKeyframe = null;
            selectedOrbitClip = null;
            selectedLinearClip = null;
            selectedLinearEndpoint = null;
            selectedOrthoClip = orthoSel.clip();
            selectedOrthoKeyframe = orthoSel.keyframe();
            selectedOrthoAnchor = orthoSel.anchor();
            showGizmoForOrthoTarget(orthoSel.clip(), orthoSel.keyframe(), selectedOrthoAnchor);
        } else if (keyframe != null && keyframe != selectedKeyframe) {
            selectedOrbitClip = null;
            selectedLinearClip = null;
            selectedLinearEndpoint = null;
            selectedOrthoClip = null;
            selectedOrthoKeyframe = null;
            selectedKeyframe = keyframe;
            showGizmoFor(keyframe);
        } else if (orbit == null && linear == null && orthoSel == null && keyframe == null && selectedOrthoClip != null) {
            // C-R04: 时间线取消选择后及时清理正交 Gizmo，防止残留
            clearOrthoSelectionAndGizmo();
        }
    }

    private OrthoPathHit pickNearestOrthoInteraction(Vec3d rayOrigin, Vec3d rayDir) {
        if (!active || !CameraPathRenderer.getInstance().isEnabled()) {
            return null;
        }
        TimelineTrack track = resolveEditableCameraTrack();
        return pickNearestOrthoInTrack(track, rayOrigin, rayDir);
    }

    /**
     * C-R01: 纯几何分层拾取（严格优先级：Tier 1 正交关键帧点 > Tier 2 路径线与起止锚点 > Tier 3 视线），
     * 保证路径线永远不会覆盖有效的关键帧命中。
     */
    public static OrthoPathHit pickNearestOrthoInTrack(TimelineTrack track, Vec3d rayOrigin, Vec3d rayDir) {
        if (track == null || track.getType() != TrackType.CAMERA || rayOrigin == null || rayDir == null) {
            return null;
        }
        OrthoPathHit bestKeyframe = null;
        double bestKfScore = Double.POSITIVE_INFINITY;
        OrthoPathHit bestPathOrAnchor = null;
        double bestPathScore = Double.POSITIVE_INFINITY;
        OrthoPathHit bestSightline = null;
        double bestSightScore = Double.POSITIVE_INFINITY;

        for (CameraPathClip pathClip : track.getCameraPathClips()) {
            if (!(pathClip instanceof OrthoPathClip ortho) || !ortho.isEnabled()) {
                continue;
            }
            CameraPathRenderer.OrthoPathPreview preview = CameraPathRenderer.sampleOrthoPath(ortho);

            // Tier 1: 正交关键帧点（相机点或目标中心点）
            List<OrthoPathClip.OrthoKeyframe> kfs = ortho.getKeyframes();
            for (int i = 0; i < kfs.size(); i++) {
                OrthoPathClip.OrthoKeyframe kf = kfs.get(i);
                Vec3d kfCam = i < preview.keyframeCameraPoints().size() ? preview.keyframeCameraPoints().get(i) : null;
                Vec3d kfTarget = i < preview.keyframeTargetPoints().size() ? preview.keyframeTargetPoints().get(i) : null;
                if (kfCam != null) {
                    double dist = distanceRayToPointStatic(rayOrigin, rayDir, kfCam);
                    double threshold = orthoPickThreshold(rayOrigin.distanceTo(kfCam), 0.90, 0.030);
                    double score = dist / threshold;
                    if (dist <= threshold && score < bestKfScore) {
                        bestKfScore = score;
                        bestKeyframe = new OrthoPathHit(ortho, kf, OrthoGizmoAnchor.CAMERA, dist);
                    }
                }
                if (kfTarget != null) {
                    double dist = distanceRayToPointStatic(rayOrigin, rayDir, kfTarget);
                    double threshold = orthoPickThreshold(rayOrigin.distanceTo(kfTarget), 0.80, 0.026);
                    double score = dist / threshold;
                    if (dist <= threshold && score < bestKfScore) {
                        bestKfScore = score;
                        bestKeyframe = new OrthoPathHit(ortho, kf, OrthoGizmoAnchor.TARGET, dist);
                    }
                }
            }

            // Tier 2: 相机轨迹线、目标中心轨迹线、起止锚点（整体选中正交路径）
            List<Vec3d> camPoly = preview.cameraPoints();
            for (int i = 0; i < camPoly.size() - 1; i++) {
                SegmentHit hit = distanceRayToSegmentStatic(rayOrigin, rayDir, camPoly.get(i), camPoly.get(i + 1));
                double threshold = orthoPickThreshold(rayOrigin.distanceTo(hit.point), 0.85, 0.026);
                double score = hit.distance / threshold;
                if (hit.distance <= threshold && score < bestPathScore) {
                    bestPathScore = score;
                    bestPathOrAnchor = new OrthoPathHit(ortho, null, OrthoGizmoAnchor.CAMERA, hit.distance);
                }
            }
            List<Vec3d> targetPoly = preview.targetPoints();
            for (int i = 0; i < targetPoly.size() - 1; i++) {
                SegmentHit hit = distanceRayToSegmentStatic(rayOrigin, rayDir, targetPoly.get(i), targetPoly.get(i + 1));
                double threshold = orthoPickThreshold(rayOrigin.distanceTo(hit.point), 0.75, 0.024);
                double score = hit.distance / threshold;
                if (hit.distance <= threshold && score < bestPathScore) {
                    bestPathScore = score;
                    bestPathOrAnchor = new OrthoPathHit(ortho, null, OrthoGizmoAnchor.TARGET, hit.distance);
                }
            }
            double camDist = distanceRayToPointStatic(rayOrigin, rayDir, preview.anchorCameraPos());
            double camThresh = orthoPickThreshold(rayOrigin.distanceTo(preview.anchorCameraPos()), 0.90, 0.028);
            if (camDist <= camThresh && (camDist / camThresh) < bestPathScore) {
                bestPathScore = camDist / camThresh;
                bestPathOrAnchor = new OrthoPathHit(ortho, null, OrthoGizmoAnchor.CAMERA, camDist);
            }
            double tgtDist = distanceRayToPointStatic(rayOrigin, rayDir, preview.anchorTargetPos());
            double tgtThresh = orthoPickThreshold(rayOrigin.distanceTo(preview.anchorTargetPos()), 0.80, 0.026);
            if (tgtDist <= tgtThresh && (tgtDist / tgtThresh) < bestPathScore) {
                bestPathScore = tgtDist / tgtThresh;
                bestPathOrAnchor = new OrthoPathHit(ortho, null, OrthoGizmoAnchor.TARGET, tgtDist);
            }

            // Tier 3: 起点视线
            if (preview.anchorCameraPos().squaredDistanceTo(preview.anchorTargetPos()) > 1e-4) {
                SegmentHit hit = distanceRayToSegmentStatic(rayOrigin, rayDir,
                        preview.anchorCameraPos(), preview.anchorTargetPos());
                double threshold = orthoPickThreshold(rayOrigin.distanceTo(hit.point), 0.75, 0.024);
                double score = hit.distance / threshold;
                if (hit.distance <= threshold && score < bestSightScore) {
                    bestSightScore = score;
                    bestSightline = new OrthoPathHit(ortho, null, OrthoGizmoAnchor.TARGET, hit.distance);
                }
            }
        }
        if (bestKeyframe != null) return bestKeyframe;
        if (bestPathOrAnchor != null) return bestPathOrAnchor;
        return bestSightline;
    }

    private static double orthoPickThreshold(double distanceFromViewer, double baseRadius, double angularScale) {
        return Math.clamp(Math.max(baseRadius, distanceFromViewer * angularScale), baseRadius, 24.0);
    }

    private static double distanceRayToPointStatic(Vec3d rayOrigin, Vec3d rayDir, Vec3d point) {
        double t = point.subtract(rayOrigin).dotProduct(rayDir);
        if (t < 0) {
            return Double.POSITIVE_INFINITY;
        }
        return rayOrigin.add(rayDir.multiply(t)).distanceTo(point);
    }

    private static SegmentHit distanceRayToSegmentStatic(Vec3d rayOrigin, Vec3d rayDir, Vec3d segA, Vec3d segB) {
        Vec3d u = rayDir;
        Vec3d v = segB.subtract(segA);
        Vec3d w = rayOrigin.subtract(segA);
        double a = u.dotProduct(u);
        double b = u.dotProduct(v);
        double c = v.dotProduct(v);
        double d = u.dotProduct(w);
        double e = v.dotProduct(w);
        double denom = a * c - b * b;

        double s;
        double t;
        if (c < 1.0e-10) {
            t = 0.0;
            s = Math.max(0.0, -d / Math.max(a, 1.0e-10));
        } else if (denom < 1.0e-10) {
            t = Math.clamp(e / c, 0.0, 1.0);
            s = Math.max(0.0, (b * t - d) / Math.max(a, 1.0e-10));
        } else {
            s = (b * e - c * d) / denom;
            t = (a * e - b * d) / denom;
            if (s < 0.0) {
                s = 0.0;
                t = Math.clamp(e / c, 0.0, 1.0);
            } else if (t < 0.0) {
                t = 0.0;
                s = Math.max(0.0, -d / Math.max(a, 1.0e-10));
            } else if (t > 1.0) {
                t = 1.0;
                s = Math.max(0.0, (b - d) / Math.max(a, 1.0e-10));
            }
        }
        Vec3d rayPoint = rayOrigin.add(rayDir.multiply(s));
        Vec3d segmentPoint = segA.add(v.multiply(t));
        return new SegmentHit(rayPoint.distanceTo(segmentPoint), segmentPoint, t);
    }

    private OrbitPathClip pickNearestOrbitInteraction(Vec3d rayOrigin, Vec3d rayDir) {
        if (!active || !CameraPathRenderer.getInstance().isEnabled()) {
            return null;
        }

        OrbitPathClip pathPick = pickNearestOrbitPath(rayOrigin, rayDir);
        OrbitPathClip centerPick = pickNearestOrbitCenter(rayOrigin, rayDir);
        if (pathPick == null) {
            return centerPick;
        }
        if (centerPick == null) {
            return pathPick;
        }
        return pickOrbitHitDistance(rayOrigin, rayDir, pathPick, true)
                <= pickOrbitHitDistance(rayOrigin, rayDir, centerPick, false)
                ? pathPick
                : centerPick;
    }

    private double pickOrbitHitDistance(Vec3d rayOrigin, Vec3d rayDir, OrbitPathClip clip, boolean pathNotCenter) {
        if (pathNotCenter) {
            double best = Double.POSITIVE_INFINITY;
            java.util.List<Vec3d> points = clip.samplePathPositions();
            for (int i = 0; i < points.size() - 1; i++) {
                SegmentHit hit = distanceRayToSegment(rayOrigin, rayDir, points.get(i), points.get(i + 1));
                if (hit.distance < best) {
                    best = hit.distance;
                }
            }
            return best;
        }
        Vec3d point = clip.getCenter();
        double t = point.subtract(rayOrigin).dotProduct(rayDir);
        if (t < 0) {
            return Double.POSITIVE_INFINITY;
        }
        Vec3d closest = rayOrigin.add(rayDir.multiply(t));
        return closest.distanceTo(point);
    }

    private OrbitPathClip pickNearestOrbitPath(Vec3d rayOrigin, Vec3d rayDir) {
        TimelineTrack track = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (track == null || track.getType() != TrackType.CAMERA) {
            return null;
        }

        OrbitPathClip best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (com.director.timeline.model.camera.path.CameraPathClip pathClip : track.getCameraPathClips()) {
            if (!(pathClip instanceof OrbitPathClip orbit) || !orbit.isEnabled()) {
                continue;
            }
            java.util.List<Vec3d> points = orbit.samplePathPositions();
            for (int i = 0; i < points.size() - 1; i++) {
                SegmentHit hit = distanceRayToSegment(rayOrigin, rayDir, points.get(i), points.get(i + 1));
                double threshold = ORBIT_PATH_PICK_BASE_RADIUS
                        + Math.min(1.0, rayOrigin.distanceTo(hit.point) * ORBIT_PATH_PICK_DISTANCE_SCALE);
                if (hit.distance <= threshold && hit.distance < bestDistance) {
                    bestDistance = hit.distance;
                    best = orbit;
                }
            }
        }
        return best;
    }

    private OrbitPathClip pickNearestOrbitCenter(Vec3d rayOrigin, Vec3d rayDir) {
        TimelineTrack track = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (track == null || track.getType() != TrackType.CAMERA) {
            return null;
        }

        OrbitPathClip best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (com.director.timeline.model.camera.path.CameraPathClip pathClip : track.getCameraPathClips()) {
            if (!(pathClip instanceof OrbitPathClip orbit) || !orbit.isEnabled()) {
                continue;
            }
            Vec3d point = orbit.getCenter();
            double t = point.subtract(rayOrigin).dotProduct(rayDir);
            if (t < 0) {
                continue;
            }
            Vec3d closest = rayOrigin.add(rayDir.multiply(t));
            double distance = closest.distanceTo(point);
            double threshold = ORBIT_CENTER_PICK_BASE_RADIUS
                    + Math.min(1.0, rayOrigin.distanceTo(point) * ORBIT_CENTER_PICK_DISTANCE_SCALE);
            if (distance <= threshold && distance < bestDistance) {
                bestDistance = distance;
                best = orbit;
            }
        }
        return best;
    }

    private LinearPathHit pickNearestLinearInteraction(Vec3d rayOrigin, Vec3d rayDir) {
        if (!active || !CameraPathRenderer.getInstance().isEnabled()) {
            return null;
        }

        TimelineTrack track = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (track == null || track.getType() != TrackType.CAMERA) {
            return null;
        }

        LinearPathHit best = null;
        for (CameraPathClip pathClip : track.getCameraPathClips()) {
            if (!(pathClip instanceof DollyPathClip || pathClip instanceof CranePathClip) || !pathClip.isEnabled()) {
                continue;
            }
            ensureLinearClipInitialized(pathClip);

            for (LinearEndpoint endpoint : LinearEndpoint.values()) {
                Vec3d point = getLinearEndpointPosition(pathClip, endpoint);
                if (point == null) {
                    continue;
                }
                double distance = distanceRayToPoint(rayOrigin, rayDir, point);
                double threshold = LINEAR_ENDPOINT_PICK_BASE_RADIUS
                        + Math.min(1.0, rayOrigin.distanceTo(point) * LINEAR_ENDPOINT_PICK_DISTANCE_SCALE);
                if (distance <= threshold && (best == null || distance < best.distance())) {
                    best = new LinearPathHit(pathClip, endpoint, distance);
                }
            }

            java.util.List<Vec3d> points = sampleLinearPathPositions(pathClip);
            for (int i = 0; i < points.size() - 1; i++) {
                SegmentHit hit = distanceRayToSegment(rayOrigin, rayDir, points.get(i), points.get(i + 1));
                double threshold = LINEAR_PATH_PICK_BASE_RADIUS
                        + Math.min(1.0, rayOrigin.distanceTo(hit.point) * LINEAR_PATH_PICK_DISTANCE_SCALE);
                if (hit.distance > threshold) {
                    continue;
                }
                Vec3d start = getLinearEndpointPosition(pathClip, LinearEndpoint.START);
                Vec3d end = getLinearEndpointPosition(pathClip, LinearEndpoint.END);
                if (start == null || end == null) {
                    continue;
                }
                LinearEndpoint endpoint = start.squaredDistanceTo(hit.point) <= end.squaredDistanceTo(hit.point)
                        ? LinearEndpoint.START
                        : LinearEndpoint.END;
                if (best == null || hit.distance < best.distance()) {
                    best = new LinearPathHit(pathClip, endpoint, hit.distance);
                }
            }
        }
        return best;
    }

    private static double distanceRayToPoint(Vec3d rayOrigin, Vec3d rayDir, Vec3d point) {
        double t = point.subtract(rayOrigin).dotProduct(rayDir);
        if (t < 0) {
            return Double.POSITIVE_INFINITY;
        }
        Vec3d closest = rayOrigin.add(rayDir.multiply(t));
        return closest.distanceTo(point);
    }

    private static java.util.List<Vec3d> sampleLinearPathPositions(CameraPathClip clip) {
        if (clip instanceof DollyPathClip dolly) {
            return dolly.samplePathPositions();
        }
        if (clip instanceof CranePathClip crane) {
            return crane.samplePathPositions();
        }
        return java.util.List.of();
    }

    private static void ensureLinearClipInitialized(CameraPathClip clip) {
        switch (clip) {
            case DollyPathClip dolly -> {
                if (dolly.getStartPosition() == null || dolly.getDollyDirection() == null) {
                    dolly.sample(clip.getStartTime());
                }
            }
            case CranePathClip crane -> {
                if (crane.getStartPosition() == null) {
                    crane.sample(clip.getStartTime());
                }
            }
            case null, default -> {
            }
        }
    }

    private boolean isDoubleClick(MinecraftClient client) {
        long now = System.currentTimeMillis();
        double dx = client.mouse.getX() - lastClickX;
        double dy = client.mouse.getY() - lastClickY;
        return lastClickTimeMs > 0L
                && now - lastClickTimeMs <= DOUBLE_CLICK_MAX_INTERVAL_MS
                && (dx * dx + dy * dy) <= DOUBLE_CLICK_MAX_DISTANCE_PX * DOUBLE_CLICK_MAX_DISTANCE_PX;
    }

    private void rememberClick(MinecraftClient client) {
        lastClickTimeMs = System.currentTimeMillis();
        lastClickX = client.mouse.getX();
        lastClickY = client.mouse.getY();
    }

    private boolean handleDoubleClickInsert() {
        DirectorInputSystem.ImGuiRay ray = DirectorInputSystem.computeImGuiRay();
        if (ray == null) {
            return false;
        }

        CurveHit hit = pickCurveHit(ray.origin(), ray.direction());
        if (hit == null) {
            return false;
        }

        TimelineTrack track = TimelineCameraController.getInstance().getActiveCameraTrack();
        TimelineModel model = getTimelineModel();
        if (model == null || track == null || track.getType() != TrackType.CAMERA || track.isLocked()) {
            return false;
        }

        CustomPathClip customPathClip = hit.pathClip;
        if (customPathClip == null) {
            return false;
        }

        TimelineCameraPathManager manager = new TimelineCameraPathManager();
        manager.setDefaultInterpolation(track.getCameraDefaultInterpolation());
        manager.setKeyframes(customPathClip.getKeyframes());
        CameraSample sample = manager.sample(hit.time).orElse(null);
        if (sample == null) {
            return false;
        }

        CameraKeyframe keyframe = getCameraKeyframe(hit, sample);

        List<Object> previousSelection = model.getSelectedItems();
        TimelineCommandBridge.execute(new AddCameraPathKeyframeCommand(model, customPathClip, keyframe) {
            @Override
            protected void doExecute() {
                super.doExecute();
                model.selectItem(keyframe, false);
                syncSelectionFromTimeline();
            }

            @Override
            protected void doUndo() {
                super.doUndo();
                model.addItemsToSelection(previousSelection, true);
                refreshCameraPathAfterUndo();
            }
        });
        return true;
    }

    private static @NotNull CameraKeyframe getCameraKeyframe(CurveHit hit, CameraSample sample) {
        CameraKeyframe keyframe = new CameraKeyframe(String.format("Camera @ %.2fs", hit.time), hit.time);
        keyframe.setPosition(new Vector3f((float) sample.position().x, (float) sample.position().y, (float) sample.position().z));
        keyframe.setRotation(new Vector3f(sample.pitch(), sample.yaw(), sample.roll()));
        keyframe.copyOpticalFrom(sample);
        if (hit.previousKeyframe != null) {
            keyframe.setKeyType(hit.previousKeyframe.getKeyType());
            keyframe.setSegmentPathType(hit.previousKeyframe.getSegmentPathType());
            keyframe.setRotationInterpolation(hit.previousKeyframe.getRotationInterpolation());
            keyframe.setHandleMode(hit.previousKeyframe.getHandleMode());
        }
        return keyframe;
    }

    private void handleBoxSelect(MinecraftClient client, double x0, double y0, double x1, double y1) {
        double minX = Math.min(x0, x1);
        double maxX = Math.max(x0, x1);
        double minY = Math.min(y0, y1);
        double maxY = Math.max(y0, y1);

        List<Object> selected = new ArrayList<>();
        for (CameraKeyframe keyframe : getActiveCameraKeyframes()) {
            ScreenPoint point = worldToScreen(client, toVec(keyframe.getPosition()));
            if (point != null && point.x >= minX && point.x <= maxX && point.y >= minY && point.y <= maxY) {
                selected.add(keyframe);
            }
        }
        TimelineTrack activeTrack = resolveEditableCameraTrack();
        if (activeTrack != null && activeTrack.getType() == TrackType.CAMERA) {
            for (CameraPathClip pathClip : activeTrack.getCameraPathClips()) {
                if (!(pathClip instanceof OrthoPathClip ortho) || !ortho.isEnabled()) continue;
                CameraPathRenderer.OrthoPathPreview preview = CameraPathRenderer.sampleOrthoPath(ortho);
                List<OrthoPathClip.OrthoKeyframe> kfs = ortho.getKeyframes();
                boolean anyKfHit = false;
                for (int i = 0; i < kfs.size(); i++) {
                    Vec3d kfCam = i < preview.keyframeCameraPoints().size() ? preview.keyframeCameraPoints().get(i) : null;
                    Vec3d kfTgt = i < preview.keyframeTargetPoints().size() ? preview.keyframeTargetPoints().get(i) : null;
                    ScreenPoint camPt = kfCam != null ? worldToScreen(client, kfCam) : null;
                    ScreenPoint tgtPt = kfTgt != null ? worldToScreen(client, kfTgt) : null;
                    boolean hit = (camPt != null && camPt.x >= minX && camPt.x <= maxX && camPt.y >= minY && camPt.y <= maxY)
                            || (tgtPt != null && tgtPt.x >= minX && tgtPt.x <= maxX && tgtPt.y >= minY && tgtPt.y <= maxY);
                    if (hit) {
                        selected.add(kfs.get(i));
                        anyKfHit = true;
                    }
                }
                if (!anyKfHit) {
                    ScreenPoint camPt = worldToScreen(client, preview.anchorCameraPos());
                    ScreenPoint tgtPt = worldToScreen(client, preview.anchorTargetPos());
                    boolean hit = (camPt != null && camPt.x >= minX && camPt.x <= maxX && camPt.y >= minY && camPt.y <= maxY)
                            || (tgtPt != null && tgtPt.x >= minX && tgtPt.x <= maxX && tgtPt.y >= minY && tgtPt.y <= maxY);
                    if (hit) {
                        selected.add(ortho);
                    }
                }
            }
        }

        TimelineModel model = getTimelineModel();
        if (model != null) {
            model.clearSelection();
            for (int i = 0; i < selected.size(); i++) {
                model.selectItem(selected.get(i), i > 0);
            }
        }

        if (selected.size() == 1 && selected.getFirst() instanceof CameraKeyframe kf) {
            selectedKeyframe = kf;
            selectedOrbitClip = null;
            selectedLinearClip = null;
            selectedLinearEndpoint = null;
            selectedOrthoClip = null;
            selectedOrthoKeyframe = null;
            showGizmoFor(selectedKeyframe);
        } else if (selected.size() == 1 && selected.getFirst() instanceof OrthoPathClip ortho) {
            selectedKeyframe = null;
            selectedOrbitClip = null;
            selectedLinearClip = null;
            selectedLinearEndpoint = null;
            selectedOrthoClip = ortho;
            selectedOrthoKeyframe = null;
            selectedOrthoAnchor = OrthoGizmoAnchor.TARGET;
            showGizmoForOrthoTarget(ortho, null, selectedOrthoAnchor);
        } else if (selected.size() == 1 && selected.getFirst() instanceof OrthoPathClip.OrthoKeyframe okf) {
            OrthoPathHit owner = findSelectedOrthoTarget();
            selectedKeyframe = null;
            selectedOrbitClip = null;
            selectedLinearClip = null;
            selectedLinearEndpoint = null;
            selectedOrthoClip = owner != null ? owner.clip() : null;
            selectedOrthoKeyframe = owner != null ? owner.keyframe() : null;
            selectedOrthoAnchor = OrthoGizmoAnchor.TARGET;
            if (selectedOrthoClip != null) {
                showGizmoForOrthoTarget(selectedOrthoClip, selectedOrthoKeyframe, selectedOrthoAnchor);
            }
        } else {
            selectedKeyframe = null;
            selectedOrbitClip = null;
            selectedLinearClip = null;
            selectedLinearEndpoint = null;
            selectedOrthoClip = null;
            selectedOrthoKeyframe = null;
            if (GizmoManager.get().isActive()) {
                GizmoManager.get().deactivate();
            }
        }
        dragCurrentX = x1;
        dragCurrentY = y1;
    }

    private CameraKeyframe pickNearestKeyframe(Vec3d rayOrigin, Vec3d rayDir) {
        List<CameraKeyframe> keyframes = getActiveCameraKeyframes();
        if (keyframes.isEmpty()) {
            return null;
        }

        CameraKeyframe best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (CameraKeyframe keyframe : keyframes) {
            Vec3d point = toVec(keyframe.getPosition());
            double t = point.subtract(rayOrigin).dotProduct(rayDir);
            if (t < 0) {
                continue;
            }
            Vec3d closest = rayOrigin.add(rayDir.multiply(t));
            double distance = closest.distanceTo(point);
            double threshold = ANCHOR_PICK_BASE_RADIUS + Math.min(0.75, rayOrigin.distanceTo(point) * ANCHOR_PICK_DISTANCE_SCALE);
            if (distance <= threshold && distance < bestDistance) {
                bestDistance = distance;
                best = keyframe;
            }
        }
        return best;
    }

    private CameraKeyframe pickNearestKeyframeFromCurve(Vec3d rayOrigin, Vec3d rayDir) {
        CurveHit hit = pickCurveHit(rayOrigin, rayDir);
        return hit != null ? hit.nearestKeyframe : null;
    }

    private CurveHit pickCurveHit(Vec3d rayOrigin, Vec3d rayDir) {
        CurveHit bestHit = null;
        for (KeyframeGroup group : getActiveCameraKeyframeGroups()) {
            CurveHit hit = pickCurveHitInGroup(rayOrigin, rayDir, group);
            if (hit == null) {
                continue;
            }
            if (bestHit == null || hit.distance < bestHit.distance) {
                bestHit = hit;
            }
        }
        return bestHit;
    }

    private CurveHit pickCurveHitInGroup(Vec3d rayOrigin, Vec3d rayDir, KeyframeGroup group) {
        List<CameraKeyframe> keyframes = group.keyframes;
        if (keyframes.size() < 2) {
            return null;
        }
        TimelineCameraPathManager manager = new TimelineCameraPathManager();
        TimelineTrack activeTrack = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (activeTrack != null) {
            manager.setDefaultInterpolation(activeTrack.getCameraDefaultInterpolation());
        }
        manager.setKeyframes(keyframes);
        float start = keyframes.getFirst().getTime();
        float end = keyframes.getLast().getTime();
        float duration = Math.max(0.0001f, end - start);
        int segments = Math.max(8, (int) (duration * 16));
        segments = Math.min(segments, 512);

        Vec3d prevPoint = null;
        float prevTime = start;
        Vec3d bestPoint = null;
        float bestTime = start;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (int i = 0; i <= segments; i++) {
            float time = start + duration * (i / (float) segments);
            CameraSample sample = manager.sample(time).orElse(null);
            if (sample == null) {
                continue;
            }
            Vec3d point = sample.position();
            if (prevPoint != null) {
                SegmentHit hit = distanceRayToSegment(rayOrigin, rayDir, prevPoint, point);
                double threshold = CURVE_PICK_BASE_RADIUS + Math.min(0.75, rayOrigin.distanceTo(hit.point) * CURVE_PICK_DISTANCE_SCALE);
                if (hit.distance <= threshold && hit.distance < bestDistance) {
                    bestDistance = hit.distance;
                    bestPoint = hit.point;
                    bestTime = prevTime + (time - prevTime) * (float) hit.segmentT;
                }
            }
            prevPoint = point;
            prevTime = time;
        }

        if (bestPoint == null) {
            return null;
        }

        CameraKeyframe nearest = null;
        CameraKeyframe previous = null;
        CameraKeyframe next = null;
        double nearestDistance = Double.POSITIVE_INFINITY;
        for (CameraKeyframe keyframe : keyframes) {
            double distance = toVec(keyframe.getPosition()).squaredDistanceTo(bestPoint);
            if (distance < nearestDistance) {
                nearestDistance = distance;
                nearest = keyframe;
            }
            if (keyframe.getTime() <= bestTime && (previous == null || keyframe.getTime() > previous.getTime())) {
                previous = keyframe;
            }
            if (keyframe.getTime() >= bestTime && (next == null || keyframe.getTime() < next.getTime())) {
                next = keyframe;
            }
        }
        return new CurveHit(bestPoint, bestTime, nearest, previous, next, group.pathClip, bestDistance);
    }

    private SegmentHit distanceRayToSegment(Vec3d rayOrigin, Vec3d rayDir, Vec3d segA, Vec3d segB) {
        Vec3d v = segB.subtract(segA);
        Vec3d w0 = rayOrigin.subtract(segA);

        double a = rayDir.dotProduct(rayDir);
        double b = rayDir.dotProduct(v);
        double c = v.dotProduct(v);
        double d = rayDir.dotProduct(w0);
        double e = v.dotProduct(w0);

        if (c < 1e-12) {
            double s = a > 1e-12 ? Math.max(0.0, -d / a) : 0.0;
            Vec3d rayPoint = rayOrigin.add(rayDir.multiply(s));
            return new SegmentHit(rayPoint.distanceTo(segA), segA, 0.0);
        }

        double denom = a * c - b * b;
        double s;
        double t;
        if (denom > 1e-8) {
            s = (b * e - c * d) / denom;
            t = (a * e - b * d) / denom;
            if (s < 0.0) {
                s = 0.0;
                t = Math.max(0.0, Math.min(1.0, e / c));
            } else if (t < 0.0) {
                t = 0.0;
                s = a > 1e-12 ? Math.max(0.0, -d / a) : 0.0;
            } else if (t > 1.0) {
                t = 1.0;
                s = a > 1e-12 ? Math.max(0.0, (b - d) / a) : 0.0;
            }
        } else {
            // Parallel or nearly parallel ray & segment: evaluate both endpoints and pick closer
            double s0 = a > 1e-12 ? Math.max(0.0, -d / a) : 0.0;
            double dist0 = rayOrigin.add(rayDir.multiply(s0)).squaredDistanceTo(segA);
            double s1 = a > 1e-12 ? Math.max(0.0, (b - d) / a) : 0.0;
            double dist1 = rayOrigin.add(rayDir.multiply(s1)).squaredDistanceTo(segB);
            if (dist0 <= dist1) {
                s = s0;
                t = 0.0;
            } else {
                s = s1;
                t = 1.0;
            }
        }

        Vec3d rayPoint = rayOrigin.add(rayDir.multiply(s));
        Vec3d segmentPoint = segA.add(v.multiply(t));
        return new SegmentHit(rayPoint.distanceTo(segmentPoint), segmentPoint, t);
    }

    private Vec3d resolveOrthoGizmoPosition(OrthoPathClip clip, OrthoPathClip.OrthoKeyframe keyframe, OrthoGizmoAnchor anchor) {
        if (clip == null) return Vec3d.ZERO;
        if (keyframe != null) {
            return anchor == OrthoGizmoAnchor.CAMERA
                    ? clip.sampleState(keyframe.getTime()).cameraPosition()
                    : keyframe.getTargetCenter();
        }
        float midTime = clip.getStartTime() + clip.getDuration() * 0.5f;
        OrthoPathClip.SampledState state = clip.sampleState(midTime);
        return anchor == OrthoGizmoAnchor.CAMERA ? state.cameraPosition() : state.targetCenter();
    }

    private void showGizmoForOrthoTarget(OrthoPathClip clip, OrthoPathClip.OrthoKeyframe keyframe, OrthoGizmoAnchor anchor) {
        if (clip == null) return;
        Vec3d pos = resolveOrthoGizmoPosition(clip, keyframe, anchor);
        Box box = anchorBox(pos);
        GizmoManager.get().activate(GizmoType.TRANSFORM, box, pos);
        lastGizmoPosition = pos;
        GizmoInteractionController controller = GizmoManager.get().getController();
        if (controller != null) {
            controller.setRotationHandles(Collections.emptyList());
            controller.setTransformApplier(new OrthoTargetTransformApplier(this));
        }
    }

    private void syncGizmoToSelectedOrthoTarget() {
        if (selectedOrthoClip == null) return;
        if (!GizmoManager.get().isActive()) {
            showGizmoForOrthoTarget(selectedOrthoClip, selectedOrthoKeyframe, selectedOrthoAnchor);
            return;
        }
        Vec3d pos = resolveOrthoGizmoPosition(selectedOrthoClip, selectedOrthoKeyframe, selectedOrthoAnchor);
        if (lastGizmoPosition == null || lastGizmoPosition.squaredDistanceTo(pos) > GIZMO_SYNC_EPSILON_SQ) {
            GizmoManager.get().setTargetBox(anchorBox(pos));
            GizmoManager.get().setPivot(pos);
            lastGizmoPosition = pos;
        }
        GizmoInteractionController controller = GizmoManager.get().getController();
        if (controller != null && !(controller.getTransformApplier() instanceof OrthoTargetTransformApplier)) {
            controller.setRotationHandles(Collections.emptyList());
            controller.setTransformApplier(new OrthoTargetTransformApplier(this));
        }
    }

    private void showGizmoForOrbitCenter(OrbitPathClip clip) {
        Vec3d pos = clip.getCenter();
        Box box = anchorBox(pos);
        GizmoManager.get().activate(GizmoType.TRANSFORM, box, pos);
        lastGizmoPosition = pos;
        GizmoInteractionController controller = GizmoManager.get().getController();
        if (controller != null) {
            controller.setRotationHandles(Collections.emptyList());
            controller.setTransformApplier(new OrbitCenterTransformApplier(this));
        }
    }

    private void syncGizmoToSelectedOrbitCenter() {
        if (!GizmoManager.get().isActive()) {
            showGizmoForOrbitCenter(selectedOrbitClip);
            return;
        }
        Vec3d pos = selectedOrbitClip.getCenter();
        if (lastGizmoPosition == null || lastGizmoPosition.squaredDistanceTo(pos) > GIZMO_SYNC_EPSILON_SQ) {
            GizmoManager.get().setTargetBox(anchorBox(pos));
            GizmoManager.get().setPivot(pos);
            lastGizmoPosition = pos;
        }
        GizmoInteractionController controller = GizmoManager.get().getController();
        if (controller != null && !(controller.getTransformApplier() instanceof OrbitCenterTransformApplier)) {
            controller.setRotationHandles(Collections.emptyList());
            controller.setTransformApplier(new OrbitCenterTransformApplier(this));
        }
    }

    private void showGizmoForLinearEndpoint(CameraPathClip clip, LinearEndpoint endpoint) {
        Vec3d pos = getLinearEndpointPosition(clip, endpoint);
        if (pos == null) {
            return;
        }
        Box box = anchorBox(pos);
        GizmoManager.get().activate(GizmoType.TRANSFORM, box, pos);
        lastGizmoPosition = pos;
        GizmoInteractionController controller = GizmoManager.get().getController();
        if (controller != null) {
            controller.setRotationHandles(Collections.emptyList());
            controller.setTransformApplier(new LinearPathEndpointTransformApplier(this));
        }
    }

    private void syncGizmoToSelectedLinearEndpoint() {
        if (!GizmoManager.get().isActive()) {
            showGizmoForLinearEndpoint(selectedLinearClip, selectedLinearEndpoint);
            return;
        }
        Vec3d pos = getLinearEndpointPosition(selectedLinearClip, selectedLinearEndpoint);
        if (pos == null) {
            return;
        }
        if (lastGizmoPosition == null || lastGizmoPosition.squaredDistanceTo(pos) > GIZMO_SYNC_EPSILON_SQ) {
            GizmoManager.get().setTargetBox(anchorBox(pos));
            GizmoManager.get().setPivot(pos);
            lastGizmoPosition = pos;
        }
        GizmoInteractionController controller = GizmoManager.get().getController();
        if (controller != null && !(controller.getTransformApplier() instanceof LinearPathEndpointTransformApplier)) {
            controller.setRotationHandles(Collections.emptyList());
            controller.setTransformApplier(new LinearPathEndpointTransformApplier(this));
        }
    }

    private void showGizmoFor(CameraKeyframe keyframe) {
        Vec3d pos = toVec(keyframe.getPosition());
        Box box = anchorBox(pos);
        GizmoManager.get().activate(GizmoType.TRANSFORM, box, pos);
        lastGizmoPosition = pos;
        GizmoInteractionController controller = GizmoManager.get().getController();
        if (controller != null) {
            controller.setRotationHandles(Collections.emptyList());
            controller.setTransformApplier(new CameraPathKeyframeTransformApplier(this));
        }
    }

    private void syncGizmoToSelectedKeyframe() {
        if (!GizmoManager.get().isActive()) {
            showGizmoFor(selectedKeyframe);
            return;
        }
        Vec3d pos = toVec(selectedKeyframe.getPosition());
        if (lastGizmoPosition == null || lastGizmoPosition.squaredDistanceTo(pos) > GIZMO_SYNC_EPSILON_SQ) {
            GizmoManager.get().setTargetBox(anchorBox(pos));
            GizmoManager.get().setPivot(pos);
            lastGizmoPosition = pos;
        }
        GizmoInteractionController controller = GizmoManager.get().getController();
        if (controller != null && !(controller.getTransformApplier() instanceof CameraPathKeyframeTransformApplier)) {
            controller.setRotationHandles(Collections.emptyList());
            controller.setTransformApplier(new CameraPathKeyframeTransformApplier(this));
        }
    }

    private void clearOrbitSelectionAndGizmo() {
        selectedOrbitClip = null;
        lastGizmoPosition = null;
        if (GizmoManager.get().isActive()
                && GizmoManager.get().getController() != null
                && GizmoManager.get().getController().getTransformApplier() instanceof OrbitCenterTransformApplier) {
            GizmoManager.get().deactivate();
        }
    }

    private void clearLinearSelectionAndGizmo() {
        selectedLinearClip = null;
        selectedLinearEndpoint = null;
        selectedOrthoClip = null;
        selectedOrthoKeyframe = null;
        lastGizmoPosition = null;
        if (GizmoManager.get().isActive()
                && GizmoManager.get().getController() != null
                && GizmoManager.get().getController().getTransformApplier() instanceof LinearPathEndpointTransformApplier) {
            GizmoManager.get().deactivate();
        }
    }

    private void clearOrthoSelectionAndGizmo() {
        selectedOrthoClip = null;
        selectedOrthoKeyframe = null;
        lastGizmoPosition = null;
        if (GizmoManager.get().isActive()
                && GizmoManager.get().getController() != null
                && GizmoManager.get().getController().getTransformApplier() instanceof OrthoTargetTransformApplier) {
            GizmoManager.get().deactivate();
        }
    }

    private void clearSelectionAndGizmo() {
        selectedKeyframe = null;
        clearOrbitSelectionAndGizmo();
        clearLinearSelectionAndGizmo();
        clearOrthoSelectionAndGizmo();
        lastGizmoPosition = null;
        TimelineModel model = getTimelineModel();
        if (model != null) {
            model.clearSelection();
        }
        if (GizmoManager.get().isActive()) {
            GizmoManager.get().deactivate();
        }
    }

    private OrthoPathHit findSelectedOrthoTarget() {
        TimelineModel model = getTimelineModel();
        if (model == null) {
            return null;
        }
        for (Object item : model.getSelectedItems()) {
            if (item instanceof OrthoPathClip.OrthoKeyframe kf) {
                for (TimelineTrack track : model.getTracks()) {
                    if (track == null || track.getType() != TrackType.CAMERA) continue;
                    OrthoPathClip ortho = track.findOrthoPathClipForKeyframe(kf);
                    if (ortho != null) {
                        OrthoPathClip.OrthoKeyframe liveKf = ortho.findKeyframeById(kf.getId());
                        if (liveKf != null) {
                            return new OrthoPathHit(ortho, liveKf, selectedOrthoAnchor, 0.0);
                        }
                    }
                }
            }
            if (item instanceof OrthoPathClip ortho && containsEditableTrackOrthoClip(ortho)) {
                return new OrthoPathHit(ortho, null, selectedOrthoAnchor, 0.0);
            }
        }
        return null;
    }

    private boolean containsEditableTrackOrthoClip(OrthoPathClip clip) {
        if (clip == null) {
            return false;
        }
        TimelineModel model = getTimelineModel();
        if (model != null) {
            for (TimelineTrack track : model.getTracks()) {
                if (track != null && track.getType() == TrackType.CAMERA
                        && track.getCameraPathClips().contains(clip)) {
                    return true;
                }
            }
        }
        TimelineTrack track = resolveEditableCameraTrack();
        return track != null && track.getType() == TrackType.CAMERA
                && track.getCameraPathClips().contains(clip);
    }

    private OrbitPathClip findSelectedOrbitClip() {
        TimelineModel model = getTimelineModel();
        if (model == null) {
            return null;
        }
        for (Object item : model.getSelectedItems()) {
            if (item instanceof OrbitPathClip orbit && containsActiveTrackOrbitClip(orbit)) {
                return orbit;
            }
        }
        return null;
    }

    private CameraPathClip findSelectedLinearPathClip() {
        TimelineModel model = getTimelineModel();
        if (model == null) {
            return selectedLinearClip;
        }
        for (Object item : model.getSelectedItems()) {
            if (item instanceof DollyPathClip dolly && containsActiveTrackLinearClip(dolly)) {
                return dolly;
            }
            if (item instanceof CranePathClip crane && containsActiveTrackLinearClip(crane)) {
                return crane;
            }
        }
        return null;
    }

    private boolean containsActiveTrackLinearClip(CameraPathClip clip) {
        if (clip == null) {
            return false;
        }
        TimelineTrack track = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (track == null || track.getType() != TrackType.CAMERA) {
            return false;
        }
        for (CameraPathClip pathClip : track.getCameraPathClips()) {
            if (pathClip == clip) {
                return true;
            }
        }
        return false;
    }

    private boolean containsActiveTrackOrbitClip(OrbitPathClip clip) {
        if (clip == null) {
            return false;
        }
        TimelineTrack track = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (track == null || track.getType() != TrackType.CAMERA) {
            return false;
        }
        for (com.director.timeline.model.camera.path.CameraPathClip pathClip : track.getCameraPathClips()) {
            if (pathClip == clip) {
                return true;
            }
        }
        return false;
    }

    private CameraKeyframe findSelectedCameraKeyframe() {
        TimelineModel model = getTimelineModel();
        if (model == null) {
            return null;
        }
        for (Object item : model.getSelectedItems()) {
            if (item instanceof CameraKeyframe keyframe && containsActiveTrackKeyframe(keyframe)) {
                return keyframe;
            }
        }
        return null;
    }

    private boolean containsActiveTrackKeyframe(CameraKeyframe keyframe) {
        if (keyframe == null) {
            return false;
        }
        TimelineTrack track = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (track == null || track.getType() != TrackType.CAMERA) {
            return false;
        }
        for (TimelineSelectable selectable : track.getAutomationKeyframes()) {
            if (selectable != null && keyframe.getId().equals(selectable.getId())) {
                return true;
            }
        }
        return track.findCustomPathClipForKeyframe(keyframe) != null;
    }

    private List<CameraKeyframe> getActiveCameraKeyframes() {
        TimelineTrack track = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (track == null || track.getType() != TrackType.CAMERA) {
            return List.of();
        }
        List<CameraKeyframe> out = new ArrayList<>();
        for (TimelineSelectable selectable : track.getAutomationKeyframes()) {
            if (selectable instanceof CameraKeyframe keyframe) {
                out.add(keyframe);
            }
        }
        for (com.director.timeline.model.camera.path.CameraPathClip pathClip : track.getCameraPathClips()) {
            if (pathClip instanceof CustomPathClip customPathClip) {
                out.addAll(customPathClip.getKeyframes());
            }
        }
        out.sort(Comparator.comparing(CameraKeyframe::getTime));
        return out;
    }

    private List<KeyframeGroup> getActiveCameraKeyframeGroups() {
        TimelineTrack track = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (track == null || track.getType() != TrackType.CAMERA) {
            return List.of();
        }

        List<KeyframeGroup> groups = new ArrayList<>();
        List<CameraKeyframe> legacyKeyframes = new ArrayList<>();
        for (TimelineSelectable selectable : track.getAutomationKeyframes()) {
            if (selectable instanceof CameraKeyframe keyframe) {
                legacyKeyframes.add(keyframe);
            }
        }
        legacyKeyframes.sort(Comparator.comparing(CameraKeyframe::getTime));
        if (legacyKeyframes.size() >= 2) {
            groups.add(new KeyframeGroup(null, legacyKeyframes));
        }

        for (com.director.timeline.model.camera.path.CameraPathClip pathClip : track.getCameraPathClips()) {
            if (!(pathClip instanceof CustomPathClip customPathClip) || customPathClip.getKeyframes().size() < 2) {
                continue;
            }
            List<CameraKeyframe> keyframes = new ArrayList<>(customPathClip.getKeyframes());
            keyframes.sort(Comparator.comparing(CameraKeyframe::getTime));
            groups.add(new KeyframeGroup(customPathClip, keyframes));
        }
        return groups;
    }

    private Vec3d toVec(Vector3f v) {
        return new Vec3d(v.x, v.y, v.z);
    }

    private Box anchorBox(Vec3d pos) {
        return new Box(
                pos.x - ANCHOR_BOX_HALF_SIZE,
                pos.y - ANCHOR_BOX_HALF_SIZE,
                pos.z - ANCHOR_BOX_HALF_SIZE,
                pos.x + ANCHOR_BOX_HALF_SIZE,
                pos.y + ANCHOR_BOX_HALF_SIZE,
                pos.z + ANCHOR_BOX_HALF_SIZE
        );
    }

    private ScreenPoint worldToScreen(MinecraftClient client, Vec3d worldPos) {
        if (client == null || client.gameRenderer == null || client.getWindow() == null) {
            return null;
        }

        Camera camera = client.gameRenderer.getCamera();
        if (camera == null) {
            return null;
        }

        Vec3d rel = worldPos.subtract(camera.getPos());
        org.joml.Vector3f view = new org.joml.Vector3f((float) rel.x, (float) rel.y, (float) rel.z);
        new org.joml.Quaternionf(camera.getRotation()).conjugate().transform(view);

        GameRenderer gr = client.gameRenderer;
        float fov;
        if (gr instanceof GameRendererAccessor accessor) {
            fov = accessor.director$invokeGetFov(camera, 0.0f, true);
        } else {
            fov = (float) client.options.getFov().getValue();
        }

        Matrix4f projection = new Matrix4f(gr.getBasicProjectionMatrix(fov));
        Vector4f clip = new Vector4f(view.x, view.y, view.z, 1.0f).mul(projection);
        if (clip.w <= 1e-6f) {
            return null;
        }

        clip.div(clip.w);
        if (!Float.isFinite(clip.x) || !Float.isFinite(clip.y) || !Float.isFinite(clip.z)
                || clip.z < -1.0f || clip.z > 1.0f) {
            return null;
        }

        double x = (clip.x + 1.0) * 0.5 * client.getWindow().getWidth();
        double y = (1.0 - clip.y) * 0.5 * client.getWindow().getHeight();
        return new ScreenPoint(x, y);
    }

    private record SegmentHit(double distance, Vec3d point, double segmentT) {}

    private record CurveHit(
            Vec3d point,
            float time,
            CameraKeyframe nearestKeyframe,
            CameraKeyframe previousKeyframe,
            CameraKeyframe nextKeyframe,
            CustomPathClip pathClip,
            double distance
    ) {}

    private record KeyframeGroup(CustomPathClip pathClip, List<CameraKeyframe> keyframes) {}

    private record ScreenPoint(double x, double y) {}
}
