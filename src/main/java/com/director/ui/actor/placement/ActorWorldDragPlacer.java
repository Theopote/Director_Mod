package com.director.ui.actor.placement;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.path.ActorSurfaceFollowEvaluator;
import com.director.actor.runtime.ActorRuntimeController;
import com.director.timeline.playback.camera.CameraAccessor;
import com.director.client.input.DirectorInputSystem;
import com.director.core.DirectorServices;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.timeline.model.TimelineModel;
import imgui.ImGui;
import imgui.flag.ImGuiKey;
import imgui.flag.ImGuiMouseButton;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Handles dragging 1 or more selected actors (or an ActorGroup) directly from the Actors panel
 * into the Minecraft 3D viewport with live ground-snapped landing rings and release-to-place.
 */
public final class ActorWorldDragPlacer {
    private static final Logger LOGGER = LoggerFactory.getLogger(ActorWorldDragPlacer.class);
    private static final ActorWorldDragPlacer INSTANCE = new ActorWorldDragPlacer();
    private static final double DEFAULT_SPACING = 1.8;
    private static final int RING_SEGMENTS = 24;
    private static final float RING_RADIUS = 0.48f;

    private List<UUID> draggingActorIds = List.of();
    private List<Vec3d> previewDropPoints = List.of();
    private Vec3d previewAnchor;
    private float previewYaw;
    private boolean overWorld;

    private ActorWorldDragPlacer() {}

    public static ActorWorldDragPlacer getInstance() {
        return INSTANCE;
    }

    public boolean isDragging() {
        return !draggingActorIds.isEmpty();
    }

    public int draggedCount() {
        return draggingActorIds.size();
    }

    public void beginDrag(List<UUID> actorIds) {
        if (actorIds == null || actorIds.isEmpty()) return;
        this.draggingActorIds = List.copyOf(actorIds);
        this.previewDropPoints = List.of();
        this.previewAnchor = null;
        this.overWorld = false;
    }

    public void cancel() {
        this.draggingActorIds = List.of();
        this.previewDropPoints = List.of();
        this.previewAnchor = null;
        this.overWorld = false;
    }

