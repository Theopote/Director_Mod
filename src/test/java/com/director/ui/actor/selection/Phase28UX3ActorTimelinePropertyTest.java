package com.director.ui.actor.selection;

import com.director.actor.*;
import com.director.core.DirectorServices;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.actor.ActorDeletionService;
import com.director.ui.actor.ActorProjectEditing;
import com.director.ui.actor.group.ActorGroupTimelineCommandService;
import com.director.ui.actor.placement.ActorPlacementEditing;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.selection.SelectionType;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.8-UX.3 — PRE fixes + contextual edit targets (T01–T20). */
class Phase28UX3ActorTimelinePropertyTest {

    private ActorRegistry registry;
    private TimelineModel model;
    private TimelineCommandHistory history;
    private PropertyContextService pcs;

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
        pcs = PropertyContextService.get();
        pcs.clear();
        ActorSelectionHub.clearSelection();
        DirectorServices.get().uiSelection().clearSelection();
        DirectorServices.get().containerTimeline().setTimelineModel(model);
        ActorPlacementEditing.clearAllFeedback();
    }

    @AfterEach
    void tearDown() {
        ActorSelectionHub.clearSelection();
        pcs.clear();
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
        DirectorServices.get().containerTimeline().setTimelineModel(null);
        DirectorServices.get().uiSelection().clearSelection();
    }

    @Test void t01_rejectedPlaceDoesNotReturnFalseSuccess() {
        Actor actor = placeAt(1f, "A");
        model.setPlaying(true);
        assertThrows(RuntimeException.class,
                () -> ActorPlacementEditing.place(model, registry, actor, new Vector3f(1), new Vector3f()));
        assertTrue(ActorPlacementEditing.success(actor.getActorId()).isBlank());
        assertFalse(model.getAllTracks().isEmpty());
        model.setPlaying(false);
    }

    @Test void t02_relocateDoesNotCreateSpawn() {
        Actor bare = new Actor("Bare", ActorType.PLAYER);
        registry.addActorIfAbsent(bare);
        int tracks = model.getAllTracks().size();
        assertThrows(IllegalArgumentException.class,
                () -> ActorPlacementEditing.relocate(model, registry, bare, new Vector3f(1), new Vector3f()));
        assertEquals(tracks, model.getAllTracks().size());
        assertTrue(com.director.actor.query.ActorUsageQuery.findTimelineTracksUsingActor(model, bare.getActorId()).isEmpty());
    }

    @Test void t03_deleteKeepsOtherMultiSelection() {
        Actor a = placeAt(1f, "A");
        Actor b = placeAt(1f, "B");
        TimelineTrack trackA = ActorSelectionTarget.resolve(model, a.getActorId());
        TimelineTrack trackB = ActorSelectionTarget.resolve(model, b.getActorId());
        EntityTimelineClip clipB = (EntityTimelineClip) trackB.getClips().getFirst();
        // Simulate camera clip selection via a non-actor track
        TimelineTrack camera = new TimelineTrack("Cam", TrackType.CAMERA);
        model.addTrack(camera);
        model.clearSelection();
        model.selectItem(trackA, true);
        model.selectItem(clipB, true);
        model.selectItem(camera, true);
        ActorSelectionHub.selectActor(a.getActorId());
        // Hub may change selection — re-apply multi-select after
        model.clearSelection();
        model.selectItem(trackA.getClips().getFirst(), true);
        model.selectItem(clipB, true);
        model.selectItem(camera, true);
        ActorDeletionService.delete(model, registry, a.getActorId());
        assertFalse(model.getSelectedItems().stream().anyMatch(i -> i == trackA || (i instanceof TimelineClip c && c.getParentTrack() == trackA)));
        assertTrue(model.getSelectedItems().contains(clipB));
        assertTrue(model.getSelectedItems().contains(camera));
    }

    @Test void t04_relocateGroupRejectedReturnsZero() {
        Actor a = placeAt(1f, "A");
        ActorGroup group = ActorProjectEditing.createGroup(model, registry, "G");
        ActorProjectEditing.addMembers(model, registry, group, List.of(a.getActorId()));
        model.setPlaying(true);
        assertEquals(0, ActorGroupTimelineCommandService.getInstance()
                .relocateGroup(model, group, new Vec3d(9, 9, 9), 0));
        model.setPlaying(false);
    }

    @Test void t05_identityContext() {
        Actor actor = placeAt(1f, "A");
        ActorSelectionHub.selectActor(actor.getActorId());
        pcs.inspectActorObject(actor);
        assertEquals(ActorEditTargetKind.ACTOR_IDENTITY, ActorEditTargetResolver.resolve());
        assertTrue(ActorEditTargetResolver.shouldShowIdentityParams(ActorEditTargetResolver.resolve()));
    }

    @Test void t06_spawnContext() {
        Actor actor = placeAt(1f, "A");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        EntityTimelineClip wrapper = (EntityTimelineClip) track.getClips().getFirst();
        DirectorServices.get().uiSelection().selectClip(wrapper.getEntityClip());
        assertEquals(ActorEditTargetKind.SPAWN_CLIP, ActorEditTargetResolver.resolve());
        assertTrue(ActorEditTargetResolver.shouldShowSpawnParams(ActorEditTargetKind.SPAWN_CLIP));
        assertFalse(ActorEditTargetResolver.shouldShowIdentityParams(ActorEditTargetKind.SPAWN_CLIP));
    }

    @Test void t07_animationClipContext() {
        EntityAnimationClip anim = new EntityAnimationClip("Anim", 0, 2);
        assertEquals(ActorEditTargetKind.ANIMATION_CLIP, ActorEditTargetResolver.kindForEntity(anim));
    }

    @Test void t08_routeClipContext() {
        ActorRouteClip route = new ActorRouteClip("Route", 0, 2);
        assertEquals(ActorEditTargetKind.ROUTE_CLIP, ActorEditTargetResolver.kindForEntity(route));
    }

    @Test void t09_interactionClipContext() {
        EntityLookAtClip look = new EntityLookAtClip("Look", 0, 1);
        assertEquals(ActorEditTargetKind.RELATION_OR_INTERACTION, ActorEditTargetResolver.kindForEntity(look));
    }

    @Test void t10_switchTargetClearsIntervalInspection() {
        Actor actor = placeAt(1f, "A");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        EntitySpawnClip spawn = (EntitySpawnClip) track.getActorTrackPayload().getClips().getFirst();
        EntityLookAtClip look = new EntityLookAtClip("L", spawn.getStartTime(), spawn.getStartTime() + 1);
        spawn.addLookTarget(look);
        pcs.inspectActorInterval(spawn, look);
        assertNotNull(pcs.inspectedActorInterval(spawn));
        pcs.clearActorInterval();
        ActorSelectionHub.selectActor(actor.getActorId());
        pcs.inspectActorObject(actor);
        assertNull(pcs.inspectedActorInterval(spawn));
        assertEquals(ActorEditTargetKind.ACTOR_IDENTITY, ActorEditTargetResolver.resolve());
    }

    @Test void t11_placeSelectsCreatedSpawn() {
        Actor actor = placeAt(1f, "A");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        EntitySpawnClip late = new EntitySpawnClip("Late", 50, 55);
        track.getActorTrackPayload().addClip(late);
        track.addClip(new EntityTimelineClip(late, track.getActorTrackPayload().getColorRgba()));
        model.setCurrentTime(10f);
        ActorPlacementEditing.place(model, registry, actor, new Vector3f(2), new Vector3f());
        assertEquals(10f, model.getCurrentTime(), 1e-3f);
        assertTrue(model.getSelectedClip() instanceof EntityTimelineClip w
                && Math.abs(((EntitySpawnClip) w.getEntityClip()).getStartTime() - 10f) < 1e-3f);
    }

    @Test void t12_customOnlyShowsCustomAssetsContract() {
        // PARTIAL_CONTRACT: type filter is UI; identity resolver still returns ACTOR_IDENTITY for PLAYER
        Actor actor = new Actor("P", ActorType.PLAYER);
        ActorProjectEditing.createIdentity(model, registry, actor);
        ActorSelectionHub.selectActor(actor.getActorId());
        pcs.inspectActorObject(actor);
        assertEquals(ActorEditTargetKind.ACTOR_IDENTITY, ActorEditTargetResolver.resolve());
        assertNotEquals(ActorType.CUSTOM, actor.getType());
    }

    @Test void t13_makeUniqueEntryRemainsOnSpawnAdapterContract() {
        // PARTIAL_CONTRACT: ActorSpawnPresetPropertyUI.renderIndependentAction still present in adapter
        assertDoesNotThrow(() -> Class.forName(
                "com.director.ui.properties.actor.ActorSpawnPresetPropertyUI"));
    }

    @Test void t14_lockedTrackBlocksAppearance() {
        Actor actor = placeAt(1f, "A");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        track.setLocked(true);
        model.setCurrentTime(8f);
        assertThrows(IllegalArgumentException.class,
                () -> ActorPlacementEditing.place(model, registry, actor, new Vector3f(1), new Vector3f()));
    }

    @Test void t15_deleteUndoRedoContext() {
        Actor a = placeAt(1f, "A");
        Actor b = placeAt(1f, "B");
        ActorSelectionHub.selectActor(a.getActorId());
        ActorDeletionService.delete(model, registry, a.getActorId());
        assertNull(ActorSelectionHub.getSelectedActorId());
        assertTrue(history.undo());
        assertTrue(registry.contains(a.getActorId()));
        assertTrue(history.redo());
        assertFalse(registry.contains(a.getActorId()));
        assertTrue(registry.contains(b.getActorId()));
    }

    @Test void t16_groupAppearanceRegression() {
        Actor a = placeAt(1f, "A");
        Actor b = placeAt(1f, "B");
        ActorGroup group = ActorProjectEditing.createGroup(model, registry, "Gux3");
        ActorProjectEditing.addMembers(model, registry, group, List.of(a.getActorId(), b.getActorId()));
        model.setCurrentTime(12f);
        int undoBefore = history.getUndoSize();
        assertEquals(2, ActorGroupTimelineCommandService.getInstance()
                .placeGroupAppearances(model, group, new Vec3d(1, 1, 1), 0));
        assertEquals(undoBefore + 1, history.getUndoSize());
        assertTrue(history.undo());
        assertEquals(1, ActorSelectionTarget.resolve(model, a.getActorId()).getActorTrackPayload().getClips().size());
    }

    @Test void t17_feedbackClearedOnProjectSwitch() {
        Actor actor = placeAt(1f, "A");
        model.setCurrentTime(3f);
        ActorPlacementEditing.place(model, registry, actor, new Vector3f(1), new Vector3f());
        assertFalse(ActorPlacementEditing.success(actor.getActorId()).isBlank());
        DirectorServices.get().containerTimeline().setTimelineModel(new TimelineModel(new TimelineViewportState(), false));
        assertTrue(ActorPlacementEditing.success(actor.getActorId()).isBlank());
        DirectorServices.get().containerTimeline().setTimelineModel(model);
    }

    @Test void t18_existingCapabilitiesProtected() {
        Actor actor = new Actor("C", ActorType.PLAYER);
        ActorProjectEditing.createIdentity(model, registry, actor);
        ActorPlacementEditing.place(model, registry, actor, new Vector3f(1, 2, 3), new Vector3f(30, 0, 0));
        assertEquals(1, model.getAllTracks().size());
        assertEquals(0f, ((EntitySpawnClip) model.getAllTracks().getFirst()
                .getActorTrackPayload().getClips().getFirst()).getPitchDeg());
    }

    @Test void t19_nonActorTrackUntouched() {
        TimelineTrack camera = new TimelineTrack("Cam", TrackType.CAMERA);
        model.addTrack(camera);
        Actor a = placeAt(1f, "A");
        ActorDeletionService.delete(model, registry, a.getActorId());
        assertTrue(model.getAllTracks().contains(camera));
    }

    @Test void t20_saveReloadContractMarker() {
        // MANUAL_REQUIRED / PARTIAL_CONTRACT: full archive round-trip covered by persistence suites.
        Actor actor = placeAt(1f, "A");
        assertTrue(registry.contains(actor.getActorId()));
        assertNotNull(ActorSelectionTarget.resolve(model, actor.getActorId()));
    }

    private Actor placeAt(float time, String name) {
        Actor actor = new Actor(name, ActorType.PLAYER);
        model.setCurrentTime(time);
        ActorPlacementEditing.create(model, registry, actor, new Vector3f(1, 2, 3), new Vector3f());
        return actor;
    }
}
