package com.director.lighting;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.lighting.PointLightEditor;
import com.director.ui.timeline.commands.DeleteClipCommand;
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
 * Phase 2.10-B: Lighting Object Management, Selection Workflow, and LT-01..LT-06 regression suite.
 */
class Phase210BLightingObjectManagementTest {

    private TimelineCommandHistory history;

    @BeforeEach
    void setUp() {
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        PointLightEditor.clearMultiSelection();
    }

    @AfterEach
    void tearDown() {
        PointLightEditor.clearMultiSelection();
        PointLightRuntime.clear();
        TimelineCommandBridge.bind(null);
    }

    private static TimelineModel newModel(float duration) {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(duration);
        return model;
    }

    // LT-01: Unified effective light pose across base, active animated clip, selected clip, and selected keyframe
    @Test
    void t01_lt01UnifiedEditPoseConsistencyAcrossStaticAnimatedAndKeyframe() {
        TimelineModel model = newModel(10f);
        TimelineTrack track = new TimelineTrack("L1", TrackType.LIGHT);
        model.addTrack(track);

        PointLight base = PointLight.create(0, 64, 0);
        model.replacePointLight(base.id(), base);
        LightTimelineClip clip = new LightTimelineClip("Anim", 0f, 10f, base.id());
        LightKeyframe k0 = new LightKeyframe(0f, base.at(0, 64, 0).settings(4f, 8f, 1f, true));
        LightKeyframe k1 = new LightKeyframe(10f, base.at(10, 74, 20).settings(14f, 12f, 1f, true));
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        track.addClip(clip);

        // At t=5s with base light selected -> resolves sampled animated pose (5, 69, 10), NOT base (0, 64, 0)
        PointLight atFive = LightEditContext.resolveEffectiveLight(model, base.id(), base.id(), 5f);
        assertEquals(5.0, atFive.x(), 1e-4);
        assertEquals(69.0, atFive.y(), 1e-4);
        assertEquals(10.0, atFive.z(), 1e-4);
        assertEquals(9f, atFive.brightness(), 1e-4f);

        // Explicitly selected keyframe k1 pins pose when paused at k1's time (10s)
        PointLight atKey1 = LightEditContext.resolveEffectiveLight(model, base.id(), k1, 10f);
        assertEquals(10.0, atKey1.x(), 1e-4);
        assertEquals(14f, atKey1.brightness(), 1e-4f);

        // When playhead scrubs away from k1 (e.g. t=2s) or during playback, follows live sampled animation pose!
        PointLight scrubbedAway = LightEditContext.resolveEffectiveLight(model, base.id(), k1, 2f);
        assertEquals(2.0, scrubbedAway.x(), 1e-4);
        assertEquals(6f, scrubbedAway.brightness(), 1e-4f);

        model.setPlaying(true);
        PointLight whilePlaying = LightEditContext.resolveEffectiveLight(model, base.id(), k1, 5f);
        assertEquals(5.0, whilePlaying.x(), 1e-4);
        model.setPlaying(false);

        // Outside clip interval -> falls back to base pose
        PointLight outside = LightEditContext.resolveEffectiveLight(model, base.id(), base.id(), 12f);
        assertEquals(0.0, outside.x(), 1e-4);
    }

    // LT-02: Multiple active animated clips referencing same light -> AMBIGUOUS unless explicitly selected
    @Test
    void t02_lt02AutoKeyingAmbiguityBlockedAndExplicitSelectionHonored() {
        TimelineModel model = newModel(10f);
        TimelineTrack t1 = new TimelineTrack("L1", TrackType.LIGHT);
        TimelineTrack t2 = new TimelineTrack("L2", TrackType.LIGHT);
        model.addTrack(t1);
        model.addTrack(t2);

        PointLight light = PointLight.create(0, 64, 0);
        model.replacePointLight(light.id(), light);

        LightTimelineClip c1 = new LightTimelineClip("C1", 0f, 10f, light.id());
        c1.addKeyframe(new LightKeyframe(0f, light));
        t1.addClip(c1);

        LightTimelineClip c2 = new LightTimelineClip("C2", 2f, 8f, light.id());
        c2.addKeyframe(new LightKeyframe(2f, light));
        t2.addClip(c2);

        // At t=5s both c1 and c2 are active and animated; with no clip selected -> AMBIGUOUS!
        var amb = LightEditContext.resolveAutoKeyTarget(model, light.id(), light.id(), 5f);
        assertEquals(LightEditContext.AutoKeyStatus.AMBIGUOUS, amb.status());
        assertEquals(2, amb.candidateCount());

        // Explicitly selecting c2 resolves unambiguously to c2
        var explicit = LightEditContext.resolveAutoKeyTarget(model, light.id(), c2, 5f);
        assertEquals(LightEditContext.AutoKeyStatus.TARGET, explicit.status());
        assertSame(c2, explicit.clip());

        // At t=1s only c1 is active -> resolves unambiguously to c1
        var single = LightEditContext.resolveAutoKeyTarget(model, light.id(), light.id(), 1f);
        assertEquals(LightEditContext.AutoKeyStatus.TARGET, single.status());
        assertSame(c1, single.clip());
    }

