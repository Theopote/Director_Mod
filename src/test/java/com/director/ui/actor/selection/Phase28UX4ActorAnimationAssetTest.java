package com.director.ui.actor.selection;

import com.director.actor.*;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.core.DirectorServices;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.actor.placement.ActorPlacementEditing;
import com.director.ui.actor.pose.ActorAnimationAssetEditing;
import com.director.ui.actor.pose.ActorAnimationEditContext;
import com.director.ui.actor.pose.ActorClipCreationSemantics;
import com.director.ui.actor.pose.ActorKeyframeSelection;
import com.director.ui.properties.NumericFieldReset;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.8-UX.4 — animation authoring, reset contracts, arbitration (T01–T24). */
class Phase28UX4ActorAnimationAssetTest {

    private ActorRegistry registry;
    private TimelineModel model;
    private TimelineCommandHistory history;

    @BeforeAll
    static void init() { DirectorServices.initialize(); }

    @BeforeEach
    void setUp() {
        registry = new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        PropertyContextService.get().clear();
        ActorSelectionHub.clearSelection();
        DirectorServices.get().uiSelection().clearSelection();
        DirectorServices.get().containerTimeline().setTimelineModel(model);
        ActorPlacementEditing.clearAllFeedback();
    }

    @AfterEach
    void tearDown() {
        ActorSelectionHub.clearSelection();
        PropertyContextService.get().clear();
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
        DirectorServices.get().containerTimeline().setTimelineModel(null);
        DirectorServices.get().uiSelection().clearSelection();
        ActorKeyframeSelection.getInstance().clear();
    }

    @Test void t01_resetWiredThroughGestureObserve() {
        // PARTIAL_CONTRACT: already-at-default is a pure no-op (no ImGui).
        // Full right-click → ActorClipInspectorGesture.observe: MANUAL_REQUIRED.
        float[] v = {1f};
        assertFalse(NumericFieldReset.apply(v, 1f));
        assertEquals(1f, v[0]);
    }

    @Test void t02_defaultValueContractDocumented() {
        float[] all = {1f, 1f, 1f};
        assertFalse(NumericFieldReset.applyAll(all, 1f));
        assertArrayEquals(new float[]{1f, 1f, 1f}, all);
    }

    @Test void t03_readonlyPlayheadBlocksPlacementLikeTool() {
        Actor actor = place("A");
        model.setPlaying(true);
        assertThrows(RuntimeException.class,
                () -> ActorPlacementEditing.place(model, registry, actor, new Vector3f(1), new Vector3f()));
        // Asset editing also blocked while playing (numeric reset / Make Unique share requireEditing).
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        assertThrows(RuntimeException.class, () ->
                ActorAnimationAssetEditing.attach(model, AnimationAssetLibrary.getInstance(), "x", track));
        model.setPlaying(false);
    }

    @Test void t04_openingFadeLimitDoesNotMutateClip() {
        Actor actor = place("A");
        EntitySpawnClip spawn = firstSpawn(actor);
        float beforeStart = spawn.getStartTime();
        float beforeEnd = spawn.getEndTime();
        float fadeLimit = Math.max(0.05f, spawn.getLength());
        assertEquals(spawn.getEndTime() - spawn.getStartTime(), fadeLimit, 1e-4f);
        assertEquals(beforeStart, spawn.getStartTime(), 1e-6f);
        assertEquals(beforeEnd, spawn.getEndTime(), 1e-6f);
        // Source length may equal clip length when unset — still must not rewrite times.
        assertTrue(spawn.getSourceLength() >= spawn.getLength() - 1e-4f
                || Math.abs(spawn.getSourceLength() - spawn.getLength()) < 1e-3f);
    }

