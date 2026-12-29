package com.director.lighting;

import com.director.timeline.model.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.lighting.PointLightParameterEditing;
import com.director.ui.timeline.commands.*;
import com.google.gson.Gson;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-D.1 — Lighting Animation Core Fixes & Editing Consistency Regression Suite.
 * Covers D-01..D-07, P-01, P-02, spotlight cone/softness animation, persistence compatibility,
 * and actor/camera attachment regression.
 */
class Phase210D1LightingAnimationTest {

    private TimelineCommandHistory history;

    @BeforeEach
    void setUp() {
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
    }

    @AfterEach
    void tearDown() {
        PointLightParameterEditing.cancelAll();
        PointLightRuntime.clear();
        TimelineCommandBridge.bind(null);
    }

    private static TimelineModel newModel(float duration) {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(duration);
        return model;
    }

    // 1 & 2. Adjacent clip boundaries, overlapping clip ownership, and end-keyframe editing/sampling (D-01)
    @Test
    void d01_adjacentClipsHalfOpenPlaybackVsEndKeyframeEditing() {
        TimelineModel model = newModel(20f);
        PointLight base = PointLight.create(0, 64, 0);
        model.replacePointLight(base.id(), base);

        TimelineTrack track = new TimelineTrack("L", TrackType.LIGHT);
        LightTimelineClip clipA = new LightTimelineClip("A", 0f, 10f, base.id());
        LightKeyframe aStart = new LightKeyframe(0f, base.settings(2f, 8f, 1f, true));
        LightKeyframe aEnd = new LightKeyframe(10f, base.settings(10f, 8f, 1f, true));
        clipA.addKeyframe(aStart);
        clipA.addKeyframe(aEnd);

        LightTimelineClip clipB = new LightTimelineClip("B", 10f, 20f, base.id());
        LightKeyframe bStart = new LightKeyframe(10f, base.settings(14f, 8f, 1f, true));
        clipB.addKeyframe(bStart);

        track.addClip(clipA);
        track.addClip(clipB);
        model.addTrack(track);

        // Playback at t = 10s belongs exclusively to B (half-open [start, end))
        var sampledAt10 = LightTimelineSampler.sample(model, 10f);
        assertEquals(1, sampledAt10.size());
        assertEquals(14f, sampledAt10.getFirst().brightness(), 1e-4f);

        // Explicitly selecting A's end keyframe at t = 10s keeps it editable without mutating playback ownership
        model.setPlaying(false);
        assertTrue(LightEditContext.isPinnedToSelectedKeyframe(model, base.id(), aEnd, 10f));
        PointLight editPose = LightEditContext.resolveEffectiveLight(model, base.id(), aEnd, 10f);
        assertEquals(10f, editPose.brightness(), 1e-4f);
        // Playback output is unaffected by selecting aEnd
        assertEquals(14f, LightTimelineSampler.sample(model, 10f).getFirst().brightness(), 1e-4f);

        // Implicit auto-key target at t = 10s (no clip selected) resolves unambiguously to B (NOT ambiguous with A!)
        var implicitRes = LightEditContext.resolveAutoKeyTarget(model, base.id(), base.id(), 10f);
        assertEquals(LightEditContext.AutoKeyStatus.TARGET, implicitRes.status());
        assertSame(clipB, implicitRes.clip());

        // Explicit selection of clipA at t = 10s still targets clipA for end-keyframe editing
        var explicitA = LightEditContext.resolveAutoKeyTarget(model, base.id(), clipA, 10f);
        assertEquals(LightEditContext.AutoKeyStatus.TARGET, explicitA.status());
        assertSame(clipA, explicitA.clip());

        // Keyframe timestamp is never shifted by end - epsilon
        assertEquals(10f, aEnd.getTime(), 0f);
    }

