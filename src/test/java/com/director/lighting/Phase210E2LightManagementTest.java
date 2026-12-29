package com.director.lighting;

import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.ui.lighting.PointLightEditor;
import com.director.ui.lighting.PointLightParameterEditing;
import com.director.ui.lighting.StaggerLightCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-E.2 regression tests covering LightSelectionScope, search-filter batch safety,
 * quick base enabled toggle, fail-closed export guard (DR-R01), and E1-R01/E1-R02 verification.
 */
class Phase210E2LightManagementTest {
    private TimelineModel model;
    private TimelineTrack track;
    private TimelineCommandHistory history;

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(20f);
        track = new TimelineTrack("Lights", TrackType.LIGHT);
        model.addTrack(track);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
    }

    @AfterEach
    void tearDown() {
        PointLightParameterEditing.cancelAll();
        PointLightEditor.clearMultiSelection();
        TimelineCommandBridge.bind(null);
        PointLightRuntime.clear();
    }

    private PointLight addLight(String name, String group, double x, double y, double z, boolean enabled) {
        PointLight light = PointLight.create(x, y, z)
                .named(name)
                .settings(15f, 8f, 1f, enabled)
                .inGroup(group);
        model.replacePointLight(light.id(), light);
        return light;
    }

    private LightTimelineClip addClip(PointLight light, float start, float end) {
        LightTimelineClip clip = new LightTimelineClip(light.name(), start, end, light.id());
        track.addClip(clip);
        return clip;
    }

    @Test
    void t01_groupSelectionModeDistinguishesSingleUngroupedSingleGroupedSameGroupAndCrossGroup() {
        PointLight solo = addLight("Solo", "", 0, 5, 0, true);
        PointLight a1 = addLight("Wall 1", "Facade", 2, 5, 0, true);
        PointLight a2 = addLight("Wall 2", "Facade", 4, 5, 0, true);
        PointLight b1 = addLight("Stage 1", "Stage", 6, 5, 0, true);

        var singleUngrouped = LightSelectionScope.resolveGroupSelection(model, List.of(solo));
        assertEquals(LightSelectionScope.GroupSelectionMode.SINGLE_UNGROUPED, singleUngrouped.mode());
        assertFalse(singleUngrouped.showsGroupSettings());

        var singleGrouped = LightSelectionScope.resolveGroupSelection(model, List.of(a1));
        assertEquals(LightSelectionScope.GroupSelectionMode.SINGLE_GROUPED, singleGrouped.mode());
        assertEquals("Facade", singleGrouped.commonGroup());
        assertEquals(2, singleGrouped.totalGroupMembers());
        assertTrue(singleGrouped.showsGroupSettings());

        var sameGroupMulti = LightSelectionScope.resolveGroupSelection(model, List.of(a1, a2));
        assertEquals(LightSelectionScope.GroupSelectionMode.MULTI_SAME_GROUP, sameGroupMulti.mode());
        assertEquals("Facade", sameGroupMulti.commonGroup());
        assertEquals(2, sameGroupMulti.totalGroupMembers());
        assertTrue(sameGroupMulti.showsGroupSettings());

        var crossGroupMulti = LightSelectionScope.resolveGroupSelection(model, List.of(a1, b1));
        assertEquals(LightSelectionScope.GroupSelectionMode.MULTI_CROSS_GROUP, crossGroupMulti.mode());
        assertFalse(crossGroupMulti.showsGroupSettings());
        assertEquals("", crossGroupMulti.commonGroup());
    }

    @Test
    void t02_searchFilterScopeDetectsHiddenSelectedLightsAndPreventsSilentMutation() {
        PointLight w1 = addLight("外墙灯 01", "建筑灯光", 0, 5, 0, true);
        PointLight w2 = addLight("外墙灯 02", "建筑灯光", 2, 5, 0, true);
        PointLight s1 = addLight("舞台灯 01", "舞台灯光", 4, 5, 0, true);
        PointLight s2 = addLight("舞台灯 02", "舞台灯光", 6, 5, 0, true);
        PointLight s3 = addLight("背景灯 01", "舞台灯光", 8, 5, 0, true);
        List<UUID> all5 = List.of(w1.id(), w2.id(), s1.id(), s2.id(), s3.id());

        var scope = LightSelectionScope.resolve(model, all5, "外墙");
        assertTrue(scope.hasActiveFilter());
        assertTrue(scope.hasHiddenSelected());
        assertEquals(5, scope.allSelected().size());
        assertEquals(2, scope.visibleSelected().size());
        assertEquals(3, scope.hiddenSelected().size());

        // Default safe batch targets exclude hidden selected lights
        assertEquals(Set.of(w1.id(), w2.id()), scope.effectiveBatchTargetIds(false));
        // Only explicit opt-in includes hidden targets
        assertEquals(Set.copyOf(all5), scope.effectiveBatchTargetIds(true));

        // Executing disable on default safe targets leaves the 3 hidden lights untouched
        assertTrue(PointLightEditor.setLightsEnabledInternal(model, scope.effectiveBatchTargetIds(false), false, false));
        assertFalse(model.getPointLight(w1.id()).enabled());
        assertFalse(model.getPointLight(w2.id()).enabled());
        assertTrue(model.getPointLight(s1.id()).enabled());
        assertTrue(model.getPointLight(s2.id()).enabled());
        assertTrue(model.getPointLight(s3.id()).enabled());
    }

    @Test
    void t03_keepOnlyVisibleSelectionProducesZeroProjectDirtyOrUndo() {
        PointLight w1 = addLight("外墙灯 01", "建筑灯光", 0, 5, 0, true);
        PointLight s1 = addLight("舞台灯 01", "舞台灯光", 4, 5, 0, true);
        PointLightEditor.toggleMultiSelect(model, w1);
        PointLightEditor.toggleMultiSelect(model, s1);
        assertEquals(2, PointLightEditor.selectedIds(model).size());

        long projRevBefore = model.getProjectRevision();
        long lightRevBefore = model.getLightEditRevision();
        int undoBefore = history.getUndoSize();

        assertTrue(PointLightEditor.keepOnlyVisibleSelection(model, "外墙"));
        assertEquals(Set.of(w1.id()), PointLightEditor.selectedIds(model));
        assertEquals(projRevBefore, model.getProjectRevision());
        assertEquals(lightRevBefore, model.getLightEditRevision());
        assertEquals(undoBefore, history.getUndoSize());
    }

    @Test
    void t04_singleAndBatchBaseEnabledToggleIsAtomicUndoableAndPreservesKeyframePrecedence() {
        PointLight l1 = addLight("Lamp 1", "", 0, 5, 0, true);
        PointLight l2 = addLight("Lamp 2", "", 2, 5, 0, false);
        LightTimelineClip clip1 = addClip(l1, 0f, 10f);
        clip1.addKeyframe(new LightKeyframe(0f, l1.settings(12f, 8f, 1f, true)));

        // Disable both: only l1 changes (l2 already false) -> 1 atomic Undo, zero keyframes added
        assertTrue(PointLightEditor.setLightsEnabledInternal(model, List.of(l1.id(), l2.id()), false, false));
        assertFalse(model.getPointLight(l1.id()).enabled());
        assertFalse(model.getPointLight(l2.id()).enabled());
        assertEquals(1, history.getUndoSize());
        assertEquals(1, clip1.getClipKeyframes().size());

        // Keyframe enabled=true still overrides base enabled=false during sampling (D.1 contract)
        assertTrue(clip1.sample(model.getPointLight(l1.id()), 5f).enabled());

        // No-op call (both already false) -> returns false, zero Undo
        assertFalse(PointLightEditor.setLightsEnabledInternal(model, List.of(l1.id(), l2.id()), false, false));
        assertEquals(1, history.getUndoSize());

        // Batch enable both -> 1 atomic Undo restores both
        assertTrue(PointLightEditor.setLightsEnabledInternal(model, List.of(l1.id(), l2.id()), true, false));
        assertTrue(model.getPointLight(l1.id()).enabled());
        assertTrue(model.getPointLight(l2.id()).enabled());
        assertEquals(2, history.getUndoSize());

        history.undo();
        assertFalse(model.getPointLight(l1.id()).enabled());
        assertFalse(model.getPointLight(l2.id()).enabled());

        history.redo();
        assertTrue(model.getPointLight(l1.id()).enabled());
        assertTrue(model.getPointLight(l2.id()).enabled());
    }

    @Test
    void t05_lockedSourceAndTargetGroupsBlockEnableAndGroupAssignment() {
        PointLight lockedLight = addLight("Locked", "LockedGrp", 0, 5, 0, true);
        PointLight freeLight = addLight("Free", "", 2, 5, 0, true);
        model.setLightGroup("LockedGrp", LightGroup.DEFAULT.withLocked(true));

        // Base enable blocked when target belongs to locked group
        assertFalse(PointLightEditor.setLightsEnabledInternal(model, List.of(lockedLight.id()), false, false));
        assertTrue(model.getPointLight(lockedLight.id()).enabled());

        // Mixed batch containing a locked-group light blocks cleanly with zero partial mutation
        assertFalse(PointLightEditor.setLightsEnabledInternal(model, List.of(freeLight.id(), lockedLight.id()), false, false));
        assertTrue(model.getPointLight(freeLight.id()).enabled());

        // Group assignment blocked into locked target group or out of locked source group
        assertFalse(PointLightEditor.assignGroup(model, List.of(freeLight), "LockedGrp"));
        assertFalse(PointLightEditor.assignGroup(model, List.of(lockedLight), ""));
        assertEquals(0, history.getUndoSize());
    }

    @Test
    void t06_exportGuardBlocksEnabledToggleAndPresetsFailClosedOnError() {
        PointLight light = addLight("Export Guard", "", 0, 5, 0, true);
        assertFalse(PointLightEditor.setLightsEnabledInternal(model, List.of(light.id()), false, true));
        assertTrue(model.getPointLight(light.id()).enabled());

        // E2-06 / DR-R01: evaluateExportGuard returns supplier value normally, and fails CLOSED (true) on error
        assertFalse(LightAnimationPresets.evaluateExportGuard(() -> false));
        assertTrue(LightAnimationPresets.evaluateExportGuard(() -> true));
        assertTrue(LightAnimationPresets.evaluateExportGuard(() -> { throw new IllegalStateException("boom"); }));
        assertTrue(LightAnimationPresets.evaluateExportGuard(null));
    }

    @Test
    void t07_groupGainAndStaggerTurnOnRegressionIntact() {
        PointLight l1 = addLight("Arch 1", "Arch", 0, 5, 0, true);
        PointLight l2 = addLight("Arch 2", "Arch", 5, 5, 0, true);
        addClip(l1, 0f, 10f);
        addClip(l2, 0f, 10f);

        model.setLightGroup("Arch", new LightGroup(true, 0.5f, LightEffect.NONE, false));
        var targets = StaggerLightCommand.targetsAt(model, "Arch", 1f);
        assertEquals(2, targets.size());
        assertTrue(StaggerLightCommand.fits(targets, 1f, 3f));

        TimelineCommandBridge.execute(StaggerLightCommand.apply(
                model, targets, l1, 1f, 3f, StaggerLightCommand.Order.DISTANCE, 0, true));
        assertNotNull(targets.get(0).clip().turnOn());
        assertNotNull(targets.get(1).clip().turnOn());
        assertEquals(0.5f, model.getLightGroup("Arch").gain(), 1e-4f);
    }

    @Test
    void t08_presetConfirmationInvalidatesOnKeyframeValueInterpolationOrOptionChange() {
        PointLight spot = PointLight.create(0, 8, 0)
                .named("Spot")
                .area(2f, 2f, 0f, -20f)
                .withRig(new LightRig(true, 45f, 0.3f, 0f, null));
        model.replacePointLight(spot.id(), spot);
        LightTimelineClip clip = addClip(spot, 0f, 10f);
        LightKeyframe kf = new LightKeyframe(2f, spot.settings(10f, 8f, 1f, true));
        kf.setInterpolation(TimelineInterpolation.LINEAR);
        clip.addKeyframe(kf);

        var opts = new LightAnimationPresets.Options(60f, false, TimelineInterpolation.SMOOTH);
        var conf = new LightPresetConfirmation();
        conf.arm(model, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, opts);
        assertTrue(conf.isValidFor(model, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, opts));

        // E1-R01: Changing keyframe value invalidates confirmation
        kf.setValue(spot.settings(4f, 8f, 1f, true));
        assertFalse(conf.isValidFor(model, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, opts));

        // E1-R01: Changing keyframe interpolation invalidates confirmation
        conf.arm(model, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, opts);
        kf.setInterpolation(TimelineInterpolation.STEP);
        assertFalse(conf.isValidFor(model, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, opts));

        // E1-R01: Changing preset options (magnitude/reverse/interp) invalidates confirmation
        conf.arm(model, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, opts);
        var changedOpts = new LightAnimationPresets.Options(90f, true, TimelineInterpolation.SMOOTH);
        assertFalse(conf.isValidFor(model, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, changedOpts));
    }

    @Test
    void t09_e1EditContextAndStalePayloadRegression() {
        PointLight light = addLight("Ctx Light", "", 0, 5, 0, true);
        LightTimelineClip clip = addClip(light, 0f, 10f);
        LightKeyframe kf = new LightKeyframe(3f, light);
        clip.addKeyframe(kf);

        assertEquals(LightEditContext.EditContext.ANIMATED_CLIP_AUTO_KEY,
                LightEditContext.resolveEditContext(model, light.id(), clip, 3f, 1).context());
        assertEquals(LightEditContext.EditContext.ANIMATED_CLIP_OUTSIDE,
                LightEditContext.resolveEditContext(model, light.id(), clip, 12f, 1).context());

        // E1-R02: Removed clip/keyframe cannot be edited via previewAutoKey / previewKey
        track.removeClip(clip);
        assertFalse(LightLifecycle.containsClip(model, clip));
        assertEquals(LightEditContext.EditContext.BASE_OBJECT,
                LightEditContext.resolveEditContext(model, light.id(), clip, 3f, 1).context());
    }
}
