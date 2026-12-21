package com.director.timeline.playback.entity;

import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorActionClip;
import com.director.timeline.model.entity.ActorRelationClip;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.entity.EntityTransformClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.google.gson.Gson;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.3-R1 (DIR-073-F12): Trimming must not rescale source-time driven actor clips.
 */
class Phase273R1ActorTrimSourceTimeTest {

    private static ActorRouteClip linearRoute(float start, float end, ActorRouteClip.LoopMode mode) {
        ActorRouteClip route = new ActorRouteClip("Route", start, end);
        route.setWaypoints(List.of(new Vector3f(0f, 0f, 0f), new Vector3f(10f, 0f, 0f)));
        route.setLoopMode(mode);
        route.setSmoothTravel(false);
        return route;
    }

    @Test
    void leftTrimmedOnceRoutePreservesExactSourceProgressAndSpeed() {
        ActorTrack track = new ActorTrack("Hero");
        track.addClip(new EntitySpawnClip("Spawn", 0f, 12f));
        ActorRouteClip route = linearRoute(0f, 10f, ActorRouteClip.LoopMode.ONCE);
        track.addClip(route);

        EntityClipSampler sampler = new EntityClipSampler(track);
        EntitySample untrimmedAt6 = sampler.sampleSnapshot(6.0f);
        assertEquals(6.0f, untrimmedAt6.position.x, 1e-3f);
        assertEquals(1.0f, untrimmedAt6.speed, 1e-3f);

        // Left trim [0, 10] -> [4, 10] (sourceOffset=4, sourceLength=10)
        route.trimTimeRange(4f, 10f);
        assertEquals(4f, route.getSourceOffset(), 1e-4f);
        assertEquals(10f, route.getSourceLength(), 1e-4f);

        EntitySample trimmedAt6 = sampler.sampleSnapshot(6.0f);
        assertEquals(6.0f, trimmedAt6.position.x, 1e-3f,
                "Left-trimmed ONCE route at t=6 must be at progress 0.6 (x=6.0), not x=10.0");
        assertEquals(1.0f, trimmedAt6.speed, 1e-3f, "Trimming must not accelerate route speed");
        assertEquals(4.0f, sampler.sampleSnapshot(4.0f).position.x, 1e-3f);
        assertEquals(10.0f, sampler.sampleSnapshot(10.0f).position.x, 1e-3f);
    }

    @Test
    void rightTrimBothEndsRepeatedTrimAndMoveAfterTrimPreservePhase() {
        ActorTrack track = new ActorTrack("Hero");
        track.addClip(new EntitySpawnClip("Spawn", 0f, 20f));
        ActorRouteClip route = linearRoute(0f, 10f, ActorRouteClip.LoopMode.ONCE);
        track.addClip(route);
        EntityClipSampler sampler = new EntityClipSampler(track);

        // Right trim [0, 6]
        route.trimTimeRange(0f, 6f);
        assertEquals(5.0f, sampler.sampleSnapshot(5.0f).position.x, 1e-3f);

        // Both ends & repeated trim [2, 6] -> [3, 5]
        route.trimTimeRange(2f, 6f);
        route.trimTimeRange(3f, 5f);
        assertEquals(4.0f, sampler.sampleSnapshot(4.0f).position.x, 1e-3f);

        // Move trimmed clip from [3, 5] to [13, 15] -> sourceOffset remains 3, so t=14 maps to sourceTime=4
        route.setTimeRange(13f, 15f);
        assertEquals(4.0f, sampler.sampleSnapshot(14.0f).position.x, 1e-3f);
    }

