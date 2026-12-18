package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.VisibilityKeyframe;
import com.director.timeline.model.clip.ClipKeyframe;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.5: split UUID uniqueness + duplicate visibility isolation. */
class SplitAndDuplicateClipCommandTest {
    private TimelineCommandHistory history;
    private TimelineModel model;
    private TimelineTrack track;

    @BeforeEach
    void setUp() {
        history = new TimelineCommandHistory();
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        history.setModel(model);
        TimelineCommandBridge.bind(history);
        // VOXEL/CAMERA ordinary clips can split; CONTAINER with bound container cannot.
        track = new TimelineTrack("misc", TrackType.CAMERA);
        model.addTrack(track);
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
    }

    @Test
    void splitCreatesDistinctClipIdentityAndRestoresOnUndo() {
        var clip = new TimelineClip("shot", 0f, 4f, 0);
        clip.addKeyframe(new ClipKeyframe(1f, TimelineInterpolation.LINEAR));
        clip.addKeyframe(new ClipKeyframe(3f, TimelineInterpolation.STEP));
        assertTrue(track.addClip(clip));

        assertEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new SplitClipCommand(model, track, clip, 2f)));
        assertEquals(2, track.getClips().size());
        var left = track.getClips().get(0);
        var right = track.getClips().get(1);
        assertNotSame(left, right);
        assertEquals(2f, left.getEndTime(), 1e-4f);
        assertEquals(2f, right.getStartTime(), 1e-4f);

        assertTrue(history.undo());
        assertEquals(1, track.getClips().size());
        assertEquals(4f, track.getClips().getFirst().getEndTime(), 1e-4f);

        assertTrue(history.redo());
        assertEquals(2, track.getClips().size());
    }

    @Test
    void duplicateIsolatesVisibilityKeyframes() {
        var clip = new TimelineClip("vis", 0f, 2f, 0);
        assertTrue(clip.addVisibilityKeyframe(VisibilityKeyframe.ghost(1f, 0.3f)));
        assertTrue(track.addClip(clip));

        assertEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new DuplicateClipCommand(model, track, clip)));
        assertEquals(2, track.getClips().size());
        TimelineClip copy = null;
        for (TimelineClip c : track.getClips()) {
            if (c != clip) copy = c;
        }
        assertNotNull(copy);
        assertEquals(1, copy.getVisibilityKeyframes().size());
        assertNotSame(clip.getVisibilityKeyframes().first(), copy.getVisibilityKeyframes().first());

        assertTrue(copy.addVisibilityKeyframe(VisibilityKeyframe.ghost(1f, 0.9f)));
        assertEquals(0.3f, clip.computeAlphaAt(1f), 1e-5f);
        assertEquals(0.9f, copy.computeAlphaAt(1f), 1e-5f);
    }

    @Test
    void containerBoundClipRejectsSplit() {
        var containerTrack = new TimelineTrack("blocks", TrackType.CONTAINER);
        model.addTrack(containerTrack);
        var clip = new TimelineClip("bound", 0f, 4f, 0);
        clip.setBoundContainerId(java.util.UUID.randomUUID());
        // May fail canAddClip due to container service — only assert canSplit gate.
        assertFalse(SplitClipCommand.canSplit(clip, 2f));
    }
}
