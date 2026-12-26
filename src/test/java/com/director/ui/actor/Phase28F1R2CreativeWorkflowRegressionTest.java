package com.director.ui.actor;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.action.ActorActionType;
import com.director.timeline.layout.TimelineClipLayoutResolver;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.ui.actor.edit.ActorClipPropertyEditSession;
import com.director.ui.actor.track.ActorEventTimeBounds;
import com.director.ui.actor.track.ActorTrackClipAuthoringService;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.properties.actor.ActorPropertyBreadcrumb;
import com.director.ui.properties.adapters.EntityActionClipPropertyAdapter;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-F.1-R2 behavioral regression suite covering R2-01 through R2-05:
 * - R2-01: Sound left-edge resize intersection & orphaned-clip recovery without Math.clamp exception.
 * - R2-02: Prop event type switching keeps a single authoritative params map (no stale field write-back).
 * - R2-03: Instantaneous sound trigger semantics (Spawn endpoints inclusive, tail allowed past Spawn end,
 *          multi-Spawn, gap, muted Spawn, zero active Spawns, orphaned recovery without silent deletion).
 * - R2-04: Drag resolution satisfies both Spawn constraint and occupied collision intervals simultaneously.
 * - R2-05: Centralized breadcrumb navigation (Actor -> Track -> Clip -> Interval, clearActorInterval,
 *          uncommitted session cancellation, project switch cleanup, zero dirty side-effects).
 */
class Phase28F1R2CreativeWorkflowRegressionTest {

    private TimelineModel model;
    private TimelineCommandHistory history;
    private Actor actor;
    private TimelineTrack track;
    private ActorTrack payload;
    private EntitySpawnClip spawn1;

    @BeforeEach
    void setUp() {
        ActorRegistryManager.getInstance().clear();
        PropertyContextService.get().clear();

        model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(30f);
        model.setCurrentTime(2.0f);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);

