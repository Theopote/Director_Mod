package com.director.ui.actor.placement;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.path.ActorSurfaceFollowEvaluator;
import com.director.actor.runtime.ActorRuntimeController;
import com.director.client.input.DirectorInputSystem;
import com.director.core.DirectorServices;
import com.director.export.video.VideoExportManager;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.playback.camera.CameraAccessor;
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
import net.minecraft.world.World;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

/**
 * Handles dragging 1 or more selected actors (or an ActorGroup) directly from the Actors panel
 * into the Minecraft 3D viewport with live ground-snapped landing rings and atomic release-to-place
 * (Phase 2.8-G.3.4-R1).
 */
public final class ActorWorldDragPlacer {
    private static final Logger LOGGER = LoggerFactory.getLogger(ActorWorldDragPlacer.class);
    private static final ActorWorldDragPlacer INSTANCE = new ActorWorldDragPlacer();
    private static final double DEFAULT_SPACING = 1.8;
    private static final int RING_SEGMENTS = 24;
    private static final float RING_RADIUS = 0.48f;

    @FunctionalInterface
    public interface SurfaceSnapper {
        /** Returns ground-snapped Y for (x, z, referenceY), or NaN to keep referenceY. */
        double snapY(double x, double z, double referenceY);
    }

    public enum StepOutcome {
        IDLE,
        DRAGGING_OVER_UI,
        DRAGGING_OVER_WORLD_INVALID,
        DRAGGING_OVER_WORLD_VALID,
        COMMITTED,
        CANCELLED
    }

    private List<UUID> draggingActorIds = List.of();
    private List<Vec3d> previewDropPoints = List.of();
    private Vec3d previewAnchor;
    private float previewYaw;
    private boolean overWorld;
    private World dragStartWorld;
    private int lastUpdateFrame = -1;
    private String lastFailureMessage = "";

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

    public List<UUID> getDraggingActorIds() {
        return draggingActorIds;
    }

    public List<Vec3d> getPreviewDropPoints() {
        return previewDropPoints;
    }

    public boolean isOverWorld() {
        return overWorld;
    }

    public String getLastFailureMessage() {
        return lastFailureMessage;
    }