    // 3 & 4. Fade-in/out proportional normalization & restore after shrink-then-extend (D-02)
    @Test
    void d02_fadeProportionalNormalizationAndShrinkExtendRecovery() {
        PointLight base = PointLight.create(0, 64, 0);
        LightTimelineClip clip = new LightTimelineClip("Fade", 0f, 10f, base.id());
        clip.setFadeIn(3f);
        clip.setFadeOut(3f);

        // Normal length (3 + 3 <= 10): midpoint is 1.0, fadeIn reaches 1.0 at t=3
        assertEquals(0f, clip.fadeMultiplierAt(0f), 1e-5f);
        assertEquals(0.5f, clip.fadeMultiplierAt(1.5f), 1e-5f);
        assertEquals(1f, clip.fadeMultiplierAt(3f), 1e-5f);
        assertEquals(1f, clip.fadeMultiplierAt(5f), 1e-5f);
        assertEquals(0f, clip.fadeMultiplierAt(10f), 1e-5f);

        // Shrink to 2s (3 + 3 > 2): normalized effective fadeIn = 1s, fadeOut = 1s -> midpoint reaches 1.0!
        clip.setTimeRange(0f, 2f);
        assertEquals(3f, clip.fadeIn(), 1e-5f, "Original fadeIn must be preserved");
        assertEquals(3f, clip.fadeOut(), 1e-5f, "Original fadeOut must be preserved");
        assertEquals(0f, clip.fadeMultiplierAt(0f), 1e-5f);
        assertEquals(0.5f, clip.fadeMultiplierAt(0.5f), 1e-5f);
        assertEquals(1f, clip.fadeMultiplierAt(1f), 1e-5f, "Midpoint must peak cleanly at 1.0");
        assertEquals(0.5f, clip.fadeMultiplierAt(1.5f), 1e-5f);
        assertEquals(0f, clip.fadeMultiplierAt(2f), 1e-5f);

        // Re-extend to 10s: original 3s/3s fade durations automatically recover
        clip.setTimeRange(0f, 10f);
        assertEquals(0.5f, clip.fadeMultiplierAt(1.5f), 1e-5f);
        assertEquals(1f, clip.fadeMultiplierAt(3f), 1e-5f);

        // Zero-length clip safely returns 0 when fades active, 1 when fades are 0
        LightTimelineClip zeroClip = new LightTimelineClip("Zero", 5f, 5f, base.id());
        assertEquals(1f, zeroClip.fadeMultiplierAt(5f), 1e-5f);
        zeroClip.setFadeIn(1f);
        assertEquals(0f, zeroClip.fadeMultiplierAt(5f), 1e-5f);
        assertEquals(1f, zeroClip.fadeMultiplierAt(Float.NaN), 1e-5f);
    }

    // 5. Base disabled vs keyframe enabled ownership (D-03)
    @Test
    void d03_baseEnabledIsDefaultWhileKeyframesOwnAnimatedEnableState() {
        TimelineModel model = newModel(10f);
        PointLight disabledBase = PointLight.create(0, 64, 0).settings(12f, 8f, 1f, false);
        model.replacePointLight(disabledBase.id(), disabledBase);

        TimelineTrack track = new TimelineTrack("L", TrackType.LIGHT);
        LightTimelineClip clip = new LightTimelineClip("L", 0f, 10f, disabledBase.id());
        track.addClip(clip);
        model.addTrack(track);

        // Unkeyed clip inherits base.enabled() == false -> stays OFF
        assertTrue(LightTimelineSampler.sample(model, 2f).isEmpty());

        // Keyframe turning ON overrides base.enabled() == false
        LightKeyframe kOn = new LightKeyframe(2f, disabledBase.settings(12f, 8f, 1f, true));
        LightKeyframe kOff = new LightKeyframe(6f, disabledBase.settings(12f, 8f, 1f, false));
        clip.addKeyframe(kOn);
        clip.addKeyframe(kOff);

        assertEquals(1, LightTimelineSampler.sample(model, 3f).size());
        assertEquals(12f, LightTimelineSampler.sample(model, 3f).getFirst().brightness(), 1e-4f);
        assertTrue(LightTimelineSampler.sample(model, 7f).isEmpty());

        // Group disable & track mute still override output
        model.replacePointLight(disabledBase.id(), disabledBase.inGroup("Stage"));
        model.setLightGroup("Stage", new LightGroup(false, 1f, LightEffect.NONE));
        assertTrue(LightTimelineSampler.sample(model, 3f).isEmpty());
        model.setLightGroup("Stage", new LightGroup(true, 1f, LightEffect.NONE));
        assertEquals(1, LightTimelineSampler.sample(model, 3f).size());

        track.setMuted(true);
        assertTrue(LightTimelineSampler.sample(model, 3f).isEmpty());
        track.setMuted(false);

        // Track lock & group lock never block playback
        track.setLocked(true);
        model.setLightGroup("Stage", LightGroup.DEFAULT.withLocked(true));
        assertEquals(1, LightTimelineSampler.sample(model, 3f).size());
    }