        actor = new Actor("WorkerA", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(actor);

        track = new TimelineTrack("Actor: WorkerA", TrackType.ACTOR);
        payload = new ActorTrack("WorkerA");
        payload.setActorRef(new ActorRef(actor.getActorId()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);

        spawn1 = new EntitySpawnClip("Spawn1", 0f, 5f);
        payload.addClip(spawn1);
        track.addClip(new EntityTimelineClip(spawn1, payload.getColorRgba()));
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        PropertyContextService.get().clear();
        ActorRegistryManager.getInstance().clear();
    }

    // ==================== R2-01: Sound left-edge resize safe intersection ====================

    @Test
    void soundResizeNeverThrowsWhenNearestSpawnStartsAfterMaxAllowedStart() {
        // Spawn2 is [10, 15], orphaned sound clip is [6.0, 6.5] -> maxAllowedStart = 6.4 < 10.0
        payload.removeClip(spawn1.getId());
        var spawn2 = new EntitySpawnClip("Spawn2", 10f, 15f);
        payload.addClip(spawn2);

        // No active Spawn intersects [0, 6.4] -> returns NaN safely instead of throwing IllegalArgumentException
        float resolved = assertDoesNotThrow(() ->
                ActorEventTimeBounds.resolveSoundResizeStart(payload, 6.2f, 0f, 6.4f));
        assertTrue(Float.isNaN(resolved));
    }

    @Test
    void soundResizeRecoversOrphanedClipIntoEarlierSpawnWithoutCrashingOnLaterSpawn() {
        // Spawn1 [0, 5], Spawn2 [10, 15], orphaned sound clip [6.0, 6.5] (maxAllowedStart = 6.4)
        var spawn2 = new EntitySpawnClip("Spawn2", 10f, 15f);
        payload.addClip(spawn2);

        // Even though candidate 6.2 is closer to Spawn1 end (5.0), Spawn2 [10,15] has no intersection with [0, 6.4]
        float resolved = ActorEventTimeBounds.resolveSoundResizeStart(payload, 5.8f, 0f, 6.4f);
        assertEquals(5.0f, resolved, 1e-4f);
        assertTrue(ActorEventTimeBounds.isValidSoundTriggerTime(payload, resolved));
    }

    // ==================== R2-02: Prop type switch authoritative params ====================

    @Test
    void propTypeSwitchClearsStaleFieldsAcrossAllPropTypesAndSurvivesUndoAndPersistence() {
        model.setCurrentTime(2.0f);
        var wrapper = ActorTrackClipAuthoringService.getInstance()
                .createPropEvent(model, track, EntityActionClip.ActionType.ATTACH_PROP);
        assertNotNull(wrapper);
        var prop = (EntityActionClip) wrapper.getEntityClip();

        // 1. ATTACH_PROP -> THROW_PROP: old propId / itemPose / offsetX must NOT leak back
        var session = new ActorClipPropertyEditSession(model, prop);
        var draft = (EntityActionClip) session.draft();
        var params = new LinkedHashMap<>(draft.getParams());
        params.put("propId", "iron_pickaxe");
        params.put("itemPose", "HAND");
        EntityActionClipPropertyAdapter.switchPropType(draft, EntityActionClip.ActionType.THROW_PROP, params);
        // Simulate trailing clip.setParams(params) at end of renderProperties:
        draft.setParams(params);
        assertTrue(session.commit());

        assertEquals(EntityActionClip.ActionType.THROW_PROP, prop.getActionType());
        assertNull(prop.getParam("propId"), "Stale ATTACH_PROP propId must not be written back");
        assertNull(prop.getParam("itemPose"), "Stale ATTACH_PROP itemPose must not be written back");
        assertNotNull(prop.getParam("slot"));

        // 2. THROW_PROP -> SWITCH_PROP: old targetX / arcHeight / flightTime must be cleared
        var s2 = new ActorClipPropertyEditSession(model, prop);
        var d2 = (EntityActionClip) s2.draft();
        var p2 = new LinkedHashMap<>(d2.getParams());
        EntityActionClipPropertyAdapter.switchPropType(d2, EntityActionClip.ActionType.SWITCH_PROP, p2);
        d2.setParams(p2);
        assertTrue(s2.commit());
        assertEquals(EntityActionClip.ActionType.SWITCH_PROP, prop.getActionType());
        assertNull(prop.getParam("arcHeight"));
        assertNotNull(prop.getParam("newSlot"));
        assertNotNull(prop.getParam("newPropId"));

        // 3. SWITCH_PROP -> DETACH_PROP: newPropId / newSlot cleared
        var s3 = new ActorClipPropertyEditSession(model, prop);
        var d3 = (EntityActionClip) s3.draft();
        var p3 = new LinkedHashMap<>(d3.getParams());
        EntityActionClipPropertyAdapter.switchPropType(d3, EntityActionClip.ActionType.DETACH_PROP, p3);
        d3.setParams(p3);
        assertTrue(s3.commit());
        assertEquals(EntityActionClip.ActionType.DETACH_PROP, prop.getActionType());
        assertNull(prop.getParam("newPropId"));
        assertNotNull(prop.getParam("slot"));

        // 4. Attempting to switch prop to PLAY_SOUND via helper is rejected
        assertThrows(IllegalArgumentException.class, () ->
                EntityActionClipPropertyAdapter.switchPropType(d3, EntityActionClip.ActionType.PLAY_SOUND, p3));

        // 5. Persistence round-trip keeps clean DETACH_PROP params
        var dto = TimelineModelPersistence.toDTO(model, model.getViewportState());
        var reloaded = new TimelineModel(new TimelineViewportState(), false);
        TimelineModelPersistence.fromDTO(dto, reloaded, reloaded.getViewportState());
        var reloadedProp = reloaded.getTracks().get(0).getActorTrackPayload().getClips().stream()
                .filter(c -> c instanceof EntityActionClip).map(c -> (EntityActionClip) c).findFirst().orElseThrow();
        assertEquals(EntityActionClip.ActionType.DETACH_PROP, reloadedProp.getActionType());
        assertNull(reloadedProp.getParam("propId"));

        // 6. Undo restores SWITCH_PROP -> THROW_PROP -> ATTACH_PROP cleanly
        history.undo();
        assertEquals(EntityActionClip.ActionType.SWITCH_PROP, prop.getActionType());
        history.undo();
        assertEquals(EntityActionClip.ActionType.THROW_PROP, prop.getActionType());
        history.undo();
        assertEquals(EntityActionClip.ActionType.ATTACH_PROP, prop.getActionType());
    }

    // ==================== R2-03: Instantaneous sound trigger semantics ====================

    @Test
    void soundInstantaneousTriggerAllowsTailPastSpawnEndAndMatchesActorEventSources() {
        // Sound starts at 4.9s (inside Spawn [0, 5]) with clip visual end at 5.4s (past Spawn end)
        var sound = new EntityActionClip("Knock", 4.9f, 5.4f);
        sound.setActionType(EntityActionClip.ActionType.PLAY_SOUND);
        sound.setParams(Map.of("soundId", "minecraft:block.stone.break", "volume", 0.8f, "pitch", 1.0f));
        payload.addClip(sound);

        // Inclusive endpoints: 0.0 and 5.0 are valid; 5.01 is invalid
        assertTrue(ActorEventTimeBounds.isValidSoundTriggerTime(payload, 0.0f));
        assertTrue(ActorEventTimeBounds.isValidSoundTriggerTime(payload, 4.9f));
        assertTrue(ActorEventTimeBounds.isValidSoundTriggerTime(payload, 5.0f));
        assertFalse(ActorEventTimeBounds.isValidSoundTriggerTime(payload, 5.01f));

        // ActorEventSources fires the sound at 4.9s even though clip end is 5.4s
        var fired = ActorEventSources.collect(payload, 0f, 6f,
                t -> t == EntityActionClip.ActionType.PLAY_SOUND, true);
        assertEquals(1, fired.size());
        assertEquals(4.9f, fired.get(0).time(), 1e-4f);

        // Muting the only Spawn -> zero active Spawns -> clamp returns NaN, existing sound NOT deleted
        spawn1.setMuted(true);
        assertTrue(Float.isNaN(ActorEventTimeBounds.clampTriggerTimeToNearestSpawn(payload, 2.0f)));
        assertTrue(payload.getClips().contains(sound));
    }

    // ==================== R2-04: Combined drag + collision + Spawn constraint ====================

    @Test
    void soundDragSimultaneouslySatisfiesSpawnBoundsAndOccupiedIntervals() {
        // Spawn1 [0, 5], occupied interval [3.5, 5.5] blocks the tail of Spawn1 for a 0.5s clip
        var occupied = List.of(new TimelineClipLayoutResolver.Interval(3.5f, 5.5f));
        // Candidate 4.2s lies inside Spawn1 but collides with [3.5, 5.5] -> must snap to 3.0s (3.5 - 0.5)
        float resolved = ActorEventTimeBounds.resolveSoundDragStart(payload, occupied, 4.2f, 0.5f, 0f);
        assertEquals(3.0f, resolved, 1e-4f);
        assertTrue(ActorEventTimeBounds.isValidSoundTriggerTime(payload, resolved));
        assertFalse(occupied.get(0).overlaps(resolved, resolved + 0.5f));

        // When Spawn1 is completely covered by occupied [0, 6], no legal position exists -> NaN
        var fullBlock = List.of(new TimelineClipLayoutResolver.Interval(0f, 6f));
        assertTrue(Float.isNaN(ActorEventTimeBounds.resolveSoundDragStart(payload, fullBlock, 2.0f, 0.5f, 0f)));
    }

    // ==================== R2-05: Breadcrumb navigation & passive browsing ====================

    @Test
    void breadcrumbSegmentsAndContextCleanupNeverDirtyModelOrLeakAcrossProjects() {
        long revBefore = model.getEditRevision();
        var actionInterval = new ActorActionClip("Work", 1.0f, 3.0f);
        actionInterval.setActionType(ActorActionType.ATTACK);
        spawn1.addActionInterval(actionInterval);

        // Breadcrumb parts reflect Actor / Track / Clip / Interval
        var parts = ActorPropertyBreadcrumb.parts(track, spawn1, null, List.of(actionInterval.getName()));
        assertEquals(4, parts.size());
        assertEquals("WorkerA", parts.get(0));
        assertEquals("Spawn1", parts.get(2));
        assertEquals("Work", parts.get(3));

        // Inspecting an interval and clearing it back to Spawn never dirties model
        var ctx = PropertyContextService.get();
        ctx.inspectActorInterval(spawn1, actionInterval);
        assertSame(actionInterval, ctx.inspectedActorInterval(spawn1));
        ctx.clearActorInterval();
        assertNull(ctx.inspectedActorInterval(spawn1));
        assertEquals(revBefore, model.getEditRevision());
        assertEquals(0, history.getUndoSize());

        // Switching project / clearing context cancels uncommitted edit session cleanly
        var session = new ActorClipPropertyEditSession(model, spawn1);
        ((EntitySpawnClip) session.draft()).setPosition(9f, 2f, 3f);
        session.publishLive();
        assertEquals(9f, spawn1.getPosition().x, 1e-4f);
        session.cancel();
        assertEquals(0f, spawn1.getPosition().x, 1e-4f);
        assertFalse(session.isCurrent(model, spawn1));

        // Project switch clears PropertyContextService so stale interval is never retained
        ctx.inspectActorInterval(spawn1, actionInterval);
        ctx.clear();
        assertNull(ctx.inspectedActorInterval(spawn1));
    }
}
