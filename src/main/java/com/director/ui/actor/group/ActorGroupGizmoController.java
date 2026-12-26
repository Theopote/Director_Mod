package com.director.ui.actor.group;

import com.director.actor.ActorGroup;
import com.director.actor.preview.ActorPreviewManager;
import com.director.actor.runtime.ActorRuntimeController;
import com.director.client.gizmo.Axis;
import com.director.client.gizmo.GizmoManager;
import com.director.client.gizmo.GizmoMode;
import com.director.client.gizmo.GizmoType;
import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.ui.actor.gizmo.ActorGizmoController;
import com.director.ui.actor.pose.ActorBoneGizmoController;
import com.director.ui.properties.PropertyContextService;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 3D Viewport Whole-Group Gizmo controller for {@link ActorGroup}.
 *
 * <p>When an {@link ActorGroup} is inspected (and no single-actor Gizmo owns the viewport),
 * activates a {@link GizmoManager} transform handle at the formation's center so the user can
 * drag-move or rotate the entire formation in 3D with live ground-snapping preview dots and
 * single-step atomic undo/redo via {@link ActorGroupEditCommand}.</p>
 */
public final class ActorGroupGizmoController {

    private static final ActorGroupGizmoController INSTANCE = new ActorGroupGizmoController();
    private static final double PIVOT_THRESHOLD_SQ = 0.0001;
    private static final float RING_RADIUS = 0.42f;
    private static final int RING_SEGMENTS = 16;

    public static ActorGroupGizmoController getInstance() {
        return INSTANCE;
    }

    public record MemberTransform(
            UUID actorId,
            TimelineTrack track,
            EntitySpawnClip spawn,
            Vector3f oldPos,
            float oldYaw,
            Vector3f newPos,
            float newYaw
    ) {}

    private record DragMember(
            UUID actorId,
            TimelineTrack track,
            EntitySpawnClip spawn,
            Vec3d basePos,
            float baseYaw
    ) {}

    private GizmoMode currentMode = GizmoMode.TRANSLATE;
    private boolean snapToGroundOnXZ = true;

    private UUID activeGroupId;
    private boolean ownsGizmo;
    private boolean dragging;
    private GizmoMode dragMode;
    private Vec3d dragPivot;
    private final List<DragMember> dragMembers = new ArrayList<>();

    private Vec3d lastPivot;
    private Box lastBox;
    private List<Vec3d> previewGroundPoints = List.of();
    private Vec3d previewCenter;

    private ActorGroupGizmoController() {
    }

    public GizmoMode getMode() {
        return currentMode;
    }

    public void setMode(GizmoMode mode) {
        GizmoMode next = (mode == GizmoMode.ROTATE) ? GizmoMode.ROTATE : GizmoMode.TRANSLATE;
        if (dragging && currentMode != next) {
            cancelDrag();
        }
        currentMode = next;
        if (ownsGizmo && GizmoManager.get().getContext() != null) {
            GizmoManager.get().getContext().setMode(currentMode);
        }
    }

    public boolean isSnapToGroundOnXZ() {
        return snapToGroundOnXZ;
    }

    public void setSnapToGroundOnXZ(boolean snap) {
        this.snapToGroundOnXZ = snap;
    }

    public boolean isDragging() {
        return dragging;
    }

    public boolean isOwnsGizmo() {
        return ownsGizmo;
    }

    public List<Vec3d> getPreviewGroundPoints() {
        return previewGroundPoints;
    }

    public Vec3d getPreviewCenter() {
        return previewCenter;
    }

