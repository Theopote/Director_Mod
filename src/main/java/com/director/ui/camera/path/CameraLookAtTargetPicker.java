package com.director.ui.camera.path;

import com.director.client.input.DirectorInputSystem;
import com.director.core.DirectorServices;
import com.director.export.video.VideoExportManager;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.camera.path.CameraPathClip;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * Phase 2.9-C.3 / C.4: 摄像机世界空间点位拾取工具（统一支持 Custom 观察目标、Dolly/Crane 起终点、Orbit 中心等）。
 * <ul>
 *   <li>鼠标悬停世界时实时更新 {@link #getHoverPreviewPoint()} 供 3D 辅助渲染；</li>
 *   <li>左键确认点位并触发单次 Undo 回调，不修改任何世界方块；</li>
 *   <li>ESC 或右键立即取消，不产生 Undo 记录与脏标记；</li>
 *   <li>切换片段、关闭 Director 或切换工程时自动清理。</li>
 * </ul>
 */
public final class CameraLookAtTargetPicker {

    private static final CameraLookAtTargetPicker INSTANCE = new CameraLookAtTargetPicker();

    private boolean picking = false;
    private java.util.function.BooleanSupplier draftValid;

    /** Use the same modal input owner for a transient, non-camera world point. */
    public boolean beginDraftPick(String tag,java.util.function.BooleanSupplier valid,Consumer<Vec3d> confirm) {
        if (picking || tag==null || valid==null || confirm==null) return false;
        draftValid=valid;
        pickTag=tag;
        onConfirm=confirm;
        picking=true;
        lastLeftMouseDown=true;
        return true;
    }

    public boolean isDraftPick(String tag) {
        return picking && draftValid!=null && Objects.equals(tag,pickTag);
    }

    private boolean validOwner() {
        return draftValid==null ? targetClip!=null : draftValid.getAsBoolean();
    }
    private CameraPathClip targetClip = null;
    private String pickTag = null;
    private TimelineTrack ownerTrack = null;
    private Consumer<Vec3d> onConfirm = null;
    private Vec3d hoverPreviewPoint = null;
    private boolean lastLeftMouseDown = false;

    private CameraLookAtTargetPicker() {}

    public static CameraLookAtTargetPicker getInstance() {
        return INSTANCE;
    }

    public boolean beginPick(CameraPathClip clip, TimelineTrack track, Consumer<Vec3d> confirmCallback) {
        return beginPick(clip, "default", track, confirmCallback);
    }

    public boolean beginPick(CameraPathClip clip, String tag, TimelineTrack track, Consumer<Vec3d> confirmCallback) {
        if (clip == null || confirmCallback == null) {
            return false;
        }
        if (track != null && track.isLocked()) {
            return false;
        }
        this.draftValid=null;
        this.targetClip = clip;
        this.pickTag = tag != null ? tag : "default";
        this.ownerTrack = track;
        this.onConfirm = confirmCallback;
        this.hoverPreviewPoint = null;
        this.picking = true;
        this.lastLeftMouseDown = true; // 防止发起按钮的同一帧点击立刻误确认
        return true;
    }

    public boolean isPicking() {
        return picking;
    }

    public boolean isPickingFor(CameraPathClip clip) {
        return picking && clip != null && targetClip == clip;
    }

    public boolean isPickingFor(CameraPathClip clip, String tag) {
        return isPickingFor(clip) && Objects.equals(pickTag, tag != null ? tag : "default");
    }

    public CameraPathClip getTargetClip() {
        return picking ? targetClip : null;
    }

    public Vec3d getHoverPreviewPoint() {
        return picking ? hoverPreviewPoint : null;
    }

    public void cancel() {
        picking = false;
        draftValid=null;
        targetClip = null;
        pickTag = null;
        ownerTrack = null;
        onConfirm = null;
        hoverPreviewPoint = null;
        lastLeftMouseDown = false;
    }

    public void update() {
        if (!picking) {
            return;
        }
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (!validOwner()
                || (ownerTrack != null && ownerTrack.isLocked())
                || VideoExportManager.getInstance().isExporting()
                || (model != null && (model.isPlaying() || model.isScrubbing()))) {
            cancel();
            return;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.getWindow() == null) {
            cancel();
            return;
        }
        if (!client.isWindowFocused()) {
            hoverPreviewPoint = null;
            return;
        }

        long window = client.getWindow().getHandle();
        boolean escPressed = GLFW.glfwGetKey(window, GLFW.GLFW_KEY_ESCAPE) == GLFW.GLFW_PRESS;
        boolean rightPressed = GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_RIGHT) == GLFW.GLFW_PRESS;
        if (escPressed || rightPressed) {
            cancel();
            return;
        }

        boolean leftDown = GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
        if (DirectorServices.get().imgui().isPointerOverDirectorUi()) {
            hoverPreviewPoint = null;
            lastLeftMouseDown = leftDown;
            return;
        }

        BlockHitResult hit = draftValid!=null?com.director.ui.actor.pick.ActorViewportRay.blockHit():DirectorInputSystem.raycastFromImGui();
        if (draftValid==null && hit == null && client.crosshairTarget instanceof BlockHitResult crosshair
                && crosshair.getType() == HitResult.Type.BLOCK) {
            hit = crosshair;
        }
        if (hit != null && hit.getType() == HitResult.Type.BLOCK) {
            Vec3d p = hit.getPos();
            hoverPreviewPoint = (p != null && Double.isFinite(p.x) && Double.isFinite(p.y) && Double.isFinite(p.z))
                    ? p
                    : Vec3d.ofCenter(hit.getBlockPos());
        } else {
            hoverPreviewPoint = null;
        }

        boolean justPressed = leftDown && !lastLeftMouseDown;
        lastLeftMouseDown = leftDown;
        if (justPressed && hoverPreviewPoint != null) {
            confirmPoint(hoverPreviewPoint);
        }
    }

    /** Headless-testable confirmation entry matching production left-click confirm. */
    public boolean confirmPoint(Vec3d point) {
        if (picking && !validOwner()) { cancel(); return false; }
        if (!picking || onConfirm == null
                || point == null || !Double.isFinite(point.x) || !Double.isFinite(point.y) || !Double.isFinite(point.z)) {
            return false;
        }
        if (ownerTrack != null && ownerTrack.isLocked()) {
            cancel();
            return false;
        }
        Consumer<Vec3d> cb = this.onConfirm;
        cancel();
        cb.accept(point);
        return true;
    }
}
