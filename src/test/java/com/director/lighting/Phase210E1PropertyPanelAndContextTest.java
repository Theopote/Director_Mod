package com.director.lighting;

import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.ui.lighting.PointLightParameterEdit;
import com.director.ui.lighting.PointLightParameterEditing;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-E.1 regression tests covering edit context resolution, deduplicated spotlight/line animation
 * routing, lock protection, transaction boundaries, and scoped preset confirmation lifecycle.
 */
class Phase210E1PropertyPanelAndContextTest {
    private TimelineModel model;
    private TimelineTrack track;
    private TimelineCommandHistory history;

    @BeforeEach
    void setup() {
        model = new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        track = new TimelineTrack("Lights", TrackType.LIGHT);
        model.addTrack(track);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
    }

    @AfterEach
    void tearDown() {
        PointLightParameterEditing.cancelAll();
        TimelineCommandBridge.bind(null);
        PointLightRuntime.clear();
    }

    private PointLight addSpotlight(String name, double x, double y, double z) {
        PointLight spot = PointLight.create(x, y, z)
                .named(name)
                .area(2f, 2f, 15f, -20f)
                .withRig(new LightRig(true, 45f, 0.3f, 0f, null));
        model.replacePointLight(spot.id(), spot);
        return spot;
    }

    private LightTimelineClip addClip(PointLight light, float start, float end) {
        LightTimelineClip clip = new LightTimelineClip(light.name(), start, end, light.id());
        track.addClip(clip);
        return clip;
    }

    @Test
    void t01_baseObjectAndMultiSelectContextResolution() {
        PointLight light = addSpotlight("Spot A", 0, 5, 0);
        var baseCtx = LightEditContext.resolveEditContext(model, light.id(), light, 3.0f, 1);
        assertEquals(LightEditContext.EditContext.BASE_OBJECT, baseCtx.context());
        assertTrue(baseCtx.animatableEditable());
        assertEquals(1, baseCtx.selectionCount());

        var multiCtx = LightEditContext.resolveEditContext(model, light.id(), light, 3.0f, 3);
        assertEquals(LightEditContext.EditContext.MULTI_SELECT, multiCtx.context());
        assertFalse(multiCtx.animatableEditable());
        assertEquals(3, multiCtx.selectionCount());
    }

    @Test
    void t02_unkeyedClipResolvesToBaseEditAndModifiesBaseLight() {
        PointLight light = addSpotlight("Unkeyed Spot", 2, 6, 2);
        LightTimelineClip clip = addClip(light, 0f, 10f);

        var ctx = LightEditContext.resolveEditContext(model, light.id(), clip, 4.0f, 1);
        assertEquals(LightEditContext.EditContext.UNKEYED_CLIP_BASE, ctx.context());
        assertTrue(ctx.animatableEditable());

        // Base parameter edit on unkeyed clip writes to base PointLight
        var edit = new PointLightParameterEdit(model, light);
        PointLight updated = light.settings(9f, 14f, 1.2f, true);
        assertTrue(edit.preview(updated));
        assertTrue(edit.commit((before, after) -> history.executeCommand(
                new StateChangeCommand(model, "Edit base light",
                        () -> model.replacePointLight(before.id(), before),
                        () -> model.replacePointLight(after.id(), after)))));
        assertEquals(9f, model.getPointLight(light.id()).brightness(), 1e-4f);
        assertTrue(clip.getClipKeyframes().isEmpty());
    }

    @Test
    void t03_keyedClipInsideIntervalResolvesAutoKeyAndWritesKeyframe() {
        PointLight light = addSpotlight("Animated Spot", 0, 8, 0);
        LightTimelineClip clip = addClip(light, 2f, 12f);
        clip.addKeyframe(new LightKeyframe(2f, light.settings(5f, 10f, 1f, true)));

        var ctx = LightEditContext.resolveEditContext(model, light.id(), clip, 7.5f, 1);
        assertEquals(LightEditContext.EditContext.ANIMATED_CLIP_AUTO_KEY, ctx.context());
        assertEquals(7.5f, ctx.timestamp(), 1e-5f);
        assertTrue(ctx.animatableEditable());

        var target = LightEditContext.resolveAutoKeyTarget(model, light.id(), clip, 7.5f);
        assertEquals(LightEditContext.AutoKeyStatus.TARGET, target.status());
        assertSame(clip, target.clip());

        PointLightParameterEditing.previewAutoKey(model, track, clip, 7.5f, light.settings(12f, 16f, 1f, true));
        assertEquals(2, clip.getClipKeyframes().size());
        LightKeyframe created = (LightKeyframe) clip.findKeyframeAt(7.5f, 1e-4f);
        assertNotNull(created);
        assertEquals(12f, created.value().brightness(), 1e-4f);
        // Base light remains unchanged
        assertEquals(light.brightness(), model.getPointLight(light.id()).brightness(), 1e-4f);
    }

