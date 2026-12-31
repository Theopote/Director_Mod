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
import com.director.timeline.model.entity.EntityClipKeyframe;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.playback.entity.EntityClipSampler;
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
 * <ul>
 *   <li>Live Gizmo pivot &amp; bounding-box follow during drag (updates every frame).</li>
 *   <li>Three rotation modes: {@link RotatePivotMode#GROUP_CENTER}, {@link RotatePivotMode#INDIVIDUAL_ORIGINS},
 *       and {@link RotatePivotMode#ORBIT_ONLY}.</li>
 *   <li>Seamless keyframing: edits base spawn transform when unkeyed, or automatically records/updates
 *       synchronized {@link EntityClipKeyframe}s at the playhead once the group has keyframes.</li>
 *   <li>Formation ground preview rings rendered inside {@code GizmoRenderEvents} (excluded from video export).</li>
 * </ul>
 */
public final class ActorGroupGizmoController {

    private static final ActorGroupGizmoController INSTANCE = new ActorGroupGizmoController();
    private static final double PIVOT_THRESHOLD_SQ = 0.0001;
    private static final float RING_RADIUS = 0.42f;
    private static final int RING_SEGMENTS = 16;

    public static ActorGroupGizmoController getInstance() {
        return INSTANCE;
    }

    /** Rotation semantics for whole-group 3D rotation gestures. */
    public enum RotatePivotMode {
        /** Orbit positions around formation center AND rotate each member's facing yaw. */
        GROUP_CENTER,
        /** Keep each member's position fixed and spin every member in place by the same yaw delta. */
        INDIVIDUAL_ORIGINS,
        /** Orbit positions around formation center while preserving each member's original facing yaw. */
        ORBIT_ONLY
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

    private static final double GROUP_PIVOT_TORSO_OFFSET_Y = 0.9;

    private static final class DragMember {
        final UUID actorId;
        final TimelineTrack track;
        final EntitySpawnClip spawn;
        final boolean relationDriven;
        final boolean locked;
        final Vec3d basePos;
        final float baseYaw;
        final float basePitch;
        final float baseRoll;
        final Vector3f baseScale;
        Vec3d currentPos;
        float currentYaw;

        DragMember(UUID actorId, TimelineTrack track, EntitySpawnClip spawn, boolean relationDriven,
                   boolean locked, Vec3d basePos, float baseYaw, float basePitch, float baseRoll, Vector3f baseScale) {
            this.actorId = actorId;
            this.track = track;
            this.spawn = spawn;
            this.relationDriven = relationDriven;
            this.locked = locked;
            this.basePos = basePos;
            this.baseYaw = baseYaw;
            this.basePitch = basePitch;
            this.baseRoll = baseRoll;
            this.baseScale = baseScale;
            this.currentPos = basePos;
            this.currentYaw = baseYaw;
        }
    }

    private GizmoMode currentMode = GizmoMode.TRANSLATE;
    private RotatePivotMode rotatePivotMode = RotatePivotMode.GROUP_CENTER;
    private boolean snapToGroundOnXZ = true;

    private UUID activeGroupId;
    private boolean ownsGizmo;
    private boolean dragging;
    private boolean dragWriteKeyframes;
    private float dragTime;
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

    public RotatePivotMode getRotatePivotMode() {
        return rotatePivotMode;
    }

    public void setRotatePivotMode(RotatePivotMode mode) {
        this.rotatePivotMode = mode != null ? mode : RotatePivotMode.GROUP_CENTER;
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
                || ActorBoneGizmoController.getInstance().isDragging()
                || com.director.ui.actor.pose.ActorBoneSelectionController.getInstance().isActive()
                || com.director.ui.camera.path.CameraPathEditController.getInstance().isActive()
                || com.director.ui.actor.path.ActorPathController.getInstance().isActive();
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

        BoundsAndPivot bp = computeBounds(members, false);
        previewGroundPoints = bp.points();
        previewCenter = bp.groundCenter();

        GizmoManager gm = GizmoManager.get();
        boolean needsActivate = !gm.isActive() || gm.getType() != GizmoType.TRANSFORM || !ownsGizmo;
        if (needsActivate) {
            if (gm.isActive()) {
                gm.deactivate();
            }
            gm.activate(GizmoType.TRANSFORM, bp.box(), bp.pivot());
            ownsGizmo = true;
            configureGroupGizmo(gm);
            lastBox = bp.box();
            lastPivot = bp.pivot();
            return;
        }

        configureGroupGizmo(gm);
        if (lastBox == null || !lastBox.equals(bp.box())) {
            gm.setTargetBox(bp.box());
            lastBox = bp.box();
        }
        if (lastPivot == null || lastPivot.squaredDistanceTo(bp.pivot()) > PIVOT_THRESHOLD_SQ) {
            gm.setPivot(bp.pivot());
            lastPivot = bp.pivot();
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
        if (members.isEmpty() || members.stream().allMatch(m -> m.locked)) return;

        dragMembers.clear();
        dragMembers.addAll(members);
        BoundsAndPivot bp = computeBounds(members, false);
        dragPivot = bp.pivot();
        dragMode = currentMode;
        dragTime = model.getCurrentTime();
        dragWriteKeyframes = ActorGroupTimelineCommandService.getInstance().hasGroupKeyframes(model, group);
        dragging = true;
    }

    void handleMoveUpdate(Vec3d totalDelta) {
        if (!dragging || dragMembers.isEmpty() || totalDelta == null) return;
        ClientWorld world = currentClientWorld();
        boolean horizontalOnly = Math.abs(totalDelta.y) < 1e-4
                && (Math.abs(totalDelta.x) > 1e-4 || Math.abs(totalDelta.z) > 1e-4);
        boolean verticalOnly = Math.abs(totalDelta.y) >= 1e-4
                && Math.abs(totalDelta.x) < 1e-4 && Math.abs(totalDelta.z) < 1e-4;

        for (DragMember m : dragMembers) {
            if (m.locked) continue;
            // When writing keyframes, ActorRuntimeController.update() is paused during drag;
            // move relation-driven followers rigidly in preview so the whole formation and Gizmo stay together.
            if (m.relationDriven && !dragWriteKeyframes) continue;
            Vec3d target = m.basePos.add(totalDelta);
            boolean memberSurfaceFollow = m.track.getActorTrackPayload() != null
                    && m.track.getActorTrackPayload().isSurfaceFollow();
            boolean shouldSnap = world != null
                    && ((snapToGroundOnXZ && horizontalOnly) || (memberSurfaceFollow && !verticalOnly));
            if (shouldSnap) {
                // Use previous frame's resolved Y (m.currentPos.y) as refY so dragging up/down tall slopes
                // continuously tracks the terrain instead of failing once the slope exceeds basePos.y + 2.5.
                double refY = Double.isFinite(m.currentPos.y) ? m.currentPos.y : target.y;
                target = ActorGroupTimelineCommandService.snapPositionToGround(
                        world, new Vec3d(target.x, refY, target.z));
            }
            m.currentPos = target;
            if (!dragWriteKeyframes && !m.relationDriven) {
                m.spawn.setPosition((float) target.x, (float) target.y, (float) target.z);
            }
        }
        refreshLiveRuntime();
        syncCurrentPositionsFromPreviews();
        // Live-update Gizmo pivot & bounding box from actual actor positions so Gizmo never detaches!
        BoundsAndPivot bp = computeBounds(dragMembers, true);
        previewGroundPoints = bp.points();
        previewCenter = bp.groundCenter();
        syncLiveGizmoTransform(bp);
    }

    void handleRotateUpdate(double yawDeltaDegrees) {
        if (!dragging || dragMembers.isEmpty() || !Double.isFinite(yawDeltaDegrees)) return;
        ClientWorld world = currentClientWorld();

        for (DragMember m : dragMembers) {
            if (m.locked) continue;
            if (m.relationDriven && !dragWriteKeyframes) continue;
            Vec3d targetPos = computeRotatedPosition(m.basePos, dragPivot, yawDeltaDegrees, rotatePivotMode);
            boolean memberSurfaceFollow = m.track.getActorTrackPayload() != null
                    && m.track.getActorTrackPayload().isSurfaceFollow();
            if ((snapToGroundOnXZ || memberSurfaceFollow)
                    && rotatePivotMode != RotatePivotMode.INDIVIDUAL_ORIGINS && world != null) {
                double refY = Double.isFinite(m.currentPos.y) ? m.currentPos.y : targetPos.y;
                targetPos = ActorGroupTimelineCommandService.snapPositionToGround(
                        world, new Vec3d(targetPos.x, refY, targetPos.z));
            }
            float targetYaw = computeRotatedYaw(m.baseYaw, yawDeltaDegrees, rotatePivotMode);
            m.currentPos = targetPos;
            m.currentYaw = targetYaw;
            if (!dragWriteKeyframes && !m.relationDriven) {
                m.spawn.setPosition((float) targetPos.x, (float) targetPos.y, (float) targetPos.z);
                m.spawn.setYawDeg(targetYaw);
            }
        }
        refreshLiveRuntime();
        syncCurrentPositionsFromPreviews();
        BoundsAndPivot bp = computeBounds(dragMembers, true);
        previewGroundPoints = bp.points();
        previewCenter = bp.groundCenter();
        syncLiveGizmoTransform(bp);
    }

    void handleDragEnd() {
        if (!dragging) return;
        dragging = false;
        TimelineModel model = resolveModel();
        if (model == null || dragMembers.isEmpty()) {
            dragMembers.clear();
            return;
        }

        String desc = dragMode == GizmoMode.ROTATE ? "Rotate actor group" : "Move actor group";
        if (dragWriteKeyframes) {
            List<KeyframeCommit> commits = new ArrayList<>(dragMembers.size());
            for (DragMember m : dragMembers) {
                if (m.locked || m.relationDriven) continue;
                if (m.basePos.squaredDistanceTo(m.currentPos) > 1e-6 || Math.abs(m.baseYaw - m.currentYaw) > 1e-4f) {
                    commits.add(new KeyframeCommit(
                            m.track, m.spawn, dragTime,
                            new Vector3f((float) m.currentPos.x, (float) m.currentPos.y, (float) m.currentPos.z),
                            new Vector3f(m.currentYaw, m.basePitch, m.baseRoll),
                            new Vector3f(m.baseScale)));
                }
            }
            dragMembers.clear();
            if (!commits.isEmpty()) {
                commitGroupKeyframeTransforms(model, commits, desc);
            }
        } else {
            List<MemberTransform> transforms = new ArrayList<>(dragMembers.size());
            for (DragMember m : dragMembers) {
                if (m.locked || m.relationDriven) continue;
                Vector3f oldPos = new Vector3f((float) m.basePos.x, (float) m.basePos.y, (float) m.basePos.z);
                Vector3f newPos = new Vector3f((float) m.currentPos.x, (float) m.currentPos.y, (float) m.currentPos.z);
                float oldYaw = m.baseYaw;
                float newYaw = m.currentYaw;
                // Restore pre-drag state so ActorGroupEditCommand snapshots cleanly.
                m.spawn.setPosition(oldPos.x, oldPos.y, oldPos.z);
                m.spawn.setYawDeg(oldYaw);
                if (oldPos.distanceSquared(newPos) > 1e-6f || Math.abs(oldYaw - newYaw) > 1e-4f) {
                    transforms.add(new MemberTransform(m.actorId, m.track, m.spawn, oldPos, oldYaw, newPos, newYaw));
                }
            }
            dragMembers.clear();
            if (!transforms.isEmpty()) {
                commitGroupTransform(model, transforms, desc);
            }
        }
        lastPivot = null;
        lastBox = null;
        dragWriteKeyframes = false;
        refreshLiveRuntime();
    }

    public void cancelDrag() {
        if (!dragging) return;
        dragging = false;
        if (!dragWriteKeyframes) {
            for (DragMember m : dragMembers) {
                if (m.locked || m.relationDriven) continue;
                m.spawn.setPosition((float) m.basePos.x, (float) m.basePos.y, (float) m.basePos.z);
                m.spawn.setYawDeg(m.baseYaw);
            }
        }
        dragMembers.clear();
        lastPivot = null;
        lastBox = null;
        dragWriteKeyframes = false;
        refreshLiveRuntime();
    }

    private void syncLiveGizmoTransform(BoundsAndPivot bp) {
        if (!ownsGizmo) return;
        GizmoManager gm = GizmoManager.get();
        if (!gm.isActive()) return;
        gm.setPivot(bp.pivot());
        gm.setTargetBox(bp.box());
        lastPivot = bp.pivot();
        lastBox = bp.box();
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

    public static Vec3d computeRotatedPosition(Vec3d basePos, Vec3d pivot, double yawDeltaDegrees, RotatePivotMode mode) {
        if (mode == RotatePivotMode.INDIVIDUAL_ORIGINS) {
            return basePos;
        }
        return pivot.add(rotateOffsetXZ(basePos.subtract(pivot), yawDeltaDegrees));
    }

    public static float computeRotatedYaw(float baseYaw, double yawDeltaDegrees, RotatePivotMode mode) {
        if (mode == RotatePivotMode.ORBIT_ONLY) {
            return baseYaw;
        }
        return (float) (baseYaw + yawDeltaDegrees);
    }

    /** Commits a batch of base spawn position/yaw transforms as one atomic undoable command. */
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

    public record KeyframeCommit(
            TimelineTrack track,
            EntitySpawnClip spawn,
            float time,
            Vector3f position,
            Vector3f rotation,
            Vector3f scale
    ) {}

    /** Commits synchronized keyframe updates/additions at {@code time} as one atomic undoable command. */
    public static int commitGroupKeyframeTransforms(TimelineModel model, List<KeyframeCommit> commits, String description) {
        if (model == null || commits == null || commits.isEmpty()) return 0;
        List<TimelineTrack> touched = new ArrayList<>(commits.size());
        List<ActorGroupEditCommand.Change> changes = new ArrayList<>(commits.size());
        for (KeyframeCommit c : commits) {
            touched.add(c.track());
            EntitySpawnClip spawn = c.spawn();
            EntityClipKeyframe existing = spawn.findKeyframeAt(c.time(), ActorGroupTimelineCommandService.GROUP_KEYFRAME_EPSILON);
            Vector3f afterPos = new Vector3f(c.position());
            Vector3f afterRot = new Vector3f(c.rotation());
            Vector3f afterScale = new Vector3f(c.scale());
            if (existing != null) {
                Vector3f beforePos = existing.getPosition();
                Vector3f beforeRot = existing.getRotation();
                Vector3f beforeScale = existing.getScale();
                int beforeChannels = existing.getChannels();
                changes.add(new ActorGroupEditCommand.Change(
                        () -> {
                            existing.setPosition(beforePos.x, beforePos.y, beforePos.z);
                            existing.setRotation(beforeRot.x, beforeRot.y, beforeRot.z);
                            existing.setScale(beforeScale.x, beforeScale.y, beforeScale.z);
                            existing.setChannels(beforeChannels);
                        },
                        () -> {
                            existing.setPosition(afterPos.x, afterPos.y, afterPos.z);
                            existing.setRotation(afterRot.x, afterRot.y, afterRot.z);
                            existing.setScale(afterScale.x, afterScale.y, afterScale.z);
                            existing.setChannels(EntityClipKeyframe.ALL);
                        }));
            } else {
                // If this member had no prior keyframes and the group keyframe is placed after spawn start,
                // seed an anchor keyframe at spawn.getStartTime() with its base transform so EVERY member
                // interpolates smoothly instead of clamping statically to a single keyframe.
                if (spawn.getKeyframes().isEmpty()
                        && c.time() > spawn.getStartTime() + ActorGroupTimelineCommandService.GROUP_KEYFRAME_EPSILON) {
                    EntityClipKeyframe anchor = new EntityClipKeyframe(spawn.getStartTime());
                    Vector3f basePos = spawn.getPosition();
                    float baseYaw = spawn.getYawDeg();
                    float basePitch = spawn.getPitchDeg();
                    float baseRoll = spawn.getRollDeg();
                    Vector3f baseScale = spawn.getScale();
                    anchor.setPosition(basePos.x, basePos.y, basePos.z);
                    anchor.setRotation(baseYaw, basePitch, baseRoll);
                    anchor.setScale(baseScale.x, baseScale.y, baseScale.z);
                    anchor.setChannels(EntityClipKeyframe.ALL);
                    changes.add(new ActorGroupEditCommand.Change(
                            () -> spawn.removeKeyframe(anchor.getId()),
                            () -> spawn.restoreKeyframe(anchor)));
                }
                EntityClipKeyframe kf = new EntityClipKeyframe(c.time());
                kf.setPosition(afterPos.x, afterPos.y, afterPos.z);
                kf.setRotation(afterRot.x, afterRot.y, afterRot.z);
                kf.setScale(afterScale.x, afterScale.y, afterScale.z);
                kf.setChannels(EntityClipKeyframe.ALL);
                changes.add(new ActorGroupEditCommand.Change(
                        () -> spawn.removeKeyframe(kf.getId()),
                        () -> spawn.restoreKeyframe(kf)));
            }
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
        matrices.push();
        matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z);
        Matrix4f mat = matrices.peek().getPositionMatrix();

        float r = dragging ? 0.35f : 0.22f;
        float g = dragging ? 0.95f : 0.74f;
        float b = 0.97f;
        float baseAlpha = dragging ? 0.95f : 0.75f;

        float cx = (float) previewCenter.x;
        float cy = (float) previewCenter.y + 0.05f;
        float cz = (float) previewCenter.z;

        // Dual-pass visible + occluded X-ray so formation ground rings stay visible even under terrain/grass
        for (boolean occluded : new boolean[]{false, true}) {
            VertexConsumer lines = vcp.getBuffer(occluded
                    ? com.director.client.renderer.RenderLayers.getGizmoLinesOccluded()
                    : com.director.client.renderer.RenderLayers.getGizmoLinesVisible());
            float a = baseAlpha * (occluded ? 0.50f : 1.0f);

            // Center ring
            drawHorizontalRing(lines, mat, cx, cy, cz, 0.28f, 1.0f, 0.85f, 0.35f, a);

            for (Vec3d p : previewGroundPoints) {
                float px = (float) p.x;
                float py = (float) p.y + 0.05f;
                float pz = (float) p.z;
                drawHorizontalRing(lines, mat, px, py, pz, RING_RADIUS, r, g, b, a);
                drawLine(lines, mat, cx, cy, cz, px, py, pz, r, g, b, a * 0.45f);
            }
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

    private record BoundsAndPivot(Box box, Vec3d pivot, Vec3d groundCenter, List<Vec3d> points) {}

    /**
     * Computes the 3D torso-center centroid of a group of actor foot positions.
     * Using the mean Y (+0.9 torso height) instead of {@code minY} keeps the Gizmo centered
     * on the formation and prevents a single lower actor or ground blocks from burying it.
     */
    public static Vec3d computeGroupPivot(List<Vec3d> positions) {
        if (positions == null || positions.isEmpty()) return Vec3d.ZERO;
        double sumX = 0, sumY = 0, sumZ = 0;
        for (Vec3d p : positions) {
            sumX += p.x;
            sumY += p.y;
            sumZ += p.z;
        }
        int n = positions.size();
        return new Vec3d(sumX / n, (sumY / n) + GROUP_PIVOT_TORSO_OFFSET_Y, sumZ / n);
    }

    private static BoundsAndPivot computeBounds(List<DragMember> members, boolean useCurrent) {
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        double sumX = 0, sumY = 0, sumZ = 0;
        List<Vec3d> points = new ArrayList<>(members.size());
        for (DragMember m : members) {
            Vec3d p = useCurrent ? m.currentPos : m.basePos;
            points.add(p);
            sumX += p.x;
            sumY += p.y;
            sumZ += p.z;
            minX = Math.min(minX, p.x - 0.5);
            minY = Math.min(minY, p.y);
            minZ = Math.min(minZ, p.z - 0.5);
            maxX = Math.max(maxX, p.x + 0.5);
            maxY = Math.max(maxY, p.y + 1.8);
            maxZ = Math.max(maxZ, p.z + 0.5);
        }
        int n = members.size();
        Vec3d groundCenter = new Vec3d(sumX / n, sumY / n, sumZ / n);
        Vec3d pivot = new Vec3d(groundCenter.x, groundCenter.y + GROUP_PIVOT_TORSO_OFFSET_Y, groundCenter.z);
        Box box = new Box(minX, minY, minZ, maxX, maxY, maxZ);
        return new BoundsAndPivot(box, pivot, groundCenter, List.copyOf(points));
    }

    private static List<DragMember> collectEditableMembers(TimelineModel model, ActorGroup group) {
        var service = ActorGroupTimelineCommandService.getInstance();
        float playhead = model.getCurrentTime();
        List<DragMember> result = new ArrayList<>();
        for (TimelineTrack track : service.resolveGroupTracks(model, group)) {
            if (track.isMuted() || track.getActorTrackPayload() == null) continue;
            var payload = track.getActorTrackPayload();
            if (payload.getActorRef() == null) continue;
            EntitySpawnClip spawn = payload.findSpawnClipAt(playhead);
            if (spawn == null) continue;
            UUID actorId = payload.getActorRef().getActorId();
            var sample = new EntityClipSampler(payload).sampleSnapshot(playhead);
            Vec3d pos = new Vec3d(sample.position.x, sample.position.y, sample.position.z);
            float yaw = sample.rotation.x;
            // Always prefer the live preview entity's resolved world position (honors relations + surfaceFollow!)
            try {
                var preview = ActorPreviewManager.getInstance().getPreview(actorId);
                if (preview != null) {
                    pos = new Vec3d(preview.getX(), preview.getY(), preview.getZ());
                    yaw = preview.getYaw();
                }
            } catch (Throwable ignored) {
                // Safe in headless unit tests.
            }
            result.add(new DragMember(actorId, track, spawn, sample.relationEnabled, track.isLocked(), pos,
                    yaw, sample.rotation.y, sample.rotation.z,
                    new Vector3f(sample.scale)));
        }
        return result;
    }

    private void syncCurrentPositionsFromPreviews() {
        if (dragWriteKeyframes) return;
        try {
            var previews = ActorPreviewManager.getInstance();
            for (DragMember m : dragMembers) {
                // Only relation-driven followers read back resolved world position from previews;
                // direct-dragged members keep their authoritative Gizmo target so terrain constraints
                // on individual preview entities never block or override the user's drag.
                if (m.locked || !m.relationDriven) continue;
                var preview = previews.getPreview(m.actorId);
                if (preview != null) {
                    m.currentPos = new Vec3d(preview.getX(), preview.getY(), preview.getZ());
                    m.currentYaw = preview.getYaw();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void refreshLiveRuntime() {
        try {
            if (!dragWriteKeyframes) {
                ActorRuntimeController.getInstance().update();
            }
            for (DragMember m : dragMembers) {
                if (m.locked) continue;
                if (m.relationDriven && !dragWriteKeyframes) continue;
                var preview = ActorPreviewManager.getInstance().getPreview(m.actorId);
                if (preview != null) {
                    preview.refreshPositionAndAngles(m.currentPos.x, m.currentPos.y, m.currentPos.z, m.currentYaw, m.basePitch);
                    preview.setBodyYaw(m.currentYaw);
                    preview.setHeadYaw(m.currentYaw);
                }
                ActorRuntimeController.getInstance().refreshAttachedVisuals(m.actorId);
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