    // LT-03: Track lock and group lock protect editing without affecting playback
    @Test
    void t03_lt03LockSemanticsProtectTrackAndGroupWithoutStoppingPlayback() {
        TimelineModel model = newModel(10f);
        TimelineTrack track = new TimelineTrack("LockedL", TrackType.LIGHT);
        model.addTrack(track);

        PointLight light = PointLight.create(0, 64, 0).inGroup("stage");
        model.replacePointLight(light.id(), light);
        LightTimelineClip clip = new LightTimelineClip("C1", 0f, 10f, light.id());
        clip.addKeyframe(new LightKeyframe(0f, light));
        track.addClip(clip);

        // Lock track -> playback still emits, auto-keying & deletion are blocked
        track.setLocked(true);
        assertEquals(1, LightTimelineSampler.sample(model, 5f).size());
        assertEquals(LightEditContext.AutoKeyStatus.LOCKED,
                LightEditContext.resolveAutoKeyTarget(model, light.id(), clip, 5f).status());
        assertTrue(LightEditContext.isDeletionBlocked(model, light.id()));
        assertFalse(PointLightEditor.deleteLights(model, List.of(light.id())));
        assertNotNull(model.getPointLight(light.id()));
        track.setLocked(false);

        // Lock group -> playback still emits, rename/group-delete/light-delete are blocked
        assertTrue(PointLightEditor.toggleGroupLock(model, "stage"));
        assertTrue(model.getLightGroup("stage").locked());
        assertEquals(1, LightTimelineSampler.sample(model, 5f).size());
        assertFalse(PointLightEditor.renameLight(model, light.id(), "NewName"));
        assertFalse(PointLightEditor.deleteGroup(model, "stage"));
        assertFalse(PointLightEditor.deleteLights(model, List.of(light.id())));

        // Unlock group -> edits allowed again
        assertTrue(PointLightEditor.toggleGroupLock(model, "stage"));
        assertTrue(PointLightEditor.renameLight(model, light.id(), "Renamed"));
        assertEquals("Renamed", model.getPointLight(light.id()).name());
    }

    // Option 1: Duplicate creates unique ID, independent copy, AND a timeline track+clip so copy emits immediately; Undo removes both
    @Test
    void t04_duplicateLightUniqueIdIndependentCreatesClipAndUndoRedo() {
        TimelineModel model = newModel(10f);
        TimelineTrack srcTrack = new TimelineTrack("Arch", TrackType.LIGHT);
        model.addTrack(srcTrack);
        PointLight src = PointLight.createArea(2, 65, 3, 45f, -15f)
                .withRig(new LightRig(true, 50f, 0.25f, 1f, null))
                .inGroup("arch");
        model.replacePointLight(src.id(), src);
        LightTimelineClip srcClip = new LightTimelineClip("Arch", 1f, 8f, src.id());
        srcClip.setFadeIn(1f);
        srcTrack.addClip(srcClip);

        int tracksBefore = model.getTracks().size();
        PointLight copy = PointLightEditor.duplicateLight(model, src, "Copy");
        assertNotNull(copy);
        assertNotEquals(src.id(), copy.id());
        assertEquals(src.group(), copy.group());
        assertEquals(src.rig(), copy.rig());
        assertEquals(tracksBefore + 1, model.getTracks().size(), "Option 1 duplicate creates a corresponding timeline track & clip");
        var copyRefs = LightEditContext.findReferencingClips(model, copy.id());
        assertEquals(1, copyRefs.size());
        assertEquals(1f, copyRefs.getFirst().clip().getStartTime(), 1e-4f);
        assertEquals(8f, copyRefs.getFirst().clip().getEndTime(), 1e-4f);
        assertEquals(1f, copyRefs.getFirst().clip().fadeIn(), 1e-4f);
        assertEquals(2, LightTimelineSampler.sample(model, 5f).size());

        // Undo removes both copy track/clip and copy light cleanly; Redo restores both
        assertTrue(history.undo());
        assertNull(model.getPointLight(copy.id()));
        assertEquals(tracksBefore, model.getTracks().size());
        assertNotNull(model.getPointLight(src.id()));
        assertTrue(history.redo());
        assertEquals(copy, model.getPointLight(copy.id()));
        assertEquals(tracksBefore + 1, model.getTracks().size());
    }

