package com.director.ui.properties.adapters;

import com.director.client.DirectorClient;
import com.director.client.camera.CameraDepthOfField;
import com.director.client.camera.CameraDepthOfFieldLifecycle;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.WholeContainerAnimationConfig;
import com.director.core.animation.WholeContainerCameraShake;
import com.director.core.animation.WholeContainerVoxelDebris;
import com.director.core.animation.effect.BlockParticleBudget;
import com.director.core.animation.effect.EffectInstance;
import com.director.core.animation.effect.EffectType;
import com.director.core.animation.effect.preset.EffectPresetRegistry;
import com.director.core.container.AnimationMode;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.block.WholeContainerEffectCursor;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.CameraTrackSampler;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.util.EffectClipboardManager;
import com.google.gson.Gson;
import net.minecraft.util.math.BlockPos;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-F.R cross-module visual effects integration & regression suite:
 * <ul>
 *   <li>Multi-container per-block + whole-container effect & cursor isolation;</li>
 *   <li>Preview vs offline export {@link BlockParticleBudget} session isolation & auxiliary pass guard;</li>
 *   <li>Camera DoF logarithmic rack-focus + whole-container camera shake non-destructive overlay;</li>
 *   <li>FR-01..FR-04 timing window display/clamping/preservation semantics;</li>
 *   <li>Project A -> B -> A lifecycle cleanup and full JSON persistence round-trip.</li>
 * </ul>
 */
class Phase210FRVisualEffectsIntegrationTest {

    private TimelineModel model;
    private TimelineCommandHistory history;

    @BeforeEach
    void setUp() {
        EffectClipboardManager.clear();
        ClipEffectEditOperations.setExportCheckForTest(() -> false);
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        history = new TimelineCommandHistory();
        history.setModel(model);
        TimelineCommandBridge.bind(history);
    }

    @AfterEach
    void tearDown() {
        ClipEffectEditOperations.setExportCheckForTest(null);
        EffectClipboardManager.clear();
        TimelineClipEditSession.cancelAllPending();
        CameraDepthOfField.close();
        TimelineCommandBridge.bind(null);
        history.setModel(null);
    }