    /** Per-frame update called from {@code DirectorScreen} right after {@code ActorGizmoController.update()}. */
    public void update() {
        if (dragging) {
            var client = MinecraftClient.getInstance();
            boolean escape = client != null && client.getWindow() != null
                    && GLFW.glfwGetKey(client.getWindow().getHandle(), GLFW.GLFW_KEY_ESCAPE) == GLFW.GLFW_PRESS;
            if (escape) {
                cancelDrag();
            }
        }

        Object inspected = PropertyContextService.get().getActorInspection();
        ActorGroup group = inspected instanceof ActorGroup g ? g : null;
        TimelineModel model = resolveModel();

        boolean blockedByOtherGizmo = ActorGizmoController.getInstance().getTargetActorId() != null
                || ActorBoneGizmoController.getInstance().isDragging();
        if (group == null || model == null || model.isPlaying() || model.isScrubbing() || blockedByOtherGizmo) {
            deactivateIfOwned();
            return;
        }

        if (!group.getGroupId().equals(activeGroupId)) {
            if (dragging) cancelDrag();
            activeGroupId = group.getGroupId();
            lastPivot = null;
            lastBox = null;
        }

        if (dragging) {
            return;
        }

        List<DragMember> members = collectEditableMembers(model, group);
        if (members.isEmpty()) {
            deactivateIfOwned();
            return;
        }

        // Compute formation bounding box & center pivot
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        double sumX = 0, sumZ = 0;
        List<Vec3d> points = new ArrayList<>(members.size());
        for (DragMember m : members) {
            Vec3d p = m.basePos();
            points.add(p);
            sumX += p.x;
            sumZ += p.z;
            minX = Math.min(minX, p.x - 0.5);
            minY = Math.min(minY, p.y);
            minZ = Math.min(minZ, p.z - 0.5);
            maxX = Math.max(maxX, p.x + 0.5);
            maxY = Math.max(maxY, p.y + 1.8);
            maxZ = Math.max(maxZ, p.z + 0.5);
        }
        Vec3d pivot = new Vec3d(sumX / members.size(), minY, sumZ / members.size());
        Box box = new Box(minX, minY, minZ, maxX, maxY, maxZ);

        previewGroundPoints = List.copyOf(points);
        previewCenter = pivot;

        GizmoManager gm = GizmoManager.get();
        boolean needsActivate = !gm.isActive() || gm.getType() != GizmoType.TRANSFORM || !ownsGizmo;
        if (needsActivate) {
            if (gm.isActive()) {
                gm.deactivate();
            }
            gm.activate(GizmoType.TRANSFORM, box, pivot);
            ownsGizmo = true;
            configureGroupGizmo(gm);
            lastBox = box;
            lastPivot = pivot;
            return;
        }

        configureGroupGizmo(gm);
        if (lastBox == null || !lastBox.equals(box)) {
            gm.setTargetBox(box);
            lastBox = box;
        }
        if (lastPivot == null || lastPivot.squaredDistanceTo(pivot) > PIVOT_THRESHOLD_SQ) {
            gm.setPivot(pivot);
            lastPivot = pivot;
        }
    }

    private void configureGroupGizmo(GizmoManager gm) {
        var controller = gm.getController();
        if (controller == null) return;
        if (!(controller.getTransformApplier() instanceof ActorGroupTransformApplier)) {
            controller.setTransformApplier(new ActorGroupTransformApplier(DirectorServices.get().selection(), this));
        }
        if (controller.getRotationHandles().size() != 1
                || controller.getRotationHandles().getFirst().getAxis() != Axis.Y) {
            gm.ensureRotationHandlesForTransform();
            controller.setRotationHandles(controller.getRotationHandles().stream()
                    .filter(handle -> handle.getAxis() == Axis.Y).toList());
        }
        if (gm.getContext() != null) {
            gm.getContext().setOrientation(null);
            gm.setRotationRadiusScale(1.35);
            gm.getContext().setMode(currentMode);
        }
    }

    private void deactivateIfOwned() {
        if (dragging) cancelDrag();
        if (ownsGizmo) {
            GizmoManager gm = GizmoManager.get();
            if (gm.isActive() && gm.getController() != null
                    && gm.getController().getTransformApplier() instanceof ActorGroupTransformApplier) {
                gm.deactivate();
            }
            ownsGizmo = false;
        }
        activeGroupId = null;
        lastPivot = null;
        lastBox = null;
        previewGroundPoints = List.of();
        previewCenter = null;
    }