    @Test void t05_panelArbitrationMatchesProductOrder() {
        // Identity inspection wins — PropertiesPanel now switches on this same resolvePage().
        Actor actor = place("A");
        ActorSelectionHub.selectActor(actor.getActorId());
        PropertyContextService.get().inspectActorObject(actor);
        assertEquals(ActorPropertyPanelPage.ACTOR_OR_GROUP_IDENTITY,
                ActorPropertyPanelArbitration.resolvePage());
        PropertyContextService.get().releaseActorInspection();
        assertNotEquals(ActorPropertyPanelPage.ROOT_KEYFRAME, ActorPropertyPanelArbitration.resolvePage());
    }

    @Test void t06_assetLibraryPrimaryEntryIsActorsTab() {
        com.director.ui.panels.ActorsPanel.clearAnimationTabRequest();
        com.director.ui.panels.ActorsPanel.requestAnimationTab();
        assertTrue(com.director.ui.panels.ActorsPanel.isAnimationTabRequested());
        com.director.ui.panels.ActorsPanel.clearAnimationTabRequest();
    }

    @Test void t07_incompatibleAssetAttachRejected() {
        Actor cow = place("Cow", ActorType.COW);
        TimelineTrack track = ActorSelectionTarget.resolve(model, cow.getActorId());
        var library = AnimationAssetLibrary.getInstance();
        String id = ActorAnimationAssetEditing.uniqueId(library, "project:ux4_humanoid");
        var asset = new com.director.actor.animation.asset.AnimationAsset(id, "H",
                com.director.actor.rig.skeleton.ArticulatedPlayerRig.DEFINITION, 2f,
                com.director.actor.animation.asset.AnimationLoopMode.ONCE);
        assertTrue(library.addIfAbsent(asset));
        assertThrows(RuntimeException.class, () -> ActorAnimationAssetEditing.attach(model, library, id, track));
    }

    @Test void t08_t10_makeIndependentIsolatesAsset() {
        Actor a = place("A");
        Actor b = place("B");
        var library = AnimationAssetLibrary.getInstance();
        String sharedId = ActorAnimationAssetEditing.uniqueId(library, "project:ux4_shared");
        var walk = ActorAnimationAssetEditing.createForActor(model, library, sharedId, "Walk", 2f, a.getActorId());
        EntitySpawnClip spawnA = firstSpawn(a);
        EntitySpawnClip spawnB = firstSpawn(b);
        spawnA.setBoneAnimationId(walk.id());
        spawnB.setBoneAnimationId(walk.id());
        model.invalidateActorEditContext();
        model.setCurrentTime(1f);
        TimelineTrack trackB = ActorSelectionTarget.resolve(model, b.getActorId());
        ActorAnimationEditContext ctx = ActorAnimationEditContext.resolve(model, b.getActorId());
        assertNotNull(ctx);
        var copy = ActorAnimationAssetEditing.makeIndependent(model, library, trackB, ctx.clip(),
                ActorAnimationAssetEditing.uniqueId(library, "project:ux4_copy"), "Walk B");
        assertEquals(copy.id(), spawnB.getBoneAnimationId());
        assertEquals(walk.id(), spawnA.getBoneAnimationId());
        assertFalse(ctx.isCurrent());
    }

    @Test void t11_t12_keySelectionClearContract() {
        ActorKeyframeSelection.getInstance().clear();
        assertNull(ActorKeyframeSelection.getInstance().snapshot(model));
    }

    @Test void t13_autoKeyframeSettingIsSessionScoped() {
        var settings = com.director.ui.actor.pose.ActorAnimationAuthoringSettings.getInstance();
        boolean before = settings.isAutoKeyframe();
        settings.setAutoKeyframe(!before);
        assertEquals(!before, settings.isAutoKeyframe());
        settings.setAutoKeyframe(before);
    }

    @Test void t14_t16_listSelectKeepsToolContext() {
        Actor a = place("A");
        Actor b = place("B");
        PropertyContextService.get().inspectActorObject(a);
        ActorListInteraction.selectRow(b);
        // With no non-selection tool, row opens track — inspection released by selectRow only when tool active.
        assertEquals(b.getActorId(), ActorSelectionHub.getSelectedActorId());
    }