    @Test
    void loopAndPingPongRoutesRemainInvariantAcrossTrimsAndSpeeds() {
        for (ActorRouteClip.LoopMode mode : List.of(ActorRouteClip.LoopMode.LOOP, ActorRouteClip.LoopMode.PING_PONG)) {
            for (float speed : new float[]{0.5f, 2.0f}) {
                ActorTrack track = new ActorTrack("Hero");
                track.addClip(new EntitySpawnClip("Spawn", 0f, 12f));
                ActorRouteClip route = linearRoute(0f, 10f, mode);
                route.setSpeed(speed);
                track.addClip(route);

                EntityClipSampler sampler = new EntityClipSampler(track);
                Vector3f before = new Vector3f(sampler.sampleSnapshot(6.5f).position);
                route.trimTimeRange(3f, 9f);
                Vector3f after = new Vector3f(sampler.sampleSnapshot(6.5f).position);
                assertEquals(before.x, after.x, 1e-3f, mode + " speed=" + speed + " must preserve position on trim");
            }
        }
    }

    @Test
    void trimmedTransformActionAndRelationPreserveSourcePhase() {
        ActorTrack track = new ActorTrack("Hero");
        track.addClip(new EntitySpawnClip("Spawn", 0f, 12f));

        EntityTransformClip tx = new EntityTransformClip("Move", 0f, 10f);
        tx.setInterpolation(TimelineInterpolation.LINEAR);
        tx.setFromPos(0f, 0f, 0f);
        tx.setToPos(10f, 0f, 0f);
        track.addClip(tx);

        ActorActionClip act = new ActorActionClip("Run", 0f, 10f);
        track.addClip(act);

        ActorRelationClip rel = new ActorRelationClip("Orbit", 0f, 10f);
        rel.setTargetActorId(UUID.randomUUID());
        rel.setRelationType(ActorRelationClip.RelationType.CIRCLE_AROUND);
        track.addClip(rel);

        EntityClipSampler sampler = new EntityClipSampler(track);
        EntitySample before = sampler.sampleSnapshot(6.0f);

        tx.trimTimeRange(4f, 10f);
        act.trimTimeRange(4f, 10f);
        rel.trimTimeRange(4f, 10f);

        EntitySample after = sampler.sampleSnapshot(6.0f);
        assertEquals(before.position.x, after.position.x, 1e-3f, "Trimmed from/to transform must preserve position");
        assertEquals(before.actionLocalTime, after.actionLocalTime, 1e-3f, "Trimmed action must preserve local phase");
        assertEquals(before.relationLocalTime, after.relationLocalTime, 1e-3f, "Trimmed relation must preserve local phase");
    }

    @Test
    void trimmedRouteSurvivesSaveReloadReverseSeekAndExportSnapshot() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack track = new TimelineTrack("Hero", TrackType.ACTOR);
        ActorTrack payload = new ActorTrack("Hero");
        payload.addClip(new EntitySpawnClip("Spawn", 0f, 10f));
        ActorRouteClip route = linearRoute(0f, 10f, ActorRouteClip.LoopMode.ONCE);
        route.trimTimeRange(4f, 10f);
        payload.addClip(route);
        track.setActorTrackPayload(payload);
        model.addTrack(track);

        // Reverse scrub & direct seek
        EntityClipSampler preview = new EntityClipSampler(payload);
        preview.sampleSnapshot(9.0f);
        EntitySample revAt6 = preview.sampleSnapshot(6.0f);
        assertEquals(6.0f, revAt6.position.x, 1e-3f);

        // Persistence round-trip (same DTO mechanism as ExportTimelineSnapshot.copy)
        Gson gson = new Gson();
        var dto = TimelineModelPersistence.toDTO(model, model.getViewportState());
        TimelineModel reloaded = new TimelineModel(new TimelineViewportState(), false);
        reloaded.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(gson.fromJson(gson.toJson(dto), TimelineModelPersistence.TimelineDTO.class),
                reloaded, reloaded.getViewportState());
        EntitySample reloadAt6 = new EntityClipSampler(reloaded.getTracks().getFirst().getActorTrackPayload()).sampleSnapshot(6.0f);
        assertEquals(6.0f, reloadAt6.position.x, 1e-3f);
    }
}
