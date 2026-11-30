package com.director.timeline;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.clip.ClipKeyframe;
import com.director.timeline.snapping.TimelineSnapping;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TimelineSnappingCacheTest {
    @Test
    void cachedSnappingMatchesUncachedResults() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setZoom(100f);
        TimelineTrack local = new TimelineTrack("local", TrackType.CONTAINER);
        TimelineTrack global = new TimelineTrack("global", TrackType.CONTAINER);
        model.addTrack(local);
        model.addTrack(global);

        TimelineClip active = clip("active", 0f, 1f);
        TimelineClip localClip = clip("local clip", 2f, 4f);
        localClip.addKeyframe(3f);
        localClip.addKeyframe(4f);
        TimelineClip globalClip = clip("global clip", 6f, 8f);
        globalClip.addKeyframe(7f);
        TimelineClip longClip = clip("long clip", 10f, 30f);
        local.addClip(active);
        local.addClip(localClip);
        global.addClip(globalClip);
        global.addClip(longClip);

        TimelineSnapping.Cache cache = TimelineSnapping.createCache(model, active);
        for (int i = 0; i <= 1_200; i++) {
            float raw = i / 100f;
            TimelineSnapping.Result expected = TimelineSnapping.snapTime(model, raw, local, active, 0f);
            TimelineSnapping.Result actual = TimelineSnapping.snapTimeCached(model, raw, local, cache, 0f);
            assertEquals(expected.snappedTime, actual.snappedTime, 0.000001f, "time at " + raw);
            assertEquals(expected.snappedToGrid, actual.snappedToGrid, "grid at " + raw);
            assertEquals(expected.snappedToClipEdge, actual.snappedToClipEdge, "clip edge at " + raw);
            assertEquals(expected.snappedToKeyframe, actual.snappedToKeyframe, "keyframe at " + raw);
        }
    }

    @Test
    void repeatedCachedQueriesDoNotRescanClipsOrKeyframes() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setZoom(100f);
        TimelineTrack local = new TimelineTrack("local", TrackType.CONTAINER);
        TimelineTrack global = new TimelineTrack("global", TrackType.CONTAINER);
        model.addTrack(local);
        model.addTrack(global);

        CountingClip active = new CountingClip("active", 0f, 1f);
        CountingClip localClip = new CountingClip("local clip", 2f, 4f);
        localClip.addKeyframe(3f);
        CountingClip globalClip = new CountingClip("global clip", 6f, 8f);
        globalClip.addKeyframe(7f);
        local.addClip(active);
        local.addClip(localClip);
        global.addClip(globalClip);

        TimelineSnapping.Cache cache = TimelineSnapping.createCache(model, active);
        TimelineSnapping.snapTimeCached(model, 100f, local, cache, 0f);
        List.of(active, localClip, globalClip).forEach(CountingClip::resetReads);

        for (int i = 0; i < 1_000; i++) {
            TimelineSnapping.snapTimeCached(model, 3.03f, local, cache, 0f);
            TimelineSnapping.snapTimeCached(model, 6.03f, local, cache, 0f);
        }

        int reads = List.of(active, localClip, globalClip).stream()
                .mapToInt(clip -> clip.startReads + clip.endReads + clip.keyframeListReads)
                .sum();
        assertEquals(0, reads, "cached queries should use the sorted candidate index");
    }

    @Test
    void cacheDetectsSnapSourceChanges() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineSnapping.Cache cache = TimelineSnapping.createCache(model, null);
        assertTrue(cache.isCompatible(model));
        model.getSnapSettings().setSnapToKeyframes(false);
        assertFalse(cache.isCompatible(model));
    }

    private static TimelineClip clip(String label, float start, float end) {
        return new TimelineClip(label, start, end, 0);
    }

    private static final class CountingClip extends TimelineClip {
        private int startReads;
        private int endReads;
        private int keyframeListReads;

        private CountingClip(String label, float start, float end) {
            super(label, start, end, 0);
        }

        private void resetReads() {
            startReads = 0;
            endReads = 0;
            keyframeListReads = 0;
        }

        @Override
        public float getStartTime() {
            startReads++;
            return super.getStartTime();
        }

        @Override
        public float getEndTime() {
            endReads++;
            return super.getEndTime();
        }

        @Override
        public List<ClipKeyframe> getClipKeyframes() {
            keyframeListReads++;
            return super.getClipKeyframes();
        }
    }
}