    @Test
    void t04_keyedClipOutsideIntervalBlocksAutoKeyWithoutFallingBackToBase() {
        PointLight light = addSpotlight("Outside Spot", 0, 8, 0);
        LightTimelineClip clip = addClip(light, 2f, 10f);
        clip.addKeyframe(new LightKeyframe(2f, light.settings(6f, 10f, 1f, true)));

        var ctxBefore = LightEditContext.resolveEditContext(model, light.id(), clip, 1.5f, 1);
        assertEquals(LightEditContext.EditContext.ANIMATED_CLIP_OUTSIDE, ctxBefore.context());
        assertFalse(ctxBefore.animatableEditable());

        var ctxAfter = LightEditContext.resolveEditContext(model, light.id(), clip, 10.5f, 1);
        assertEquals(LightEditContext.EditContext.ANIMATED_CLIP_OUTSIDE, ctxAfter.context());
        assertFalse(ctxAfter.animatableEditable());

        // Auto-key at outside timestamp must be ignored and base light untouched
        PointLightParameterEditing.previewAutoKey(model, track, clip, 10.5f, light.settings(1f, 4f, 1f, true));
        assertEquals(1, clip.getClipKeyframes().size());
        assertEquals(light.brightness(), model.getPointLight(light.id()).brightness(), 1e-4f);
    }

    @Test
    void t05_explicitEndKeyframeAndExactEndBoundaryPreservedWithoutEpsilonShift() {
        PointLight light = addSpotlight("Boundary Spot", 0, 6, 0);
        LightTimelineClip clip = addClip(light, 0f, 10f);
        LightKeyframe endKey = new LightKeyframe(10f, light.settings(3f, 8f, 1f, true));
        clip.addKeyframe(new LightKeyframe(0f, light.settings(15f, 8f, 1f, true)));
        clip.addKeyframe(endKey);

        // Selecting clip at exact endTime (10.0s) remains editable for explicit clip (D.1 closed [start, end] rule)
        var clipEndCtx = LightEditContext.resolveEditContext(model, light.id(), clip, 10f, 1);
        assertEquals(LightEditContext.EditContext.ANIMATED_CLIP_AUTO_KEY, clipEndCtx.context());
        assertEquals(10f, clipEndCtx.timestamp(), 0f);

        // Selecting the end keyframe explicitly resolves KEYFRAME at exact 10.0s
        var keyCtx = LightEditContext.resolveEditContext(model, light.id(), endKey, 10f, 1);
        assertEquals(LightEditContext.EditContext.KEYFRAME, keyCtx.context());
        assertEquals(10f, keyCtx.timestamp(), 0f);
        assertEquals(10f, endKey.getTime(), 0f);
    }

    @Test
    void t06_lockedTrackAndLockedGroupBlockClipAndAutoKeyEditing() {
        PointLight light = addSpotlight("Locked Spot", 0, 6, 0).inGroup("Stage");
        model.replacePointLight(light.id(), light);
        LightTimelineClip clip = addClip(light, 0f, 10f);
        clip.addKeyframe(new LightKeyframe(0f, light));

        // Track lock blocks clip edit and auto-key
        track.setLocked(true);
        assertTrue(LightEditContext.isClipEditLocked(model, track, clip));
        PointLightParameterEditing.previewAutoKey(model, track, clip, 5f, light.settings(2f, 8f, 1f, true));
        assertEquals(1, clip.getClipKeyframes().size());

        // Unlock track, lock group -> still blocked
        track.setLocked(false);
        model.setLightGroup("Stage", model.getLightGroup("Stage").withLocked(true));
        assertTrue(LightEditContext.isClipEditLocked(model, track, clip));
        PointLightParameterEditing.previewAutoKey(model, track, clip, 5f, light.settings(2f, 8f, 1f, true));
        assertEquals(1, clip.getClipKeyframes().size());
    }

