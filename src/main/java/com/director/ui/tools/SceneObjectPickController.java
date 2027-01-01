package com.director.ui.tools;

import com.director.atmosphere.ParticleEmitterClip;
import com.director.client.gizmo.GizmoManager;
import com.director.client.gizmo.ParticleEmitterGizmo;
import com.director.client.gizmo.VoxelGizmo;
import com.director.client.input.DirectorInputSystem;
import com.director.client.renderer.CameraPathRenderer;
import com.director.core.DirectorServices;
import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelGraphic;
import com.director.lighting.PointLight;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.ui.actor.path.ActorPathController;
import com.director.ui.actor.pick.ActorPickController;
import com.director.ui.actor.selection.ActorSelectionHub;
import com.director.ui.lighting.PointLightController;
import com.director.ui.lighting.PointLightEditor;
import com.director.ui.selection.SelectionType;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Universal scene object picker for {@link com.director.ui.tools.impl.SceneObjectSelectTool}.
 * <p>
 * Ray-picks Director scene objects (never Minecraft terrain blocks) and highlights the corresponding
 * timeline clip upon selection:
 * <ul>
 *   <li>Lights & line-light anchors</li>
 *   <li>Actor paths</li>
 *   <li>Visible camera paths (when {@link CameraPathRenderer} is enabled)</li>
 *   <li>Actor preview entities</li>
 *   <li>Active voxel graphics ({@link VoxelClip})</li>
 * </ul>
 */
public final class SceneObjectPickController {
    private static final SceneObjectPickController INSTANCE = new SceneObjectPickController();

    /** Squared distance tolerance (blocks^2) within which higher-priority control handles win over larger bodies. */
    static final double TIE_EPSILON_SQ = 0.25;

