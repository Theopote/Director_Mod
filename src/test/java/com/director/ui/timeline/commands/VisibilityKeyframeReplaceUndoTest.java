package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.VisibilityKeyframe;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.5 DIR-020-07: same-time visibility replace must restore the prior key on undo. */
class VisibilityKeyframeReplaceUndoTest {
    private TimelineCommandHistory history;
    private TimelineModel model;
    private TimelineClip clip;

    @BeforeEach
    void setUp() {
        history = new TimelineCommandHistory();
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        history.setModel(model);
        TimelineCommandBridge.bind(history);
        var track = new TimelineTrack("blocks", TrackType.CONTAINER);
        model.addTrack(track);
        clip = new TimelineClip("c", 0f, 10f, 0);
        track.addClip(clip);
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
    }

    @Test
    void replaceSameTimeVisibilityUndoesToPreviousValue() {
        var first = VisibilityKeyframe.ghost(2f, 0.2f);
        assertEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new AddVisibilityKeyframeCommand(model, clip, first)));
        assertEquals(0.2f, clip.computeAlphaAt(2f), 1e-5f);

        var second = VisibilityKeyframe.ghost(2f, 0.9f);
        assertEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new AddVisibilityKeyframeCommand(model, clip, second)));
        assertEquals(1, clip.getVisibilityKeyframes().size());
        assertEquals(0.9f, clip.computeAlphaAt(2f), 1e-5f);

        assertTrue(history.undo());
        assertEquals(0.2f, clip.computeAlphaAt(2f), 1e-5f);

        assertTrue(history.redo());
        assertEquals(0.9f, clip.computeAlphaAt(2f), 1e-5f);
    }

    @Test
    void identicalReplaceIsNoOp() {
        var key = VisibilityKeyframe.ghost(1f, 0.5f);
        TimelineCommandBridge.execute(new AddVisibilityKeyframeCommand(model, clip, key));
        int undoSize = history.getUndoSize();
        assertEquals(TimelineCommand.Result.NO_CHANGE,
                TimelineCommandBridge.execute(new AddVisibilityKeyframeCommand(model, clip,
                        VisibilityKeyframe.ghost(1f, 0.5f))));
        assertEquals(undoSize, history.getUndoSize());
    }
}