    @Test
    void t07_spotlightConeAngleSoftnessAndOrientationAnimateThroughUnifiedRoute() {
        PointLight spot = addSpotlight("Hero Spot", 0, 10, 0);
        LightTimelineClip clip = addClip(spot, 0f, 10f);
        clip.addKeyframe(new LightKeyframe(0f, spot
                .area(2f, 2f, -30f, -10f)
                .withRig(spot.rig().withCone(20f, 0.1f))));

        // Auto-key at t=5s with updated cone angle, softness, yaw, pitch (single route via LightParameterControls)
        PointLight atMid = spot
                .area(2f, 2f, 60f, -45f)
                .withRig(spot.rig().withCone(80f, 0.7f));
        PointLightParameterEditing.previewAutoKey(model, track, clip, 5f, atMid);
        assertEquals(2, clip.getClipKeyframes().size());

        PointLight sampledQuarter = clip.sample(spot, 2.5f);
        assertEquals(15f, sampledQuarter.yaw(), 1e-2f);
        assertEquals(-27.5f, sampledQuarter.pitch(), 1e-2f);
        assertEquals(50f, sampledQuarter.rig().angle(), 1e-2f);
        assertEquals(0.4f, sampledQuarter.rig().softness(), 1e-2f);
    }

    @Test
    void t08_lineLightEndpointsRemainAnimatableThroughKeyframeAndAutoKeyRouting() {
        PointLight line = PointLight.createLine(List.of(new LightPoint(0, 4, 0), new LightPoint(6, 4, 0)))
                .named("Strip 01");
        model.replacePointLight(line.id(), line);
        LightTimelineClip clip = addClip(line, 0f, 10f);
        clip.addKeyframe(new LightKeyframe(0f, line));

        PointLight movedEnd = line.withAnchor(1, new LightPoint(6, 8, 4));
        PointLightParameterEditing.previewAutoKey(model, track, clip, 5f, movedEnd);
        assertEquals(2, clip.getClipKeyframes().size());

        PointLight mid = clip.sample(line, 2.5f);
        assertEquals(2, mid.anchors().size());
        LightPoint midEnd = mid.worldAnchor(1);
        assertEquals(6.0, midEnd.y(), 1e-3);
        assertEquals(2.0, midEnd.z(), 1e-3);
    }

    @Test
    void t09_switchingTargetEndsPreviousTransactionAndCancelAllRevertsWithoutUndo() {
        PointLight lightA = addSpotlight("Spot A", 0, 5, 0);
        PointLight lightB = addSpotlight("Spot B", 10, 5, 0);

        var editA = new PointLightParameterEdit(model, lightA);
        assertTrue(editA.preview(lightA.settings(4f, 12f, 1f, true)));
        assertFalse(editA.belongsTo(model, lightB.id()));
        assertTrue(editA.commit((before, after) -> history.executeCommand(
                new StateChangeCommand(model, "Edit A",
                        () -> model.replacePointLight(before.id(), before),
                        () -> model.replacePointLight(after.id(), after)))));
        assertEquals(4f, model.getPointLight(lightA.id()).brightness(), 1e-4f);
        assertEquals(lightB.brightness(), model.getPointLight(lightB.id()).brightness(), 1e-4f);
        assertEquals(1, history.getUndoSize());

        // In-flight auto-key reverted cleanly by cancelAll() (ESC / panel close / project switch)
        LightTimelineClip clip = addClip(lightA, 0f, 10f);
        clip.addKeyframe(new LightKeyframe(0f, lightA));
        PointLightParameterEditing.previewAutoKey(model, track, clip, 4f, lightA.settings(1f, 8f, 1f, true));
        assertEquals(2, clip.getClipKeyframes().size());
        PointLightParameterEditing.cancelAll();
        assertEquals(1, clip.getClipKeyframes().size());
        assertEquals(1, history.getUndoSize());
    }