    /** Per-frame update called from the Actors panel UI loop while dragging. */
    public void updateFromUi() {
        if (!isDragging()) return;
        if (ImGui.isKeyPressed(ImGuiKey.Escape)
                || com.director.export.video.VideoExportManager.getInstance().isExporting()) {
            cancel();
            return;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        boolean pointerOverUi = true;
        try {
            pointerOverUi = DirectorServices.get().imgui().isPointerOverDirectorUi();
        } catch (Throwable ignored) {
        }
        overWorld = !pointerOverUi;

        if (overWorld && client != null && client.world != null) {
            BlockHitResult hit = DirectorInputSystem.raycastFromImGui();
            if (hit == null) hit = DirectorInputSystem.getCurrentRay();
            if (hit != null && hit.getType() == HitResult.Type.BLOCK) {
                Vec3d anchor = hit.getPos();
                var cam = CameraAccessor.sampleFromGameCamera(client);
                previewYaw = (cam != null && Float.isFinite(cam.yaw())) ? cam.yaw() : 0f;
                List<Vec3d> raw = computeDropPositions(anchor, previewYaw, draggingActorIds.size(), DEFAULT_SPACING);
                List<Vec3d> snapped = new ArrayList<>(raw.size());
                var query = ActorSurfaceFollowEvaluator.worldQuery(client.world);
                for (Vec3d p : raw) {
                    double sy = ActorSurfaceFollowEvaluator.evaluateSurfaceY(p.x, p.z, p.y, query);
                    snapped.add(Double.isFinite(sy) ? new Vec3d(p.x, sy, p.z) : p);
                }
                previewAnchor = anchor;
                previewDropPoints = List.copyOf(snapped);
            } else {
                previewAnchor = null;
                previewDropPoints = List.of();
            }
        } else {
            previewAnchor = null;
            previewDropPoints = List.of();
        }

        // Visual drag tooltip
        String tip = overWorld && !previewDropPoints.isEmpty()
                ? ActorPropertyAdapterI18n.tr("gui.director.actor.browser.drag_drop_release", draggingActorIds.size())
                : ActorPropertyAdapterI18n.tr("gui.director.actor.browser.drag_drop_hint", draggingActorIds.size());
        ImGui.setTooltip(tip);

        if (!ImGui.isMouseDown(ImGuiMouseButton.Left)) {
            if (overWorld && !previewDropPoints.isEmpty()) {
                commitPlacement();
            }
            cancel();
        }
    }

    private void commitPlacement() {
        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        ActorRegistry registry = ActorRegistryManager.getInstance();
        if (model == null || registry == null || model.isPlaying() || model.isScrubbing()) return;

        int placed = 0;
        for (int i = 0; i < draggingActorIds.size() && i < previewDropPoints.size(); i++) {
            Actor actor = registry.getActor(draggingActorIds.get(i)).orElse(null);
            if (actor == null) continue;
            Vec3d pos = previewDropPoints.get(i);
            try {
                var owner = ActorPlacementEditing.create(
                        model, registry, actor,
                        new Vector3f((float) pos.x, (float) pos.y, (float) pos.z),
                        new Vector3f(previewYaw, 0f, 0f));
                if (owner != null) {
                    model.selectItem(owner, placed > 0);
                    placed++;
                }
            } catch (RuntimeException e) {
                LOGGER.warn("[ActorWorldDragPlacer] 拖放放置演员失败: {}", actor.getName(), e);
            }
        }
        if (placed > 0) {
            ActorRuntimeController.getInstance().update();
        }
    }

    /**
     * Pure layout helper: arranges {@code count} drop points in a neat centered grid facing {@code yawDeg}.
     * Single actor places at exact {@code anchor}.
     */
    public static List<Vec3d> computeDropPositions(Vec3d anchor, float yawDeg, int count, double spacing) {
        if (anchor == null || count <= 0) return List.of();
        if (count == 1) return List.of(anchor);
        int cols = (int) Math.ceil(Math.sqrt(count));
        int rows = (int) Math.ceil(count / (double) cols);
        double rad = Math.toRadians(yawDeg);
        // Minecraft yaw: forward = (-sin, cos), right = (-cos, -sin)
        double fx = -Math.sin(rad), fz = Math.cos(rad);
        double rx = -Math.cos(rad), rz = -Math.sin(rad);

        List<Vec3d> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int col = i % cols;
            int row = i / cols;
            double localX = (col - (cols - 1) * 0.5) * spacing;
            double localZ = (row - (rows - 1) * 0.5) * spacing;
            double wx = anchor.x + rx * localX + fx * localZ;
            double wz = anchor.z + rz * localX + fz * localZ;
            out.add(new Vec3d(wx, anchor.y, wz));
        }
        return out;
    }

    /** Renders glowing 3D landing rings in the Minecraft world (excluded during video export). */
    public void renderPreview(MatrixStack matrices, VertexConsumerProvider vcp, Vec3d cameraPos) {
        if (!isDragging() || !overWorld || previewDropPoints.isEmpty()
                || matrices == null || vcp == null || cameraPos == null) {
            return;
        }
        matrices.push();
        matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z);
        Matrix4f mat = matrices.peek().getPositionMatrix();

        for (boolean occluded : new boolean[]{false, true}) {
            VertexConsumer lines = vcp.getBuffer(occluded
                    ? com.director.client.renderer.RenderLayers.getGizmoLinesOccluded()
                    : com.director.client.renderer.RenderLayers.getGizmoLinesVisible());
            float a = occluded ? 0.45f : 0.95f;
            for (Vec3d p : previewDropPoints) {
                drawRing(lines, mat, (float) p.x, (float) p.y + 0.06f, (float) p.z, RING_RADIUS, 0.30f, 0.92f, 0.55f, a);
            }
        }
        matrices.pop();
    }

    private static void drawRing(VertexConsumer vc, Matrix4f mat, float cx, float y, float cz,
                                 float radius, float r, float g, float b, float a) {
        double step = (Math.PI * 2.0) / RING_SEGMENTS;
        for (int i = 0; i < RING_SEGMENTS; i++) {
            double a0 = i * step;
            double a1 = (i + 1) * step;
            float x0 = cx + (float) (Math.cos(a0) * radius);
            float z0 = cz + (float) (Math.sin(a0) * radius);
            float x1 = cx + (float) (Math.cos(a1) * radius);
            float z1 = cz + (float) (Math.sin(a1) * radius);
            vc.vertex(mat, x0, y, z0).color(r, g, b, a).normal(0f, 1f, 0f);
            vc.vertex(mat, x1, y, z1).color(r, g, b, a).normal(0f, 1f, 0f);
        }
    }
}