    // Deleting light removes referencing clips atomically, preserves unrelated lights & selections, supports Undo/Redo
    @Test
    void t05_deleteLightCleansClipsPreservesUnrelatedLightsAndUndoRedo() {
        TimelineModel model = newModel(10f);
        TimelineTrack t = new TimelineTrack("L", TrackType.LIGHT);
        model.addTrack(t);
        PointLight a = PointLight.create(0, 64, 0);
        PointLight b = PointLight.create(5, 64, 5);
        model.replacePointLight(a.id(), a);
        model.replacePointLight(b.id(), b);
        LightTimelineClip ca = new LightTimelineClip("CA", 0f, 5f, a.id());
        LightTimelineClip cb = new LightTimelineClip("CB", 5f, 10f, b.id());
        t.addClip(ca);
        t.addClip(cb);

        PointLightEditor.toggleMultiSelect(model, a);
        PointLightEditor.toggleMultiSelect(model, b);
        assertEquals(Set.of(a.id(), b.id()), PointLightEditor.selectedIds(model));

        assertTrue(PointLightEditor.deleteLights(model, List.of(a.id())));
        assertNull(model.getPointLight(a.id()));
        assertFalse(t.getClips().contains(ca));
        assertNotNull(model.getPointLight(b.id()));
        assertTrue(t.getClips().contains(cb));
        // Deleting A must NOT wipe unrelated valid selection B
        assertEquals(Set.of(b.id()), PointLightEditor.selectedIds(model));

        assertTrue(history.undo());
        assertEquals(a, model.getPointLight(a.id()));
        assertTrue(t.getClips().contains(ca));
    }

    // Option 1: Deleting non-last clip keeps light; deleting last clip removes light atomically & Undo restores both
    @Test
    void t06_deleteLastTimelineClipRemovesLightAndUndoRestoresBoth() {
        TimelineModel model = newModel(10f);
        TimelineTrack t = new TimelineTrack("L", TrackType.LIGHT);
        model.addTrack(t);
        PointLight light = PointLight.create(1, 65, 2);
        model.replacePointLight(light.id(), light);
        LightTimelineClip clip1 = new LightTimelineClip("C1", 0f, 4f, light.id());
        LightTimelineClip clip2 = new LightTimelineClip("C2", 5f, 9f, light.id());
        t.addClip(clip1);
        t.addClip(clip2);

        // Deleting first clip keeps light because clip2 still references it
        history.executeCommand(new DeleteClipCommand(model, clip1, t.getClips()));
        assertEquals(light, model.getPointLight(light.id()));

        // Deleting last clip removes light object too; Undo restores both
        history.executeCommand(new DeleteClipCommand(model, clip2, t.getClips()));
        assertTrue(t.getClips().isEmpty());
        assertNull(model.getPointLight(light.id()));

        assertTrue(history.undo());
        assertEquals(light, model.getPointLight(light.id()));
        assertTrue(t.getClips().contains(clip2));
    }