    // ==================== Drag Session ====================

    void handleDragStart() {
        if (dragging) return;
        Object inspected = PropertyContextService.get().getActorInspection();
        if (!(inspected instanceof ActorGroup group)) return;
        TimelineModel model = resolveModel();
        if (model == null || model.isPlaying() || model.isScrubbing()) return;

        List<DragMember> members = collectEditableMembers(model, group);
        if (members.isEmpty()) return;

        dragMembers.clear();
        dragMembers.addAll(members);
        double sx = 0, sy = Double.POSITIVE_INFINITY, sz = 0;
        for (DragMember m : members) {
            sx += m.basePos().x;
            sy = Math.min(sy, m.basePos().y);
            sz += m.basePos().z;
        }
        dragPivot = new Vec3d(sx / members.size(), sy, sz / members.size());
        dragMode = currentMode;
        dragging = true;
    }

    void handleMoveUpdate(Vec3d totalDelta) {
        if (!dragging || dragMembers.isEmpty() || totalDelta == null) return;
        ClientWorld world = currentClientWorld();
        boolean horizontalOnly = Math.abs(totalDelta.y) < 1e-4
                && (Math.abs(totalDelta.x) > 1e-4 || Math.abs(totalDelta.z) > 1e-4);

        List<Vec3d> points = new ArrayList<>(dragMembers.size());
        for (DragMember m : dragMembers) {
            Vec3d target = m.basePos().add(totalDelta);
            if (snapToGroundOnXZ && horizontalOnly && world != null) {
                target = ActorGroupTimelineCommandService.snapPositionToGround(world, target);
            }
            m.spawn().setPosition((float) target.x, (float) target.y, (float) target.z);
            points.add(target);
        }
        previewGroundPoints = List.copyOf(points);
        previewCenter = dragPivot.add(totalDelta);
        refreshLiveRuntime();
    }

    void handleRotateUpdate(double yawDeltaDegrees) {
        if (!dragging || dragMembers.isEmpty() || !Double.isFinite(yawDeltaDegrees)) return;
        ClientWorld world = currentClientWorld();

        List<Vec3d> points = new ArrayList<>(dragMembers.size());
        for (DragMember m : dragMembers) {
            Vec3d offset = m.basePos().subtract(dragPivot);
            Vec3d rotatedOffset = rotateOffsetXZ(offset, yawDeltaDegrees);
            Vec3d target = dragPivot.add(rotatedOffset);
            if (snapToGroundOnXZ && world != null) {
                target = ActorGroupTimelineCommandService.snapPositionToGround(world, target);
            }
            m.spawn().setPosition((float) target.x, (float) target.y, (float) target.z);
            m.spawn().setYawDeg((float) (m.baseYaw() + yawDeltaDegrees));
            points.add(target);
        }
        previewGroundPoints = List.copyOf(points);
        previewCenter = dragPivot;
        refreshLiveRuntime();
    }

    void handleDragEnd() {
        if (!dragging) return;
        dragging = false;
        TimelineModel model = resolveModel();
        if (model == null || dragMembers.isEmpty()) {
            dragMembers.clear();
            return;
        }

        List<MemberTransform> transforms = new ArrayList<>(dragMembers.size());
        for (DragMember m : dragMembers) {
            Vector3f oldPos = new Vector3f((float) m.basePos().x, (float) m.basePos().y, (float) m.basePos().z);
            Vector3f newPos = new Vector3f(m.spawn().getPosition());
            float oldYaw = m.baseYaw();
            float newYaw = m.spawn().getYawDeg();
            // Restore original before atomic command commit so ActorGroupEditCommand snapshots pre-drag state.
            m.spawn().setPosition(oldPos.x, oldPos.y, oldPos.z);
            m.spawn().setYawDeg(oldYaw);
            if (oldPos.distanceSquared(newPos) > 1e-6f || Math.abs(oldYaw - newYaw) > 1e-4f) {
                transforms.add(new MemberTransform(m.actorId(), m.track(), m.spawn(), oldPos, oldYaw, newPos, newYaw));
            }
        }
        dragMembers.clear();

        if (!transforms.isEmpty()) {
            String desc = dragMode == GizmoMode.ROTATE ? "Rotate actor group" : "Move actor group";
            commitGroupTransform(model, transforms, desc);
        }
        refreshLiveRuntime();
    }