    public enum PickKind {
        LIGHT_OR_ANCHOR(0),
        PARTICLE_EMITTER(1),
        ACTOR_PATH(2),
        CAMERA_PATH(3),
        ACTOR_ENTITY(4),
        VOXEL_GRAPHIC(5);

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
            UUID targetId,
            VoxelClip voxelClip,
            CameraPathClip cameraPathClip,
            ParticleEmitterClip particleEmitterClip
    ) {
        public static PickCandidate light(PointLight light, int anchorIndex, double distanceSq) {
            return new PickCandidate(PickKind.LIGHT_OR_ANCHOR, distanceSq, light, anchorIndex,
                    light != null ? light.id() : null, null, null, null);
        }

        public static PickCandidate particleEmitter(ParticleEmitterClip clip, double distanceSq) {
            return new PickCandidate(PickKind.PARTICLE_EMITTER, distanceSq, null, -1,
                    clip != null ? clip.getClipId() : null, null, null, clip);
        }

        public static PickCandidate actorPath(UUID pathId, double distanceSq) {
            return new PickCandidate(PickKind.ACTOR_PATH, distanceSq, null, -1, pathId, null, null, null);
        }

        public static PickCandidate cameraPath(CameraPathClip clip, double distanceSq) {
            return new PickCandidate(PickKind.CAMERA_PATH, distanceSq, null, -1, null, null, clip, null);
        }

        public static PickCandidate actor(UUID actorId, double distanceSq) {
            return new PickCandidate(PickKind.ACTOR_ENTITY, distanceSq, null, -1, actorId, null, null, null);
        }

        public static PickCandidate voxel(VoxelClip clip, double distanceSq) {
            return new PickCandidate(PickKind.VOXEL_GRAPHIC, distanceSq, null, -1, null, clip, null, null);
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
     * Picks the closest valid candidate; within {@link #TIE_EPSILON_SQ} prefers
     * {@code LIGHT_OR_ANCHOR > ACTOR_PATH > CAMERA_PATH > ACTOR_ENTITY > VOXEL_GRAPHIC}.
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

    /** Use the same local anchor and Y-X-Z rotation as the renderer. */
    static Box voxelBoundsAt(VoxelClip clip, float time) {
        if (clip==null || clip.graphic()==null) return null;
        return voxelBounds(clip.graphic(),clip.sample(time));
    }

    static Box voxelBounds(VoxelGraphic g,VoxelGraphic.Pose p) {
        var rotation=new org.joml.Quaterniond().rotationYXZ(Math.toRadians(p.yaw()),
                Math.toRadians(p.pitch()),Math.toRadians(p.roll()));
        var min=new org.joml.Vector3d(Double.POSITIVE_INFINITY);
        var max=new org.joml.Vector3d(Double.NEGATIVE_INFINITY);
        var corner=new org.joml.Vector3d();
        for (int n=0;n<8;n++) {
            corner.set(g.offsetX()+((n&1)==0 ? 0 : g.width()),
                    g.offsetY()+((n&2)==0 ? 0 : g.height()),g.offsetZ()+((n&4)==0 ? 0 : g.depth()))
                    .mul(p.scale(),p.scaleY(),p.scaleZ()).rotate(rotation).add(p.x(),p.y(),p.z());
            min.min(corner);
            max.max(corner);
        }
        return new Box(min.x,min.y,min.z,max.x,max.y,max.z);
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
        TimelineModel model = DirectorServices.isInitialized()
                ? DirectorServices.get().containerTimeline().getTimelineModel() : null;

        List<PickCandidate> candidates = new ArrayList<>(5);

        var lightHit = PointLightController.get().pickLightOrAnchor(ray.origin(), ray.direction());
        if (lightHit != null) {
            candidates.add(PickCandidate.light(lightHit.light(), lightHit.anchorIndex(), lightHit.distanceSq()));
        }

        PickCandidate emitterHit = pickVisibleParticleEmitter(model, ray.origin(), ray.direction());
        if (emitterHit != null) {
            candidates.add(emitterHit);
        }

        var pathHit = ActorPathController.getInstance().pickLibraryPathForUniversalTool(ray.origin(), ray.direction());
        if (pathHit != null) {
            candidates.add(PickCandidate.actorPath(pathHit.pathId(), pathHit.distanceSq()));
        }

        PickCandidate cameraHit = pickVisibleCameraPath(model, ray.origin(), ray.direction());
        if (cameraHit != null) {
            candidates.add(cameraHit);
        }

        var actorHit = ActorPickController.getInstance().pickActorAtRay(ray.origin(), ray.direction());
        if (actorHit != null) {
            candidates.add(PickCandidate.actor(actorHit.actorId(), actorHit.distanceSq()));
        }

        PickCandidate voxelHit = pickVisibleVoxelClip(model, ray.origin(), ray.direction());
        if (voxelHit != null) {
            candidates.add(voxelHit);
        }

        PickCandidate winner = chooseWinner(candidates);
        if (winner == null) {
            // Clicked empty space: clear Director object selection without touching Minecraft blocks
            PointLightController.get().stop();
            PointLightEditor.clearMultiSelection();
            VoxelGizmo.stop();
            ParticleEmitterGizmo.stop();
            com.director.ui.actor.gizmo.ActorGizmoController.getInstance().clearTarget();
            com.director.ui.actor.lookat.ActorLookAtGizmoController.getInstance().clearTarget();
            if (model != null) model.clearSelection();
            if (DirectorServices.isInitialized()) {
                DirectorServices.get().uiSelection().clearSelection();
            }
            return;
        }

        switch (winner.kind()) {
            case LIGHT_OR_ANCHOR -> {
                VoxelGizmo.stop();
                ParticleEmitterGizmo.stop();
                com.director.ui.actor.gizmo.ActorGizmoController.getInstance().clearTarget();
                com.director.ui.actor.lookat.ActorLookAtGizmoController.getInstance().clearTarget();
                PointLightController.get().selectFromWorld(winner.light(), winner.anchorIndex());
            }
            case PARTICLE_EMITTER -> {
                PointLightController.get().stop();
                VoxelGizmo.stop();
                com.director.ui.actor.gizmo.ActorGizmoController.getInstance().clearTarget();
                com.director.ui.actor.lookat.ActorLookAtGizmoController.getInstance().clearTarget();
                if (model != null && winner.particleEmitterClip() != null) {
                    model.selectItem(winner.particleEmitterClip(), false);
                }
                if (DirectorServices.isInitialized() && winner.particleEmitterClip() != null) {
                    DirectorServices.get().uiSelection().setSelection(SelectionType.CLIP, winner.particleEmitterClip());
                }
            }
            case ACTOR_PATH -> {
                PointLightController.get().stop();
                VoxelGizmo.stop();
                ParticleEmitterGizmo.stop();
                ActorPathController.getInstance().openLibraryPathForUniversalTool(winner.targetId());
            }
            case CAMERA_PATH -> {
                PointLightController.get().stop();
                VoxelGizmo.stop();
                ParticleEmitterGizmo.stop();
                com.director.ui.actor.gizmo.ActorGizmoController.getInstance().clearTarget();
                com.director.ui.actor.lookat.ActorLookAtGizmoController.getInstance().clearTarget();
                if (model != null && winner.cameraPathClip() != null) {
                    model.selectItem(winner.cameraPathClip(), false);
                }
                if (DirectorServices.isInitialized() && winner.cameraPathClip() != null) {
                    DirectorServices.get().uiSelection().setSelection(SelectionType.CLIP, winner.cameraPathClip());
                }
            }
            case ACTOR_ENTITY -> {
                PointLightController.get().stop();
                VoxelGizmo.stop();
                ParticleEmitterGizmo.stop();
                ActorSelectionHub.selectWholeActorInCurrentTool(winner.targetId());
            }
            case VOXEL_GRAPHIC -> {
                PointLightController.get().stop();
                ParticleEmitterGizmo.stop();
                com.director.ui.actor.gizmo.ActorGizmoController.getInstance().clearTarget();
                com.director.ui.actor.lookat.ActorLookAtGizmoController.getInstance().clearTarget();
                if (model != null && winner.voxelClip() != null) {
                    model.selectItem(winner.voxelClip(), false);
                }
                if (DirectorServices.isInitialized() && winner.voxelClip() != null) {
                    DirectorServices.get().uiSelection().setSelection(SelectionType.CLIP, winner.voxelClip());
                }
            }
        }
    }

    static PickCandidate pickVisibleParticleEmitter(TimelineModel model, Vec3d origin, Vec3d dir) {
        if (model == null || origin == null || dir == null) return null;
        boolean hasSolo = model.getTracks().stream()
                .anyMatch(t -> t != null && t.getType() == TrackType.PARTICLE
                        && t.isVisible() && !t.isMuted() && t.isSolo());
        Vec3d rayEnd = origin.add(dir.multiply(256.0));
        ParticleEmitterClip bestClip = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (TimelineTrack track : model.getTracks()) {
            if (track == null || track.getType() != TrackType.PARTICLE
                    || !track.isVisible() || track.isMuted()
                    || (hasSolo && !track.isSolo())) {
                continue;
            }
            for (TimelineClip clip : track.getClips()) {
                if (!(clip instanceof ParticleEmitterClip emitter)) continue;
                var cfg = emitter.getConfig();
                if (cfg == null) continue;
                Box box = new Box(cfg.x() - 0.65, cfg.y() - 0.65, cfg.z() - 0.65,
                        cfg.x() + 0.65, cfg.y() + 0.65, cfg.z() + 0.65);
                var hit = box.raycast(origin, rayEnd);
                if (hit.isPresent()) {
                    double d = hit.get().squaredDistanceTo(origin);
                    if (d < bestDistSq) {
                        bestDistSq = d;
                        bestClip = emitter;
                    }
                }
            }
        }
        return bestClip != null ? PickCandidate.particleEmitter(bestClip, bestDistSq) : null;
    }

    static PickCandidate pickVisibleVoxelClip(TimelineModel model, Vec3d origin, Vec3d dir) {
        if (model == null || origin == null || dir == null) return null;
        float now = model.getCurrentTime();
        boolean hasSolo = model.getTracks().stream()
                .anyMatch(t -> t.getType() == TrackType.VOXEL && t.isVisible() && !t.isMuted() && t.isSolo());
        Vec3d rayEnd = origin.add(dir.multiply(256.0));
        VoxelClip bestClip = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (TimelineTrack track : model.getTracks()) {
            if (track.getType() != TrackType.VOXEL || !track.isVisible() || track.isMuted()
                    || (hasSolo && !track.isSolo())) {
                continue;
            }
            for (TimelineClip clip : track.getClips()) {
                if (!(clip instanceof VoxelClip voxel) || voxel.hidden()) continue;
                if (now < voxel.getStartTime() || now >= voxel.getEndTime()) continue;
                var draft=com.director.ui.properties.adapters.VoxelAnimationPreview.geometryFor(voxel);
                Box box=draft!=null && com.director.ui.properties.adapters.VoxelAnimationPreview.available(model,voxel)
                        ? voxelBounds(draft.graphic(),com.director.ui.properties.adapters.VoxelAnimationPreview.renderPose(voxel,now,true))
                        : voxelBoundsAt(voxel,now);
                if (box == null) continue;
                var hit = box.raycast(origin, rayEnd);
                if (hit.isPresent()) {
                    double d = hit.get().squaredDistanceTo(origin);
                    if (d < bestDistSq) {
                        bestDistSq = d;
                        bestClip = voxel;
                    }
                }
            }
        }
        return bestClip != null ? PickCandidate.voxel(bestClip, bestDistSq) : null;
    }

    static PickCandidate pickVisibleCameraPath(TimelineModel model, Vec3d origin, Vec3d dir) {
        if (model == null || origin == null || dir == null) return null;
        if (!CameraPathRenderer.getInstance().isEnabled()) return null;
        TimelineCameraController camCtrl = TimelineCameraController.getInstance();
        if (camCtrl.isProgramPreviewMode()) return null;

        Object selected = null;
        if (DirectorServices.isInitialized()) {
            selected = DirectorServices.get().uiSelection().getCurrentSelection();
        }
        TimelineTrack overlayTrack = CameraPathRenderer.getInstance().resolveOverlayTargetTrack(model, selected);
        List<TimelineTrack> candidateTracks = new ArrayList<>();
        if (overlayTrack != null && overlayTrack.isVisible() && !overlayTrack.isMuted()) {
            candidateTracks.add(overlayTrack);
        }
        for (TimelineTrack track : model.getTracks()) {
            if (track != null && track.getType() == TrackType.CAMERA
                    && track.isVisible() && !track.isMuted()
                    && !candidateTracks.contains(track)) {
                candidateTracks.add(track);
            }
        }
        if (candidateTracks.isEmpty()) return null;

        CameraPathClip bestClip = null;
        double nearestT = Double.POSITIVE_INFINITY;
        for (TimelineTrack track : candidateTracks) {
            for (CameraPathClip clip : track.getCameraPathClips()) {
                if (clip == null || !clip.isEnabled()) continue;
                List<Vec3d> points = sampleClipSpatialPositions(track, clip);
                if (points.isEmpty()) continue;
                for (Vec3d point : points) {
                    if (point == null) continue;
                    double proj = point.subtract(origin).dotProduct(dir);
                    if (proj < 0) continue;
                    double dist = origin.add(dir.multiply(proj)).distanceTo(point);
                    double radius = 0.35 + Math.min(0.6, proj * 0.006);
                    if (dist <= radius && proj < nearestT) {
                        nearestT = proj;
                        bestClip = clip;
                    }
                }
            }
        }
        return bestClip != null ? PickCandidate.cameraPath(bestClip, nearestT * nearestT) : null;
    }

    /**
     * Phase 2.10-F.1 (F1-03): Samples a single {@link CameraPathClip}'s own spatial path directly
     * (matching {@link CameraPathRenderer} for Orbit/Dolly/Crane/Recorded/Custom/Follow) without
     * calling global cut-redirected {@code resolveExportSample(t)}.
     */
    static List<Vec3d> sampleClipSpatialPositions(TimelineTrack track, CameraPathClip clip) {
        if (clip == null) return List.of();
        if (clip instanceof com.director.timeline.model.camera.path.OrbitPathClip orbit) {
            return orbit.samplePathPositions();
        }
        if (clip instanceof com.director.timeline.model.camera.path.DollyPathClip dolly) {
            return dolly.samplePathPositions();
        }
        if (clip instanceof com.director.timeline.model.camera.path.CranePathClip crane) {
            return crane.samplePathPositions();
        }
        float start = clip.getStartTime();
        float end = clip.getEndTime();
        if (!Float.isFinite(start) || !Float.isFinite(end) || end <= start) {
            return List.of();
        }
        if (clip instanceof com.director.timeline.model.camera.path.RecordedPathClip recorded) {
            int count = Math.max(1, Math.min(64, recorded.size() - 1));
            List<Vec3d> pts = new ArrayList<>(count + 1);
            for (int i = 0; i <= count; i++) {
                float t = start + (end - start) * (i / (float) count);
                var sample = recorded.sampleCamera(t);
                if (sample != null && sample.position() != null) pts.add(sample.position());
            }
            return pts;
        }
        final int samples = 24;
        List<Vec3d> pts = new ArrayList<>(samples + 1);
        TimelineCameraController camCtrl = TimelineCameraController.getInstance();
        for (int i = 0; i <= samples; i++) {
            float t = start + (end - start) * (i / (float) samples);
            var pathSample = clip.sample(t);
            if (pathSample != null && pathSample.getPosition() != null) {
                pts.add(pathSample.getPosition());
            } else if (track != null) {
                // Fallback for FollowPathClip or relative clips needing same-track context (never cross-track cuts)
                var trackSample = camCtrl.sampleTrackSnapshot(track, t);
                if (trackSample.isPresent() && trackSample.get().position() != null) {
                    pts.add(trackSample.get().position());
                }
            }
        }
        return pts;
    }

    private static boolean isLeftMouseDown(MinecraftClient client) {
        return GLFW.glfwGetMouseButton(client.getWindow().getHandle(), GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
    }
}
