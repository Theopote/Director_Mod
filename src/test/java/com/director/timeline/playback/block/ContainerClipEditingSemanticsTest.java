package com.director.timeline.playback.block;

import com.director.core.DirectorServices;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.effect.EffectInstance;
import com.director.core.animation.effect.EffectType;
import com.director.core.container.AnimationMode;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioTimelineClip;
import com.director.ui.timeline.commands.*;
import com.director.ui.timeline.state.ClipboardManager;
import com.director.ui.timeline.state.ContainerClipPropertiesSnapshot;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.5.3-B.2-C production-path regression suite for:
 * - DIR-053-01: Auto-fade previous clips
 * - DIR-053-02: Container clip property copy/paste & unique binding protection
 * - DIR-053-03: Track locked vs visible decoupling
 */
class ContainerClipEditingSemanticsTest {

    private final List<Container> createdContainers = new ArrayList<>();

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @AfterEach
    void cleanup() {
        ClipboardManager.getInstance().clear();
        ClipboardManager.getInstance().clearContainerClipProperties();
        TimelineClipBlockController.getInstance().setCameraViewOverrideForTesting(null);
        TimelineClipBlockController.getInstance().setTimelineModel(null);
        ContainerManager mgr = DirectorServices.get().containers();
        for (Container c : createdContainers) {
            try {
                mgr.removeContainer(c);
            } catch (Exception ignored) {
            }
        }
        createdContainers.clear();
    }

    private Container newRegisteredContainer(String name, ContainerType type, BlockPos... blocks) {
        Container c = new Container(name, type);
        c.addBlocks(Arrays.asList(blocks));
        DirectorServices.get().containers().addContainer(c);
        createdContainers.add(c);
        return c;
    }

    // =========================================================================
    // DIR-053-01: Auto-fade previous clips
    // =========================================================================

    @Test
    void dir053_01_autoFadeFadesPreviousCompletedContainersWithoutMandatoryOcclusionAndRestoresAfterEnd() {
        Container c1 = newRegisteredContainer("foundation", ContainerType.GENERAL, new BlockPos(0, 64, 0));
        Container c2 = newRegisteredContainer("walls", ContainerType.GENERAL, new BlockPos(50, 64, 50));

        TimelineModel model = new TimelineModel(new TimelineViewportState());
        TimelineTrack track = new TimelineTrack("Container Track", TrackType.CONTAINER);
        model.addTrack(track);

        TimelineClip clip1 = new TimelineClip("foundation", 0f, 2f, 0xFF44AAFF);
        clip1.bindToContainer(c1.getId(), c1.getName());
        clip1.getAnimationConfigForEditing().setOcclusionTransparencyEnabled(false); // must NOT block normal auto-fade

        TimelineClip clip2 = new TimelineClip("walls", 2f, 5f, 0xFF88CC44);
        clip2.bindToContainer(c2.getId(), c2.getName());
        clip2.setAutoFadePreviousClips(true);
        clip2.setAutoFadeOpacity(0.25f);
        clip2.setAutoFadeOnlyOccluding(false);

        track.addClip(clip1);
        track.addClip(clip2);

        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.setTimelineModel(model);

        Map<UUID, Set<BlockPos>> visible = new LinkedHashMap<>();
        visible.put(c1.getId(), Set.of(new BlockPos(0, 64, 0)));
        visible.put(c2.getId(), Set.of(new BlockPos(50, 64, 50)));
        Map<UUID, TimelineClip> clipMap = Map.of(c1.getId(), clip1, c2.getId(), clip2);

        // Inside clip2 [2, 5] -> c1 fades to 0.25, c2 stays 1.0 (never fades itself)
        Map<UUID, Float> opacityIn = new LinkedHashMap<>(Map.of(c1.getId(), 1.0f, c2.getId(), 1.0f));
        Set<UUID> occludedIn = new HashSet<>();
        controller.applyOcclusionOverrides(3.0f, visible, opacityIn, occludedIn, clipMap, new HashSet<>());
        assertEquals(0.25f, opacityIn.get(c1.getId()), 1e-4f, "c1 must fade even when non-occluding and occlusionTransparencyEnabled=false");
        assertEquals(1.0f, opacityIn.get(c2.getId()), 1e-4f, "active clip must never fade its own container");
        assertTrue(occludedIn.contains(c1.getId()));

        // Change opacity while paused -> immediate different result + preview resync wakes controller
        clip2.setAutoFadeOpacity(0.65f);
        controller.requestPreviewResync();
        assertTrue(controller.needsClipBlockUpdate(model), "paused parameter edit must wake preview controller");
        Map<UUID, Float> opacityUpdated = new LinkedHashMap<>(Map.of(c1.getId(), 1.0f, c2.getId(), 1.0f));
        controller.applyOcclusionOverrides(3.0f, visible, opacityUpdated, new HashSet<>(), clipMap, new HashSet<>());
        assertEquals(0.65f, opacityUpdated.get(c1.getId()), 1e-4f);

        // After clip2 ends (t=5.5) -> c1 restores to 1.0
        Map<UUID, Float> opacityAfter = new LinkedHashMap<>(Map.of(c1.getId(), 1.0f, c2.getId(), 1.0f));
        controller.applyOcclusionOverrides(5.5f, visible, opacityAfter, new HashSet<>(), clipMap, new HashSet<>());
        assertEquals(1.0f, opacityAfter.get(c1.getId()), 1e-4f, "after active clip ends, previous container must restore to 1.0");

        // Seek back to t=3.0 -> fades again; disable autoFade -> immediately restores to 1.0
        clip2.setAutoFadePreviousClips(false);
        Map<UUID, Float> opacityDisabled = new LinkedHashMap<>(Map.of(c1.getId(), 1.0f, c2.getId(), 1.0f));
        controller.applyOcclusionOverrides(3.0f, visible, opacityDisabled, new HashSet<>(), clipMap, new HashSet<>());
        assertEquals(1.0f, opacityDisabled.get(c1.getId()), 1e-4f);
    }

