package com.director.ui.tools;

import com.director.client.gizmo.GizmoManager;
import com.director.client.input.DirectorInputSystem;
import com.director.core.DirectorServices;
import com.director.lighting.PointLight;
import com.director.ui.actor.path.ActorPathController;
import com.director.ui.actor.pick.ActorPickController;
import com.director.ui.actor.selection.ActorSelectionHub;
import com.director.ui.lighting.PointLightController;
import com.director.ui.lighting.PointLightEditor;
import net.minecraft.client.MinecraftClient;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Universal scene object picker for {@link com.director.ui.tools.impl.SceneObjectSelectTool}.
 * <p>
 * Ray-picks Director scene objects in priority order (never selects Minecraft terrain blocks):
 * active Gizmo handles always win; otherwise picks the closest hit among lights / line-light anchors,
 * actor paths, and actor preview entities (with a small tie-breaker favoring smaller control handles:
 * {@code LIGHT_OR_ANCHOR > ACTOR_PATH > ACTOR_ENTITY}).
 */
public final class SceneObjectPickController {
    private static final SceneObjectPickController INSTANCE = new SceneObjectPickController();

    /** Squared distance tolerance (blocks^2) within which higher-priority control handles win over larger bodies. */
    static final double TIE_EPSILON_SQ = 0.25;

    public enum PickKind {
        LIGHT_OR_ANCHOR(0),
        ACTOR_PATH(1),
        ACTOR_ENTITY(2);

        private final int priority;

        PickKind(int priority) {
            this.priority = priority;
        }

        public int priority() {
            return priority;
        }
    }

    public record PickCandidate(
            PickKind kind,
            double distanceSq,
            PointLight light,
            int anchorIndex,
            UUID targetId
    ) {
        public static PickCandidate light(PointLight light, int anchorIndex, double distanceSq) {
            return new PickCandidate(PickKind.LIGHT_OR_ANCHOR, distanceSq, light, anchorIndex, light != null ? light.id() : null);
        }

        public static PickCandidate actorPath(UUID pathId, double distanceSq) {
            return new PickCandidate(PickKind.ACTOR_PATH, distanceSq, null, -1, pathId);
        }

        public static PickCandidate actor(UUID actorId, double distanceSq) {
            return new PickCandidate(PickKind.ACTOR_ENTITY, distanceSq, null, -1, actorId);
        }
    }

    private boolean lastLeftMouseDown;

    private SceneObjectPickController() {}

    public static SceneObjectPickController getInstance() {
        return INSTANCE;
    }

    public void resetInputState() {
        lastLeftMouseDown = false;
    }

    /**
     * Pure deterministic winner selection for unit testing and runtime dispatch.
     * Picks the closest valid candidate; when two candidates are within {@link #TIE_EPSILON_SQ},
     * prefers {@code LIGHT_OR_ANCHOR > ACTOR_PATH > ACTOR_ENTITY}.
     */
    public static PickCandidate chooseWinner(List<PickCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) return null;
        PickCandidate best = null;
        for (PickCandidate c : candidates) {
            if (c == null || !Double.isFinite(c.distanceSq()) || c.distanceSq() < 0) continue;
            if (best == null) {
                best = c;
                continue;
            }
            double diff = c.distanceSq() - best.distanceSq();
            if (Math.abs(diff) <= TIE_EPSILON_SQ) {
                if (c.kind().priority() < best.kind().priority()) {
                    best = c;
                }
            } else if (diff < 0) {
                best = c;
            }
        }
        return best;
    }

    public void update() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.player == null || client.world == null) {
            lastLeftMouseDown = false;
            return;
        }
        if (!ToolRegistry.SCENE_SELECT_TOOL_ID.equals(ToolRegistry.get().getActiveNonSelectionToolId())) {
            lastLeftMouseDown = false;
            return;
        }
        if (com.director.export.video.VideoExportManager.getInstance().isExporting()) {
            lastLeftMouseDown = isLeftMouseDown(client);
            return;
        }
        if (PointLightController.get().isPlacing() || PointLightController.get().isAimPicking()) {
            lastLeftMouseDown = isLeftMouseDown(client);
            return;
        }
        if (ActorSelectionHub.isPlacingActor()
                || com.director.ui.actor.placement.ActorWorldDragPlacer.getInstance().isDragging()
                || com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().isPicking()) {
            lastLeftMouseDown = isLeftMouseDown(client);
            return;
        }
        if (DirectorServices.isInitialized() && DirectorServices.get().imgui().isPointerOverDirectorUi()) {
            lastLeftMouseDown = isLeftMouseDown(client);
            return;
        }
        GizmoManager gm = GizmoManager.get();
        if (gm.isHot() || gm.isDraggingHandle()) {
            lastLeftMouseDown = isLeftMouseDown(client);
            return;
        }

        boolean leftDown = isLeftMouseDown(client);
        if (leftDown && !lastLeftMouseDown) {
            handleClick();
        }
        lastLeftMouseDown = leftDown;
    }

    private void handleClick() {
        DirectorInputSystem.ImGuiRay ray = DirectorInputSystem.computeImGuiRay();
        if (ray == null) return;

        List<PickCandidate> candidates = new ArrayList<>(3);

        var lightHit = PointLightController.get().pickLightOrAnchor(ray.origin(), ray.direction());
        if (lightHit != null) {
            candidates.add(PickCandidate.light(lightHit.light(), lightHit.anchorIndex(), lightHit.distanceSq()));
        }

        var pathHit = ActorPathController.getInstance().pickLibraryPathForUniversalTool(ray.origin(), ray.direction());
        if (pathHit != null) {
            candidates.add(PickCandidate.actorPath(pathHit.pathId(), pathHit.distanceSq()));
        }

        var actorHit = ActorPickController.getInstance().pickActorAtRay(ray.origin(), ray.direction());
        if (actorHit != null) {
            candidates.add(PickCandidate.actor(actorHit.actorId(), actorHit.distanceSq()));
        }

        PickCandidate winner = chooseWinner(candidates);
        if (winner == null) {
            // Clicked empty space: clear Director object selection without touching Minecraft blocks
            PointLightController.get().stop();
            PointLightEditor.clearMultiSelection();
            com.director.ui.actor.gizmo.ActorGizmoController.getInstance().clearTarget();
            com.director.ui.actor.lookat.ActorLookAtGizmoController.getInstance().clearTarget();
            if (DirectorServices.isInitialized()) {
                DirectorServices.get().uiSelection().clearSelection();
            }
            return;
        }

        switch (winner.kind()) {
            case LIGHT_OR_ANCHOR -> {
                com.director.ui.actor.gizmo.ActorGizmoController.getInstance().clearTarget();
                com.director.ui.actor.lookat.ActorLookAtGizmoController.getInstance().clearTarget();
                PointLightController.get().selectFromWorld(winner.light(), winner.anchorIndex());
            }
            case ACTOR_PATH -> {
                PointLightController.get().stop();
                ActorPathController.getInstance().openLibraryPathForUniversalTool(winner.targetId());
            }
            case ACTOR_ENTITY -> {
                PointLightController.get().stop();
                ActorSelectionHub.selectWholeActorInCurrentTool(winner.targetId());
            }
        }
    }

    private static boolean isLeftMouseDown(MinecraftClient client) {
        return GLFW.glfwGetMouseButton(client.getWindow().getHandle(), GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
    }
}