    // 6. Group lock enforcement across commands & edit context (D-04)
    @Test
    void d04_groupLockBlocksKeyframeCommandsWithoutAffectingPlayback() {
        TimelineModel model = newModel(10f);
        PointLight light = PointLight.create(0, 64, 0).inGroup("LockedGrp");
        model.replacePointLight(light.id(), light);
        model.setLightGroup("LockedGrp", LightGroup.DEFAULT.withLocked(true));

        TimelineTrack track = new TimelineTrack("L", TrackType.LIGHT);
        LightTimelineClip clip = new LightTimelineClip("L", 0f, 10f, light.id());
        LightKeyframe k0 = new LightKeyframe(2f, light.settings(10f, 8f, 1f, true));
        clip.addKeyframe(k0);
        track.addClip(clip);
        model.addTrack(track);

        assertTrue(LightEditContext.isClipEditLocked(model, track, clip));

        // All keyframe commands must reject / NO_CHANGE while group is locked
        var addGeneric = new AddKeyframeCommand(model, clip, 5f);
        history.executeCommand(addGeneric);
        assertFalse(addGeneric.canUndo());
        assertEquals(1, clip.getClipKeyframes().size());

        var addCmd = new AddClipKeyframeCommand(model, track, clip, new LightKeyframe(5f, light));
        assertEquals(TimelineCommand.Result.NO_CHANGE, history.executeCommand(addCmd));

        var moveCmd = new MoveClipKeyframeCommand(model, track, clip, k0, 2f, 4f);
        assertEquals(TimelineCommand.Result.NO_CHANGE, history.executeCommand(moveCmd));
        assertEquals(2f, k0.getTime(), 1e-5f);

        var interpCmd = new ChangeClipKeyframeInterpolationCommand(model, track, clip, k0, TimelineInterpolation.SMOOTH);
        assertEquals(TimelineCommand.Result.NO_CHANGE, history.executeCommand(interpCmd));
        assertEquals(TimelineInterpolation.LINEAR, k0.getInterpolation());

        var remCmd = new RemoveClipKeyframeCommand(model, track, clip, k0);
        assertEquals(TimelineCommand.Result.NO_CHANGE, history.executeCommand(remCmd));
        assertEquals(1, clip.getClipKeyframes().size());

        // Auto-key resolution reports LOCKED
        assertEquals(LightEditContext.AutoKeyStatus.LOCKED,
                LightEditContext.resolveAutoKeyTarget(model, light.id(), clip, 5f).status());

        // Unlocking restores full editing capability
        model.setLightGroup("LockedGrp", LightGroup.DEFAULT.withLocked(false));
        assertFalse(LightEditContext.isClipEditLocked(model, track, clip));
        assertEquals(TimelineCommand.Result.APPLIED,
                history.executeCommand(new MoveClipKeyframeCommand(model, track, clip, k0, 2f, 4f)));
        assertEquals(4f, k0.getTime(), 1e-5f);
    }

