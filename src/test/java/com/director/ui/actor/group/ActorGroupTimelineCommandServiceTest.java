package com.director.ui.actor.group;

import com.director.actor.ActorGroup;
import com.director.actor.ActorRef;
import com.director.actor.action.ActorActionType;
import com.director.actor.group.ActorGroupController;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorActionClip;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityClipKeyframe;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.playback.entity.EntityClipSampler;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ActorGroupTimelineCommandServiceTest {
    @Test void groupPlacementMovesOnlyTheSpawnUsedByPlayback() {
        var model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(4);
        var id = UUID.randomUUID();
        var payload = createActorTrackPayload(id);
        model.addTrack(createActorTimelineTrack("Actor", payload));
        var earlier = new EntitySpawnClip("Earlier", 0, 8);
        earlier.setPosition(1, 0, 0);
        earlier.addKeyframe(new EntityClipKeyframe(2));
        var later = new EntitySpawnClip("Later", 3, 8);
        later.setPosition(2, 0, 0);
        payload.addClip(later);
        payload.addClip(earlier);
        var group = new ActorGroup("Group");
        group.addActor(id);
        var history = new com.director.ui.timeline.commands.TimelineCommandHistory();
        com.director.ui.timeline.commands.TimelineCommandBridge.bind(history);

        var sampler = new EntityClipSampler(payload);
        assertEquals(2f, sampler.sampleSnapshot(4).position.x);
        assertEquals(1, ActorGroupTimelineCommandService.getInstance().relocateGroup(model, group,
                new net.minecraft.util.math.Vec3d(20, 0, 0), 0));
        assertEquals(1f, earlier.getPosition().x);
        assertEquals(20f, sampler.sampleSnapshot(4).position.x);
        assertTrue(history.undo());
        assertEquals(2f, sampler.sampleSnapshot(4).position.x);
    }
    @Test void groupPresetsPlayAtStaggeredTimesAndUndoTogether() {
        var library = com.director.actor.animation.asset.AnimationAssetLibrary.getInstance();
        var asset = new com.director.actor.animation.asset.AnimationAsset("test:group-wave", "Wave",
                com.director.actor.rig.skeleton.ArticulatedPlayerRig.DEFINITION, 2f,
                com.director.actor.animation.asset.AnimationLoopMode.ONCE);
        library.register(asset);
        try {
            var model = new TimelineModel(new TimelineViewportState());
            model.setSuppressPersistenceWrites(true);
            model.setCurrentTime(1f);
            var group = new ActorGroup("Wave");
            group.setDelayPolicy(ActorGroup.DelayPolicy.SEQUENTIAL);
            group.setDelayStepSeconds(.25f);
            var tracks = new java.util.ArrayList<TimelineTrack>();
            var spawns = new java.util.ArrayList<com.director.timeline.model.entity.EntitySpawnClip>();
            for (int i = 0; i < 2; i++) {
                UUID id = UUID.randomUUID();
                group.addActor(id);
                var payload = createActorTrackPayload(id);
                var track = createActorTimelineTrack("Actor " + i, payload);
                var spawn = new com.director.timeline.model.entity.EntitySpawnClip("Spawn", 0, 5);
                payload.addClip(spawn);
                track.addClip(new com.director.timeline.model.entity.EntityTimelineClip(spawn, 0));
                model.addTrack(track);
                tracks.add(track);
                spawns.add(spawn);
            }
            var history = new com.director.ui.timeline.commands.TimelineCommandHistory();
            com.director.ui.timeline.commands.TimelineCommandBridge.bind(history);
            var service = ActorGroupTimelineCommandService.getInstance();
            assertEquals(group.getActorIds(), service.previewPresets(model, group, asset.id(), 2f).eligible());
            assertEquals(2, service.createPresetClips(model, group, asset.id(), 2f, false));
            for (int i = 0; i < tracks.size(); i++) {
                var payload = tracks.get(i).getActorTrackPayload();
                float expected = 1f + i * .25f;
                var sampler = new com.director.timeline.playback.entity.EntityClipSampler(payload);
                assertNull(sampler.sampleSnapshot(expected - .01f).animationId);
                assertEquals(asset.id(), sampler.sampleSnapshot(expected + .01f).animationId);
                assertEquals(expected, payload.getClips().getLast().getStartTime());
                assertEquals(0f, spawns.get(i).getStartTime());
                assertNull(spawns.get(i).getPreset());
            }
            assertEquals(1, history.getUndoSize());
            assertTrue(history.undo());
            for (var track : tracks) {
                assertEquals(1, track.getClips().size());
                assertEquals(1, track.getActorTrackPayload().getClips().size());
            }
            assertTrue(history.redo());
            assertEquals(2, tracks.getLast().getClips().size());
        } finally {
            library.remove(asset.id());
        }
    }

    @Test void presetPreviewReportsAnOccupiedWindowAndMissingSpawn() {
        var model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(1f);
        var group = new ActorGroup("Wave");
        UUID occupied = UUID.randomUUID(), absent = UUID.randomUUID();
        group.addActor(occupied);
        group.addActor(absent);
        var occupiedTrack = createActorTimelineTrack("Occupied", createActorTrackPayload(occupied));
        var spawn = new com.director.timeline.model.entity.EntitySpawnClip("Spawn", 0, 5);
        spawn.setPreset(com.director.timeline.model.entity.ActorPresetBinding.select("wave", null));
        occupiedTrack.getActorTrackPayload().addClip(spawn);
        model.addTrack(occupiedTrack);
        model.addTrack(createActorTimelineTrack("Absent", createActorTrackPayload(absent)));
        var service = ActorGroupTimelineCommandService.getInstance();
        var preview = service.previewPresets(model, group, "wave", 2f);
        assertEquals(List.of(
                new ActorGroupTimelineCommandService.SkippedMember(occupied, ActorGroupTimelineCommandService.SkipReason.PRESET_CONFLICT),
                new ActorGroupTimelineCommandService.SkippedMember(absent, ActorGroupTimelineCommandService.SkipReason.NO_PRESET_SPAWN)),
                preview.skipped());
        assertEquals(0, service.createPresetClips(model, group, "wave", 2f, false));
        assertEquals(List.of(spawn), occupiedTrack.getActorTrackPayload().getClips());
    }

    @org.junit.jupiter.api.BeforeEach void registry() {
        com.director.actor.ActorRegistryManager.setRegistry(null);
        com.director.actor.ActorRegistryManager.setRegistry(new com.director.actor.ActorRegistry());
        com.director.ui.timeline.commands.TimelineCommandBridge.bind(
                new com.director.ui.timeline.commands.TimelineCommandHistory());
    }
    @org.junit.jupiter.api.AfterEach void cleanup() {
        com.director.ui.timeline.commands.TimelineCommandBridge.bind(null);
        com.director.actor.ActorRegistryManager.setRegistry(null);
    }


    @Test void explicitTrackSelectionControlsGroupWriteTarget() {
        var model = new TimelineModel(new TimelineViewportState());
        var id = UUID.randomUUID();
        var first = createActorTimelineTrack("First", createActorTrackPayload(id));
        var second = createActorTimelineTrack("Second", createActorTrackPayload(id));
        model.addTrack(first); model.addTrack(second);
        var group = new ActorGroup("Group"); group.addActor(id);
        var service = ActorGroupTimelineCommandService.getInstance();
        assertFalse(service.previewActions(model, group, ActorActionType.IDLE, 2).canExecute());
        addActionSpawn(second);
        model.selectItem(second, false);
        assertEquals(1, service.createActionClips(model, group, ActorActionType.IDLE, 2, 1, false));
        assertTrue(first.getActorTrackPayload().getActionClips().isEmpty());
        assertEquals(1, ownedActions(second.getActorTrackPayload()).size());
    }

    private static final float EPS = 0.0001f;
    private static final ActorGroupController GROUP_CONTROLLER = ActorGroupController.getInstance();

    @Test
    void createActionClipsHonorsSequentialDelay() {
        TimelineModel model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(10.0f);

        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();

        ActorTrack atA = createActorTrackPayload(a);
        ActorTrack atB = createActorTrackPayload(b);
        ActorTrack atC = createActorTrackPayload(c);

        TimelineTrack ta = createActorTimelineTrack("A", atA);
        TimelineTrack tb = createActorTimelineTrack("B", atB);
        TimelineTrack tc = createActorTimelineTrack("C", atC);

        model.addTrack(addActionSpawn(ta));
        model.addTrack(addActionSpawn(tb));
        model.addTrack(addActionSpawn(tc));

        ActorGroup group = new ActorGroup("g");
        group.addActor(a);
        group.addActor(b);
        group.addActor(c);
        group.setDelayPolicy(ActorGroup.DelayPolicy.SEQUENTIAL);
        group.setDelayStepSeconds(0.25f);

        ActorGroupTimelineCommandService svc = ActorGroupTimelineCommandService.getInstance();
        int created = svc.createActionClips(model, group, ActorActionType.WALK, 2.0f, 1.0f, true);
        assertEquals(3, created);

        assertSingleActionClip(atA, 10.0f, 12.0f, ActorActionType.WALK);
        assertSingleActionClip(atB, 10.25f, 12.25f, ActorActionType.WALK);
        assertSingleActionClip(atC, 10.50f, 12.50f, ActorActionType.WALK);
    }

    @Test
    void createActionClipsHonorsWaveDelay() {
        TimelineModel model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(3.0f);

        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        UUID d = UUID.randomUUID();
        UUID e = UUID.randomUUID();

        ActorTrack atA = createActorTrackPayload(a);
        ActorTrack atB = createActorTrackPayload(b);
        ActorTrack atC = createActorTrackPayload(c);
        ActorTrack atD = createActorTrackPayload(d);
        ActorTrack atE = createActorTrackPayload(e);

        model.addTrack(addActionSpawn(createActorTimelineTrack("A", atA)));
        model.addTrack(addActionSpawn(createActorTimelineTrack("B", atB)));
        model.addTrack(addActionSpawn(createActorTimelineTrack("C", atC)));
        model.addTrack(addActionSpawn(createActorTimelineTrack("D", atD)));
        model.addTrack(addActionSpawn(createActorTimelineTrack("E", atE)));

        ActorGroup group = new ActorGroup("g");
        group.addActor(a);
        group.addActor(b);
        group.addActor(c);
        group.addActor(d);
        group.addActor(e);
        group.setDelayPolicy(ActorGroup.DelayPolicy.WAVE);
        group.setDelayStepSeconds(0.1f);

        ActorGroupTimelineCommandService svc = ActorGroupTimelineCommandService.getInstance();
        int created = svc.createActionClips(model, group, ActorActionType.IDLE, 1.0f, 1.0f, true);
        assertEquals(5, created);

        // The center member triggers first, then both sides of each subsequent wave.
        assertSingleActionClip(atA, 3.2f, 4.2f, ActorActionType.IDLE);
        assertSingleActionClip(atB, 3.1f, 4.1f, ActorActionType.IDLE);
        assertSingleActionClip(atC, 3.0f, 4.0f, ActorActionType.IDLE);
        assertSingleActionClip(atD, 3.1f, 4.1f, ActorActionType.IDLE);
        assertSingleActionClip(atE, 3.2f, 4.2f, ActorActionType.IDLE);
    }

    @Test
    void createActionClipsRandomDelayWithinBounds() {
        TimelineModel model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(8.0f);

        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        UUID d = UUID.randomUUID();

        ActorTrack atA = createActorTrackPayload(a);
        ActorTrack atB = createActorTrackPayload(b);
        ActorTrack atC = createActorTrackPayload(c);
        ActorTrack atD = createActorTrackPayload(d);

        model.addTrack(addActionSpawn(createActorTimelineTrack("A", atA)));
        model.addTrack(addActionSpawn(createActorTimelineTrack("B", atB)));
        model.addTrack(addActionSpawn(createActorTimelineTrack("C", atC)));
        model.addTrack(addActionSpawn(createActorTimelineTrack("D", atD)));

        ActorGroup group = new ActorGroup("g");
        group.addActor(a);
        group.addActor(b);
        group.addActor(c);
        group.addActor(d);
        group.setDelayPolicy(ActorGroup.DelayPolicy.RANDOM);
        group.setDelayStepSeconds(0.2f);

        float duration = 2.0f;
        ActorGroupTimelineCommandService svc = ActorGroupTimelineCommandService.getInstance();
        int created = svc.createActionClips(model, group, ActorActionType.RUN, duration, 1.0f, true);
        assertEquals(4, created);

        assertRandomDelayClipBounds(atA, 8.0f, 8.0f + 0.2f, duration, ActorActionType.RUN);
        assertRandomDelayClipBounds(atB, 8.0f, 8.0f + 0.2f, duration, ActorActionType.RUN);
        assertRandomDelayClipBounds(atC, 8.0f, 8.0f + 0.2f, duration, ActorActionType.RUN);
        assertRandomDelayClipBounds(atD, 8.0f, 8.0f + 0.2f, duration, ActorActionType.RUN);
    }

    @Test
    void copyLatestRouteAppliesLineFormationOffset() {
        TimelineModel model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(1.0f);

        UUID sourceId = UUID.randomUUID();
        UUID t1 = UUID.randomUUID();
        UUID t2 = UUID.randomUUID();
        UUID t3 = UUID.randomUUID();

        ActorTrack srcTrack = createActorTrackPayload(sourceId);
        ActorRouteClip srcRoute = new ActorRouteClip("route", 0.0f, 5.0f);
        srcRoute.setWaypoints(List.of(
                new Vector3f(0, 64, 0),
                new Vector3f(0, 64, 10)
        ));
        srcRoute.setSmoothTravel(true);
        srcRoute.setEndpointTurnDuration(.65f);
        srcRoute.setLoopMode(ActorRouteClip.LoopMode.PING_PONG);
        srcRoute.setJumpStart(1f);
        srcRoute.setJumpDuration(0.7f);
        srcRoute.setJumpHeight(0.8f);
        srcTrack.addClip(srcRoute);

        TimelineTrack srcTimeline = createActorTimelineTrack("src", srcTrack);
        TimelineTrack tt1 = createActorTimelineTrack("t1", createActorTrackPayload(t1));
        TimelineTrack tt2 = createActorTimelineTrack("t2", createActorTrackPayload(t2));
        TimelineTrack tt3 = createActorTimelineTrack("t3", createActorTrackPayload(t3));

        model.addTrack(srcTimeline);
        model.addTrack(tt1);
        model.addTrack(tt2);
        model.addTrack(tt3);

        ActorGroup group = new ActorGroup("g");
        group.addActor(t1);
        group.addActor(t2);
        group.addActor(t3);
        group.setFormationType(ActorGroup.FormationType.LINE);
        group.setFormationSpacing(2.0f);
        group.setDelayPolicy(ActorGroup.DelayPolicy.NONE);

        ActorGroupTimelineCommandService svc = ActorGroupTimelineCommandService.getInstance();
        int created = svc.copyLatestRouteFromActor(model, group, sourceId);
        assertEquals(3, created);
        var copied = (ActorRouteClip) tt1.getActorTrackPayload().getClips().getFirst();
        assertEquals(1f, copied.getJumpStart());
        assertEquals(0.7f, copied.getJumpDuration());
        assertEquals(0.8f, copied.getJumpHeight());
        assertTrue(copied.isSmoothTravel());
        assertEquals(.65f,copied.getEndpointTurnDuration());
        assertEquals(srcRoute.getLoopMode(),copied.getLoopMode());

        // Compare against controller formation (single source of truth).
        assertRouteWaypointMatchesFormationOffset(group, srcRoute, tt1.getActorTrackPayload(), t1);
        assertRouteWaypointMatchesFormationOffset(group, srcRoute, tt2.getActorTrackPayload(), t2);
        assertRouteWaypointMatchesFormationOffset(group, srcRoute, tt3.getActorTrackPayload(), t3);
    }

    @Test
    void copyLatestRouteAppliesGridFormationOffset() {
        TimelineModel model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(1.0f);

        UUID sourceId = UUID.randomUUID();
        UUID t1 = UUID.randomUUID();
        UUID t2 = UUID.randomUUID();
        UUID t3 = UUID.randomUUID();
        UUID t4 = UUID.randomUUID();

        ActorTrack srcTrack = createActorTrackPayload(sourceId);
        ActorRouteClip srcRoute = new ActorRouteClip("route", 0.0f, 5.0f);
        srcRoute.setWaypoints(List.of(
                new Vector3f(0, 64, 0),
                new Vector3f(0, 64, 10)
        ));
        srcTrack.addClip(srcRoute);

        TimelineTrack srcTimeline = createActorTimelineTrack("src", srcTrack);
        TimelineTrack tt1 = createActorTimelineTrack("t1", createActorTrackPayload(t1));
        TimelineTrack tt2 = createActorTimelineTrack("t2", createActorTrackPayload(t2));
        TimelineTrack tt3 = createActorTimelineTrack("t3", createActorTrackPayload(t3));
        TimelineTrack tt4 = createActorTimelineTrack("t4", createActorTrackPayload(t4));

        model.addTrack(srcTimeline);
        model.addTrack(tt1);
        model.addTrack(tt2);
        model.addTrack(tt3);
        model.addTrack(tt4);

        ActorGroup group = new ActorGroup("g");
        group.addActor(t1);
        group.addActor(t2);
        group.addActor(t3);
        group.addActor(t4);
        group.setFormationType(ActorGroup.FormationType.GRID);
        group.setFormationSpacing(2.0f);
        group.setDelayPolicy(ActorGroup.DelayPolicy.NONE);

        ActorGroupTimelineCommandService svc = ActorGroupTimelineCommandService.getInstance();
        int created = svc.copyLatestRouteFromActor(model, group, sourceId);
        assertEquals(4, created);

        assertRouteWaypointMatchesFormationOffset(group, srcRoute, tt1.getActorTrackPayload(), t1);
        assertRouteWaypointMatchesFormationOffset(group, srcRoute, tt2.getActorTrackPayload(), t2);
        assertRouteWaypointMatchesFormationOffset(group, srcRoute, tt3.getActorTrackPayload(), t3);
        assertRouteWaypointMatchesFormationOffset(group, srcRoute, tt4.getActorTrackPayload(), t4);
    }

    @Test
    void copyLatestRouteAppliesFollowLeaderFormationOffset() {
        TimelineModel model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(1.0f);

        UUID sourceId = UUID.randomUUID();
        UUID t1 = UUID.randomUUID();
        UUID t2 = UUID.randomUUID();
        UUID t3 = UUID.randomUUID();

        ActorTrack srcTrack = createActorTrackPayload(sourceId);
        ActorRouteClip srcRoute = new ActorRouteClip("route", 0.0f, 5.0f);
        srcRoute.setWaypoints(List.of(
                new Vector3f(0, 64, 0),
                new Vector3f(0, 64, 10)
        ));
        srcTrack.addClip(srcRoute);

        TimelineTrack srcTimeline = createActorTimelineTrack("src", srcTrack);
        TimelineTrack tt1 = createActorTimelineTrack("t1", createActorTrackPayload(t1));
        TimelineTrack tt2 = createActorTimelineTrack("t2", createActorTrackPayload(t2));
        TimelineTrack tt3 = createActorTimelineTrack("t3", createActorTrackPayload(t3));

        model.addTrack(srcTimeline);
        model.addTrack(tt1);
        model.addTrack(tt2);
        model.addTrack(tt3);

        ActorGroup group = new ActorGroup("g");
        group.addActor(t1);
        group.addActor(t2);
        group.addActor(t3);
        group.setFormationType(ActorGroup.FormationType.FOLLOW_LEADER);
        group.setFormationSpacing(1.5f);
        group.setDelayPolicy(ActorGroup.DelayPolicy.NONE);

        ActorGroupTimelineCommandService svc = ActorGroupTimelineCommandService.getInstance();
        int created = svc.copyLatestRouteFromActor(model, group, sourceId);
        assertEquals(3, created);

        var copies = java.util.List.of(tt1, tt2, tt3);
        for (int i = 0; i < copies.size(); i++) {
            var copy = (ActorRouteClip) copies.get(i).getActorTrackPayload().getClips().getFirst();
            assertEquals(srcRoute.getWaypoints(), copy.getWaypoints());
            assertEquals(i * .75f, copy.getStartTime(), EPS);
            assertEquals(5 + i * .75f, copy.getEndTime(), EPS);
        }
    }

    @Test
    void copyLatestRouteAppliesCircleFormationOffset() {
        TimelineModel model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(1.0f);

        UUID sourceId = UUID.randomUUID();
        UUID t1 = UUID.randomUUID();
        UUID t2 = UUID.randomUUID();
        UUID t3 = UUID.randomUUID();

        ActorTrack srcTrack = createActorTrackPayload(sourceId);
        ActorRouteClip srcRoute = new ActorRouteClip("route", 0.0f, 5.0f);
        srcRoute.setWaypoints(List.of(
                new Vector3f(0, 64, 0),
                new Vector3f(0, 64, 10)
        ));
        srcTrack.addClip(srcRoute);

        TimelineTrack srcTimeline = createActorTimelineTrack("src", srcTrack);
        TimelineTrack tt1 = createActorTimelineTrack("t1", createActorTrackPayload(t1));
        TimelineTrack tt2 = createActorTimelineTrack("t2", createActorTrackPayload(t2));
        TimelineTrack tt3 = createActorTimelineTrack("t3", createActorTrackPayload(t3));

        model.addTrack(srcTimeline);
        model.addTrack(tt1);
        model.addTrack(tt2);
        model.addTrack(tt3);

        ActorGroup group = new ActorGroup("g");
        group.addActor(t1);
        group.addActor(t2);
        group.addActor(t3);
        group.setFormationType(ActorGroup.FormationType.CIRCLE);
        group.setFormationSpacing(2.0f);
        group.setDelayPolicy(ActorGroup.DelayPolicy.NONE);

        ActorGroupTimelineCommandService svc = ActorGroupTimelineCommandService.getInstance();
        int created = svc.copyLatestRouteFromActor(model, group, sourceId);
        assertEquals(3, created);

        assertRouteWaypointMatchesFormationOffset(group, srcRoute, tt1.getActorTrackPayload(), t1);
        assertRouteWaypointMatchesFormationOffset(group, srcRoute, tt2.getActorTrackPayload(), t2);
        assertRouteWaypointMatchesFormationOffset(group, srcRoute, tt3.getActorTrackPayload(), t3);
    }

    @Test
    void copyLatestRouteHonorsSequentialDelay() {
        TimelineModel model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(1.0f);

        UUID sourceId = UUID.randomUUID();
        UUID t1 = UUID.randomUUID();
        UUID t2 = UUID.randomUUID();
        UUID t3 = UUID.randomUUID();

        ActorRouteClip source = new ActorRouteClip("route", 2.0f, 6.0f);
        source.setWaypoints(List.of(
                new Vector3f(0, 64, 0),
                new Vector3f(0, 64, 10)
        ));
        ActorTrack srcTrack = createActorTrackPayload(sourceId);
        srcTrack.addClip(source);

        TimelineTrack srcTimeline = createActorTimelineTrack("src", srcTrack);
        TimelineTrack tt1 = createActorTimelineTrack("t1", createActorTrackPayload(t1));
        TimelineTrack tt2 = createActorTimelineTrack("t2", createActorTrackPayload(t2));
        TimelineTrack tt3 = createActorTimelineTrack("t3", createActorTrackPayload(t3));
        model.addTrack(srcTimeline);
        model.addTrack(tt1);
        model.addTrack(tt2);
        model.addTrack(tt3);

        ActorGroup group = new ActorGroup("g");
        group.addActor(t1);
        group.addActor(t2);
        group.addActor(t3);
        group.setDelayPolicy(ActorGroup.DelayPolicy.SEQUENTIAL);
        group.setDelayStepSeconds(0.5f);
        group.setFormationType(ActorGroup.FormationType.FREE);

        ActorGroupTimelineCommandService svc = ActorGroupTimelineCommandService.getInstance();
        int created = svc.copyLatestRouteFromActor(model, group, sourceId);
        assertEquals(3, created);

        assertRouteClipStart(tt1.getActorTrackPayload(), 2.0f);
        assertRouteClipStart(tt2.getActorTrackPayload(), 2.5f);
        assertRouteClipStart(tt3.getActorTrackPayload(), 3.0f);
    }

    @Test
    void copyLatestRouteHonorsWaveDelay() {
        TimelineModel model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(1.0f);

        UUID sourceId = UUID.randomUUID();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        UUID d = UUID.randomUUID();
        UUID e = UUID.randomUUID();

        ActorRouteClip source = new ActorRouteClip("route", 1.0f, 3.0f);
        source.setWaypoints(List.of(
                new Vector3f(0, 64, 0),
                new Vector3f(0, 64, 10)
        ));
        ActorTrack srcTrack = createActorTrackPayload(sourceId);
        srcTrack.addClip(source);

        TimelineTrack srcTimeline = createActorTimelineTrack("src", srcTrack);
        TimelineTrack ta = createActorTimelineTrack("a", createActorTrackPayload(a));
        TimelineTrack tb = createActorTimelineTrack("b", createActorTrackPayload(b));
        TimelineTrack tc = createActorTimelineTrack("c", createActorTrackPayload(c));
        TimelineTrack td = createActorTimelineTrack("d", createActorTrackPayload(d));
        TimelineTrack te = createActorTimelineTrack("e", createActorTrackPayload(e));
        model.addTrack(srcTimeline);
        model.addTrack(ta);
        model.addTrack(tb);
        model.addTrack(tc);
        model.addTrack(td);
        model.addTrack(te);

        ActorGroup group = new ActorGroup("g");
        group.addActor(a);
        group.addActor(b);
        group.addActor(c);
        group.addActor(d);
        group.addActor(e);
        group.setDelayPolicy(ActorGroup.DelayPolicy.WAVE);
        group.setDelayStepSeconds(0.1f);
        group.setFormationType(ActorGroup.FormationType.FREE);

        // Reference delays from controller (ensures "same semantics" guarantee)
        var triggers = GROUP_CONTROLLER.applyDelayPolicy(group, ActorActionType.IDLE, 0.0f);
        float da = triggerTime(triggers, a);
        float db = triggerTime(triggers, b);
        float dc = triggerTime(triggers, c);
        float dd = triggerTime(triggers, d);
        float de = triggerTime(triggers, e);

        ActorGroupTimelineCommandService svc = ActorGroupTimelineCommandService.getInstance();
        int created = svc.copyLatestRouteFromActor(model, group, sourceId);
        assertEquals(5, created);

        assertRouteClipStart(ta.getActorTrackPayload(), 1.0f + da);
        assertRouteClipStart(tb.getActorTrackPayload(), 1.0f + db);
        assertRouteClipStart(tc.getActorTrackPayload(), 1.0f + dc);
        assertRouteClipStart(td.getActorTrackPayload(), 1.0f + dd);
        assertRouteClipStart(te.getActorTrackPayload(), 1.0f + de);
    }

    @Test
    void copyLatestRouteRandomDelayMatchesGroupController() {
        TimelineModel model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(1.0f);

        UUID groupId = UUID.fromString("00000000-0000-0000-0000-000000000007");
        UUID sourceId = UUID.fromString("00000000-0000-0000-0000-000000000100");
        UUID a = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID b = UUID.fromString("00000000-0000-0000-0000-000000000002");
        UUID c = UUID.fromString("00000000-0000-0000-0000-000000000003");

        ActorRouteClip source = new ActorRouteClip("route", 5.0f, 7.0f);
        source.setWaypoints(List.of(
                new Vector3f(0, 64, 0),
                new Vector3f(0, 64, 10)
        ));
        ActorTrack srcTrack = createActorTrackPayload(sourceId);
        srcTrack.addClip(source);

        TimelineTrack srcTimeline = createActorTimelineTrack("src", srcTrack);
        TimelineTrack ta = createActorTimelineTrack("a", createActorTrackPayload(a));
        TimelineTrack tb = createActorTimelineTrack("b", createActorTrackPayload(b));
        TimelineTrack tc = createActorTimelineTrack("c", createActorTrackPayload(c));
        model.addTrack(srcTimeline);
        model.addTrack(ta);
        model.addTrack(tb);
        model.addTrack(tc);

        ActorGroup group = new ActorGroup(groupId, "g");
        group.addActor(a);
        group.addActor(b);
        group.addActor(c);
        group.setDelayPolicy(ActorGroup.DelayPolicy.RANDOM);
        group.setDelayStepSeconds(0.2f);
        group.setFormationType(ActorGroup.FormationType.FREE);

        var triggers = GROUP_CONTROLLER.applyDelayPolicy(group, ActorActionType.IDLE, 0.0f);
        float da = triggerTime(triggers, a);
        float db = triggerTime(triggers, b);
        float dc = triggerTime(triggers, c);

        ActorGroupTimelineCommandService svc = ActorGroupTimelineCommandService.getInstance();
        int created = svc.copyLatestRouteFromActor(model, group, sourceId);
        assertEquals(3, created);

        assertRouteClipStart(ta.getActorTrackPayload(), 5.0f + da);
        assertRouteClipStart(tb.getActorTrackPayload(), 5.0f + db);
        assertRouteClipStart(tc.getActorTrackPayload(), 5.0f + dc);
    }

    private static ActorTrack createActorTrackPayload(UUID actorId) {
        com.director.actor.ActorRegistryManager.getInstance().registerActor(
                new com.director.actor.Actor(actorId, "Actor", com.director.actor.ActorType.PLAYER));
        ActorTrack actorTrack = new ActorTrack("actor");
        actorTrack.setActorRef(new ActorRef(actorId));
        return actorTrack;
    }

    private static TimelineTrack createActorTimelineTrack(String name, ActorTrack payload) {
        TimelineTrack track = new TimelineTrack(name, TrackType.ACTOR);
        track.setActorTrackPayload(payload);
        return track;
    }

    private static TimelineTrack addActionSpawn(TimelineTrack track) {
        var spawn = new EntitySpawnClip("Performance", 0, 30);
        track.getActorTrackPayload().addClip(spawn);
        track.addClip(new com.director.timeline.model.entity.EntityTimelineClip(spawn, 0));
        return track;
    }

    private static List<ActorActionClip> ownedActions(ActorTrack track) {
        return ((EntitySpawnClip) track.getClips().getFirst()).getActionIntervals();
    }

    private static void assertSingleActionClip(ActorTrack track, float start, float end, ActorActionType type) {
        List<ActorActionClip> clips = ownedActions(track);
        assertEquals(1, clips.size());
        ActorActionClip clip = clips.getFirst();
        assertEquals(type, clip.getActionType());
        assertEquals(start, clip.getStartTime(), EPS);
        assertEquals(end, clip.getEndTime(), EPS);
    }

    private static void assertRandomDelayClipBounds(ActorTrack track,
                                                   float minStart,
                                                   float maxStartInclusive,
                                                   float duration,
                                                   ActorActionType type) {
        List<ActorActionClip> clips = ownedActions(track);
        assertEquals(1, clips.size());
        ActorActionClip clip = clips.getFirst();
        assertEquals(type, clip.getActionType());
        assertTrue(clip.getStartTime() >= minStart - EPS, "startTime should be >= base");
        assertTrue(clip.getStartTime() <= maxStartInclusive + EPS, "startTime should be <= base + delayStep * count");
        assertEquals(clip.getStartTime() + duration, clip.getEndTime(), 0.001f);
    }

    private static ActorRouteClip findLatestRouteClip(ActorTrack track) {
        ActorRouteClip latest = null;
        for (var clip : track.getClips()) {
            if (!(clip instanceof ActorRouteClip route)) {
                continue;
            }
            if (latest == null || route.getStartTime() > latest.getStartTime()) {
                latest = route;
            }
        }
        return latest;
    }

    private static float triggerTime(List<ActorGroupController.ActionTrigger> triggers, UUID actorId) {
        for (var t : triggers) {
            if (t.actorId().equals(actorId)) {
                return t.triggerTime();
            }
        }
        fail("Missing trigger for actor " + actorId);
        return 0.0f;
    }

    private static void assertRouteClipStart(ActorTrack track, float expectedStart) {
        ActorRouteClip clip = findLatestRouteClip(track);
        assertNotNull(clip);
        assertEquals(expectedStart, clip.getStartTime(), 0.001f);
    }

    private static void assertRouteWaypointMatchesFormationOffset(ActorGroup group,
                                                                  ActorRouteClip source,
                                                                  ActorTrack targetTrack,
                                                                  UUID targetActorId) {
        ActorRouteClip copy = findLatestRouteClip(targetTrack);
        assertNotNull(copy);

        Vector3f srcFirst = source.getWaypoints().getFirst();
        float yaw = routeHeadingYaw(source);
        var formations = GROUP_CONTROLLER.calculateFormation(
                group,
                new net.minecraft.util.math.Vec3d(srcFirst.x, srcFirst.y, srcFirst.z),
                yaw
        );
        net.minecraft.util.math.Vec3d expected = formationPosition(formations, targetActorId);

        Vector3f actual = copy.getWaypoints().getFirst();
        assertEquals((float) expected.x, actual.x, 0.001f);
        assertEquals((float) expected.y, actual.y, 0.001f);
        assertEquals((float) expected.z, actual.z, 0.001f);
    }

    private static net.minecraft.util.math.Vec3d formationPosition(
            List<ActorGroupController.FormationPosition> positions,
            UUID actorId) {
        for (var p : positions) {
            if (p.actorId().equals(actorId)) {
                return p.position();
            }
        }
        fail("Missing formation position for actor " + actorId);
        return new net.minecraft.util.math.Vec3d(0, 0, 0);
    }

    private static float routeHeadingYaw(ActorRouteClip source) {
        Vector3f forward = new Vector3f(0.0f, 0.0f, 1.0f);
        List<Vector3f> points = source.getWaypoints();
        if (points.size() >= 2) {
            Vector3f first = points.getFirst();
            for (int i = 1; i < points.size(); i++) {
                Vector3f candidate = new Vector3f(points.get(i)).sub(first);
                candidate.y = 0.0f;
                if (candidate.lengthSquared() > 0.0001f) {
                    forward = candidate.normalize();
                    break;
                }
            }
        }
        return (float) Math.toDegrees(Math.atan2(-forward.x, forward.z));
    }

    @Test
    void copyRouteWestwardHeadingUsesMinecraftYawConvention() {
        TimelineModel model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(1.0f);

        UUID sourceId = UUID.randomUUID();
        UUID t1 = UUID.randomUUID();
        UUID t2 = UUID.randomUUID();
        UUID t3 = UUID.randomUUID();

        ActorTrack srcTrack = createActorTrackPayload(sourceId);
        ActorRouteClip srcRoute = new ActorRouteClip("west-route", 0.0f, 5.0f);
        // Heading West (-X): Minecraft yaw = +90 deg.
        srcRoute.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(-10, 64, 0)));
        srcTrack.addClip(srcRoute);

        TimelineTrack tt1 = createActorTimelineTrack("t1", createActorTrackPayload(t1));
        TimelineTrack tt2 = createActorTimelineTrack("t2", createActorTrackPayload(t2));
        TimelineTrack tt3 = createActorTimelineTrack("t3", createActorTrackPayload(t3));
        model.addTrack(createActorTimelineTrack("src", srcTrack));
        model.addTrack(tt1);
        model.addTrack(tt2);
        model.addTrack(tt3);

        ActorGroup group = new ActorGroup("west-line");
        group.addActor(t1);
        group.addActor(t2);
        group.addActor(t3);
        group.setFormationType(ActorGroup.FormationType.LINE);
        group.setFormationSpacing(2.0f);

        assertEquals(3, ActorGroupTimelineCommandService.getInstance().copyLatestRouteFromActor(model, group, sourceId));
        // At yaw=+90 deg, LINE offsets (-2, 0, +2) along local X map to (0, -2), (0, 0), (0, +2) in world Z.
        assertEquals(-2.0f, findLatestRouteClip(tt1.getActorTrackPayload()).getWaypoints().getFirst().z, 0.001f);
        assertEquals(0.0f, findLatestRouteClip(tt2.getActorTrackPayload()).getWaypoints().getFirst().z, 0.001f);
        assertEquals(2.0f, findLatestRouteClip(tt3.getActorTrackPayload()).getWaypoints().getFirst().z, 0.001f);
    }

    @Test
    void freeRouteCopyPreservesSpawnOffsetWhenPlayheadOutsideSpawn() {
        TimelineModel model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(0.0f); // Outside spawns [10, 20]

        UUID sourceId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();

        ActorTrack srcTrack = createActorTrackPayload(sourceId);
        EntitySpawnClip srcSpawn = new EntitySpawnClip("SrcSpawn", 10f, 20f);
        srcSpawn.setPosition(1, 64, 2);
        srcTrack.addClip(srcSpawn);
        ActorRouteClip srcRoute = new ActorRouteClip("route", 12f, 16f);
        srcRoute.setWaypoints(List.of(new Vector3f(1, 64, 2), new Vector3f(1, 64, 12)));
        srcTrack.addClip(srcRoute);

        ActorTrack memTrack = createActorTrackPayload(memberId);
        EntitySpawnClip memSpawn = new EntitySpawnClip("MemSpawn", 10f, 20f);
        memSpawn.setPosition(6, 64, 5);
        memTrack.addClip(memSpawn);

        model.addTrack(createActorTimelineTrack("src", srcTrack));
        model.addTrack(createActorTimelineTrack("mem", memTrack));

        ActorGroup group = new ActorGroup("free-group");
        group.addActor(memberId);
        group.setFormationType(ActorGroup.FormationType.FREE);

        assertEquals(1, ActorGroupTimelineCommandService.getInstance().copyLatestRouteFromActor(model, group, sourceId));
        ActorRouteClip copied = findLatestRouteClip(memTrack);
        assertNotNull(copied);
        assertEquals(new Vector3f(6, 64, 5), copied.getWaypoints().getFirst());
        assertEquals(new Vector3f(6, 64, 15), copied.getWaypoints().get(1));
    }

    @Test void groupActionsUseEachMembersDelayedSpawnAndUndoTogether() {
        var model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(3);
        var group = new ActorGroup("Group");
        group.setDelayPolicy(ActorGroup.DelayPolicy.SEQUENTIAL);
        group.setDelayStepSeconds(.5f);

        var spawns = new java.util.ArrayList<EntitySpawnClip>();
        var tracks = new java.util.ArrayList<TimelineTrack>();
        for (int i = 0; i < 3; i++) {
            var id = UUID.randomUUID();
            group.addActor(id);
            var track = createActorTimelineTrack("Member " + i, createActorTrackPayload(id));
            var spawn = new EntitySpawnClip("Performance", i == 2 ? 5 : 2, i == 2 ? 8 : 4);
            track.getActorTrackPayload().addClip(spawn);
            track.addClip(new com.director.timeline.model.entity.EntityTimelineClip(spawn, 0));
            model.addTrack(track);
            spawns.add(spawn);
            tracks.add(track);
        }

        var history = new com.director.ui.timeline.commands.TimelineCommandHistory();
        com.director.ui.timeline.commands.TimelineCommandBridge.bind(history);
        var service = ActorGroupTimelineCommandService.getInstance();
        var preview = service.previewActions(model, group, ActorActionType.RUN, 2);
        assertEquals(2, preview.eligible().size());
        assertEquals(ActorGroupTimelineCommandService.SkipReason.NO_ACTION_SPAWN, preview.skipped().getFirst().reason());
        assertEquals(2, service.createActionClips(model, group, ActorActionType.RUN, 2, .6f, true));
        assertEquals(3f, spawns.get(0).getActionIntervals().getFirst().getStartTime());
        assertEquals(3.5f, spawns.get(1).getActionIntervals().getFirst().getStartTime());
        assertEquals(4f, spawns.get(1).getActionIntervals().getFirst().getEndTime());
        assertTrue(spawns.get(2).getActionIntervals().isEmpty());
        assertTrue(tracks.stream().allMatch(track -> track.getClips().size() == 1));
        assertEquals(1, history.getUndoSize());
        assertTrue(history.undo());
        assertTrue(spawns.stream().allMatch(spawn -> spawn.getActionIntervals().isEmpty()));
        assertTrue(history.redo());
        assertEquals(ActorActionType.RUN, new EntityClipSampler(tracks.get(1).getActorTrackPayload()).sampleSnapshot(3.75f).action);
    }

    @Test
    void previewPlacementSkipsMembersWithoutActiveSpawnAtPlayhead() {
        var model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(1.0f);
        var group = new ActorGroup("RelocateCheck");
        UUID presentId = UUID.randomUUID();
        UUID absentId = UUID.randomUUID();
        group.addActor(presentId);
        group.addActor(absentId);

        var t1 = addActionSpawn(createActorTimelineTrack("Present", createActorTrackPayload(presentId)));
        var t2 = createActorTimelineTrack("Absent", createActorTrackPayload(absentId));
        var futureSpawn = new EntitySpawnClip("Future", 5f, 10f);
        t2.getActorTrackPayload().addClip(futureSpawn);
        t2.addClip(new com.director.timeline.model.entity.EntityTimelineClip(futureSpawn, 0));
        model.addTrack(t1);
        model.addTrack(t2);

        var preview = ActorGroupTimelineCommandService.getInstance().previewPlacement(model, group);
        assertEquals(List.of(presentId), preview.eligible());
        assertEquals(1, preview.skipped().size());
        assertEquals(ActorGroupTimelineCommandService.SkipReason.NO_ACTION_SPAWN, preview.skipped().getFirst().reason());
    }

    @Test
    void bindLeaderRelationsSupportsFollowChainAndLineRelativeWithSingleUndo() {
        var model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(1.0f);
        var history = new com.director.ui.timeline.commands.TimelineCommandHistory();
        com.director.ui.timeline.commands.TimelineCommandBridge.bind(history);

        var group = new ActorGroup("Squad");
        group.setFormationType(ActorGroup.FormationType.FOLLOW_LEADER);
        group.setFormationSpacing(2.5f);
        UUID leader = UUID.randomUUID();
        UUID f1 = UUID.randomUUID();
        UUID f2 = UUID.randomUUID();
        group.addActor(leader);
        group.addActor(f1);
        group.addActor(f2);

        var tLeader = addActionSpawn(createActorTimelineTrack("Leader", createActorTrackPayload(leader)));
        var t1 = addActionSpawn(createActorTimelineTrack("F1", createActorTrackPayload(f1)));
        var t2 = addActionSpawn(createActorTimelineTrack("F2", createActorTrackPayload(f2)));
        model.addTrack(tLeader);
        model.addTrack(t1);
        model.addTrack(t2);

        var svc = ActorGroupTimelineCommandService.getInstance();
        int bound = svc.bindLeaderRelations(model, group);
        assertEquals(2, bound);
        var rel1 = t1.getActorTrackPayload().getClips().stream()
                .filter(com.director.timeline.model.entity.ActorRelationClip.class::isInstance)
                .map(com.director.timeline.model.entity.ActorRelationClip.class::cast).findFirst().orElseThrow();
        var rel2 = t2.getActorTrackPayload().getClips().stream()
                .filter(com.director.timeline.model.entity.ActorRelationClip.class::isInstance)
                .map(com.director.timeline.model.entity.ActorRelationClip.class::cast).findFirst().orElseThrow();
        assertEquals(com.director.timeline.model.entity.ActorRelationClip.RelationType.FOLLOW, rel1.getRelationType());
        assertEquals(leader, rel1.getTargetActorId());
        assertEquals(2.5f, rel1.getDistance(), 1e-4f);
        assertEquals(f1, rel2.getTargetActorId(), "FOLLOW_LEADER should chain member #3 to member #2");

        assertTrue(history.undo());
        assertTrue(t1.getActorTrackPayload().getClips().stream()
                .noneMatch(com.director.timeline.model.entity.ActorRelationClip.class::isInstance));
        assertTrue(t2.getActorTrackPayload().getClips().stream()
                .noneMatch(com.director.timeline.model.entity.ActorRelationClip.class::isInstance));
    }

    @Test
    void createGroupPropEventsAppliesDelayPolicyAndCalibratedHoldPose() {
        var model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(2.0f);
        var history = new com.director.ui.timeline.commands.TimelineCommandHistory();
        com.director.ui.timeline.commands.TimelineCommandBridge.bind(history);

        var group = new ActorGroup("Guards");
        group.setDelayPolicy(ActorGroup.DelayPolicy.SEQUENTIAL);
        group.setDelayStepSeconds(0.5f);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        group.addActor(a);
        group.addActor(b);

        var tA = addActionSpawn(createActorTimelineTrack("GuardA", createActorTrackPayload(a)));
        var tB = addActionSpawn(createActorTimelineTrack("GuardB", createActorTrackPayload(b)));
        model.addTrack(tA);
        model.addTrack(tB);

        var svc = ActorGroupTimelineCommandService.getInstance();
        int equipped = svc.createGroupPropEvents(model, group, "iron_sword", com.director.actor.prop.ActorPropSlot.MAIN_HAND);
        assertEquals(2, equipped);
        var actA = tA.getActorTrackPayload().getClips().stream()
                .filter(com.director.timeline.model.entity.EntityActionClip.class::isInstance)
                .map(com.director.timeline.model.entity.EntityActionClip.class::cast).findFirst().orElseThrow();
        var actB = tB.getActorTrackPayload().getClips().stream()
                .filter(com.director.timeline.model.entity.EntityActionClip.class::isInstance)
                .map(com.director.timeline.model.entity.EntityActionClip.class::cast).findFirst().orElseThrow();
        assertEquals(2.0f, actA.getStartTime(), 1e-4f);
        assertEquals(2.5f, actB.getStartTime(), 1e-4f);
        assertEquals("HAND", actA.getParams().get("itemPose"));
        assertEquals(-90f, ((Number) actA.getParams().get("rotationZ")).floatValue(), 1e-4f);

        assertTrue(history.undo());
        assertTrue(tA.getActorTrackPayload().getClips().stream()
                .noneMatch(com.director.timeline.model.entity.EntityActionClip.class::isInstance));
    }

    @Test
    void shiftGroupTimePreservesDelayOffsetsClampsAtZeroAndUndoesInOneStep() {
        var model = new TimelineModel(new TimelineViewportState());
        var history = new com.director.ui.timeline.commands.TimelineCommandHistory();
        com.director.ui.timeline.commands.TimelineCommandBridge.bind(history);

        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        var group = new ActorGroup("Squad");
        group.addActor(a);
        group.addActor(b);

        var tA = createActorTimelineTrack("A", createActorTrackPayload(a));
        var tB = createActorTimelineTrack("B", createActorTrackPayload(b));
        var sA = new EntitySpawnClip("SpawnA", 1.0f, 5.0f);
        var sB = new EntitySpawnClip("SpawnB", 2.5f, 6.5f);
        tA.getActorTrackPayload().addClip(sA);
        tA.addClip(new com.director.timeline.model.entity.EntityTimelineClip(sA, 0xFFFFFFFF));
        tB.getActorTrackPayload().addClip(sB);
        tB.addClip(new com.director.timeline.model.entity.EntityTimelineClip(sB, 0xFFFFFFFF));
        model.addTrack(tA);
        model.addTrack(tB);

        var svc = ActorGroupTimelineCommandService.getInstance();
        var range = svc.computeGroupTimeRange(model, group);
        assertEquals(1.0f, range.startTime(), 1e-4f);
        assertEquals(6.5f, range.endTime(), 1e-4f);
        assertEquals(2, range.clipCount());
        assertEquals(2, range.memberTrackCount());

        // Shift forward by +3.0s
        int shifted = svc.shiftGroupTime(model, group, 3.0f);
        assertEquals(2, shifted);
        assertEquals(4.0f, sA.getStartTime(), 1e-4f);
        assertEquals(8.0f, sA.getEndTime(), 1e-4f);
        assertEquals(5.5f, sB.getStartTime(), 1e-4f);
        assertEquals(9.5f, sB.getEndTime(), 1e-4f);

        // Shift backward past t=0: clamped by minStart (4.0s), preserving 1.5s relative delay!
        int clamped = svc.shiftGroupTime(model, group, -10.0f);
        assertEquals(2, clamped);
        assertEquals(0.0f, sA.getStartTime(), 1e-4f);
        assertEquals(1.5f, sB.getStartTime(), 1e-4f);

        // Undo back to +3.0s, then undo back to original
        assertTrue(history.undo());
        assertEquals(4.0f, sA.getStartTime(), 1e-4f);
        assertEquals(5.5f, sB.getStartTime(), 1e-4f);
        assertTrue(history.undo());
        assertEquals(1.0f, sA.getStartTime(), 1e-4f);
        assertEquals(2.5f, sB.getStartTime(), 1e-4f);
    }

    @Test
    void adjustGroupDurationMuteLockAndSelectClipsWorkAtomically() {
        var model = new TimelineModel(new TimelineViewportState());
        var history = new com.director.ui.timeline.commands.TimelineCommandHistory();
        com.director.ui.timeline.commands.TimelineCommandBridge.bind(history);

        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        var group = new ActorGroup("Chorus");
        group.addActor(a);
        group.addActor(b);

        var tA = createActorTimelineTrack("A", createActorTrackPayload(a));
        var tB = createActorTimelineTrack("B", createActorTrackPayload(b));
        var sA = new EntitySpawnClip("SpawnA", 1.0f, 5.0f);
        var sB = new EntitySpawnClip("SpawnB", 2.0f, 6.0f);
        tA.getActorTrackPayload().addClip(sA);
        tA.addClip(new com.director.timeline.model.entity.EntityTimelineClip(sA, 0xFFFFFFFF));
        tB.getActorTrackPayload().addClip(sB);
        tB.addClip(new com.director.timeline.model.entity.EntityTimelineClip(sB, 0xFFFFFFFF));
        model.addTrack(tA);
        model.addTrack(tB);

        var svc = ActorGroupTimelineCommandService.getInstance();

        // Uniform duration
        assertEquals(2, svc.setGroupSpawnDuration(model, group, 8.0f));
        assertEquals(9.0f, sA.getEndTime(), 1e-4f);
        assertEquals(10.0f, sB.getEndTime(), 1e-4f);
        assertTrue(history.undo());
        assertEquals(5.0f, sA.getEndTime(), 1e-4f);
        assertEquals(6.0f, sB.getEndTime(), 1e-4f);

        // Extend end time
        assertEquals(2, svc.adjustGroupSpawnEnd(model, group, 2.5f));
        assertEquals(7.5f, sA.getEndTime(), 1e-4f);
        assertEquals(8.5f, sB.getEndTime(), 1e-4f);
        assertTrue(history.undo());
        assertEquals(5.0f, sA.getEndTime(), 1e-4f);

        // Whole-group mute + undo
        assertEquals(2, svc.setGroupTracksMuted(model, group, true));
        assertTrue(tA.isMuted() && tB.isMuted());
        assertTrue(history.undo());
        assertFalse(tA.isMuted() || tB.isMuted());

        // Whole-group lock + undo
        assertEquals(2, svc.setGroupTracksLocked(model, group, true));
        assertTrue(tA.isLocked() && tB.isLocked());
        assertTrue(history.undo());
        assertFalse(tA.isLocked() || tB.isLocked());

        // Select all group clips
        assertEquals(2, svc.selectAllGroupClips(model, group));
        assertEquals(2, model.getSelectedItems().size());
    }

    @Test
    void actorGroupTimelineFoldersDefaultCompoundRowAndDrillInIsolation() {
        var model = new TimelineModel(new TimelineViewportState());
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        UUID outsider = UUID.randomUUID();
        var group = new ActorGroup("Dancers");
        group.addActor(a);
        group.addActor(b);
        group.addActor(c);
        com.director.actor.ActorRegistryManager.getInstance().registerGroup(group);

        var tA = createActorTimelineTrack("A", createActorTrackPayload(a));
        var tB = createActorTimelineTrack("B", createActorTrackPayload(b));
        var tC = createActorTimelineTrack("C", createActorTrackPayload(c));
        var tOut = createActorTimelineTrack("Outsider", createActorTrackPayload(outsider));
        model.addTrack(tA);
        model.addTrack(tB);
        model.addTrack(tC);
        model.addTrack(tOut);

        var folders = new com.director.ui.timeline.render.ActorGroupTimelineFolders();
        // Main Timeline (default): group collapses to 1 compound row; outsider stays normal
        folders.prepare(model);
        assertFalse(folders.isInGroupIsolation());
        assertTrue(folders.isCompoundGroupAnchor(tA));
        assertFalse(folders.isTrackHidden(tA));
        assertTrue(folders.isTrackHidden(tB));
        assertTrue(folders.isTrackHidden(tC));
        assertFalse(folders.isTrackHidden(tOut));

        // Drill-In Isolation: only group members are visible as normal tracks; outsider is hidden
        folders.enterGroup(group.getGroupId());
        folders.prepare(model);
        assertTrue(folders.isInGroupIsolation());
        assertFalse(folders.isCompoundGroupAnchor(tA));
        assertFalse(folders.isTrackHidden(tA));
        assertFalse(folders.isTrackHidden(tB));
        assertFalse(folders.isTrackHidden(tC));
        assertTrue(folders.isTrackHidden(tOut));

        // Exit isolation returns to Main Timeline compound row
        folders.exitGroup();
        folders.prepare(model);
        assertFalse(folders.isInGroupIsolation());
        assertTrue(folders.isCompoundGroupAnchor(tA));
        assertTrue(folders.isTrackHidden(tB));
        assertFalse(folders.isTrackHidden(tOut));
    }

    @Test
    void actorGroupGizmoRotateAndAtomicCommitUndoCleanly() {
        // Verify Minecraft yaw rotation (+90° maps +Z forward to -X)
        var rotated = ActorGroupGizmoController.rotateOffsetXZ(new net.minecraft.util.math.Vec3d(0, 1.5, 2.0), 90.0);
        assertEquals(-2.0, rotated.x, 1e-4);
        assertEquals(1.5, rotated.y, 1e-4);
        assertEquals(0.0, rotated.z, 1e-4);

        var model = new TimelineModel(new TimelineViewportState());
        var history = new com.director.ui.timeline.commands.TimelineCommandHistory();
        com.director.ui.timeline.commands.TimelineCommandBridge.bind(history);

        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        var tA = createActorTimelineTrack("A", createActorTrackPayload(a));
        var tB = createActorTimelineTrack("B", createActorTrackPayload(b));
        var sA = new EntitySpawnClip("SpawnA", 0f, 5f);
        sA.setPosition(10f, 64f, 10f);
        sA.setYawDeg(0f);
        var sB = new EntitySpawnClip("SpawnB", 0f, 5f);
        sB.setPosition(12f, 64f, 10f);
        sB.setYawDeg(0f);
        tA.getActorTrackPayload().addClip(sA);
        tA.addClip(new com.director.timeline.model.entity.EntityTimelineClip(sA, 0xFFFFFFFF));
        tB.getActorTrackPayload().addClip(sB);
        tB.addClip(new com.director.timeline.model.entity.EntityTimelineClip(sB, 0xFFFFFFFF));
        model.addTrack(tA);
        model.addTrack(tB);

        var transforms = List.of(
                new ActorGroupGizmoController.MemberTransform(a, tA, sA,
                        new Vector3f(10f, 64f, 10f), 0f, new Vector3f(15f, 65f, 12f), 45f),
                new ActorGroupGizmoController.MemberTransform(b, tB, sB,
                        new Vector3f(12f, 64f, 10f), 0f, new Vector3f(17f, 65f, 12f), 45f)
        );
        assertEquals(2, ActorGroupGizmoController.commitGroupTransform(model, transforms, "Move actor group"));
        assertEquals(15f, sA.getPosition().x, 1e-4f);
        assertEquals(45f, sA.getYawDeg(), 1e-4f);
        assertEquals(17f, sB.getPosition().x, 1e-4f);

        // Single undo restores both members atomically
        assertTrue(history.undo());
        assertEquals(10f, sA.getPosition().x, 1e-4f);
        assertEquals(0f, sA.getYawDeg(), 1e-4f);
        assertEquals(12f, sB.getPosition().x, 1e-4f);
        assertEquals(0f, sB.getYawDeg(), 1e-4f);
    }

    @Test
    void batchCreateCloneTemplateAndDeleteGroupWithMembersUndoCleanly() {
        var model = new TimelineModel(new TimelineViewportState());
        var history = new com.director.ui.timeline.commands.TimelineCommandHistory();
        com.director.ui.timeline.commands.TimelineCommandBridge.bind(history);
        var registry = com.director.actor.ActorRegistryManager.getInstance();

        var group = com.director.ui.actor.ActorProjectEditing.createGroup(model, registry, "Guards");

        // 1. Batch create 3 actors directly inside the group
        var created = com.director.ui.actor.ActorProjectEditing.createAndAddMembers(
                model, registry, group, com.director.actor.ActorType.PLAYER, 3);
        assertEquals(3, created.size());
        assertEquals(3, group.size());
        for (var a : created) {
            assertTrue(registry.contains(a.getActorId()));
            assertTrue(group.containsActor(a.getActorId()));
        }
        assertTrue(history.undo());
        assertEquals(0, group.size());
        for (var a : created) assertFalse(registry.contains(a.getActorId()));
        assertTrue(history.redo());
        assertEquals(3, group.size());

        // 2. Deep-clone a configured template actor (with skin + custom rig/model) into the group
        var template = new com.director.actor.Actor("Knight", com.director.actor.ActorType.CUSTOM);
        template.setSkinFileName("skins/knight.png");
        template.setCustomRigId("project:knight_rig");
        template.setCustomModelId("project:knight_model");
        registry.registerActor(template);

        var clones = com.director.ui.actor.ActorProjectEditing.cloneAndAddMembers(
                model, registry, group, template, 2, true);
        assertEquals(2, clones.size());
        assertEquals(6, group.size()); // 3 created + template + 2 clones
        assertTrue(group.containsActor(template.getActorId()));
        for (var clone : clones) {
            assertEquals("skins/knight.png", clone.getSkinFileName());
            assertEquals("project:knight_rig", clone.getCustomRigId());
            assertEquals("project:knight_model", clone.getCustomModelId());
            assertTrue(group.containsActor(clone.getActorId()));
        }

        // 3. Put one member into a second group so we verify shared members are preserved on cascade delete
        var otherGroup = com.director.ui.actor.ActorProjectEditing.createGroup(model, registry, "VIP");
        com.director.ui.actor.ActorProjectEditing.setMembership(model, registry, otherGroup, template.getActorId(), true);

        // Give one exclusive member a timeline track
        var exclusiveActor = clones.getFirst();
        var exclusiveTrack = createActorTimelineTrack("Knight_1", createActorTrackPayload(exclusiveActor.getActorId()));
        model.addTrack(exclusiveTrack);
        assertEquals(1, model.getTrackCount());

        int deletedCount = com.director.ui.actor.ActorProjectEditing.deleteGroupWithMembers(model, registry, group, () -> {});
        assertEquals(5, deletedCount); // 6 members minus 1 shared template
        assertFalse(registry.containsGroup(group.getGroupId()));
        assertTrue(registry.contains(template.getActorId()), "Actor shared with another group must be preserved");
        assertFalse(registry.contains(exclusiveActor.getActorId()));
        assertEquals(0, model.getTrackCount(), "Deleted member's timeline track must be removed");

        // Single undo restores the group, all 5 exclusive actors, AND the removed timeline track
        assertTrue(history.undo());
        assertTrue(registry.containsGroup(group.getGroupId()));
        assertTrue(registry.contains(exclusiveActor.getActorId()));
        assertEquals(1, model.getTrackCount());
    }

    @Test
    void groupKeyframesAndThreeRotationModesWorkAtomically() {
        // 1. Verify all 3 rotation pivot modes
        var base = new net.minecraft.util.math.Vec3d(0, 64, 2);
        var pivot = new net.minecraft.util.math.Vec3d(0, 64, 0);
        // GROUP_CENTER: orbits pos (-2, 64, 0) AND rotates yaw (+90)
        var posGroup = ActorGroupGizmoController.computeRotatedPosition(base, pivot, 90.0, ActorGroupGizmoController.RotatePivotMode.GROUP_CENTER);
        assertEquals(-2.0, posGroup.x, 1e-4);
        assertEquals(0.0, posGroup.z, 1e-4);
        assertEquals(90f, ActorGroupGizmoController.computeRotatedYaw(0f, 90.0, ActorGroupGizmoController.RotatePivotMode.GROUP_CENTER), 1e-4f);
        // INDIVIDUAL_ORIGINS: keeps pos fixed (0, 64, 2) AND rotates yaw (+90)
        var posInd = ActorGroupGizmoController.computeRotatedPosition(base, pivot, 90.0, ActorGroupGizmoController.RotatePivotMode.INDIVIDUAL_ORIGINS);
        assertEquals(0.0, posInd.x, 1e-4);
        assertEquals(2.0, posInd.z, 1e-4);
        assertEquals(90f, ActorGroupGizmoController.computeRotatedYaw(0f, 90.0, ActorGroupGizmoController.RotatePivotMode.INDIVIDUAL_ORIGINS), 1e-4f);
        // ORBIT_ONLY: orbits pos (-2, 64, 0) AND keeps original yaw (0)
        var posOrbit = ActorGroupGizmoController.computeRotatedPosition(base, pivot, 90.0, ActorGroupGizmoController.RotatePivotMode.ORBIT_ONLY);
        assertEquals(-2.0, posOrbit.x, 1e-4);
        assertEquals(0f, ActorGroupGizmoController.computeRotatedYaw(0f, 90.0, ActorGroupGizmoController.RotatePivotMode.ORBIT_ONLY), 1e-4f);

        // 2. Verify record, move, interpolation, auto-key commit, delete + single-step undo
        var model = new TimelineModel(new TimelineViewportState());
        var history = new com.director.ui.timeline.commands.TimelineCommandHistory();
        com.director.ui.timeline.commands.TimelineCommandBridge.bind(history);

        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        var group = new ActorGroup("March");
        group.addActor(a);
        group.addActor(b);

        var tA = createActorTimelineTrack("A", createActorTrackPayload(a));
        var tB = createActorTimelineTrack("B", createActorTrackPayload(b));
        var sA = new EntitySpawnClip("SpawnA", 0f, 10f);
        sA.setPosition(0f, 64f, 0f);
        var sB = new EntitySpawnClip("SpawnB", 0f, 10f);
        sB.setPosition(2f, 64f, 0f);
        tA.getActorTrackPayload().addClip(sA);
        tA.addClip(new com.director.timeline.model.entity.EntityTimelineClip(sA, 0xFFFFFFFF));
        tB.getActorTrackPayload().addClip(sB);
        tB.addClip(new com.director.timeline.model.entity.EntityTimelineClip(sB, 0xFFFFFFFF));
        model.addTrack(tA);
        model.addTrack(tB);

        var svc = ActorGroupTimelineCommandService.getInstance();
        assertFalse(svc.hasGroupKeyframes(model, group));

        model.setCurrentTime(1.0f);
        assertEquals(2, svc.recordGroupKeyframeAtPlayhead(model, group));
        assertTrue(svc.hasGroupKeyframes(model, group));
        var markers = svc.collectGroupKeyframes(model, group);
        assertEquals(1, markers.size());
        assertEquals(1.0f, markers.getFirst().time(), 1e-4f);
        assertEquals(2, markers.getFirst().memberCount());

        // Auto-keyframe commit at t=4.0s
        assertEquals(2, ActorGroupGizmoController.commitGroupKeyframeTransforms(model, List.of(
                new ActorGroupGizmoController.KeyframeCommit(tA, sA, 4.0f, new Vector3f(5f, 64f, 0f), new Vector3f(90f, 0f, 0f), new Vector3f(1f, 1f, 1f)),
                new ActorGroupGizmoController.KeyframeCommit(tB, sB, 4.0f, new Vector3f(7f, 64f, 0f), new Vector3f(90f, 0f, 0f), new Vector3f(1f, 1f, 1f))
        ), "Move actor group"));
        assertEquals(2, svc.collectGroupKeyframes(model, group).size());

        // Move group keyframe from 4.0s to 6.0s + change interpolation to EASE_IN_OUT
        assertEquals(2, svc.moveGroupKeyframe(model, group, 4.0f, 6.0f));
        assertEquals(6.0f, svc.collectGroupKeyframes(model, group).get(1).time(), 1e-4f);
        assertEquals(2, svc.setGroupKeyframeInterpolation(model, group, 6.0f,
                com.director.timeline.model.TimelineInterpolation.SMOOTH));
        assertEquals(com.director.timeline.model.TimelineInterpolation.SMOOTH,
                svc.collectGroupKeyframes(model, group).get(1).interpolation());

        // Delete group keyframe at 6.0s and undo to restore
        assertEquals(2, svc.deleteGroupKeyframe(model, group, 6.0f));
        assertEquals(1, svc.collectGroupKeyframes(model, group).size());
        assertTrue(history.undo());
        assertEquals(2, svc.collectGroupKeyframes(model, group).size());
    }
}