    @Test
    void t10_presetConfirmationInvalidatesOnClipPresetKeyframeDeleteAndProjectChange() {
        PointLight spotA = addSpotlight("Spot A", 0, 8, 0);
        PointLight spotB = addSpotlight("Spot B", 5, 8, 0);
        LightTimelineClip clipA = addClip(spotA, 0f, 10f);
        LightTimelineClip clipB = addClip(spotB, 0f, 10f);
        clipA.addKeyframe(new LightKeyframe(0f, spotA));
        clipB.addKeyframe(new LightKeyframe(0f, spotB));

        var conf = new LightPresetConfirmation();
        conf.arm(model, clipA, LightAnimationPresets.Preset.HORIZONTAL_SWEEP);
        assertTrue(conf.isValidFor(model, clipA, LightAnimationPresets.Preset.HORIZONTAL_SWEEP));

        // 1. Switching clip invalidates
        assertFalse(conf.isValidFor(model, clipB, LightAnimationPresets.Preset.HORIZONTAL_SWEEP));
        assertFalse(conf.isActive());

        // 2. Switching preset invalidates
        conf.arm(model, clipA, LightAnimationPresets.Preset.HORIZONTAL_SWEEP);
        assertFalse(conf.isValidFor(model, clipA, LightAnimationPresets.Preset.VERTICAL_SWEEP));

        // 3. Mutating keyframes during confirmation invalidates
        conf.arm(model, clipA, LightAnimationPresets.Preset.HORIZONTAL_SWEEP);
        clipA.addKeyframe(new LightKeyframe(5f, spotA));
        assertFalse(conf.isValidFor(model, clipA, LightAnimationPresets.Preset.HORIZONTAL_SWEEP));

        // 4. Switching project (different TimelineModel instance) invalidates
        conf.arm(model, clipA, LightAnimationPresets.Preset.HORIZONTAL_SWEEP);
        TimelineModel otherProject = new TimelineModel(new TimelineViewportState());
        otherProject.setSuppressPersistenceWrites(true);
        assertFalse(conf.isValidFor(otherProject, clipA, LightAnimationPresets.Preset.HORIZONTAL_SWEEP));

        // 5. Deleting target clip invalidates
        conf.arm(model, clipA, LightAnimationPresets.Preset.HORIZONTAL_SWEEP);
        track.removeClip(clipA);
        assertFalse(conf.isValidFor(model, clipA, LightAnimationPresets.Preset.HORIZONTAL_SWEEP));
    }

    @Test
    void t11_cancelingPresetConfirmationProducesZeroDirtyOrUndoChanges() {
        PointLight spot = addSpotlight("Spot Cancel", 0, 8, 0);
        LightTimelineClip clip = addClip(spot, 0f, 10f);
        clip.addKeyframe(new LightKeyframe(0f, spot));

        long projRevBefore = model.getProjectRevision();
        long lightRevBefore = model.getLightEditRevision();
        int undoBefore = history.getUndoSize();

        var res = LightAnimationPresets.apply(model, track, clip,
                LightAnimationPresets.Preset.HORIZONTAL_SWEEP,
                LightAnimationPresets.Options.defaultsFor(LightAnimationPresets.Preset.HORIZONTAL_SWEEP),
                false);
        assertEquals(LightAnimationPresets.ApplyResult.REQUIRES_CONFIRMATION, res);

        var conf = new LightPresetConfirmation();
        conf.arm(model, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP);
        assertTrue(conf.isActive());
        conf.clear();
        assertFalse(conf.isActive());

        assertEquals(projRevBefore, model.getProjectRevision());
        assertEquals(lightRevBefore, model.getLightEditRevision());
        assertEquals(undoBefore, history.getUndoSize());
        assertEquals(1, clip.getClipKeyframes().size());
    }

    @Test
    void t12_presetApplyUndoRedoRegressionIntact() {
        PointLight spot = addSpotlight("Spot Undo", 0, 8, 0);
        LightTimelineClip clip = addClip(spot, 0f, 10f);
        LightKeyframe original = new LightKeyframe(2f, spot.settings(7f, 10f, 1f, true));
        clip.addKeyframe(original);

        var opts = new LightAnimationPresets.Options(90f, false, TimelineInterpolation.SMOOTH);
        var res = LightAnimationPresets.apply(model, track, clip,
                LightAnimationPresets.Preset.HORIZONTAL_SWEEP, opts, true);
        assertEquals(LightAnimationPresets.ApplyResult.APPLIED, res);
        assertEquals(2, clip.getClipKeyframes().size());
        assertEquals(1, history.getUndoSize());

        history.undo();
        assertEquals(1, clip.getClipKeyframes().size());
        assertEquals(2f, ((LightKeyframe) clip.getClipKeyframes().getFirst()).getTime(), 1e-4f);

        history.redo();
        assertEquals(2, clip.getClipKeyframes().size());
        assertEquals(0f, ((LightKeyframe) clip.getClipKeyframes().get(0)).getTime(), 1e-4f);
        assertEquals(10f, ((LightKeyframe) clip.getClipKeyframes().get(1)).getTime(), 1e-4f);
    }
}
