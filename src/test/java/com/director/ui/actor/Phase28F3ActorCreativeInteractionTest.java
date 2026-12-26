package com.director.ui.actor;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.animation.AnimationLibrary;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.prop.ActorPropSlot;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.actor.rig.skeleton.PoseBlendSettings;
import com.director.actor.rig.skeleton.QuadrupedRig;
import com.director.actor.rig.skeleton.VillagerRig;
import com.director.actor.runtime.ActorControlAttribution;
import com.director.actor.runtime.ActorCoordinationFeedback;
import com.director.actor.runtime.ActorEditorOverrides;
import com.director.actor.runtime.ActorPoseFeedback;
import com.director.actor.runtime.ActorRuntimeController;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.EntitySample;
import com.director.ui.actor.pose.ActorAnimationCatalog;
import com.director.ui.actor.pose.ActorAnimationEditingLifecycle;
import com.director.ui.actor.pose.ActorAnimationTryOnSession;
import com.director.ui.actor.track.ActorTrackClipAuthoringService;
import com.director.ui.properties.actor.ActorSpawnContextSummary;
import com.director.ui.properties.actor.ActorWorldToolStatus;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-F.3 behavioral regression suite covering:
 * - Task 01 (F-UX-02): Multi-Spawn prop ownership summary & non-inheritance.
 * - Task 02 (F-UX-03): Root control attribution for RELATION overriding own route.
 * - Task 03 (F-UX-04, F-UX-07): World tool status priority & playback/export suppression.
 * - Task 04: Animation capability levels (DIRECT_EDITABLE / PLAYBACK_MAPPED / INCOMPATIBLE)
 *            and non-destructive actor type-change diagnostics.
 * - Task 06: Unified lifecycle cleanup (play start, cancelTransientWork) without dirty/undo.
 */
class Phase28F3ActorCreativeInteractionTest {

    private TimelineModel model;
    private TimelineCommandHistory history;
    private Actor player;
    private TimelineTrack track;
    private ActorTrack payload;
    private EntitySpawnClip spawn1;
    private EntitySpawnClip spawn2;

    @BeforeEach
    void setUp() {
        ActorRegistryManager.getInstance().clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        ActorAnimationTryOnSession.getInstance().stop();
        ActorRuntimeController.getInstance().setExportSessionActive(false, false);
        ActorEditorOverrides.install(new UiActorEditorOverrideProvider());

        model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(40f);
        model.setCurrentTime(2.0f);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);