    // Group create, rename, delete (preserving member lights), and Undo/Redo
    @Test
    void t07_groupCreateRenameDeleteKeepMembersAndUndoRedo() {
        TimelineModel model = newModel(10f);
        PointLight a = PointLight.create(0, 64, 0);
        PointLight b = PointLight.create(4, 64, 0);
        model.replacePointLight(a.id(), a);
        model.replacePointLight(b.id(), b);

        assertTrue(PointLightEditor.assignGroup(model, List.of(a, b), "Facade"));
        assertEquals("Facade", model.getPointLight(a.id()).group());
        assertEquals("Facade", model.getPointLight(b.id()).group());

        model.setLightGroup("Facade", new LightGroup(true, 1.5f, LightEffect.NONE, false));
        assertTrue(PointLightEditor.renameGroup(model, "Facade", "Architecture"));
        assertEquals("Architecture", model.getPointLight(a.id()).group());
        assertEquals(1.5f, model.getLightGroup("Architecture").gain(), 1e-4f);
        assertEquals(LightGroup.DEFAULT, model.getLightGroup("Facade"));

        // Deleting group preserves member light objects
        assertTrue(PointLightEditor.deleteGroup(model, "Architecture"));
        assertEquals("", model.getPointLight(a.id()).group());
        assertEquals("", model.getPointLight(b.id()).group());
        assertNotNull(model.getPointLight(a.id()));
        assertNotNull(model.getPointLight(b.id()));

        // Undo restores group and its config
        assertTrue(history.undo());
        assertEquals("Architecture", model.getPointLight(a.id()).group());
        assertEquals(1.5f, model.getLightGroup("Architecture").gain(), 1e-4f);
    }

    // Multi-selection (Ctrl toggle, Shift range, selectGroup) produces zero editRevision dirty and clears on project switch
    @Test
    void t08_multiSelectCtrlShiftGroupZeroDirtyAndProjectSwitchClear() {
        TimelineModel modelA = newModel(10f);
        PointLight l1 = PointLight.create(0, 64, 0).inGroup("G1");
        PointLight l2 = PointLight.create(2, 64, 0).inGroup("G1");
        PointLight l3 = PointLight.create(4, 64, 0);
        modelA.replacePointLight(l1.id(), l1);
        modelA.replacePointLight(l2.id(), l2);
        modelA.replacePointLight(l3.id(), l3);
        List<PointLight> ordered = List.of(l1, l2, l3);

        long revBefore = modelA.getEditRevision();
        PointLightEditor.toggleMultiSelect(modelA, l1);
        PointLightEditor.selectRange(modelA, ordered, l3);
        assertEquals(Set.of(l1.id(), l2.id(), l3.id()), PointLightEditor.selectedIds(modelA));
        assertTrue(PointLightEditor.isMultiSelected(modelA));

        PointLightEditor.selectGroup(modelA, "G1");
        assertEquals(Set.of(l1.id(), l2.id()), PointLightEditor.selectedIds(modelA));
        assertEquals(revBefore, modelA.getEditRevision(), "Selection operations must not dirty the project");

        // Switching to Project B clears old selection automatically
        TimelineModel modelB = newModel(10f);
        assertTrue(PointLightEditor.selectedIds(modelB).isEmpty());
    }

    // Persistence round-trip preserves scheduled duplicated lights and group locked flag
    @Test
    void t09_persistenceRoundTripDuplicatedLightsAndLockedGroups() {
        TimelineModel model = newModel(10f);
        TimelineTrack t = new TimelineTrack("L", TrackType.LIGHT);
        model.addTrack(t);
        PointLight src = PointLight.create(3, 66, 4).inGroup("LockedGrp");
        model.replacePointLight(src.id(), src);
        t.addClip(new LightTimelineClip("Src", 0f, 10f, src.id()));
        model.setLightGroup("LockedGrp", new LightGroup(true, 1.25f, LightEffect.NONE, true));
        PointLight dup = PointLightEditor.duplicateLight(model, src, "Copy");
        assertNotNull(dup);

        String json = TimelineModelPersistence.toCompactJson(
                TimelineModelPersistence.toDTO(model, new TimelineViewportState()));
        TimelineModel restored = newModel(10f);
        TimelineModelPersistence.fromDTO(
                TimelineModelPersistence.fromJson(json), restored, new TimelineViewportState());

        assertEquals(src, restored.getPointLight(src.id()));
        assertEquals(dup, restored.getPointLight(dup.id()));
        assertTrue(restored.getLightGroup("LockedGrp").locked());
        assertEquals(1.25f, restored.getLightGroup("LockedGrp").gain(), 1e-4f);
    }

