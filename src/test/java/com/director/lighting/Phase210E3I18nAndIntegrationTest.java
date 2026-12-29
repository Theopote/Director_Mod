package com.director.lighting;

import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.ui.lighting.PointLightEditor;
import com.director.ui.lighting.PointLightParameterEditing;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-E.3 regression tests covering:
 * - E3-01: Lighting i18n key parity & format specifier consistency (zh_cn <-> en_us)
 * - E3-04: E2-R01 hidden-target authorization lifecycle & E2-R02 search-filter lifecycle
 * - E3-05: DR-R02 real camera-attached light + clip switch + unbind & DR-R04 multi-pose actor attachment
 */
class Phase210E3I18nAndIntegrationTest {
    private static final Pattern FORMAT_SPEC = Pattern.compile("%(\\d+\\$)?[-#+ 0,(]*\\d*(\\.\\d+)?[a-zA-Z]");

    private TimelineModel model;
    private TimelineTrack lightTrack;
    private TimelineCommandHistory history;

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(20f);
        lightTrack = new TimelineTrack("Lights", TrackType.LIGHT);
        model.addTrack(lightTrack);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        TimelineCameraController.getInstance().init(model);
        TimelineCameraController.getInstance().setWorkMode(TimelineCameraController.CameraWorkMode.FREE_EDIT);
    }

    @AfterEach
    void tearDown() {
        PointLightParameterEditing.cancelAll();
        PointLightEditor.clearMultiSelection();
        PointLightEditor.clearSearchFilter();
        TimelineCameraController.getInstance().setWorkMode(TimelineCameraController.CameraWorkMode.FREE_EDIT);
        TimelineCameraController.getInstance().clear();
        TimelineCommandBridge.bind(null);
        PointLightRuntime.clear();
    }

    private static List<String> extractFormatSpecifiers(String text) {
        List<String> specs = new ArrayList<>();
        Matcher m = FORMAT_SPEC.matcher(text);
        while (m.find()) {
            specs.add(m.group());
        }
        return specs;
    }

    // 1 & 2. E3-01: All gui.director.light.* keys exist in both zh_cn.json and en_us.json with matching format args
    @Test
    void t01_lightingI18nKeysParityAndFormatSpecifiersMatch() throws Exception {
        Path zhPath = Path.of("src/main/resources/assets/director/lang/zh_cn.json");
        Path enPath = Path.of("src/main/resources/assets/director/lang/en_us.json");
        assertTrue(Files.exists(zhPath), "zh_cn.json must exist");
        assertTrue(Files.exists(enPath), "en_us.json must exist");

        Gson gson = new Gson();
        var mapType = new TypeToken<Map<String, String>>() {}.getType();
        Map<String, String> zh = gson.fromJson(Files.readString(zhPath, StandardCharsets.UTF_8), mapType);
        Map<String, String> en = gson.fromJson(Files.readString(enPath, StandardCharsets.UTF_8), mapType);

        List<String> zhLightKeys = zh.keySet().stream().filter(k -> k.startsWith("gui.director.light.")).sorted().toList();
        List<String> enLightKeys = en.keySet().stream().filter(k -> k.startsWith("gui.director.light.")).sorted().toList();

        assertFalse(zhLightKeys.isEmpty());
        assertEquals(zhLightKeys, enLightKeys, "zh_cn and en_us must define the exact same gui.director.light.* keys");

        for (String key : zhLightKeys) {
            String zhVal = zh.get(key);
            String enVal = en.get(key);
            assertNotNull(zhVal, key + " missing in zh_cn");
            assertNotNull(enVal, key + " missing in en_us");
            assertFalse(zhVal.isBlank(), key + " blank in zh_cn");
            assertFalse(enVal.isBlank(), key + " blank in en_us");
            assertEquals(extractFormatSpecifiers(zhVal), extractFormatSpecifiers(enVal),
                    "Format specifier mismatch for key: " + key + " (zh='" + zhVal + "', en='" + enVal + "')");
        }
    }

    // 3. E2-R01: Hidden target authorization invalidates on query/selection/hidden/deletion/project change
    @Test
    void t02_hiddenTargetAuthorizationInvalidatesAcrossAllBoundaryChanges() {
        PointLight w1 = PointLight.create(0, 5, 0).named("外墙灯 01").inGroup("建筑");
        PointLight s1 = PointLight.create(2, 5, 0).named("舞台灯 01").inGroup("舞台");
        PointLight s2 = PointLight.create(4, 5, 0).named("舞台灯 02").inGroup("舞台");
        model.replacePointLight(w1.id(), w1);
        model.replacePointLight(s1.id(), s1);
        model.replacePointLight(s2.id(), s2);

        Set<UUID> all3 = Set.of(w1.id(), s1.id(), s2.id());
        var scopeWall = LightSelectionScope.resolve(model, all3, "外墙");
        assertTrue(scopeWall.hasHiddenSelected());

        var auth = new LightSelectionScope.HiddenTargetAuthorization();
        auth.setAuthorized(model, scopeWall, true);
        assertTrue(auth.isAuthorizedFor(model, scopeWall));

        // 1) Search query changes -> invalidated
        var scopeStage = LightSelectionScope.resolve(model, all3, "舞台");
        assertTrue(scopeStage.hasHiddenSelected());
        assertFalse(auth.isAuthorizedFor(model, scopeStage));

        // 2) Selected set changes (e.g. light deselected/deleted) -> invalidated
        auth.setAuthorized(model, scopeWall, true);
        var scope2 = LightSelectionScope.resolve(model, Set.of(w1.id(), s1.id()), "外墙");
        assertFalse(auth.isAuthorizedFor(model, scope2));

        // 3) Project switch -> invalidated
        auth.setAuthorized(model, scopeWall, true);
        TimelineModel otherProject = new TimelineModel(new TimelineViewportState(), false);
        otherProject.setSuppressPersistenceWrites(true);
        assertFalse(auth.isAuthorizedFor(otherProject, scopeWall));

        // 4) Clear produces zero Dirty/Undo
        long projRev = model.getProjectRevision();
        int undoBefore = history.getUndoSize();
        auth.setAuthorized(model, scopeWall, true);
        auth.clear();
        assertFalse(auth.isAuthorizedFor(model, scopeWall));
        assertEquals(projRev, model.getProjectRevision());
        assertEquals(undoBefore, history.getUndoSize());
    }

    // 4. E2-R02: Shared search filter lifecycle across project switch, revision bump, and clear
    @Test
    void t03_searchFilterLifecycleResetsOnProjectSwitchAndClearWithoutDirtyOrUndo() {
        long projRev = model.getProjectRevision();
        int undoBefore = history.getUndoSize();

        PointLightEditor.setSearchFilter(model, "外墙");
        assertEquals("外墙", PointLightEditor.getSearchFilter(model));

        // Switching to a different project resets shared search filter automatically
        TimelineModel projectB = new TimelineModel(new TimelineViewportState(), false);
        projectB.setSuppressPersistenceWrites(true);
        assertEquals("", PointLightEditor.getSearchFilter(projectB));

        // Explicit clear (e.g. panel/Director close) resets filter
        PointLightEditor.setSearchFilter(projectB, "舞台");
        PointLightEditor.clearSearchFilter();
        assertEquals("", PointLightEditor.getSearchFilter(projectB));

        assertEquals(projRev, model.getProjectRevision());
        assertEquals(undoBefore, history.getUndoSize());
    }

    // 5. DR-R02: Real camera-attached light with camera movement, clip switch, light animation, forward/reverse & unbind
    @Test
    void t04_cameraAttachedLightMovementClipSwitchAnimationForwardReverseAndUnbind() {
        TimelineTrack camTrack = new TimelineTrack("MainCam", TrackType.CAMERA);
        model.addTrack(camTrack);
        TimelineCameraController ctrl = TimelineCameraController.getInstance();
        ctrl.setActiveCameraTrack(camTrack);

        // Camera Clip A [0, 5]: moves (0,10,0) -> (10,10,0), yaw=0, pitch=0
        DollyPathClip camA = new DollyPathClip("CamA", 0f, 5f);
        camA.setAlignStartToCurrentPosition(false);
        camA.setStartPosition(new Vec3d(0, 10, 0));
        camA.setDirectionMode(DollyPathClip.DirectionMode.FIXED_DIRECTION);
        camA.setFixedDirection(new Vec3d(1, 0, 0));
        camA.setDistance(10f);
        camA.setEntryYaw(0f);
        camA.setEntryPitch(0f);
        camTrack.addCameraPathClip(camA);

        // Camera Clip B [5, 10]: static at (50,20,-10), yaw=180, pitch=0
        DollyPathClip camB = new DollyPathClip("CamB", 5f, 10f);
        camB.setAlignStartToCurrentPosition(false);
        camB.setStartPosition(new Vec3d(50, 20, -10));
        camB.setDirectionMode(DollyPathClip.DirectionMode.FIXED_DIRECTION);
        camB.setFixedDirection(new Vec3d(0, 0, 1));
        camB.setDistance(0f);
        camB.setEntryYaw(180f);
        camB.setEntryPitch(0f);
        camTrack.addCameraPathClip(camB);

        // Spotlight attached to CAMERA with animated local offset & brightness
        PointLight camLight = PointLight.createSpotlight(0, 1, 2, 0f, 0f)
                .withRig(new LightRig(true, 45f, 0.3f, 0f, LightAttachments.CAMERA));
        model.replacePointLight(camLight.id(), camLight);
        LightTimelineClip clip = new LightTimelineClip("CamSpot", 0f, 10f, camLight.id());
        clip.addKeyframe(new LightKeyframe(0f, camLight.at(0, 1, 2).settings(6f, 12f, 1f, true)));
        clip.addKeyframe(new LightKeyframe(10f, camLight.at(0, 1, 2).settings(14f, 12f, 1f, true)));
        lightTrack.addClip(clip);

        ctrl.setWorkMode(TimelineCameraController.CameraWorkMode.PROGRAM_PREVIEW);

        // Probe at t=0s (CamA start: pos=(0,10,0), camYaw=0 -> world=(0,11,2))
        model.setCurrentTime(0f);
        PointLight resolved0 = LightAttachments.resolve(model, LightTimelineSampler.sample(model, 0f).getFirst());
        assertNotNull(resolved0);
        assertEquals(0.0, resolved0.x(), 1e-2);
        assertEquals(11.0, resolved0.y(), 1e-2);
        assertEquals(2.0, resolved0.z(), 1e-2);
        assertEquals(6f, resolved0.brightness(), 1e-2f);

        // Probe at t=2.5s (CamA mid: pos=(5,10,0), camYaw=0 -> world=(5,11,2), brightness=8)
        model.setCurrentTime(2.5f);
        PointLight resolvedMid = LightAttachments.resolve(model, LightTimelineSampler.sample(model, 2.5f).getFirst());
        assertNotNull(resolvedMid);
        assertEquals(5.0, resolvedMid.x(), 1e-2);
        assertEquals(11.0, resolvedMid.y(), 1e-2);
        assertEquals(2.0, resolvedMid.z(), 1e-2);
        assertEquals(8f, resolvedMid.brightness(), 1e-2f);

        // Probe at t=7.5s (CamB: pos=(50,20,-10), camYaw=180 -> attachYaw=-180, local=(0,1,2) -> world=(50,21,-12))
        model.setCurrentTime(7.5f);
        PointLight resolvedClipB = LightAttachments.resolve(model, LightTimelineSampler.sample(model, 7.5f).getFirst());
        assertNotNull(resolvedClipB);
        assertEquals(50.0, resolvedClipB.x(), 1e-2);
        assertEquals(21.0, resolvedClipB.y(), 1e-2);
        assertEquals(-12.0, resolvedClipB.z(), 1e-2);
        assertEquals(12f, resolvedClipB.brightness(), 1e-2f);

        // Reverse jump back to t=0s matches forward sample bit-for-bit
        model.setCurrentTime(0f);
        PointLight reverse0 = LightAttachments.resolve(model, LightTimelineSampler.sample(model, 0f).getFirst());
        assertEquals(resolved0, reverse0);

        // Unbinding camera attachment returns light to world coordinates independent of camera
        PointLight unbound = camLight.at(12, 34, 56).withRig(new LightRig(true, 45f, 0.3f, 0f, null));
        model.setCurrentTime(7.5f);
        PointLight resolvedUnbound = LightAttachments.resolve(model, unbound);
        assertEquals(12.0, resolvedUnbound.x(), 1e-4);
        assertEquals(34.0, resolvedUnbound.y(), 1e-4);
        assertEquals(56.0, resolvedUnbound.z(), 1e-4);
    }

    // 6. DR-R04: Multi-pose actor attachment verified against independent expected values + missing actor safety
    @Test
    void t05_actorAttachmentMultiPoseIndependentExpectedValuesAndMissingActorSafety() {
        UUID actorId = UUID.randomUUID();
        PointLight base = PointLight.createSpotlight(2, 1, 3, 10f, -5f)
                .withRig(new LightRig(true, 40f, 0.25f, 0f, actorId));
        model.replacePointLight(base.id(), base);
        LightTimelineClip clip = new LightTimelineClip("ActorSpot", 0f, 10f, base.id());
        clip.addKeyframe(new LightKeyframe(0f, base.at(2, 1, 0).area(2, 2, 0f, 0f)));
        clip.addKeyframe(new LightKeyframe(10f, base.at(2, 3, 4).area(2, 2, 20f, -10f)));
        lightTrack.addClip(clip);

        // At t=5s: local offset = (2, 2, 2), local yaw = 10, local pitch = -5
        PointLight sampledMid = LightTimelineSampler.sample(model, 5f).getFirst();
        assertEquals(2.0, sampledMid.x(), 1e-3);
        assertEquals(2.0, sampledMid.y(), 1e-3);
        assertEquals(2.0, sampledMid.z(), 1e-3);

        // Pose 1: actor at (10, 64, 20), yaw=0, pitch=0 -> world = (10+2, 64+2, 20+2) = (12, 66, 22)
        PointLight pose1 = LightAttachments.transform(sampledMid, new Vec3d(10, 64, 20), 0f, 0f);
        assertEquals(12.0, pose1.x(), 1e-3);
        assertEquals(66.0, pose1.y(), 1e-3);
        assertEquals(22.0, pose1.z(), 1e-3);
        assertEquals(10f, pose1.yaw(), 1e-3f);
        assertEquals(-5f, pose1.pitch(), 1e-3f);

        // Pose 2: actor moves to (30, 68, -10), rotates yaw=90 deg, pitch=0:
        // cos(90)=0, sin(90)=1 -> wx = 30 + 2*0 + 2*1 = 32, wy = 70, wz = -10 - 2*1 + 2*0 = -12, yaw = 10+90 = 100
        PointLight pose2 = LightAttachments.transform(sampledMid, new Vec3d(30, 68, -10), 90f, 0f);
        assertEquals(32.0, pose2.x(), 1e-3);
        assertEquals(70.0, pose2.y(), 1e-3);
        assertEquals(-12.0, pose2.z(), 1e-3);
        assertEquals(100f, pose2.yaw(), 1e-3f);

        // Pose 3: actor at (0, 70, 0), yaw=180 deg, pitch=0:
        // cos(180)=-1, sin(180)=0 -> wx = -2, wy = 72, wz = -2, yaw = 190
        PointLight pose3 = LightAttachments.transform(sampledMid, new Vec3d(0, 70, 0), 180f, 0f);
        assertEquals(-2.0, pose3.x(), 1e-3);
        assertEquals(72.0, pose3.y(), 1e-3);
        assertEquals(-2.0, pose3.z(), 1e-3);
        assertEquals(190f, pose3.yaw(), 1e-3f);

        // Forward/reverse jump consistency
        assertEquals(sampledMid, LightTimelineSampler.sample(model, 5f).getFirst());

        // Missing actor target safely returns null (no NPE or phantom world light)
        assertNull(LightAttachments.resolve(model, sampledMid));
    }

    // 7. Multi-clip batch operations: linked-light dedup, atomic fade/effect Undo/Redo, lock & export guards
    @Test
    void t06_multiSelectedLightClipsBatchFadeClearEffectDedupAndLockProtection() {
        TimelineTrack track2 = new TimelineTrack("Lights 2", TrackType.LIGHT);
        model.addTrack(track2);

        PointLight l1 = PointLight.create(0, 5, 0).named("L1").inGroup("G");
        PointLight l2 = PointLight.create(4, 5, 0).named("L2").inGroup("G");
        model.replacePointLight(l1.id(), l1);
        model.replacePointLight(l2.id(), l2);

        // Two clips referencing l1 + one clip referencing l2 -> 3 clips, 2 unique linked lights
        LightTimelineClip c1 = new LightTimelineClip("C1", 0f, 1.0f, l1.id());
        LightTimelineClip c2 = new LightTimelineClip("C2", 2f, 8.0f, l1.id());
        LightTimelineClip c3 = new LightTimelineClip("C3", 0f, 5.0f, l2.id());
        c2.setEffect(new LightEffect(LightEffect.Mode.BREATH, 0.5f, 1f, 0));
        lightTrack.addClip(c1);
        lightTrack.addClip(c2);
        track2.addClip(c3);

        List<LightTimelineClip> selection = List.of(c1, c2, c3);
        List<PointLight> linked = LightClipBatchOperations.resolveLinkedLights(model, selection);
        assertEquals(2, linked.size());
        assertEquals(LightSelectionScope.GroupSelectionMode.MULTI_SAME_GROUP,
                LightSelectionScope.resolveGroupSelection(model, linked).mode());

        // ER-01: Batch fade preserves user-requested values (1.5s/0.5s) across all clips without truncating short clips,
        // while D.1 proportional normalization handles sampling cleanly. Single atomic Undo.
        assertTrue(LightClipBatchOperations.applyBatchFadeInternal(model, selection, 1.5f, 0.5f, false));
        assertEquals(1.5f, c1.fadeIn(), 1e-4f);
        assertEquals(1.5f, c2.fadeIn(), 1e-4f);
        assertEquals(1.5f, c3.fadeIn(), 1e-4f);
        assertEquals(0.5f, c1.fadeOut(), 1e-4f);
        assertEquals(1, history.getUndoSize());

        // No-op repeat produces zero Undo
        assertFalse(LightClipBatchOperations.applyBatchFadeInternal(model, selection, 1.5f, 0.5f, false));
        assertEquals(1, history.getUndoSize());

        history.undo();
        assertEquals(0f, c1.fadeIn(), 1e-4f);
        assertEquals(0f, c2.fadeIn(), 1e-4f);
        assertEquals(0f, c3.fadeIn(), 1e-4f);
        history.redo();
        assertEquals(1.5f, c2.fadeIn(), 1e-4f);

        // Batch clear effects clears c2 cleanly with Undo/Redo
        assertTrue(LightClipBatchOperations.clearBatchEffectsInternal(model, selection, false));
        assertEquals(LightEffect.Mode.NONE, c2.effect().mode());
        assertEquals(2, history.getUndoSize());
        history.undo();
        assertEquals(LightEffect.Mode.BREATH, c2.effect().mode());

        // Track lock or exporting blocks batch operations cleanly
        track2.setLocked(true);
        assertTrue(LightClipBatchOperations.isAnyClipLocked(model, selection));
        assertFalse(LightClipBatchOperations.applyBatchFadeInternal(model, selection, 0.2f, 0.2f, false));
        track2.setLocked(false);
        assertFalse(LightClipBatchOperations.applyBatchFadeInternal(model, selection, 0.2f, 0.2f, true));
    }
}