    @Test
    void multiContainerSceneWithDoFCameraAndShakePreservesOpticalParamsAndIsolation() {
        // Container A: per-block build [0, 12s] with 3 concurrent effects
        TimelineTrack containerTrackA = new TimelineTrack("BuildA", TrackType.CONTAINER);
        TimelineClip clipA = new TimelineClip("TowerA", 0f, 12f, 0xFF4A90E2);
        ClipAnimationConfig cfgA = clipA.getAnimationConfigForEditing();
        cfgA.setMode(AnimationMode.FALL_DOWN);
        cfgA.setDuration(0.8f);
        containerTrackA.addClip(clipA);
        model.addTrack(containerTrackA);

        assertTrue(ClipEffectEditOperations.toggleQuickEffect(model, clipA, EffectType.DUST_BURST, true, 0.8f, 0.2f));
        assertTrue(ClipEffectEditOperations.toggleQuickEffect(model, clipA, EffectType.GLOW_PULSE, true, 0.1f, 0.6f));
        assertTrue(ClipEffectEditOperations.toggleQuickEffect(model, clipA, EffectType.MOTION_TRAIL, true, 0.0f, 1.0f));
        assertEquals(3, cfgA.getEffects().size());

        // Container B: whole-container build [12, 27s] with Shockwave + 3D Debris + Camera Shake
        TimelineTrack containerTrackB = new TimelineTrack("BuildB", TrackType.CONTAINER);
        TimelineClip clipB = new TimelineClip("HallB", 12f, 27f, 0xFF4A90E2);
        ClipAnimationConfig cfgB = clipB.getAnimationConfigForEditing();
        cfgB.setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        cfgB.setDuration(2.0f);
        containerTrackB.addClip(clipB);
        model.addTrack(containerTrackB);

        assertTrue(ClipEffectEditOperations.updateWholeContainerEffects(
                model, clipB, WholeContainerAnimationConfig.DustPreset.SHOCKWAVE, true, true));

        // Camera track: Custom clip [0, 40s] with logarithmic DoF rack focus (5 -> 45)
        TimelineTrack camTrack = new TimelineTrack("MainCam", TrackType.CAMERA);
        CustomPathClip camClip = new CustomPathClip("HeroShot", 0f, 40f);
        CameraKeyframe k0 = new CameraKeyframe("K0", 0f);
        k0.setPosition(new Vector3f(0f, 70f, 0f));
        k0.setFov(60f);
        k0.setNearPlane(0.1f);
        k0.setFarPlane(800f);
        k0.setDepthOfFieldEnabled(true);
        k0.setFocusDistance(5.0f);
        k0.setAperture(2.0f);

        CameraKeyframe k1 = new CameraKeyframe("K1", 40f);
        k1.setPosition(new Vector3f(20f, 75f, 10f));
        k1.setFov(60f);
        k1.setNearPlane(0.1f);
        k1.setFarPlane(800f);
        k1.setDepthOfFieldEnabled(true);
        k1.setFocusDistance(45.0f);
        k1.setAperture(8.0f);
        camClip.addKeyframe(k0);
        camClip.addKeyframe(k1);
        camTrack.addCameraPathClip(camClip);
        model.addTrack(camTrack);

        CameraTrackSampler sampler = new CameraTrackSampler();
        // Midpoint t=20s -> logarithmic focus sqrt(5*45)=15.0, aperture sqrt(2*8)=4.0
        CameraSample baseSample = sampler.sampleSnapshot(camTrack, List.of(), 20.0f).orElseThrow();
        assertEquals(15.0f, baseSample.focusDistance(), 1e-3f);
        assertEquals(4.0f, baseSample.aperture(), 1e-3f);

        // Apply WholeContainerCameraShake overlay (even when clip has no bound container, it must be safe & non-destructive)
        CameraSample shaken = WholeContainerCameraShake.apply(model, baseSample, 20.0f);
        assertEquals(baseSample.fov(), shaken.fov(), 1e-5f);
        assertEquals(baseSample.nearPlane(), shaken.nearPlane(), 1e-5f);
        assertEquals(baseSample.farPlane(), shaken.farPlane(), 1e-5f);
        assertEquals(baseSample.depthOfFieldEnabled(), shaken.depthOfFieldEnabled());
        assertEquals(baseSample.focusDistance(), shaken.focusDistance(), 1e-5f);
        assertEquals(baseSample.aperture(), shaken.aperture(), 1e-5f);

        // Keyframes must remain untouched after sampling
        assertEquals(5.0f, k0.getFocusDistance(), 1e-4f);
        assertEquals(45.0f, k1.getFocusDistance(), 1e-4f);

        // Whole-container 3D debris sampling is bounded and deterministic
        List<BlockPos> sampleBlocks = List.of(
                new BlockPos(0, 64, 0), new BlockPos(1, 64, 0), new BlockPos(2, 64, 0),
                new BlockPos(0, 64, 1), new BlockPos(1, 64, 1), new BlockPos(2, 64, 1));
        var debrisA = WholeContainerVoxelDebris.sample(sampleBlocks, cfgB.getWholeContainer(), 42L, 14.0f, 14.2f);
        var debrisB = WholeContainerVoxelDebris.sample(sampleBlocks, cfgB.getWholeContainer(), 42L, 14.0f, 14.2f);
        assertFalse(debrisA.isEmpty(), "Enabled 3D debris inside active window must produce shards");
        assertEquals(debrisA.size(), debrisB.size());
        assertTrue(debrisA.size() <= WholeContainerVoxelDebris.MAX_SHARDS);
    }

