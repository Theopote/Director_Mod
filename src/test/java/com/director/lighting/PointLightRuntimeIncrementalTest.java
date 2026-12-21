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
}