    @Test
    void dir053_01_multipleTriggersUseDeterministicMinimumAndNeverRaiseLowerOpacityOrRevealHidden() {
        Container c1 = newRegisteredContainer("base", ContainerType.GENERAL, new BlockPos(0, 64, 0));
        Container cHidden = newRegisteredContainer("hidden_prev", ContainerType.GENERAL, new BlockPos(2, 64, 0));
        Container c2 = newRegisteredContainer("mid_a", ContainerType.GENERAL, new BlockPos(10, 64, 0));
        Container c3 = newRegisteredContainer("mid_b", ContainerType.GENERAL, new BlockPos(20, 64, 0));

        TimelineModel model = new TimelineModel(new TimelineViewportState());
        TimelineTrack track = new TimelineTrack("Track 1", TrackType.CONTAINER);
        model.addTrack(track);

        TimelineClip clip1 = new TimelineClip("base", 0f, 1f, 0);
        clip1.bindToContainer(c1.getId(), c1.getName());
        TimelineClip clipHidden = new TimelineClip("hidden_prev", 0f, 1f, 0);
        clipHidden.bindToContainer(cHidden.getId(), cHidden.getName());

        TimelineClip clip2 = new TimelineClip("mid_a", 2f, 6f, 0);
        clip2.bindToContainer(c2.getId(), c2.getName());
        clip2.setAutoFadePreviousClips(true);
        clip2.setAutoFadeOnlyOccluding(false);
        clip2.setAutoFadeOpacity(0.60f);

        TimelineClip clip3 = new TimelineClip("mid_b", 3f, 6f, 0);
        clip3.bindToContainer(c3.getId(), c3.getName());
        clip3.setAutoFadePreviousClips(true);
        clip3.setAutoFadeOnlyOccluding(false);
        clip3.setAutoFadeOpacity(0.20f);

        track.addClip(clip1);
        track.addClip(clipHidden);
        track.addClip(clip2);
        track.addClip(clip3);

        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.setTimelineModel(model);

        Map<UUID, Set<BlockPos>> visible = new LinkedHashMap<>();
        visible.put(c1.getId(), Set.of(new BlockPos(0, 64, 0)));
        visible.put(cHidden.getId(), Set.of()); // invisible!
        visible.put(c2.getId(), Set.of(new BlockPos(10, 64, 0)));
        visible.put(c3.getId(), Set.of(new BlockPos(20, 64, 0)));
        Map<UUID, TimelineClip> clipMap = Map.of(
                c1.getId(), clip1, cHidden.getId(), clipHidden, c2.getId(), clip2, c3.getId(), clip3);

        // Both clip2 (0.60) and clip3 (0.20) active at t=4.0 -> c1 must get min(0.60, 0.20) = 0.20
        Map<UUID, Float> opacity = new LinkedHashMap<>(Map.of(
                c1.getId(), 1.0f, cHidden.getId(), 0.0f, c2.getId(), 1.0f, c3.getId(), 1.0f));
        Set<UUID> occluded = new HashSet<>();
        controller.applyOcclusionOverrides(4.0f, visible, opacity, occluded, clipMap, new HashSet<>());
        assertEquals(0.20f, opacity.get(c1.getId()), 1e-4f, "multiple active clips must compose by minimum opacity");
        assertEquals(0.0f, opacity.get(cHidden.getId()), 1e-4f, "auto-fade must never reveal an invisible container");
        assertFalse(occluded.contains(cHidden.getId()));

        // Auto-fade must never raise an already lower base opacity (e.g. 0.10 < 0.20)
        Map<UUID, Float> lowerBase = new LinkedHashMap<>(Map.of(
                c1.getId(), 0.10f, cHidden.getId(), 0.0f, c2.getId(), 1.0f, c3.getId(), 1.0f));
        controller.applyOcclusionOverrides(4.0f, visible, lowerBase, new HashSet<>(), clipMap, new HashSet<>());
        assertEquals(0.10f, lowerBase.get(c1.getId()), 1e-4f, "auto-fade must never raise a lower opacity");

        // staticTimeBucket distinguishes in-clip after completion (3) vs after clip end (4)
        clip2.getAnimationConfigForEditing().setMode(AnimationMode.FADE_IN);
        clip2.getAnimationConfigForEditing().setDuration(1.0f);
        clip2.getAnimationConfigForEditing().getSequenceParameters().setConcurrencyMode(
                com.director.core.animation.sequence.ConcurrencyMode.ALL_AT_ONCE);
        assertEquals(3, TimelineClipBlockController.staticTimeBucket(clip2, 5.5f, true, c2));
        assertEquals(4, TimelineClipBlockController.staticTimeBucket(clip2, 6.5f, true, c2));
    }

