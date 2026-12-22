package com.director.persistence;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineMarker;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTrack;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.persistence.TimelineModelPersistence;
import net.minecraft.util.math.BlockPos;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 方案 A2：完整 .director 工程包（时间线 + 容器）另存为与加载回归测试。
 */
class DirectorProjectArchiveTest {

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @AfterEach
    void tearDown() {
        ProjectWorldBinding.overrideForTesting(null);
        PersistenceSaveStatus.resetForTests();
    }

    @org.junit.jupiter.api.BeforeEach
    void setUpBinding() {
        ProjectWorldBinding.overrideForTesting(ProjectWorldBinding.Binding.reliable(
                "world-uuid:11111111-1111-1111-1111-111111111111",
                "minecraft:overworld",
                "TestWorld",
                "session-director-archive-test"));
    }

    private TimelineModel newOfflineModel() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        return model;
    }

    @Test
    void saveAndLoadDirectorArchiveRoundTripsTimelineAndContainersAtomically() {
        ContainerManager srcContainers = new ContainerManager();
        Container house = new Container("Castle", ContainerType.GENERAL);
        house.addBlocks(List.of(new BlockPos(10, 64, 20), new BlockPos(11, 64, 20)));
        srcContainers.addContainer(house);

        TimelineModel srcModel = newOfflineModel();
        srcModel.setDuration(75f);
        srcModel.setFrameRate(60f);

        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        TimelineClip cClip = new TimelineClip("Castle", 2f, 8f, 0xFF4488CC);
        cClip.bindToContainer(house.getId(), house.getName());
        cTrack.addClip(cClip);
        srcModel.addTrack(cTrack);

        AudioTrack aTrack = new AudioTrack("BGM");
        aTrack.setTrackVolume(0.35f);
        AudioEvent ev = new AudioEvent("Beat", "minecraft:block.stone.place", 1.5f);
        UUID evId = ev.getId();
        aTrack.addEvent(ev);
        srcModel.addTrack(aTrack);

        TimelineTrack cam = new TimelineTrack("Camera", TrackType.CAMERA);
        CameraKeyframe kf = new CameraKeyframe("K0", 0f);
        kf.setPosition(new Vector3f(1f, 70f, 2f));
        cam.addAutomationKeyframe(kf);
        srcModel.addTrack(cam);
        srcModel.addMarker(new TimelineMarker("Intro", 3f));

        // Save without extension -> auto-appends .director
        Path rawTarget = tempDir.resolve("my_movie");
        var saveRes = DirectorProjectArchive.saveArchive(rawTarget, srcModel, srcModel.getViewportState(), srcContainers);
        assertTrue(saveRes.success(), () -> "Save failed: " + saveRes.errorMessage());
        assertTrue(saveRes.savedPath().toString().endsWith(".director"));
        assertTrue(Files.isRegularFile(saveRes.savedPath()));
        assertEquals(3, saveRes.trackCount());
        assertEquals(1, saveRes.containerCount());

        // Load into fresh model & container manager
        TimelineModel dstModel = newOfflineModel();
        ContainerManager dstContainers = new ContainerManager();
        var loadRes = DirectorProjectArchive.loadArchive(
                saveRes.savedPath(), dstModel, dstModel.getViewportState(), dstContainers);
        assertTrue(loadRes.success(), () -> "Load failed: " + loadRes.errorMessage());
        assertEquals(3, loadRes.trackCount());
        assertEquals(1, loadRes.containerCount());
        assertEquals(75f, dstModel.getDuration(), 1e-4f);
        assertEquals(60f, dstModel.getFrameRate(), 1e-4f);
        assertEquals(1, dstModel.getMarkers().size());

        // Container & binding preserved
        Container loadedHouse = dstContainers.getContainer(house.getId());
        assertNotNull(loadedHouse);
        assertEquals("Castle", loadedHouse.getName());
        assertEquals(2, loadedHouse.getBlockCount());
        assertEquals(house.getId(), dstModel.getTracks().get(0).getClips().getFirst().getBoundContainerId());

        // Audio volume & AudioEvent UUID preserved
        AudioTrack loadedAudio = (AudioTrack) dstModel.getTracks().get(1);
        assertEquals(0.35f, loadedAudio.getTrackVolume(), 1e-4f);
        assertEquals(evId, loadedAudio.getEvents().getFirst().getId());
    }

    @Test
    void corruptArchiveOrMissingTimelineLeavesLiveProjectAndContainersUntouched() throws Exception {
        TimelineModel liveModel = newOfflineModel();
        liveModel.setDuration(33f);
        liveModel.addTrack(new TimelineTrack("ExistingCam", TrackType.CAMERA));
        ContainerManager liveContainers = new ContainerManager();
        Container keep = new Container("Keep", ContainerType.GENERAL);
        keep.addBlocks(List.of(new BlockPos(0, 64, 0)));
        liveContainers.addContainer(keep);

        // 1) ZIP missing timeline_model.json
        Path missingTimeline = tempDir.resolve("bad_missing.director");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(missingTimeline))) {
            zos.putNextEntry(new ZipEntry("manifest.json"));
            zos.write("{\"formatVersion\":1}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        var r1 = DirectorProjectArchive.loadArchive(missingTimeline, liveModel, liveModel.getViewportState(), liveContainers);
        assertFalse(r1.success());
        assertEquals(33f, liveModel.getDuration(), 1e-4f);
        assertEquals(1, liveModel.getTrackCount());
        assertNotNull(liveContainers.getContainer(keep.getId()));

        // 2) Corrupt timeline JSON inside archive -> live containers NOT cleared!
        Path corruptTimeline = tempDir.resolve("bad_json.director");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(corruptTimeline))) {
            zos.putNextEntry(new ZipEntry(DirectorProjectArchive.ENTRY_TIMELINE));
            zos.write("{broken json".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        var r2 = DirectorProjectArchive.loadArchive(corruptTimeline, liveModel, liveModel.getViewportState(), liveContainers);
        assertFalse(r2.success());
        assertEquals(33f, liveModel.getDuration(), 1e-4f);
        assertNotNull(liveContainers.getContainer(keep.getId()), "Failed archive load must NOT clear existing containers");

        // 3) Standalone .json timeline file compatibility
        Path standaloneJson = tempDir.resolve("standalone_timeline.json");
        TimelineModel another = newOfflineModel();
        another.setDuration(55f);
        assertTrue(TimelineModelPersistence.saveToFile(another, another.getViewportState(), standaloneJson));
        var r3 = DirectorProjectArchive.loadArchive(standaloneJson, liveModel, liveModel.getViewportState(), liveContainers);
        assertTrue(r3.success());
        assertEquals(55f, liveModel.getDuration(), 1e-4f);
        assertNotNull(liveContainers.getContainer(keep.getId()), "Standalone timeline JSON load preserves existing containers");
    }
}