    // 7 & 8. Transaction hook flush/cancel on interruption & ESC revert of live parameter/auto-key previews (D-06)
    @Test
    void d06_transactionHooksFlushOnFinishAndRevertOnCancelAll() {
        List<Boolean> calls = new ArrayList<>();
        PointLightParameterEditing.registerTransactionHook(calls::add);

        PointLightParameterEditing.finish();
        assertTrue(calls.contains(Boolean.FALSE), "finish() must invoke hooks with revertOnly=false");

        // Live parameter preview + auto-key preview must both revert cleanly on cancelAll() with zero Undo entries
        TimelineModel model = newModel(10f);
        PointLight light = PointLight.create(0, 64, 0).settings(8f, 8f, 1f, true);
        model.replacePointLight(light.id(), light);
        TimelineTrack track = new TimelineTrack("L", TrackType.LIGHT);
        LightTimelineClip clip = new LightTimelineClip("L", 0f, 10f, light.id());
        LightKeyframe k0 = new LightKeyframe(0f, light);
        clip.addKeyframe(k0);
        track.addClip(clip);
        model.addTrack(track);

        // Preview keyframe edit -> cancelAll() restores k0 without adding Undo
        int undoBefore = history.getUndoSize();
        PointLightParameterEditing.previewKey(model, clip, k0, light.settings(14f, 8f, 1f, true));
        assertEquals(14f, k0.value().brightness(), 1e-4f);
        assertTrue(PointLightParameterEditing.hasPendingEdits());

        calls.clear();
        PointLightParameterEditing.cancelAll();
        assertTrue(calls.contains(Boolean.TRUE), "cancelAll() must invoke hooks with revertOnly=true");
        assertEquals(8f, k0.value().brightness(), 1e-4f, "cancelAll() must revert live keyframe edit");
        assertEquals(undoBefore, history.getUndoSize(), "cancelAll() must not record an Undo entry");
        assertFalse(PointLightParameterEditing.hasPendingEdits());

        // Preview auto-key at t=5s -> cancelAll() removes transient keyframe with zero Undo
        PointLightParameterEditing.previewAutoKey(model, track, clip, 5f, light.settings(12f, 8f, 1f, true));
        assertEquals(2, clip.getClipKeyframes().size());
        PointLightParameterEditing.cancelAll();
        assertEquals(1, clip.getClipKeyframes().size(), "cancelAll() must remove transient auto-key");
        assertEquals(undoBefore, history.getUndoSize());
    }

    // 9. Different anchor counts on LINE light switch deterministically (D-07)
    @Test
    void d07_lineLightDifferentAnchorCountsSwitchDeterministically() {
        PointLight line2 = PointLight.createLine(List.of(
                new LightPoint(0, 64, 0), new LightPoint(10, 64, 0)));
        PointLight line3 = line2.insertAnchor(1, new LightPoint(5, 68, 0));

        assertEquals(2, LightTimelineClip.interpolate(line2, line3, 0.0).anchors().size());
        assertEquals(2, LightTimelineClip.interpolate(line2, line3, 0.5).anchors().size());
        assertEquals(2, LightTimelineClip.interpolate(line2, line3, 0.999).anchors().size());
        assertEquals(3, LightTimelineClip.interpolate(line2, line3, 1.0).anchors().size());

        // Clip sampling forward & backward across exact boundary
        LightTimelineClip clip = new LightTimelineClip("Line", 0f, 10f, line2.id());
        clip.addKeyframe(new LightKeyframe(0f, line2));
        clip.addKeyframe(new LightKeyframe(10f, line3));
        assertEquals(2, clip.sample(line2, 5f).anchors().size());
        assertEquals(3, clip.sample(line2, 10f).anchors().size());
        assertEquals(2, clip.sample(line2, 5f).anchors().size());
    }

