package com.director.lighting;

import com.director.client.WorldPlaySession;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Group E & F (DIR-072-03): Verifies PointLightRuntime separates incremental logic evaluation
 * from runtime flush/maintenance and properly invalidates on time, edit, and world changes.
 */
class PointLightRuntimeIncrementalTest {

    @AfterEach
    void tearDown() {
        PointLightRuntime.clear();
    }

    @Test
    void groupE_logicCacheHitsOnStationaryFrameAndInvalidatesOnTimeEditOrWorldBump() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(30f);
        model.setCurrentTime(5.0f);

        PointLightRuntime.invalidateLogicCache();
        long samplesStart = PointLightRuntime.logicalSampleCount();
        long hitsStart = PointLightRuntime.logicCacheHitCount();

        // First evaluation computes once
        List<PointLight> first = PointLightRuntime.evaluateLightsIncremental(model, true);
        assertEquals(samplesStart + 1, PointLightRuntime.logicalSampleCount());
        assertEquals(hitsStart, PointLightRuntime.logicCacheHitCount());

        // 100 stationary paused evaluations hit cache without rescanning tracks
        for (int i = 0; i < 100; i++) {
            assertSame(first, PointLightRuntime.evaluateLightsIncremental(model, true));
        }
        assertEquals(samplesStart + 1, PointLightRuntime.logicalSampleCount());
        assertEquals(hitsStart + 100, PointLightRuntime.logicCacheHitCount());

        // Time change invalidates cache
        model.setCurrentTime(6.0f);
        PointLightRuntime.evaluateLightsIncremental(model, true);
        assertEquals(samplesStart + 2, PointLightRuntime.logicalSampleCount());

        // Model edit while paused invalidates cache
        model.notifyModelChanged("model_changed");
        PointLightRuntime.evaluateLightsIncremental(model, true);
        assertEquals(samplesStart + 3, PointLightRuntime.logicalSampleCount());

        // Unrelated marker edit does NOT invalidate light logic cache
        long samplesBeforeMarker = PointLightRuntime.logicalSampleCount();
        model.notifyModelChanged("marker_added");
        PointLightRuntime.evaluateLightsIncremental(model, true);
        assertEquals(samplesBeforeMarker, PointLightRuntime.logicalSampleCount());

        // WorldPlaySession bump invalidates cache
        WorldPlaySession.bump();
        PointLightRuntime.evaluateLightsIncremental(model, true);
        assertEquals(samplesBeforeMarker + 1, PointLightRuntime.logicalSampleCount());

        // Part B runtime maintenance (LightTerrainRefresh) remains independent of paused logic cache
        LightBuildSnapshots builds = new LightBuildSnapshots();
        LightTerrainRefresh refresh = new LightTerrainRefresh(builds);
        refresh.requireRender();
        assertTrue(refresh.hasTerrainWork(), "Runtime maintenance work stays active regardless of paused state");
    }

    @Test
    void dir072R02AndR03_clearDetachesModelListenerAndAttachedLightsReEvaluateWhilePaused() {
        TimelineModel modelA = new TimelineModel(new TimelineViewportState(), false);
        modelA.setSuppressPersistenceWrites(true);
        modelA.setDuration(30f);
        modelA.setCurrentTime(2.0f);

        // Bind modelA via incremental evaluation
        PointLightRuntime.evaluateLightsIncremental(modelA, true);
        assertSame(modelA, PointLightRuntime.cachedModelForTest());

        // Switching to modelB detaches modelA
        TimelineModel modelB = new TimelineModel(new TimelineViewportState(), false);
        modelB.setSuppressPersistenceWrites(true);
        modelB.setDuration(30f);
        modelB.setCurrentTime(2.0f);
        PointLightRuntime.evaluateLightsIncremental(modelB, true);
        assertSame(modelB, PointLightRuntime.cachedModelForTest());

        // Mutating detached modelA must NOT dirty modelB's cache
        long samplesBefore = PointLightRuntime.logicalSampleCount();
        modelA.notifyModelChanged("model_changed");
        PointLightRuntime.evaluateLightsIncremental(modelB, true);
        assertEquals(samplesBefore, PointLightRuntime.logicalSampleCount(),
                "Detached modelA events must not invalidate active modelB cache");

        // DIR-072-R03: clear() must detach listener and release static cachedModel reference
        PointLightRuntime.clear();
        assertNull(PointLightRuntime.cachedModelForTest(),
                "clear() must release cachedModel reference to prevent memory retention");

        // DIR-072-R02: Attached light (rig.actorId != null) must re-evaluate even when paused
        TimelineModel attachedModel = new TimelineModel(new TimelineViewportState(), false);
        attachedModel.setSuppressPersistenceWrites(true);
        attachedModel.setDuration(30f);
        attachedModel.setCurrentTime(1.0f);

        var actorId = java.util.UUID.fromString("00000000-0000-0000-0000-000000000042");
        var attachedLight = PointLight.create(0, 0, 0).withRig(new LightRig(false, 45f, 0.3f, 0f, actorId));
        attachedModel.replacePointLight(attachedLight.id(), attachedLight);
        var lightTrack = new com.director.timeline.model.TimelineTrack("Lights", com.director.timeline.model.TrackType.LIGHT);
        lightTrack.addClip(new LightTimelineClip("L1", 0f, 10f, attachedLight.id()));
        attachedModel.addTrack(lightTrack);

        long beforeAttached = PointLightRuntime.logicalSampleCount();
        PointLightRuntime.evaluateLightsIncremental(attachedModel, true);
        PointLightRuntime.evaluateLightsIncremental(attachedModel, true);
        assertEquals(beforeAttached + 2, PointLightRuntime.logicalSampleCount(),
                "Attached lights must re-resolve live actor/camera transforms even while paused");
    }
}