    public void cancelDrag() {
        if (!dragging) return;
        dragging = false;
        for (DragMember m : dragMembers) {
            m.spawn().setPosition((float) m.basePos().x, (float) m.basePos().y, (float) m.basePos().z);
            m.spawn().setYawDeg(m.baseYaw());
        }
        dragMembers.clear();
        refreshLiveRuntime();
    }

    // ==================== Pure Testable Helpers ====================

    /**
     * Rotates an XZ offset around the vertical Y axis using Minecraft yaw convention
     * ({@code forward = (-sin(yaw), cos(yaw))}, so {@code +yawDeltaDegrees} rotates clockwise from +Z toward -X).
     */
    public static Vec3d rotateOffsetXZ(Vec3d offset, double yawDeltaDegrees) {
        double rad = Math.toRadians(yawDeltaDegrees);
        double cos = Math.cos(rad);
        double sin = Math.sin(rad);
        double rx = offset.x * cos - offset.z * sin;
        double rz = offset.x * sin + offset.z * cos;
        return new Vec3d(rx, offset.y, rz);
    }

    /** Commits a batch of member spawn position/yaw transforms as one atomic undoable command. */
    public static int commitGroupTransform(TimelineModel model, List<MemberTransform> transforms, String description) {
        if (model == null || transforms == null || transforms.isEmpty()) return 0;
        List<TimelineTrack> touched = new ArrayList<>(transforms.size());
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>(transforms.size());
        for (MemberTransform t : transforms) {
            touched.add(t.track());
            Vector3f beforePos = new Vector3f(t.oldPos());
            Vector3f afterPos = new Vector3f(t.newPos());
            float beforeYaw = t.oldYaw();
            float afterYaw = t.newYaw();
            EntitySpawnClip spawn = t.spawn();
            changes.add(new ActorGroupEditCommand.Change(
                    () -> {
                        spawn.setPosition(beforePos.x, beforePos.y, beforePos.z);
                        spawn.setYawDeg(beforeYaw);
                    },
                    () -> {
                        spawn.setPosition(afterPos.x, afterPos.y, afterPos.z);
                        spawn.setYawDeg(afterYaw);
                    }));
        }
        ActorGroupEditCommand.execute(model, description, touched, changes);
        return changes.size();
    }

    // ==================== 3D Formation Ground Preview Rendering ====================

    /**
     * Renders glowing cyan formation ground rings under every member and subtle spokes
     * connecting them to the group center. Invoked from {@code GizmoRenderEvents.render(...)},
     * so it is automatically excluded during video export.
     */
    public void renderGroundPreview(MatrixStack matrices, VertexConsumerProvider vcp, Vec3d cameraPos) {
        if (!ownsGizmo || previewGroundPoints.isEmpty() || previewCenter == null
                || matrices == null || vcp == null || cameraPos == null) {
            return;
        }
        VertexConsumer lines = vcp.getBuffer(RenderLayer.getLines());
        matrices.push();
        matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z);
        Matrix4f mat = matrices.peek().getPositionMatrix();

        float r = dragging ? 0.35f : 0.22f;
        float g = dragging ? 0.95f : 0.74f;
        float b = 0.97f;
        float a = dragging ? 0.95f : 0.75f;

        float cx = (float) previewCenter.x;
        float cy = (float) previewCenter.y + 0.05f;
        float cz = (float) previewCenter.z;