    // 10 & 11. Spotlight cone angle & softness animation + persistence round-trip
    @Test
    void spotlightAngleAndSoftnessInterpolateAcrossAllModesAndPersist() {
        TimelineModel model = newModel(10f);
        PointLight spot = PointLight.createSpotlight(0, 70, 0, 0f, 90f); // angle=45, softness=0.3
        model.replacePointLight(spot.id(), spot);

        TimelineTrack track = new TimelineTrack("Spot", TrackType.LIGHT);
        LightTimelineClip clip = new LightTimelineClip("Spot", 0f, 10f, spot.id());
        LightKeyframe k0 = new LightKeyframe(0f, spot.withRig(spot.rig().withCone(20f, 0.1f)));
        LightKeyframe k1 = new LightKeyframe(10f, spot.withRig(spot.rig().withCone(100f, 0.9f)));
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        track.addClip(clip);
        model.addTrack(track);

        // LINEAR at t = 5s -> angle=60, softness=0.5, keeping base spotlight=true
        PointLight mid = LightTimelineSampler.sample(model, 5f).getFirst();
        assertTrue(mid.rig().spotlight());
        assertEquals(60f, mid.rig().angle(), 1e-4f);
        assertEquals(0.5f, mid.rig().softness(), 1e-4f);

        // Effective edit pose matches sampler
        PointLight editMid = LightEditContext.resolveEffectiveLight(model, spot.id(), clip, 5f);
        assertEquals(60f, editMid.rig().angle(), 1e-4f);
        assertEquals(0.5f, editMid.rig().softness(), 1e-4f);

        // SMOOTH at t = 2.5s -> smoothstep(0.25) = 0.15625 -> angle = 20 + 80*0.15625 = 32.5
        k0.setInterpolation(TimelineInterpolation.SMOOTH);
        PointLight smoothSample = LightTimelineSampler.sample(model, 2.5f).getFirst();
        assertEquals(32.5f, smoothSample.rig().angle(), 1e-3f);

        // STEP holds k0 until k1
        k0.setInterpolation(TimelineInterpolation.STEP);
        assertEquals(20f, LightTimelineSampler.sample(model, 9.9f).getFirst().rig().angle(), 1e-4f);
        k0.setInterpolation(TimelineInterpolation.LINEAR);

        // Object-level rig fields (spotlight, emitterSize, actorId) remain inherited from base
        UUID actorId = UUID.randomUUID();
        model.replacePointLight(spot.id(), spot.withRig(new LightRig(true, 45f, 0.3f, 2.5f, actorId)));
        PointLight inherited = LightTimelineSampler.sample(model, 5f).getFirst();
        assertEquals(actorId, inherited.rig().actorId());
        assertEquals(2.5f, inherited.rig().emitterSize(), 1e-4f);
        assertEquals(60f, inherited.rig().angle(), 1e-4f);

        // JSON persistence round-trip preserves animated cone angle/softness
        Gson gson = new Gson();
        var dto = gson.fromJson(gson.toJson(TimelineModelPersistence.toDTO(model, null)),
                TimelineModelPersistence.TimelineDTO.class);
        TimelineModel restored = newModel(10f);
        TimelineModelPersistence.fromDTO(dto, restored, null);
        PointLight restoredMid = LightTimelineSampler.sample(restored, 5f).getFirst();
        assertEquals(60f, restoredMid.rig().angle(), 1e-4f);
        assertEquals(0.5f, restoredMid.rig().softness(), 1e-4f);
    }

    // 12. P-01: Out-of-order keyframe mutation (e.g. mid-drag direct setTime) never produces stale samples
    @Test
    void p01_sampleHandlesSortedFastPathAndOutOfOrderFallbackSafely() {
        PointLight base = PointLight.create(0, 64, 0);
        LightTimelineClip clip = new LightTimelineClip("Fast", 0f, 10f, base.id());
        LightKeyframe k0 = new LightKeyframe(0f, base.settings(0f, 8f, 1f, true));
        LightKeyframe k1 = new LightKeyframe(10f, base.settings(10f, 8f, 1f, true));
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);