    // Adding an extra timeline clip for an existing light via scheduleLightOnTimeline supports Undo/Redo
    @Test
    void t10_scheduleAdditionalClipForExistingLightAndUndoRedo() {
        TimelineModel model = newModel(20f);
        model.setCurrentTime(4f);
        PointLight src = PointLight.create(1, 66, 2);
        model.replacePointLight(src.id(), src);

        LightTimelineClip clip = PointLightEditor.scheduleLightOnTimeline(model, src);
        assertNotNull(clip);
        assertEquals(4f, clip.getStartTime(), 1e-4f);
        assertEquals(1, LightEditContext.findReferencingClips(model, src.id()).size());
        assertEquals(1, LightTimelineSampler.sample(model, 5f).size());

        assertTrue(history.undo());
        assertTrue(LightEditContext.findReferencingClips(model, src.id()).isEmpty());
        assertTrue(LightTimelineSampler.sample(model, 5f).isEmpty());

        assertTrue(history.redo());
        assertEquals(1, LightTimelineSampler.sample(model, 5f).size());
    }

    // Regression: constructing LightsPanel must NOT overwrite persisted visible=true in LayoutPersistenceManager
    @Test
    void t11_lightsPanelConstructorDoesNotClobberPersistedVisibility() {
        var layoutMgr = com.director.ui.layout.LayoutPersistenceManager.getInstance();
        layoutMgr.updatePanelVisibility(com.director.ui.PanelId.LIGHTS, true);
        assertEquals(Boolean.TRUE, layoutMgr.getStoredPanelVisibility(com.director.ui.PanelId.LIGHTS));

        var panel = new com.director.ui.panels.LightsPanel();
        assertFalse(panel.isVisible(), "Default visibility before layout restore remains false");
        assertEquals(Boolean.TRUE, layoutMgr.getStoredPanelVisibility(com.director.ui.PanelId.LIGHTS),
                "Constructing LightsPanel must not overwrite stored visibility=true");
    }

    // Regression: emptying a group via ungroup or delete prunes stale LightGroup config and Undo restores it
    @Test
    void t12_emptyGroupConfigCleanedOnUngroupAndDeleteWithUndoRestore() {
        TimelineModel model = newModel(10f);
        PointLight a = PointLight.create(0, 64, 0).inGroup("TempGrp");
        model.replacePointLight(a.id(), a);
        LightGroup customCfg = new LightGroup(true, 1.75f, new LightEffect(LightEffect.Mode.BREATH, 0.4f, 1.5f, 3), false);
        model.setLightGroup("TempGrp", customCfg);

        // Moving last member out of TempGrp prunes TempGrp's config
        assertTrue(PointLightEditor.assignGroup(model, List.of(a), ""));
        assertEquals(LightGroup.DEFAULT, model.getLightGroup("TempGrp"));
        assertTrue(history.undo());
        assertEquals(customCfg, model.getLightGroup("TempGrp"));

        // Deleting last member of TempGrp also prunes TempGrp's config, and Undo restores it
        assertTrue(PointLightEditor.deleteLights(model, List.of(a.id())));
        assertEquals(LightGroup.DEFAULT, model.getLightGroup("TempGrp"));
        assertTrue(history.undo());
        assertEquals(customCfg, model.getLightGroup("TempGrp"));
        assertNotNull(model.getPointLight(a.id()));
    }

    // Regression: renaming a group to an already-existing group name is rejected (no silent merge/overwrite)
    @Test
    void t13_renameGroupRejectsCollisionWithExistingGroup() {
        TimelineModel model = newModel(10f);
        PointLight a = PointLight.create(0, 64, 0).inGroup("GroupA");
        PointLight b = PointLight.create(4, 64, 0).inGroup("GroupB");
        model.replacePointLight(a.id(), a);
        model.replacePointLight(b.id(), b);
        model.setLightGroup("GroupA", new LightGroup(true, 0.5f, LightEffect.NONE, false));
        model.setLightGroup("GroupB", new LightGroup(true, 1.8f, LightEffect.NONE, false));

        assertFalse(PointLightEditor.renameGroup(model, "GroupA", "GroupB"));
        assertEquals("GroupA", model.getPointLight(a.id()).group());
        assertEquals(1.8f, model.getLightGroup("GroupB").gain(), 1e-4f);
    }
}