        // Center ring
        drawHorizontalRing(lines, mat, cx, cy, cz, 0.28f, 1.0f, 0.85f, 0.35f, a);

        for (Vec3d p : previewGroundPoints) {
            float px = (float) p.x;
            float py = (float) p.y + 0.05f;
            float pz = (float) p.z;
            drawHorizontalRing(lines, mat, px, py, pz, RING_RADIUS, r, g, b, a);
            // Spoke line connecting center to member ground point
            drawLine(lines, mat, cx, cy, cz, px, py, pz, r, g, b, a * 0.45f);
        }
        matrices.pop();
    }

    private static void drawHorizontalRing(VertexConsumer vc, Matrix4f mat,
                                           float cx, float y, float cz, float radius,
                                           float r, float g, float b, float a) {
        double step = (Math.PI * 2.0) / RING_SEGMENTS;
        for (int i = 0; i < RING_SEGMENTS; i++) {
            double a0 = i * step;
            double a1 = (i + 1) * step;
            float x0 = cx + (float) (Math.cos(a0) * radius);
            float z0 = cz + (float) (Math.sin(a0) * radius);
            float x1 = cx + (float) (Math.cos(a1) * radius);
            float z1 = cz + (float) (Math.sin(a1) * radius);
            drawLine(vc, mat, x0, y, z0, x1, y, z1, r, g, b, a);
        }
    }

    private static void drawLine(VertexConsumer vc, Matrix4f mat,
                                 float x0, float y0, float z0,
                                 float x1, float y1, float z1,
                                 float r, float g, float b, float a) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        float dz = z1 - z0;
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        float nx = len > 1e-5f ? dx / len : 0f;
        float ny = len > 1e-5f ? dy / len : 1f;
        float nz = len > 1e-5f ? dz / len : 0f;
        vc.vertex(mat, x0, y0, z0).color(r, g, b, a).normal(nx, ny, nz);
        vc.vertex(mat, x1, y1, z1).color(r, g, b, a).normal(nx, ny, nz);
    }

    // ==================== Internal Lookups ====================

    private static List<DragMember> collectEditableMembers(TimelineModel model, ActorGroup group) {
        var service = ActorGroupTimelineCommandService.getInstance();
        float playhead = model.getCurrentTime();
        List<DragMember> result = new ArrayList<>();
        for (TimelineTrack track : service.resolveGroupTracks(model, group)) {
            if (track.isLocked() || track.isMuted() || track.getActorTrackPayload() == null) continue;
            var payload = track.getActorTrackPayload();
            if (payload.getActorRef() == null) continue;
            EntitySpawnClip spawn = payload.findSpawnClipAt(playhead);
            if (spawn == null) continue;
            UUID actorId = payload.getActorRef().getActorId();
            Vector3f pos = spawn.getPosition();
            if (pos == null) continue;
            result.add(new DragMember(actorId, track, spawn, new Vec3d(pos.x, pos.y, pos.z), spawn.getYawDeg()));
        }
        return result;
    }

    private void refreshLiveRuntime() {
        try {
            ActorRuntimeController.getInstance().update();
            for (DragMember m : dragMembers) {
                var preview = ActorPreviewManager.getInstance().getPreview(m.actorId());
                if (preview != null) {
                    Vector3f p = m.spawn().getPosition();
                    float yaw = m.spawn().getYawDeg();
                    preview.setPosition(p.x, p.y, p.z);
                    preview.setYaw(yaw);
                    preview.setBodyYaw(yaw);
                    preview.setHeadYaw(yaw);
                }
                ActorRuntimeController.getInstance().refreshAttachedVisuals(m.actorId());
            }
        } catch (Throwable ignored) {
            // Safe in headless unit tests where MinecraftClient / runtime is absent.
        }
    }

    private static TimelineModel resolveModel() {
        try {
            return DirectorServices.get().containerTimeline().getTimelineModel();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static ClientWorld currentClientWorld() {
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            return client != null ? client.world : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
