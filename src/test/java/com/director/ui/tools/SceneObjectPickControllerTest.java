package com.director.ui.tools;

import com.director.client.renderer.CameraPathRenderer;
import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelGraphic;
import com.director.lighting.LightGroup;
import com.director.lighting.LightKeyframe;
import com.director.lighting.LightPoint;
import com.director.lighting.LightTimelineClip;
import com.director.lighting.PointLight;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.ui.lighting.PointLightController;
import com.director.ui.tools.SceneObjectPickController.PickCandidate;
import com.director.ui.tools.SceneObjectPickController.PickKind;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SceneObjectPickControllerTest {

    @AfterEach
    void tearDown() {
        CameraPathRenderer.getInstance().setEnabled(false);
        TimelineCameraController.getInstance().setWorkMode(TimelineCameraController.CameraWorkMode.FREE_EDIT);
        TimelineCameraController.getInstance().clear();
    }

    @Test
    void closestCandidateWinsWhenSeparated() {
        PointLight light = PointLight.create(0, 5, 0);
        UUID pathId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        var cLight = PickCandidate.light(light, -1, 16.0);
        var cPath = PickCandidate.actorPath(pathId, 9.0);
        var cActor = PickCandidate.actor(actorId, 4.0);

        PickCandidate winner = SceneObjectPickController.chooseWinner(List.of(cLight, cPath, cActor));
        assertNotNull(winner);
        assertEquals(PickKind.ACTOR_ENTITY, winner.kind());
        assertEquals(actorId, winner.targetId());

        // Closer line anchor beats actor and path
        PointLight line = PointLight.createLine(List.of(new LightPoint(0, 5, 0), new LightPoint(4, 5, 0)));
        var cAnchor = PickCandidate.light(line, 1, 2.0);
        PickCandidate anchorWinner = SceneObjectPickController.chooseWinner(List.of(cActor, cPath, cAnchor));
        assertEquals(PickKind.LIGHT_OR_ANCHOR, anchorWinner.kind());
        assertEquals(1, anchorWinner.anchorIndex());
    }

    @Test
    void tieBreakerFavorsLightOrAnchorOverPathOverActor() {
        PointLight light = PointLight.create(0, 5, 0);
        UUID pathId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        // Within TIE_EPSILON_SQ (0.25): light/anchor beats path and actor even if slightly farther
        var cActor = PickCandidate.actor(actorId, 10.00);
        var cPath = PickCandidate.actorPath(pathId, 10.10);
        var cLight = PickCandidate.light(light, 0, 10.20);

        PickCandidate w1 = SceneObjectPickController.chooseWinner(List.of(cActor, cPath, cLight));
        assertEquals(PickKind.LIGHT_OR_ANCHOR, w1.kind());

        // Without light: path beats actor within tie epsilon
        PickCandidate w2 = SceneObjectPickController.chooseWinner(List.of(cActor, cPath));
        assertEquals(PickKind.ACTOR_PATH, w2.kind());
    }

    @Test
    void invalidAndEmptyCandidatesAreHandledSafely() {
        assertNull(SceneObjectPickController.chooseWinner(null));
        assertNull(SceneObjectPickController.chooseWinner(List.of()));
        assertNull(SceneObjectPickController.chooseWinner(List.of(
                PickCandidate.actor(UUID.randomUUID(), Double.NaN),
                PickCandidate.actor(UUID.randomUUID(), -1.0),
                PickCandidate.actor(UUID.randomUUID(), Double.POSITIVE_INFINITY))));
    }

    @Test
    void toolMetadataAndI18nKeysAreRegistered() throws Exception {
        ToolMetadata meta = ToolRegistry.get().getMetadata(ToolRegistry.SCENE_SELECT_TOOL_ID);
        assertNotNull(meta);
        assertEquals(ToolGroup.WORLD, meta.getGroup());

        Gson gson = new Gson();
        var mapType = new TypeToken<Map<String, String>>() {}.getType();
        Map<String, String> zh = gson.fromJson(
                Files.readString(Path.of("src/main/resources/assets/director/lang/zh_cn.json"), StandardCharsets.UTF_8), mapType);
        Map<String, String> en = gson.fromJson(
                Files.readString(Path.of("src/main/resources/assets/director/lang/en_us.json"), StandardCharsets.UTF_8), mapType);
        for (String key : List.of(
                "gui.director.tool.scene_select.name",
                "gui.director.tool.scene_select.desc",
                "gui.director.tool.scene_select.tip.1",
                "gui.director.tool.scene_select.tip.2")) {
            assertNotNull(zh.get(key), key + " missing in zh_cn");
            assertFalse(zh.get(key).isBlank(), key + " blank in zh_cn");
            assertNotNull(en.get(key), key + " missing in en_us");
            assertFalse(en.get(key).isBlank(), key + " blank in en_us");
        }
    }

    @Test
    void pickVisibleVoxelClipHitsActiveClipAndSkipsMutedOrInactive() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setCurrentTime(2.0f);

        TimelineTrack voxelTrack = new TimelineTrack("Voxels", TrackType.VOXEL);
        model.addTrack(voxelTrack);
        var pose = new VoxelGraphic.Pose(10, 64, 0, 0f, 1f, 0f, 0f);
        VoxelGraphic graphic = VoxelGraphic.create("A", 8, 1, VoxelGraphic.Material.GOLD_BLOCK, pose, pose).withAnchor(VoxelGraphic.Anchor.CENTER);
        VoxelClip clip = new VoxelClip("Sign", 0f, 5f, graphic);
        voxelTrack.addClip(clip);

        // Ray straight toward (10, 64, 0) from (0, 64, 0) along +X
        PickCandidate hit = SceneObjectPickController.pickVisibleVoxelClip(model, new Vec3d(0, 64, 0), new Vec3d(1, 0, 0));
        assertNotNull(hit);
        assertEquals(PickKind.VOXEL_GRAPHIC, hit.kind());
        assertSame(clip, hit.voxelClip());

        // Muted track is ignored
        voxelTrack.setMuted(true);
        assertNull(SceneObjectPickController.pickVisibleVoxelClip(model, new Vec3d(0, 64, 0), new Vec3d(1, 0, 0)));
        voxelTrack.setMuted(false);

        // Playhead outside clip range is ignored
        model.setCurrentTime(8.0f);
        assertNull(SceneObjectPickController.pickVisibleVoxelClip(model, new Vec3d(0, 64, 0), new Vec3d(1, 0, 0)));
    }

    @Test
    void pickVisibleCameraPathOnlyHitsWhenRendererEnabledAndNotInProgramPreview() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack camTrack = new TimelineTrack("Cam", TrackType.CAMERA);
        model.addTrack(camTrack);

        DollyPathClip dolly = new DollyPathClip("Dolly", 0f, 5f);
        dolly.setAlignStartToCurrentPosition(false);
        dolly.setStartPosition(new Vec3d(0, 70, 10));
        dolly.setDirectionMode(DollyPathClip.DirectionMode.FIXED_DIRECTION);
        dolly.setFixedDirection(new Vec3d(1, 0, 0));
        dolly.setDistance(10f);
        camTrack.addCameraPathClip(dolly);

        TimelineCameraController ctrl = TimelineCameraController.getInstance();
        ctrl.init(model);
        ctrl.setActiveCameraTrack(camTrack);
        ctrl.setWorkMode(TimelineCameraController.CameraWorkMode.FREE_EDIT);

        // Disabled renderer -> never picks
        CameraPathRenderer.getInstance().setEnabled(false);
        assertNull(SceneObjectPickController.pickVisibleCameraPath(model, new Vec3d(5, 70, 0), new Vec3d(0, 0, 1)));

        // Enabled renderer -> picks camera path clip
        CameraPathRenderer.getInstance().setEnabled(true);
        PickCandidate hit = SceneObjectPickController.pickVisibleCameraPath(model, new Vec3d(5, 70, 0), new Vec3d(0, 0, 1));
        assertNotNull(hit);
        assertEquals(PickKind.CAMERA_PATH, hit.kind());
        assertSame(dolly, hit.cameraPathClip());

        // Program preview hides editor path -> never picks
        ctrl.setWorkMode(TimelineCameraController.CameraWorkMode.PROGRAM_PREVIEW);
        assertNull(SceneObjectPickController.pickVisibleCameraPath(model, new Vec3d(5, 70, 0), new Vec3d(0, 0, 1)));
    }

    // --- Phase 2.10-F.1 (F0-P2-02 / F1-03): Camera path picking independent of global cuts ---

    @Test
    void pickVisibleCameraPathIgnoresGlobalCameraCutRedirection() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);

        TimelineTrack trackA = new TimelineTrack("Cam A", TrackType.CAMERA);
        TimelineTrack trackB = new TimelineTrack("Cam B", TrackType.CAMERA);
        model.addTrack(trackA);
        model.addTrack(trackB);

        // Track A path lies along X=[0..10], Y=70, Z=10
        DollyPathClip clipA = new DollyPathClip("Dolly A", 0f, 5f);
        clipA.setAlignStartToCurrentPosition(false);
        clipA.setStartPosition(new Vec3d(0, 70, 10));
        clipA.setDirectionMode(DollyPathClip.DirectionMode.FIXED_DIRECTION);
        clipA.setFixedDirection(new Vec3d(1, 0, 0));
        clipA.setDistance(10f);
        trackA.addCameraPathClip(clipA);

        // Track B path lies far away along X=[0..10], Y=70, Z=60 and holds a camera cut at t=0
        DollyPathClip clipB = new DollyPathClip("Dolly B", 0f, 5f);
        clipB.setAlignStartToCurrentPosition(false);
        clipB.setStartPosition(new Vec3d(0, 70, 60));
        clipB.setDirectionMode(DollyPathClip.DirectionMode.FIXED_DIRECTION);
        clipB.setFixedDirection(new Vec3d(1, 0, 0));
        clipB.setDistance(10f);
        trackB.addCameraPathClip(clipB);
        trackB.setCameraCutTimes(List.of(0.0f));

        TimelineCameraController ctrl = TimelineCameraController.getInstance();
        ctrl.init(model);
        ctrl.setActiveCameraTrack(trackA);
        ctrl.setWorkMode(TimelineCameraController.CameraWorkMode.FREE_EDIT);
        CameraPathRenderer.getInstance().setEnabled(true);

        // Ray aimed at Track A's spatial path (5, 70, 10) must pick clipA even though a camera cut points to Track B
        PickCandidate hitA = SceneObjectPickController.pickVisibleCameraPath(model, new Vec3d(5, 70, 0), new Vec3d(0, 0, 1));
        assertNotNull(hitA);
        assertEquals(PickKind.CAMERA_PATH, hitA.kind());
        assertSame(clipA, hitA.cameraPathClip());

        // Ray aimed at Track B's spatial path (5, 70, 60) picks clipB (multi-track visible picking)
        PickCandidate hitB = SceneObjectPickController.pickVisibleCameraPath(model, new Vec3d(5, 70, 50), new Vec3d(0, 0, 1));
        assertNotNull(hitB);
        assertEquals(PickKind.CAMERA_PATH, hitB.kind());
        assertSame(clipB, hitB.cameraPathClip());
    }

    @Test
    void pickVisibleCameraPathSkipsMutedHiddenAndDisabledClips() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack camTrack = new TimelineTrack("Cam", TrackType.CAMERA);
        model.addTrack(camTrack);

        OrbitPathClip orbit = new OrbitPathClip("Orbit", 0f, 6f, new Vec3d(0, 70, 20), 5f, 70f);
        orbit.setRadiusMode(OrbitPathClip.RadiusMode.ABSOLUTE);
        orbit.setHeightMode(OrbitPathClip.HeightMode.ABSOLUTE);
        orbit.setStartAngleMode(OrbitPathClip.StartAngleMode.CUSTOM);
        orbit.setStartAngle(0f);
        orbit.setEndAngle(360f);
        camTrack.addCameraPathClip(orbit);

        TimelineCameraController ctrl = TimelineCameraController.getInstance();
        ctrl.init(model);
        ctrl.setActiveCameraTrack(camTrack);
        ctrl.setWorkMode(TimelineCameraController.CameraWorkMode.FREE_EDIT);
        CameraPathRenderer.getInstance().setEnabled(true);

        // Ray aimed at (5, 70, 20) on the orbit circle hits
        assertNotNull(SceneObjectPickController.pickVisibleCameraPath(model, new Vec3d(5, 70, 10), new Vec3d(0, 0, 1)));

        // Disabled clip -> ignored
        orbit.setEnabled(false);
        assertNull(SceneObjectPickController.pickVisibleCameraPath(model, new Vec3d(5, 70, 10), new Vec3d(0, 0, 1)));
        orbit.setEnabled(true);

        // Muted track -> ignored
        camTrack.setMuted(true);
        assertNull(SceneObjectPickController.pickVisibleCameraPath(model, new Vec3d(5, 70, 10), new Vec3d(0, 0, 1)));
        camTrack.setMuted(false);

        // Hidden track -> ignored
        camTrack.setVisible(false);
        assertNull(SceneObjectPickController.pickVisibleCameraPath(model, new Vec3d(5, 70, 10), new Vec3d(0, 0, 1)));
    }

    @Test
    void pickVisibleCameraPathResolvesOverlappingPathsDeterministicallyByNearestRayHit() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack camTrack = new TimelineTrack("Cam", TrackType.CAMERA);
        model.addTrack(camTrack);

        DollyPathClip nearClip = new DollyPathClip("Near", 0f, 3f);
        nearClip.setAlignStartToCurrentPosition(false);
        nearClip.setStartPosition(new Vec3d(0, 70, 10));
        nearClip.setDirectionMode(DollyPathClip.DirectionMode.FIXED_DIRECTION);
        nearClip.setFixedDirection(new Vec3d(1, 0, 0));
        nearClip.setDistance(10f);

        DollyPathClip farClip = new DollyPathClip("Far", 4f, 3f);
        farClip.setAlignStartToCurrentPosition(false);
        farClip.setStartPosition(new Vec3d(0, 70, 25));
        farClip.setDirectionMode(DollyPathClip.DirectionMode.FIXED_DIRECTION);
        farClip.setFixedDirection(new Vec3d(1, 0, 0));
        farClip.setDistance(10f);

        camTrack.addCameraPathClip(nearClip);
        camTrack.addCameraPathClip(farClip);

        TimelineCameraController ctrl = TimelineCameraController.getInstance();
        ctrl.init(model);
        ctrl.setActiveCameraTrack(camTrack);
        ctrl.setWorkMode(TimelineCameraController.CameraWorkMode.FREE_EDIT);
        CameraPathRenderer.getInstance().setEnabled(true);

        // Ray along +Z from (5, 70, 0) passes through both paths -> must pick nearer one (Z=10)
        PickCandidate hit = SceneObjectPickController.pickVisibleCameraPath(model, new Vec3d(5, 70, 0), new Vec3d(0, 0, 1));
        assertNotNull(hit);
        assertSame(nearClip, hit.cameraPathClip());
    }

    // --- Phase 2.10-F.1 (F0-P2-02 / F1-04): Animated light clip outside-interval Gizmo edit boundary ---

    @Test
    void animatedLightClipOutsidePlayheadIntervalBlocksGizmoAndReenablesInsideInterval() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);

        PointLight light = PointLight.create(4, 70, 4);
        model.replacePointLight(light.id(), light);

        TimelineTrack track = new TimelineTrack("Lights", TrackType.LIGHT);
        model.addTrack(track);
        LightTimelineClip clip = new LightTimelineClip(light.name(), 2.0f, 5.0f, light.id());
        clip.addKeyframe(new LightKeyframe(2.0f, light));
        clip.addKeyframe(new LightKeyframe(5.0f, light.at(8, 70, 4)));
        track.addClip(clip);

        // Playhead outside [2.0, 5.0] -> ANIMATED_CLIP_OUTSIDE -> Gizmo must NOT attach
        assertFalse(PointLightController.canAttachTransformGizmo(model, light.id(), clip, 0.5f, 1, false));
        assertFalse(PointLightController.canAttachTransformGizmo(model, light.id(), clip, 6.0f, 1, false));

        // Playhead re-enters [2.0, 5.0] (including inclusive endpoints) -> Gizmo allowed
        assertTrue(PointLightController.canAttachTransformGizmo(model, light.id(), clip, 2.0f, 1, false));
        assertTrue(PointLightController.canAttachTransformGizmo(model, light.id(), clip, 3.5f, 1, false));
        assertTrue(PointLightController.canAttachTransformGizmo(model, light.id(), clip, 5.0f, 1, false));

        // Track lock, group lock, multi-select, and exporting all block Gizmo even inside valid interval
        track.setLocked(true);
        assertFalse(PointLightController.canAttachTransformGizmo(model, light.id(), clip, 3.5f, 1, false));
        track.setLocked(false);

        model.replacePointLight(light.id(), light.inGroup("Stage"));
        model.setLightGroup("Stage", LightGroup.DEFAULT.withLocked(true));
        assertFalse(PointLightController.canAttachTransformGizmo(model, light.id(), clip, 3.5f, 1, false));
        model.setLightGroup("Stage", LightGroup.DEFAULT.withLocked(false));

        assertFalse(PointLightController.canAttachTransformGizmo(model, light.id(), clip, 3.5f, 2, false));
        assertFalse(PointLightController.canAttachTransformGizmo(model, light.id(), clip, 3.5f, 1, true));
    }

    @Test
    void unkeyedClipAndLineLightAnchorRemainEditableWhenUnlocked() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);

        PointLight line = PointLight.createLine(List.of(new LightPoint(0, 70, 0), new LightPoint(6, 70, 0)));
        model.replacePointLight(line.id(), line);

        TimelineTrack track = new TimelineTrack("Lights", TrackType.LIGHT);
        model.addTrack(track);
        LightTimelineClip unkeyedClip = new LightTimelineClip(line.name(), 2.0f, 5.0f, line.id());
        track.addClip(unkeyedClip);

        // Unkeyed clip edits base light cleanly even when playhead is outside [2.0, 5.0]
        assertTrue(PointLightController.canAttachTransformGizmo(model, line.id(), unkeyedClip, 0.5f, 1, false));
        assertTrue(PointLightController.canAttachTransformGizmo(model, line.id(), unkeyedClip, 3.0f, 1, false));

        // Locking track blocks editing
        track.setLocked(true);
        assertFalse(PointLightController.canAttachTransformGizmo(model, line.id(), unkeyedClip, 3.0f, 1, false));
    }

    @Test void voxelPickingUsesAnchorRotationAndActualScale() {
        var p=new VoxelGraphic.Pose(10,64,20,0,2,0,90);
        var g=VoxelGraphic.create("AB",8,2,VoxelGraphic.Material.WHITE,p,p);
        var box=SceneObjectPickController.voxelBounds(g,p);
        assertEquals(10-2*g.height(),box.minX,1e-6);
        assertEquals(10,box.maxX,1e-6);
        assertEquals(64-g.width(),box.minY,1e-6);
        assertEquals(64+g.width(),box.maxY,1e-6);
        assertEquals(18,box.minZ,1e-6);
        var tiny=new VoxelGraphic.Pose(0,0,0,90,.01f);
        var left=SceneObjectPickController.voxelBounds(g.withAnchor(VoxelGraphic.Anchor.LEFT),tiny);
        assertEquals(-g.width()*.01,left.minZ,1e-6);
        assertEquals(0,left.maxZ,1e-6);
        assertEquals(.01,left.maxX,1e-6);
    }
}