    // =========================================================================
    // DIR-053-02: Container clip property copy & paste
    // =========================================================================

    @Test
    void dir053_02_containerDuplicateRejectedAndPropertyCopyPasteIsDeepCopiedWithUndoRedo() {
        Container cA = newRegisteredContainer("build_a", ContainerType.GENERAL, new BlockPos(0, 64, 0));
        Container cB = newRegisteredContainer("build_b", ContainerType.GENERAL, new BlockPos(10, 64, 0));
        Container cDemo = newRegisteredContainer("demo_c", ContainerType.DEMOLITION, new BlockPos(20, 64, 0));

        TimelineModel model = new TimelineModel(new TimelineViewportState());
        TimelineTrack track = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(track);

        TimelineClip clipA = new TimelineClip("build_a", 0f, 3f, 0xFF112233);
        clipA.bindToContainer(cA.getId(), cA.getName());
        ClipAnimationConfig cfgA = clipA.getAnimationConfigForEditing();
        cfgA.setMode(AnimationMode.FADE_IN);
        cfgA.setEasing("EASE_OUT_BOUNCE");
        cfgA.setParam("height", 12.0f);
        cfgA.getEffects().add(new EffectInstance(EffectType.values()[0]));
        clipA.setAutoFadePreviousClips(true);
        clipA.setAutoFadeOpacity(0.28f);
        clipA.setAutoFadeOnlyOccluding(true);
        clipA.setPostAnimationFadeEnabled(true);
        clipA.setPostAnimationFadeStart(0.5f);
        clipA.setPostAnimationFadeEnd(2.5f);

        TimelineClip clipB = new TimelineClip("build_b", 5f, 9f, 0xFF445566);
        clipB.bindToContainer(cB.getId(), cB.getName());
        clipB.getAnimationConfigForEditing().setMode(AnimationMode.INSTANT);
        clipB.setAutoFadePreviousClips(false);
        clipB.setAutoFadeOpacity(0.80f);

        TimelineClip clipDemo = new TimelineClip("demo_c", 10f, 12f, 0xFF778899);
        clipDemo.bindToContainer(cDemo.getId(), cDemo.getName());
        clipDemo.getAnimationConfigForEditing().setPhase(ClipAnimationConfig.AnimationPhase.EXIT);

        track.addClip(clipA);
        track.addClip(clipB);
        track.addClip(clipDemo);

        // 1. Direct container clip duplication must still be rejected
        DuplicateClipCommand dupCmd = new DuplicateClipCommand(model, track, clipA);
        assertEquals(TimelineCommand.Result.REJECTED, dupCmd.executeResult());
        assertEquals(3, track.getClips().size());

        // 2. Copy properties via ClipboardManager (Ctrl+C route)
        ClipboardManager clipboard = ClipboardManager.getInstance();
        clipboard.copy(clipA, model);
        assertTrue(clipboard.hasContainerClipProperties());
        assertFalse(clipboard.hasClip(), "copying container clip must not populate clip-duplication clipboard");

        // 3. Paste onto clipB via PasteClipPropertiesCommand with TimelineCommandHistory
        TimelineCommandHistory history = new TimelineCommandHistory();
        PasteClipPropertiesCommand pasteCmd = new PasteClipPropertiesCommand(
                model, track, clipB, clipboard.getContainerClipProperties());
        history.executeCommand(pasteCmd);
        assertTrue(pasteCmd.canUndo(), "paste command must apply and support undo");

        // Verify whitelisted fields copied
        assertEquals(AnimationMode.FADE_IN, clipB.getAnimationConfigForEditing().getMode());
        assertEquals("EASE_OUT_BOUNCE", clipB.getAnimationConfigForEditing().getEasing());
        assertEquals(12.0f, clipB.getAnimationConfigForEditing().getParams().get("height"));
        assertEquals(1, clipB.getAnimationConfigForEditing().getEffects().size());
        assertTrue(clipB.isAutoFadePreviousClips());
        assertEquals(0.28f, clipB.getAutoFadeOpacity(), 1e-4f);
        assertTrue(clipB.isAutoFadeOnlyOccluding());
        assertTrue(clipB.isPostAnimationFadeEnabled());

        // Verify excluded fields preserved (binding, time, track, label, clip count)
        assertEquals(cB.getId(), clipB.getBoundContainerId());
        assertEquals("build_b", clipB.getBoundContainerName());
        assertEquals(5f, clipB.getStartTime(), 1e-4f);
        assertEquals(9f, clipB.getEndTime(), 1e-4f);
        assertEquals(3, track.getClips().size());

        // 4. Deep-copy isolation: mutating clipB must NOT mutate clipA
        clipB.getAnimationConfigForEditing().setParam("height", 99.0f);
        clipB.getAnimationConfigForEditing().getEffects().clear();
        assertEquals(12.0f, clipA.getAnimationConfigForEditing().getParams().get("height"),
                "mutating pasted clip params must not mutate source clip");
        assertEquals(1, clipA.getAnimationConfigForEditing().getEffects().size(),
                "mutating pasted clip effects must not mutate source clip");

        // 5. Undo & Redo
        history.undo();
        assertEquals(AnimationMode.INSTANT, clipB.getAnimationConfigForEditing().getMode());
        assertFalse(clipB.isAutoFadePreviousClips());
        assertEquals(0.80f, clipB.getAutoFadeOpacity(), 1e-4f);

        history.redo();
        assertEquals(AnimationMode.FADE_IN, clipB.getAnimationConfigForEditing().getMode());
        assertEquals(0.28f, clipB.getAutoFadeOpacity(), 1e-4f);

        // 6. Incompatible container type (ENTER -> DEMOLITION EXIT) rejected cleanly
        PasteClipPropertiesCommand incompatible = new PasteClipPropertiesCommand(
                model, track, clipDemo, clipboard.getContainerClipProperties());
        assertEquals(TimelineCommand.Result.REJECTED, incompatible.executeResult());
        assertNotNull(incompatible.getRejectionReason());
        assertEquals(ClipAnimationConfig.AnimationPhase.EXIT, clipDemo.getAnimationConfigForEditing().getPhase());

        // 7. Non-container clip duplication (AudioTimelineClip) still works with no regression
        TimelineTrack audioTrack = new TimelineTrack("Audio", TrackType.AUDIO);
        model.addTrack(audioTrack);
        AudioTimelineClip audioClip = new AudioTimelineClip("sfx", 0f, 1f, 0xFF00FF00);
        audioTrack.addClip(audioClip);
        DuplicateClipCommand audioDup = new DuplicateClipCommand(model, audioTrack, audioClip);
        assertEquals(TimelineCommand.Result.APPLIED, audioDup.executeResult());
        assertEquals(2, audioTrack.getClips().size());
    }