    @Test
    void exportBudgetSessionAndCursorPreventDuplicateTriggersAndLeakage() {
        // 1. Export budget isolation: simulation time drives 50ms windows, auxiliary pass consumes 0
        long session = BlockParticleBudget.beginExportSession();
        try {
            assertTrue(BlockParticleBudget.isExportSessionActive());
            BlockParticleBudget.setExportFrame(1.00f, true);
            // Auxiliary pass must NOT consume budget
            assertEquals(BlockParticleBudget.simulationWindow(1.00f), BlockParticleBudget.simulationWindow(1.04f));
            assertNotEquals(BlockParticleBudget.simulationWindow(1.00f), BlockParticleBudget.simulationWindow(1.06f));
        } finally {
            BlockParticleBudget.endExportSession(session);
        }
        assertFalse(BlockParticleBudget.isExportSessionActive());

        // 2. WholeContainerEffectCursor: forward fires once, pause/scrub/backward never replays
        WholeContainerEffectCursor cursor = new WholeContainerEffectCursor();
        cursor.beginFrame(0.0f, true, false);
        assertFalse(cursor.crosses(0.0f), "Initial anchor frame has not advanced yet");

        cursor.beginFrame(0.5f, true, false);
        assertTrue(cursor.crosses(0.0f), "First advancing interval [0.0, 0.5] fires start-of-playback event at t=0");
        assertTrue(cursor.crosses(0.4f), "Forward interval (0.0, 0.5] fires event at 0.4s");

        cursor.beginFrame(1.0f, true, false);
        assertFalse(cursor.crosses(0.0f), "Already passed event must not re-fire");
        assertFalse(cursor.crosses(0.4f), "Already passed event must not re-fire");

        // Same-time paused redraw must NOT re-fire
        cursor.beginFrame(1.0f, false, false);
        assertFalse(cursor.crosses(1.0f));

        // Backward scrub triggers clear and never fires events
        cursor.beginFrame(0.2f, false, true);
        assertTrue(cursor.shouldClearEffects(true));
        assertFalse(cursor.crosses(0.4f));
    }

    @Test
    void timingDisplayClampsOverflowPreservesPrecisionAndMaintainsInstantData() throws Exception {
        TimelineTrack track = new TimelineTrack("Containers", TrackType.CONTAINER);
        TimelineClip clip = new TimelineClip("House", 0f, 5f, 0xFF4A90E2);
        track.addClip(clip);
        model.addTrack(track);

        ClipAnimationConfig cfg = clip.getAnimationConfigForEditing();
        EffectInstance inst = new EffectInstance(EffectType.DUST_BURST);
        inst.setStartOffset(0.8f);
        inst.setDuration(0.5f); // start + dur = 1.3 > 1.0 -> runtime clamps endNorm to 1.0
        cfg.addEffect(inst);
        UUID idBefore = inst.getId();

        // FR-03: seconds mode clamps end time to animLen (1.00s, NOT 1.30s)
        cfg.setMode(AnimationMode.FALL_DOWN);
        cfg.setDuration(1.0f);
        assertEquals("0.80-1.00s", TimelineClipPropertyUi.formatEffectTimingSummary(inst, 1.0f));

        // FR-02: short window (< 0.1s) uses 3-decimal precision matching slider format
        cfg.setDuration(0.05f);
        float shortWin = TimelineClipPropertyUi.resolveEffectWindowSeconds(cfg, clip.getLength());
        assertEquals(0.05f, shortWin, 1e-5f);
        assertEquals("0.040-0.050s", TimelineClipPropertyUi.formatEffectTimingSummary(inst, shortWin));

        // FR-04: switching to INSTANT and back preserves normalized startOffset, duration, and UUID
        long revBefore = model.getEditRevision();
        cfg.setMode(AnimationMode.INSTANT);
        assertEquals(0f, TimelineClipPropertyUi.resolveEffectWindowSeconds(cfg, clip.getLength()), 1e-6f);
        assertEquals("80%-100%", TimelineClipPropertyUi.formatEffectTimingSummary(inst, 0f));
        cfg.setMode(AnimationMode.FALL_DOWN);
        assertEquals(0.8f, inst.getStartOffset(), 1e-5f);
        assertEquals(0.5f, inst.getDuration(), 1e-5f);
        assertEquals(idBefore, inst.getId());
        assertEquals(revBefore, model.getEditRevision());

        // FR-01: percent-mode i18n keys exist in both EN and ZH
        String enUs = Files.readString(Path.of("src/main/resources/assets/director/lang/en_us.json"), StandardCharsets.UTF_8);
        String zhCn = Files.readString(Path.of("src/main/resources/assets/director/lang/zh_cn.json"), StandardCharsets.UTF_8);
        for (String key : List.of(
                "gui.director.properties.clip_ui.effects.start_percent",
                "gui.director.properties.clip_ui.effects.start_percent_tooltip",
                "gui.director.properties.clip_ui.effects.duration_percent",
                "gui.director.properties.clip_ui.effects.duration_percent_tooltip")) {
            assertTrue(enUs.contains("\"" + key + "\""), "Missing EN key: " + key);
            assertTrue(zhCn.contains("\"" + key + "\""), "Missing ZH key: " + key);
        }
    }