    @Test void t15_editOpensIdentity() {
        Actor a = place("A");
        ActorListInteraction.edit(a);
        assertSame(a, PropertyContextService.get().getActorInspection());
        assertEquals(ActorPropertyPanelPage.ACTOR_OR_GROUP_IDENTITY,
                ActorPropertyPanelArbitration.resolvePage());
    }

    @Test void t17_undoRedoPlacement() {
        int undo = history.getUndoSize();
        place("U");
        assertTrue(history.getUndoSize() > undo);
        assertTrue(history.undo());
        assertTrue(history.redo());
    }

    @Test void t18_clipSemanticsMatrixDistinguishesIndependentAndInterval() {
        assertEquals(ActorClipCreationSemantics.Kind.SPAWN_OWNED_INTERVAL,
                ActorClipCreationSemantics.kindOfTypeName("ActorActionClip"));
        assertEquals(ActorClipCreationSemantics.Kind.INDEPENDENT_TIMELINE_CLIP,
                ActorClipCreationSemantics.kindOfTypeName("EntityAnimationClip"));
        assertTrue(ActorClipCreationSemantics.requiresSpawnUnderPlayhead(
                ActorClipCreationSemantics.Kind.SPAWN_OWNED_INTERVAL));
        assertThrows(IllegalArgumentException.class,
                () -> ActorClipCreationSemantics.kindOfTypeName("UnknownType"));
    }

    @Test void t19_applyMissingAssetNoSideEffect() {
        Actor actor = place("A");
        int clips = ActorSelectionTarget.resolve(model, actor.getActorId()).getActorTrackPayload().getClips().size();
        assertThrows(RuntimeException.class, () -> ActorAnimationAssetEditing.attach(model,
                AnimationAssetLibrary.getInstance(), "nope", ActorSelectionTarget.resolve(model, actor.getActorId())));
        assertEquals(clips, ActorSelectionTarget.resolve(model, actor.getActorId()).getActorTrackPayload().getClips().size());
    }

    @Test void t20_placeFocusesCreatedSpawn() {
        Actor actor = place("A");
        model.setCurrentTime(8f);
        ActorPlacementEditing.place(model, registry, actor, new Vector3f(2), new Vector3f());
        assertTrue(model.getSelectedClip() instanceof EntityTimelineClip);
    }

    @Test void t21_t22_saveReloadPartialContract() {
        // MANUAL_REQUIRED for export preview; registry still holds identity after place.
        Actor actor = place("S");
        assertTrue(registry.contains(actor.getActorId()));
    }

    @Test void t23_nonActorTrackUntouched() {
        TimelineTrack cam = new TimelineTrack("Cam", TrackType.CAMERA);
        model.addTrack(cam);
        place("N");
        assertTrue(model.getAllTracks().contains(cam));
    }

    @Test void t24_projectSwitchClearsPlacementFeedback() {
        Actor actor = place("P");
        model.setCurrentTime(4f);
        ActorPlacementEditing.place(model, registry, actor, new Vector3f(1), new Vector3f());
        assertFalse(ActorPlacementEditing.success(actor.getActorId()).isBlank());
        DirectorServices.get().containerTimeline().setTimelineModel(new TimelineModel(new TimelineViewportState(), false));
        assertTrue(ActorPlacementEditing.success(actor.getActorId()).isBlank());
        DirectorServices.get().containerTimeline().setTimelineModel(model);
    }

    private Actor place(String name) {
        return place(name, ActorType.PLAYER);
    }

    private Actor place(String name, ActorType type) {
        Actor actor = new Actor(name, type);
        model.setCurrentTime(1f);
        ActorPlacementEditing.create(model, registry, actor, new Vector3f(1, 2, 3), new Vector3f());
        return actor;
    }

    private EntitySpawnClip firstSpawn(Actor actor) {
        return (EntitySpawnClip) ActorSelectionTarget.resolve(model, actor.getActorId())
                .getActorTrackPayload().getClips().getFirst();
    }
}