    // =========================================================================
    // DIR-053-03: Track locked vs visible decoupling
    // =========================================================================

    @Test
    void dir053_03_lockedAndVisibleMatrixDecoupledInPlaybackAndEditCommands() {
        Container c1 = newRegisteredContainer("c1", ContainerType.GENERAL, new BlockPos(0, 64, 0));
        Container c2 = newRegisteredContainer("c2", ContainerType.GENERAL, new BlockPos(5, 64, 0));

        TimelineModel model = new TimelineModel(new TimelineViewportState());
        TimelineTrack track = new TimelineTrack("Main Track", TrackType.CONTAINER);
        model.addTrack(track);

        TimelineClip clip1 = new TimelineClip("c1", 0f, 2f, 0);
        clip1.bindToContainer(c1.getId(), c1.getName());
        TimelineClip clip2 = new TimelineClip("c2", 2f, 4f, 0);
        clip2.bindToContainer(c2.getId(), c2.getName());
        clip2.setAutoFadePreviousClips(true);
        clip2.setAutoFadeOnlyOccluding(false);
        clip2.setAutoFadeOpacity(0.30f);

        track.addClip(clip1);
        track.addClip(clip2);

        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.setTimelineModel(model);

        Map<UUID, Set<BlockPos>> visible = Map.of(
                c1.getId(), Set.of(new BlockPos(0, 64, 0)),
                c2.getId(), Set.of(new BlockPos(5, 64, 0)));
        Map<UUID, TimelineClip> clipMap = Map.of(c1.getId(), clip1, c2.getId(), clip2);

        // ToggleTrackLockCommand and SetTrackVisibleCommand are completely independent
        new ToggleTrackLockCommand(model, track).executeResult();
        assertTrue(track.isLocked());
        assertTrue(track.isVisible(), "locking track must not change visibility");

        // Matrix (locked=true, visible=true): auto-fade & playback STILL WORK!
        Map<UUID, Float> opacityLockedVisible = new LinkedHashMap<>(Map.of(c1.getId(), 1.0f, c2.getId(), 1.0f));
        controller.applyOcclusionOverrides(3.0f, visible, opacityLockedVisible, new HashSet<>(), clipMap, new HashSet<>());
        assertEquals(0.30f, opacityLockedVisible.get(c1.getId()), 1e-4f,
                "locked + visible track must still play auto-fade normally");

        // Matrix (locked=true, visible=false): hidden disables auto-fade & visibility
        new SetTrackVisibleCommand(model, track, false).executeResult();
        assertTrue(track.isLocked(), "hiding track must not unlock it");
        assertFalse(track.isVisible());
        Map<UUID, Float> opacityLockedHidden = new LinkedHashMap<>(Map.of(c1.getId(), 1.0f, c2.getId(), 1.0f));
        controller.applyOcclusionOverrides(3.0f, visible, opacityLockedHidden, new HashSet<>(), clipMap, new HashSet<>());
        assertEquals(1.0f, opacityLockedHidden.get(c1.getId()), 1e-4f,
                "hidden track must not apply auto-fade");

        // Locked track rejects ALL edit commands
        assertEquals(TimelineCommand.Result.REJECTED,
                new MoveClipCommand(model, clip1, track, track, 0f, 2f, 1f, 3f).executeResult());
        assertEquals(TimelineCommand.Result.REJECTED,
                new ResizeClipCommand(model, clip1, 0f, 2f, 0f, 2.5f).executeResult());
        assertEquals(TimelineCommand.Result.REJECTED,
                new SetClipLengthCommand(model, clip1, 5.0f).executeResult());
        assertEquals(TimelineCommand.Result.REJECTED,
                new RenameClipCommand(model, clip1, "renamed").executeResult());
        assertEquals(TimelineCommand.Result.REJECTED,
                new BindClipToContainerCommand(model, clip1, null, null).executeResult());
        assertEquals(TimelineCommand.Result.REJECTED,
                new DeleteTrackCommand(model, track, model.getTracks()).executeResult());
        assertEquals(TimelineCommand.Result.REJECTED,
                new PasteClipPropertiesCommand(model, track, clip2,
                        ContainerClipPropertiesSnapshot.capture(clip1)).executeResult());

        // Verify nothing was mutated by rejected commands
        assertEquals(0f, clip1.getStartTime(), 1e-4f);
        assertEquals(2f, clip1.getEndTime(), 1e-4f);
        assertEquals("c1", clip1.getLabel());
        assertEquals(c1.getId(), clip1.getBoundContainerId());
        assertTrue(model.getAllTracks().contains(track));

        // Unlock + show -> editing succeeds again
        new ToggleTrackLockCommand(model, track).executeResult();
        new SetTrackVisibleCommand(model, track, true).executeResult();
        assertFalse(track.isLocked());
        assertTrue(track.isVisible());
        assertEquals(TimelineCommand.Result.APPLIED,
                new SetClipLengthCommand(model, clip1, 1.5f).executeResult());
        assertEquals(1.5f, clip1.getLength(), 1e-4f);
    }