        // Fast path (already sorted)
        assertEquals(5f, clip.sample(base, 5f).brightness(), 1e-4f);

        // Mutate k0 past k1 without calling moveKeyframe (simulating mid-drag direct setTime)
        k0.setTime(8f);
        k1.setTime(2f);
        // Fallback sort must still evaluate correctly: at t=2 -> 10, at t=8 -> 0, at t=5 -> 5
        assertEquals(10f, clip.sample(base, 2f).brightness(), 1e-4f);
        assertEquals(5f, clip.sample(base, 5f).brightness(), 1e-4f);
        assertEquals(0f, clip.sample(base, 8f).brightness(), 1e-4f);
    }

    // 13. P-02: HashSet-backed PointLightChanges.affected() handles add/remove/move/line-anchor edits
    @Test
    void p02_pointLightChangesAffectedDetectsAllMutationsInLinearTime() {
        List<PointLight> before = new ArrayList<>();
        List<PointLight> after = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            PointLight l = PointLight.create(i * 10, 64, 0);
            before.add(l);
            after.add(i == 50 ? l.at(i * 10, 74, 0) : l);
        }
        // Only index 50 moved -> exactly 2 bounds (old + new)
        var bounds = PointLightChanges.affected(before, after);
        assertEquals(2, bounds.size());

        // Line anchor mutation changes equals/hashCode -> detected
        PointLight lineBefore = PointLight.createLine(List.of(new LightPoint(0, 64, 0), new LightPoint(10, 64, 0)));
        PointLight lineAfter = lineBefore.withAnchor(1, new LightPoint(12, 64, 0));
        assertNotEquals(lineBefore, lineAfter);
        assertEquals(2, PointLightChanges.affected(List.of(lineBefore), List.of(lineAfter)).size());

        // Identical lists -> empty bounds
        assertTrue(PointLightChanges.affected(before, List.copyOf(before)).isEmpty());
    }

    // 14 & 15. Actor attachment + forward/backward/repeated sampling determinism
    @Test
    void forwardBackwardAndRepeatedSamplingAreDeterministicWithAttachedLights() {
        TimelineModel model = newModel(10f);
        UUID actorId = UUID.randomUUID();
        PointLight attached = PointLight.create(0, 2, 1)
                .withRig(new LightRig(true, 45f, 0.3f, 0f, actorId));
        model.replacePointLight(attached.id(), attached);

        TimelineTrack track = new TimelineTrack("Attached", TrackType.LIGHT);
        LightTimelineClip clip = new LightTimelineClip("Attached", 0f, 10f, attached.id());
        clip.setFadeIn(2f);
        clip.setFadeOut(2f);
        clip.setEffect(new LightEffect(LightEffect.Mode.BREATH, 0.4f, 1.5f, 42));
        clip.addKeyframe(new LightKeyframe(0f, attached.at(0, 1, 0).settings(6f, 8f, 1f, true)));
        clip.addKeyframe(new LightKeyframe(10f, attached.at(0, 3, 2).settings(14f, 12f, 1f, true)));
        track.addClip(clip);
        model.addTrack(track);

        float[] probes = {0.5f, 2.3f, 5.0f, 8.7f, 9.5f};
        List<PointLight> forward = new ArrayList<>();
        for (float t : probes) {
            PointLight s = LightTimelineSampler.sample(model, t).getFirst();
            forward.add(LightAttachments.transform(s, new Vec3d(10 + t, 64, -5), 30f * t, 0f));
        }
        // Reverse order & repeated sampling must match bit-for-bit
        for (int i = probes.length - 1; i >= 0; i--) {
            float t = probes[i];
            PointLight s = LightTimelineSampler.sample(model, t).getFirst();
            PointLight world = LightAttachments.transform(s, new Vec3d(10 + t, 64, -5), 30f * t, 0f);
            assertEquals(forward.get(i), world);
        }
    }
}