    @Test
    void projectSwitchRoundTripAndDisconnectCleanRuntimeStateWithoutCorruptingData() {
        TimelineTrack track = new TimelineTrack("Containers", TrackType.CONTAINER);
        TimelineClip clip = new TimelineClip("Castle", 0f, 10f, 0xFF4A90E2);
        track.addClip(clip);
        model.addTrack(track);

        assertTrue(ClipEffectEditOperations.applyPreset(model, clip, EffectPresetRegistry.getPresets().getFirst()));
        assertTrue(ClipEffectEditOperations.updateWholeContainerEffects(
                model, clip, WholeContainerAnimationConfig.DustPreset.COLOSSAL_IMPACT, true, true));

        // Copy effect to clipboard before switching projects
        EffectClipboardManager.setCopiedEffect(clip.getAnimationConfigForEditing().getEffects().getFirst());
        assertTrue(EffectClipboardManager.hasCopiedEffect());

        // Save Project A DTO
        Gson gson = new Gson();
        String projectAJson = gson.toJson(TimelineModelPersistence.toDTO(model, model.getViewportState()));

        // Switch to empty Project B -> clipboard & history cleared
        model.resetInMemoryToDefaults();
        assertFalse(EffectClipboardManager.hasCopiedEffect());
        assertEquals(0, history.getUndoSize());

        // Reload Project A -> all block effects & whole-container effects intact
        TimelineModelPersistence.fromDTO(
                gson.fromJson(projectAJson, TimelineModelPersistence.TimelineDTO.class),
                model, model.getViewportState());
        TimelineClip restored = model.getAllTracks().stream()
                .filter(t -> t.getType() == TrackType.CONTAINER).findFirst().orElseThrow()
                .getClips().getFirst();
        assertFalse(restored.getAnimationConfigForEditing().getEffects().isEmpty());
        assertEquals(WholeContainerAnimationConfig.DustPreset.COLOSSAL_IMPACT,
                restored.getAnimationConfigForEditing().getWholeContainer().getDustPreset());
        assertTrue(restored.getAnimationConfigForEditing().getWholeContainer().isDebris3dEnabled());
        assertTrue(restored.getAnimationConfigForEditing().getWholeContainer().isCameraShakeEnabled());

        // DoF lifecycle & disconnect cleanup
        CameraDepthOfFieldLifecycle lc = new CameraDepthOfFieldLifecycle();
        lc.onCreated(1920, 1080);
        lc.onReleased();
        assertFalse(lc.isAllocated());
        EffectClipboardManager.setCopiedEffect(restored.getAnimationConfigForEditing().getEffects().getFirst());
        DirectorClient.cleanupSessionOnDisconnect();
        assertFalse(EffectClipboardManager.hasCopiedEffect());
    }
}