    @Test
    void cameraLineOfSightOcclusionFadesForegroundAcrossTracksAndRestoresWhenCameraMoves() {
        // Front wall at z=10 (x in [-4, 4], y in [64, 68]), back building at z=22 (x in [-2, 2], y in [64, 67])
        // Zero 3D AABB overlap!
        Container frontWall = newRegisteredContainer("front_wall", ContainerType.GENERAL,
                new BlockPos(-4, 64, 10), new BlockPos(4, 68, 10));
        Container backBuilding = newRegisteredContainer("back_building", ContainerType.GENERAL,
                new BlockPos(-2, 64, 22), new BlockPos(2, 67, 22));

        TimelineModel model = new TimelineModel(new TimelineViewportState());
        TimelineTrack track1 = new TimelineTrack("Track 1 - Front", TrackType.CONTAINER);
        TimelineTrack track2 = new TimelineTrack("Track 2 - Back", TrackType.CONTAINER);
        model.addTrack(track1);
        model.addTrack(track2);

        TimelineClip frontClip = new TimelineClip("front", 0f, 2f, 0);
        frontClip.bindToContainer(frontWall.getId(), frontWall.getName());
        TimelineClip backClip = new TimelineClip("back", 2f, 6f, 0);
        backClip.bindToContainer(backBuilding.getId(), backBuilding.getName());
        assertFalse(backClip.isAutoFadePreviousClips(), "autoFadePreviousClips should default to false");
        assertTrue(backClip.isAutoFadeOnlyOccluding(), "new clips should default to camera-occlusion mode");
        backClip.setAutoFadePreviousClips(true);
        backClip.setAutoFadeOpacity(0.30f);

        track1.addClip(frontClip);
        track2.addClip(backClip);

        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.setTimelineModel(model);
        model.setCurrentTime(3.0f);

        Map<UUID, Set<BlockPos>> visible = Map.of(
                frontWall.getId(), Set.of(new BlockPos(0, 65, 10)),
                backBuilding.getId(), Set.of(new BlockPos(0, 65, 22)));
        Map<UUID, TimelineClip> clipMap = Map.of(
                frontWall.getId(), frontClip,
                backBuilding.getId(), backClip);

        // 1) Camera in front looking +Z: frontWall blocks view of backBuilding -> fades across tracks!
        controller.setCameraViewOverrideForTesting(
                BlockOcclusionResolver.CameraView.fromPolar(0.5, 66.0, 0.0, 0f, 0f, 70.0, 16.0 / 9.0));
        Map<UUID, Float> opacityBlocked = new LinkedHashMap<>(Map.of(frontWall.getId(), 1.0f, backBuilding.getId(), 1.0f));
        Set<UUID> occluded = new HashSet<>();
        controller.applyOcclusionOverrides(3.0f, visible, opacityBlocked, occluded, clipMap, new HashSet<>());
        assertEquals(0.30f, opacityBlocked.get(frontWall.getId()), 1e-4f,
                "foreground container on Track 1 must fade when blocking camera view of Track 2");
        assertEquals(1.0f, opacityBlocked.get(backBuilding.getId()), 1e-4f);
        assertTrue(occluded.contains(frontWall.getId()));

        // 2) Camera orbits to side looking -X: frontWall no longer blocks backBuilding -> wakes update & restores 1.0
        controller.setCameraViewOverrideForTesting(
                BlockOcclusionResolver.CameraView.fromPolar(25.0, 66.0, 16.0, 90f, 0f, 70.0, 16.0 / 9.0));
        assertTrue(controller.needsClipBlockUpdate(model), "camera movement must wake occlusion re-evaluation");
        Map<UUID, Float> opacitySide = new LinkedHashMap<>(Map.of(frontWall.getId(), 1.0f, backBuilding.getId(), 1.0f));
        controller.applyOcclusionOverrides(3.0f, visible, opacitySide, new HashSet<>(), clipMap, new HashSet<>());
        assertEquals(1.0f, opacitySide.get(frontWall.getId()), 1e-4f,
                "foreground container must restore to opaque when camera moves to side");

        // 3) Camera behind backBuilding looking -Z: backBuilding is closer than frontWall -> frontWall stays opaque
        controller.setCameraViewOverrideForTesting(
                BlockOcclusionResolver.CameraView.fromPolar(0.5, 66.0, 35.0, 180f, 0f, 70.0, 16.0 / 9.0));
        Map<UUID, Float> opacityBehind = new LinkedHashMap<>(Map.of(frontWall.getId(), 1.0f, backBuilding.getId(), 1.0f));
        controller.applyOcclusionOverrides(3.0f, visible, opacityBehind, new HashSet<>(), clipMap, new HashSet<>());
        assertEquals(1.0f, opacityBehind.get(frontWall.getId()), 1e-4f,
                "container behind target relative to camera must not fade");

        // 4) Opt-out on frontClip (occlusionTransparencyEnabled = false) protects frontWall from fading
        frontClip.getAnimationConfigForEditing().setOcclusionTransparencyEnabled(false);
        controller.setCameraViewOverrideForTesting(
                BlockOcclusionResolver.CameraView.fromPolar(0.5, 66.0, 0.0, 0f, 0f, 70.0, 16.0 / 9.0));
        Map<UUID, Float> opacityProtected = new LinkedHashMap<>(Map.of(frontWall.getId(), 1.0f, backBuilding.getId(), 1.0f));
        controller.applyOcclusionOverrides(3.0f, visible, opacityProtected, new HashSet<>(), clipMap, new HashSet<>());
        assertEquals(1.0f, opacityProtected.get(frontWall.getId()), 1e-4f,
                "disabling occlusionTransparencyEnabled on foreground clip must keep it opaque");
    }
}
