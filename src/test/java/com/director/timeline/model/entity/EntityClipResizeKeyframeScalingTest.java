package com.director.timeline.model.entity;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.ui.timeline.commands.ResizeClipCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies that resizing an actor EntityClip from either edge proportionally rescales its
 * keyframes to stay inside [startTime, endTime], while translating shifts them uniformly
 * and ResizeClipCommand Undo/Redo restores exact original keyframe timestamps.
 */
class EntityClipResizeKeyframeScalingTest {

    private static EntityTimelineClip createSpawnWithThreeKeys() {
        EntitySpawnClip spawn = new EntitySpawnClip("Actor", 0f, 10f);
        EntityClipKeyframe k0 = new EntityClipKeyframe(0f);
        k0.setPosition(0f, 64f, 0f);
        EntityClipKeyframe k1 = new EntityClipKeyframe(5f);
        k1.setPosition(5f, 64f, 0f);
        EntityClipKeyframe k2 = new EntityClipKeyframe(10f);
        k2.setPosition(10f, 64f, 0f);
        spawn.addKeyframe(k0);
        spawn.addKeyframe(k1);
        spawn.addKeyframe(k2);
        return new EntityTimelineClip(spawn, 0xFF44AA88);
    }

    @Test
    void shrinkingRightEdgeRescalesKeyframesProportionallyInsideClip() {
        EntityTimelineClip wrapper = createSpawnWithThreeKeys();
        wrapper.setEndTime(5f);

        var keys = wrapper.getEntityClip().getKeyframes();
        assertEquals(3, keys.size());
        assertEquals(0f, keys.get(0).getTime(), 1e-4f);
        assertEquals(2.5f, keys.get(1).getTime(), 1e-4f);
        assertEquals(5f, keys.get(2).getTime(), 1e-4f);
        // TimelineClip mirror stays in sync
        assertEquals(5f, wrapper.getClipKeyframes().get(2).getTime(), 1e-4f);
    }

    @Test
    void shrinkingLeftEdgeViaTrimRescalesKeyframesInsideClip() {
        EntityTimelineClip wrapper = createSpawnWithThreeKeys();
        wrapper.trimTimeRange(4f, 10f);

        var keys = wrapper.getEntityClip().getKeyframes();
        assertEquals(3, keys.size());
        assertEquals(4f, keys.get(0).getTime(), 1e-4f);
        assertEquals(7f, keys.get(1).getTime(), 1e-4f);
        assertEquals(10f, keys.get(2).getTime(), 1e-4f);
    }

    @Test
    void translatingClipPreservesKeyframeSpacing() {
        EntityTimelineClip wrapper = createSpawnWithThreeKeys();
        wrapper.offsetTime(5f);

        var keys = wrapper.getEntityClip().getKeyframes();
        assertEquals(5f, keys.get(0).getTime(), 1e-4f);
        assertEquals(10f, keys.get(1).getTime(), 1e-4f);
        assertEquals(15f, keys.get(2).getTime(), 1e-4f);
    }

    @Test
    void resizeClipCommandUndoRedoRestoresExactOriginalKeyframeTimes() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack track = new TimelineTrack("Actor", TrackType.ACTOR);
        EntityTimelineClip wrapper = createSpawnWithThreeKeys();
        track.addClip(wrapper);
        model.addTrack(track);

        TimelineCommandHistory history = new TimelineCommandHistory();
        history.executeCommand(new ResizeClipCommand(model, wrapper, 0f, 10f, 0f, 4f));
        assertEquals(0f, wrapper.getEntityClip().getKeyframes().get(0).getTime(), 1e-4f);
        assertEquals(2f, wrapper.getEntityClip().getKeyframes().get(1).getTime(), 1e-4f);
        assertEquals(4f, wrapper.getEntityClip().getKeyframes().get(2).getTime(), 1e-4f);

        history.undo();
        assertEquals(0f, wrapper.getStartTime(), 1e-4f);
        assertEquals(10f, wrapper.getEndTime(), 1e-4f);
        assertEquals(0f, wrapper.getEntityClip().getKeyframes().get(0).getTime(), 1e-4f);
        assertEquals(5f, wrapper.getEntityClip().getKeyframes().get(1).getTime(), 1e-4f);
        assertEquals(10f, wrapper.getEntityClip().getKeyframes().get(2).getTime(), 1e-4f);

        history.redo();
        assertEquals(4f, wrapper.getEndTime(), 1e-4f);
        assertEquals(2f, wrapper.getEntityClip().getKeyframes().get(1).getTime(), 1e-4f);
        assertEquals(4f, wrapper.getEntityClip().getKeyframes().get(2).getTime(), 1e-4f);
    }
}