        player = new Actor("ActorA", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(player);

        track = new TimelineTrack("Actor: ActorA", TrackType.ACTOR);
        payload = new ActorTrack("ActorA");
        payload.setActorRef(new ActorRef(player.getActorId()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);

        spawn1 = new EntitySpawnClip("Spawn1", 0f, 10f);
        spawn2 = new EntitySpawnClip("Spawn2", 20f, 35f);
        payload.addClip(spawn1);
        payload.addClip(spawn2);
        track.addClip(new EntityTimelineClip(spawn1, payload.getColorRgba()));
        track.addClip(new EntityTimelineClip(spawn2, payload.getColorRgba()));
    }

    @AfterEach
    void tearDown() {
        ActorAnimationEditingLifecycle.cancelTransientWork();
        ActorRuntimeController.getInstance().setExportSessionActive(false, false);
        TimelineCommandBridge.bind(null);
        AnimationAssetLibrary.getEditorInstance().clear();
        ActorRegistryManager.getInstance().clear();
    }

    // ==================== Task 01 (F-UX-02): Multi-Spawn Prop Ownership ====================

    @Test
    void multiSpawnContextDistinguishesOwnedPropsOtherSpawnPropsAndLiveHeldProps() {
        // Attach a prop in Spawn1 at t=2.0s; leave Spawn2 without any props
        model.setCurrentTime(2.0f);
        var prop1 = ActorTrackClipAuthoringService.getInstance()
                .createPropEvent(model, track, EntityActionClip.ActionType.ATTACH_PROP);
        assertNotNull(prop1);
        ((EntityActionClip) prop1.getEntityClip()).setParam("propId", "iron_pickaxe");

        // Summarize Spawn1 at t=3.0s -> 1 owned prop, 0 other-Spawn props, 1 active held prop
        var s1 = ActorSpawnContextSummary.summarize(payload, spawn1, 3.0f);
        assertEquals(1, s1.spawnIndex());
        assertEquals(2, s1.totalSpawns());
        assertTrue(s1.isMultiSpawn());
        assertEquals(1, s1.ownedProps().size());
        assertEquals(0, s1.otherSpawnPropCount());
        assertTrue(s1.playheadInsideSpawn());
        assertTrue(s1.activeHeldProps().containsKey(ActorPropSlot.MAIN_HAND));

        // Summarize Spawn2 at t=22.0s -> 0 owned props, 1 other-Spawn prop, 0 active held props (no inheritance!)
        var s2 = ActorSpawnContextSummary.summarize(payload, spawn2, 22.0f);
        assertEquals(2, s2.spawnIndex());
        assertEquals(2, s2.totalSpawns());
        assertTrue(s2.ownedProps().isEmpty());
        assertEquals(1, s2.otherSpawnPropCount());
        assertTrue(s2.playheadInsideSpawn());
        assertTrue(s2.activeHeldProps().isEmpty(), "Spawn2 must not auto-inherit Spawn1 props");
    }

    // ==================== Task 02 (F-UX-03): FOLLOW Root Control Feedback ====================

    @Test
    void rootControlAttributionExplainsRelationOverridingOwnRoute() {
        var sample = new EntitySample();
        sample.rootControl = EntitySample.RootControl.RELATION;
        sample.speed = 2.0f;
        var motion = ActorCoordinationFeedback.Motion.capture(sample);
        var feedback = new ActorPoseFeedback(2.0f, 1L, java.util.Map.of(), List.of(),
                "", false, 0f, new ActorCoordinationFeedback(motion, null, false, List.of()));

        var withRoute = ActorControlAttribution.rootControlSummary(feedback, true);
        assertEquals(EntitySample.RootControl.RELATION, withRoute.control());
        assertEquals("gui.director.actor.control.tip.root_relation_overrides_route", withRoute.explanationKey());

        var withoutRoute = ActorControlAttribution.rootControlSummary(feedback, false);
        assertEquals("gui.director.actor.control.tip.root_relation", withoutRoute.explanationKey());

        // Route control (no relation) has no override warning
        sample.rootControl = EntitySample.RootControl.ROUTE;
        var routeFeedback = new ActorPoseFeedback(2.0f, 1L, java.util.Map.of(), List.of(),
                "", false, 0f, new ActorCoordinationFeedback(
                        ActorCoordinationFeedback.Motion.capture(sample), null, false, List.of()));
        var routeSummary = ActorControlAttribution.rootControlSummary(routeFeedback, true);
        assertEquals(EntitySample.RootControl.ROUTE, routeSummary.control());
        assertFalse(routeSummary.hasExplanation());
    }

    // ==================== Task 03 (F-UX-04, F-UX-07): World Tool Status ====================

    @Test
    void worldToolStatusResolvesPriorityAndSuppressesDuringPlaybackOrExport() {
        var place = ActorWorldToolStatus.resolve(true, true, true, true, true);
        assertEquals(ActorWorldToolStatus.Mode.PLACE_ACTOR, place.mode());
        assertFalse(place.label().isBlank());
        assertFalse(place.hint().isBlank());

        var pick = ActorWorldToolStatus.resolve(false, true, true, true, true);
        assertEquals(ActorWorldToolStatus.Mode.PICK_LOOK_AT, pick.mode());

        var draw = ActorWorldToolStatus.resolve(false, false, true, true, true);
        assertEquals(ActorWorldToolStatus.Mode.DRAW_PATH, draw.mode());

        var edit = ActorWorldToolStatus.resolve(false, false, false, true, false);
        assertEquals(ActorWorldToolStatus.Mode.EDIT_PATH, edit.mode());

        var pose = ActorWorldToolStatus.resolve(false, false, false, false, true);
        assertEquals(ActorWorldToolStatus.Mode.BONE_GIZMO, pose.mode());

        assertFalse(ActorWorldToolStatus.resolve(false, false, false, false, false).isActive());
        assertFalse(ActorWorldToolStatus.current(true, false).isActive());
        assertFalse(ActorWorldToolStatus.current(false, true).isActive());
    }

    // ==================== Task 04: Compatibility Capabilities & Type-Change Diagnostics ====================

    @Test
    void animationCapabilitiesDistinguishEditableMappedAndIncompatible() {
        var villager = new Actor("VillagerA", ActorType.VILLAGER);
        var cow = new Actor("CowA", ActorType.COW);
        var unboundCustom = new Actor("CustomUnbound", ActorType.CUSTOM);
        ActorRegistryManager.getInstance().registerActor(villager);
        ActorRegistryManager.getInstance().registerActor(cow);
        ActorRegistryManager.getInstance().registerActor(unboundCustom);

        var playerAsset = new AnimationAsset("f3:player_walk", "Player Walk",
                ArticulatedPlayerRig.DEFINITION, 1.0f, AnimationLoopMode.LOOP);
        var villagerAsset = new AnimationAsset("f3:villager_wave", "Villager Wave",
                VillagerRig.DEFINITION, 1.0f, AnimationLoopMode.LOOP);
        var cowAsset = new AnimationAsset("f3:cow_run", "Cow Run",
                QuadrupedRig.DEFINITION, 1.0f, AnimationLoopMode.LOOP);
        AnimationAssetLibrary.getEditorInstance().register(playerAsset);
        AnimationAssetLibrary.getEditorInstance().register(villagerAsset);
        AnimationAssetLibrary.getEditorInstance().register(cowAsset);

        // Villager viewing villager asset -> DIRECT_EDITABLE
        assertEquals(ActorRigCompatibility.CompatibilityLevel.DIRECT_EDITABLE,
                ActorRigCompatibility.evaluateAsset(villager, villagerAsset));
        // Villager viewing player asset -> PLAYBACK_MAPPED (playable/try-on, not directly editable)
        var mapped = ActorRigCompatibility.evaluateAsset(villager, playerAsset);
        assertEquals(ActorRigCompatibility.CompatibilityLevel.PLAYBACK_MAPPED, mapped);
        assertTrue(mapped.canPlay());
        assertTrue(mapped.canTryOn());
        assertFalse(mapped.canEdit());
        // Villager viewing cow asset -> INCOMPATIBLE
        assertEquals(ActorRigCompatibility.CompatibilityLevel.INCOMPATIBLE,
                ActorRigCompatibility.evaluateAsset(villager, cowAsset));
        // Unbound CUSTOM viewing player asset -> INCOMPATIBLE
        assertEquals(ActorRigCompatibility.CompatibilityLevel.INCOMPATIBLE,
                ActorRigCompatibility.evaluateAsset(unboundCustom, playerAsset));

        // Catalog entries expose exact capability level
        var entries = ActorAnimationCatalog.entries(AnimationAssetLibrary.getEditorInstance(),
                AnimationLibrary.getInstance().getAllAnimations(), villager);
        var playerEntry = entries.stream().filter(e -> e.id().equals("f3:player_walk")).findFirst().orElseThrow();
        assertTrue(playerEntry.compatible());
        assertFalse(playerEntry.editable());
        assertEquals(ActorRigCompatibility.CompatibilityLevel.PLAYBACK_MAPPED, playerEntry.compatibilityLevel());
    }

    @Test
    void typeChangeRejectionReportsBlockingAnimationsWithoutMutatingOrDirtying() {
        var playerAsset = new AnimationAsset("f3:player_only_asset", "Hero Swing",
                ArticulatedPlayerRig.DEFINITION, 1.5f, AnimationLoopMode.LOOP);
        AnimationAssetLibrary.getEditorInstance().register(playerAsset);
        spawn1.setPreset(new ActorPresetBinding(playerAsset.id(), true, 1f, PoseBlendSettings.DEFAULT));

        long revBefore = model.getEditRevision();
        int undoBefore = history.getUndoSize();

        // Diagnose PLAYER -> COW: rejected with blocking animation name + suggestion
        var check = ActorRigCompatibility.diagnoseTypeChange(model, player.getActorId(), ActorType.COW);
        assertFalse(check.allowed());
        assertFalse(check.blockingAnimations().isEmpty());
        assertTrue(check.blockingAnimations().get(0).contains("Hero Swing"));
        assertFalse(check.suggestion().isBlank());

        // Attempting ActorPropertyEditing.changeType throws and leaves zero side effects
        assertThrows(IllegalArgumentException.class, () ->
                ActorPropertyEditing.changeType(model, player, ActorType.COW, () -> {}));
        assertEquals(ActorType.PLAYER, player.getType());
        assertEquals(playerAsset.id(), spawn1.getPreset().animationId());
        assertEquals(revBefore, model.getEditRevision());
        assertEquals(undoBefore, history.getUndoSize());
    }

    // ==================== Task 06: Unified Lifecycle Cleanup ====================

    @Test
    void startingPlaybackCancelsTransientTryOnWithoutDirtyOrUndo() {
        var asset = new AnimationAsset("f3:try_on_life", "Try On Life",
                ArticulatedPlayerRig.DEFINITION, 1.0f, AnimationLoopMode.LOOP);
        AnimationAssetLibrary.getEditorInstance().register(asset);

        long revBefore = model.getEditRevision();
        int undoBefore = history.getUndoSize();

        assertTrue(ActorAnimationTryOnSession.getInstance().start(model, player.getActorId(), asset.id()));
        assertTrue(ActorAnimationTryOnSession.getInstance().isActive());

        // Starting playback triggers clearTransientPreviews() -> ActorAnimationEditingLifecycle.cancelTransientWork()
        model.setPlaying(true);
        assertFalse(ActorAnimationTryOnSession.getInstance().isActive());
        model.setPlaying(false);
        assertFalse(ActorAnimationTryOnSession.getInstance().isActive());

        assertEquals(revBefore, model.getEditRevision());
        assertEquals(undoBefore, history.getUndoSize());
    }
}