    public void beginDrag(List<UUID> actorIds) {
        if (actorIds == null || actorIds.isEmpty()) return;
        // Deduplicate while preserving selection order
        LinkedHashSet<UUID> unique = new LinkedHashSet<>();
        for (UUID id : actorIds) {
            if (id != null) unique.add(id);
        }
        if (unique.isEmpty()) return;
        this.draggingActorIds = List.copyOf(unique);
        this.previewDropPoints = List.of();
        this.previewAnchor = null;
        this.overWorld = false;
        this.lastFailureMessage = "";
        this.lastUpdateFrame = -1;
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            this.dragStartWorld = client != null ? client.world : null;
        } catch (Throwable ignored) {
            this.dragStartWorld = null;
        }
    }

    public void cancel() {
        this.draggingActorIds = List.of();
        this.previewDropPoints = List.of();
        this.previewAnchor = null;
        this.overWorld = false;
        this.dragStartWorld = null;
        this.lastUpdateFrame = -1;
    }

    /**
     * Unified per-frame update called once per frame from {@link com.director.ui.DirectorScreen#render}.
     */
    public void updateFromUi() {
        if (!isDragging()) return;

        // Deduplicate to at most one update per ImGui frame
        int frame = ImGui.getFrameCount();
        if (frame == lastUpdateFrame) return;
        lastUpdateFrame = frame;

        MinecraftClient client = MinecraftClient.getInstance();
        World currentWorld = client != null ? client.world : null;
        if (currentWorld == null || (dragStartWorld != null && currentWorld != dragStartWorld)) {
            cancel();
            return;
        }

        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        ActorRegistry registry = ActorRegistryManager.getInstance();
        if (model == null || registry == null || model.isPlaying() || model.isScrubbing()) {
            cancel();
            return;
        }
        // Cancel if all dragged actors were deleted while dragging
        boolean anyExists = false;
        for (UUID id : draggingActorIds) {
            if (registry.contains(id)) { anyExists = true; break; }
        }
        if (!anyExists) {
            cancel();
            return;
        }

        boolean escapePressed = ImGui.isKeyPressed(ImGuiKey.Escape);
        boolean rightClickPressed = ImGui.isMouseClicked(ImGuiMouseButton.Right);
        boolean exporting = VideoExportManager.getInstance().isExporting();
        boolean windowFocused = true;
        boolean pointerOverPanels = true;
        try {
            var imguiRenderer = DirectorServices.get().imgui();
            windowFocused = imguiRenderer.isPrimaryWindowFocused();
            // Pure geometric panel/popup check (does NOT treat the source Selectable's active state as over UI!)
            pointerOverPanels = imguiRenderer.isPointerOverDirectorPanels();
        } catch (Throwable ignored) {
        }

        // Live raycast ONLY from current ImGui mouse coordinates — never fall back to stale getCurrentRay().
        Vec3d liveHitPos = null;
        float camYaw = previewYaw;
        if (!pointerOverPanels && windowFocused) {
            BlockHitResult hit = DirectorInputSystem.raycastFromImGui();
            if (hit != null && hit.getType() == HitResult.Type.BLOCK) {
                liveHitPos = hit.getPos();
            }
            var cam = CameraAccessor.sampleFromGameCamera(client);
            camYaw = (cam != null && Float.isFinite(cam.yaw())) ? cam.yaw() : 0f;
        }

        var query = ActorSurfaceFollowEvaluator.worldQuery(currentWorld);
        SurfaceSnapper snapper = (x, z, refY) -> ActorSurfaceFollowEvaluator.evaluateSurfaceY(x, z, refY, query);
        boolean leftDown = ImGui.isMouseDown(ImGuiMouseButton.Left);

        StepOutcome outcome = stepFrame(
                escapePressed, rightClickPressed, exporting, windowFocused,
                pointerOverPanels, leftDown, liveHitPos, camYaw, snapper,
                () -> {
                    if (commitPlacement(model, registry)) {
                        ActorRuntimeController.getInstance().update();
                    }
                });

        if (outcome == StepOutcome.DRAGGING_OVER_WORLD_VALID || outcome == StepOutcome.DRAGGING_OVER_WORLD_INVALID
                || outcome == StepOutcome.DRAGGING_OVER_UI) {
            String tip = (outcome == StepOutcome.DRAGGING_OVER_WORLD_VALID)
                    ? ActorPropertyAdapterI18n.tr("gui.director.actor.browser.drag_drop_release", draggingActorIds.size())
                    : ActorPropertyAdapterI18n.tr("gui.director.actor.browser.drag_drop_hint", draggingActorIds.size());
            ImGui.setTooltip(tip);
        }
    }

    /**
     * Pure deterministic drag state-machine step (unit-testable without GLFW/Minecraft world).
     */
    public StepOutcome stepFrame(
            boolean escapePressed,
            boolean rightClickPressed,
            boolean exporting,
            boolean windowFocused,
            boolean pointerOverPanels,
            boolean leftMouseDown,
            Vec3d liveHitPos,
            float cameraYaw,
            SurfaceSnapper snapper,
            Runnable commitAction) {
        if (!isDragging()) return StepOutcome.IDLE;
        if (escapePressed || rightClickPressed || exporting || !windowFocused) {
            cancel();
            return StepOutcome.CANCELLED;
        }

        overWorld = !pointerOverPanels;
        if (overWorld && liveHitPos != null
                && Double.isFinite(liveHitPos.x) && Double.isFinite(liveHitPos.y) && Double.isFinite(liveHitPos.z)) {
            previewYaw = Float.isFinite(cameraYaw) ? cameraYaw : 0f;
            List<Vec3d> raw = computeDropPositions(liveHitPos, previewYaw, draggingActorIds.size(), DEFAULT_SPACING);
            List<Vec3d> snapped = new ArrayList<>(raw.size());
            for (Vec3d p : raw) {
                double sy = snapper != null ? snapper.snapY(p.x, p.z, p.y) : Double.NaN;
                snapped.add(Double.isFinite(sy) ? new Vec3d(p.x, sy, p.z) : p);
            }
            previewAnchor = liveHitPos;
            previewDropPoints = List.copyOf(snapped);
        } else {
            previewAnchor = null;
            previewDropPoints = List.of();
        }

        if (!leftMouseDown) {
            boolean canCommit = overWorld && !previewDropPoints.isEmpty();
            if (canCommit && commitAction != null) {
                commitAction.run();
                cancel();
                return StepOutcome.COMMITTED;
            }
            cancel();
            return StepOutcome.CANCELLED;
        }

        if (!overWorld) return StepOutcome.DRAGGING_OVER_UI;
        return previewDropPoints.isEmpty()
                ? StepOutcome.DRAGGING_OVER_WORLD_INVALID
                : StepOutcome.DRAGGING_OVER_WORLD_VALID;
    }

    /**
     * Atomically commits the dragged actor(s) via {@link ActorPlacementEditing#placeBatch}.
     * Package/public for unit testing.
     */
    public boolean commitPlacement(TimelineModel model, ActorRegistry registry) {
        if (model == null || registry == null || model.isPlaying() || model.isScrubbing()
                || draggingActorIds.isEmpty() || previewDropPoints.isEmpty()) {
            return false;
        }
        List<Actor> actors = new ArrayList<>(draggingActorIds.size());
        List<Vector3f> positions = new ArrayList<>(draggingActorIds.size());
        int count = Math.min(draggingActorIds.size(), previewDropPoints.size());
        for (int i = 0; i < count; i++) {
            Actor actor = registry.getActor(draggingActorIds.get(i)).orElse(null);
            if (actor == null) {
                lastFailureMessage = "部分被拖拽的演员已不存在";
                return false;
            }
            Vec3d p = previewDropPoints.get(i);
            actors.add(actor);
            positions.add(new Vector3f((float) p.x, (float) p.y, (float) p.z));
        }
        try {
            var placedOwners = ActorPlacementEditing.placeBatch(
                    model, registry, actors, positions, new Vector3f(previewYaw, 0f, 0f));
            lastFailureMessage = "";
            return !placedOwners.isEmpty();
        } catch (RuntimeException e) {
            lastFailureMessage = e.getMessage() != null ? e.getMessage() : "拖放放置演员失败";
            for (Actor actor : actors) {
                ActorPlacementEditing.reportFailure(actor.getActorId(), lastFailureMessage);
            }
            LOGGER.warn("[ActorWorldDragPlacer] 拖放放置演员失败: {}", lastFailureMessage, e);
            return false;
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
                || VideoExportManager.getInstance().isExporting()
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
