package com.director.ui.tools;

import com.director.client.renderer.CameraPathRenderer;
import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelGraphic;
import com.director.lighting.LightPoint;
import com.director.lighting.PointLight;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.playback.camera.TimelineCameraController;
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
}
