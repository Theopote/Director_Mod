package com.director.ui.timeline.interaction;

import com.director.timeline.model.*;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.entity.*;
import com.director.ui.timeline.commands.BatchMoveSelectionCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TimelineDirectionalMarqueeAndBatchMoveTest {

    @Test
    void leftToRightRequiresContainmentAndRightToLeftSelectsOnTouch() {
        assertFalse(TimelineMarqueeSelector.isCrossingMode(100f, 220f), "Left->Right must be contain mode");
        assertTrue(TimelineMarqueeSelector.isCrossingMode(220f, 100f), "Right->Left must be crossing/touch mode");

        // Clip spans [120, 260] x [40, 68]; marquee box is [100, 200] x [30, 80] (partial X overlap)
        assertFalse(TimelineMarqueeSelector.matchesClip(false, 120, 260, 40, 68, 100, 200, 30, 80),
                "Left->Right must NOT select partially overlapping clip");
        assertTrue(TimelineMarqueeSelector.matchesClip(true, 120, 260, 40, 68, 100, 200, 30, 80),
                "Right->Left MUST select touched clip");

        // Clip spans [110, 190] x [40, 68] (fully contained inside [100, 200] x [30, 80])
        assertTrue(TimelineMarqueeSelector.matchesClip(false, 110, 190, 40, 68, 100, 200, 30, 80),
                "Left->Right MUST select fully contained clip");
        assertTrue(TimelineMarqueeSelector.matchesClip(true, 110, 190, 40, 68, 100, 200, 30, 80));

        // Disjoint clip [250, 300] is never selected in either mode
        assertFalse(TimelineMarqueeSelector.matchesClip(true, 250, 300, 40, 68, 100, 200, 30, 80));

        // Keyframe center at (203, 50) with radius 6: outside [100, 200] for L->R, touched for R->L
        assertFalse(TimelineMarqueeSelector.matchesKeyframe(false, 203, 50, 6, 100, 200, 30, 80));
        assertTrue(TimelineMarqueeSelector.matchesKeyframe(true, 203, 50, 6, 100, 200, 30, 80));
        assertTrue(TimelineMarqueeSelector.matchesKeyframe(false, 150, 50, 6, 100, 200, 30, 80));
    }

    @Test
    void batchMoveSelectionCommandMovesMultipleClipsAndKeyframesInSingleUndo() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(60f);
        TimelineCommandHistory history = new TimelineCommandHistory();

        TimelineTrack t1 = new TimelineTrack("Actor1", TrackType.ACTOR);
        ActorTrack p1 = new ActorTrack("Actor1");
        EntitySpawnClip sp1 = new EntitySpawnClip("Sp1", 2f, 8f);
        p1.addClip(sp1);
        EntityTimelineClip w1 = new EntityTimelineClip(sp1, p1.getColorRgba());
        t1.setActorTrackPayload(p1);
        t1.addClip(w1);
        model.addTrack(t1);

        TimelineTrack t2 = new TimelineTrack("Actor2", TrackType.ACTOR);
        ActorTrack p2 = new ActorTrack("Actor2");
        EntitySpawnClip sp2 = new EntitySpawnClip("Sp2", 4f, 10f);
        p2.addClip(sp2);
        EntityTimelineClip w2 = new EntityTimelineClip(sp2, p2.getColorRgba());
        t2.setActorTrackPayload(p2);
        t2.addClip(w2);
        model.addTrack(t2);

        TimelineTrack camTrack = new TimelineTrack("Cam", TrackType.CAMERA);
        CameraKeyframe ckf = new CameraKeyframe("KF1", 3.0f);
        camTrack.addAutomationKeyframe(ckf);
        model.addTrack(camTrack);

        float delta = 2.5f;
        var clipShifts = List.of(
                new BatchMoveSelectionCommand.ClipShift(t1, w1, 2f, 8f, 4.5f, 10.5f, w1.snapshot()),
                new BatchMoveSelectionCommand.ClipShift(t2, w2, 4f, 10f, 6.5f, 12.5f, w2.snapshot())
        );
        var kfMoves = List.of(
                new TimelineKeyframeMoves.Move(TimelineKeyframeMoves.Kind.AUTOMATION, camTrack, null, null, ckf, 3.0f, 5.5f)
        );

        history.executeCommand(new BatchMoveSelectionCommand(model, clipShifts, kfMoves, delta));
        assertEquals(4.5f, w1.getStartTime(), 1e-4f);
        assertEquals(6.5f, w2.getStartTime(), 1e-4f);
        assertEquals(5.5f, ckf.getTime(), 1e-4f);

        // Single Undo restores all 3 items
        assertTrue(history.undo());
        assertEquals(2.0f, w1.getStartTime(), 1e-4f);
        assertEquals(4.0f, w2.getStartTime(), 1e-4f);
        assertEquals(3.0f, ckf.getTime(), 1e-4f);
        assertFalse(history.canUndo());

        // Single Redo re-applies all 3 items
        assertTrue(history.redo());
        assertEquals(4.5f, w1.getStartTime(), 1e-4f);
        assertEquals(6.5f, w2.getStartTime(), 1e-4f);
        assertEquals(5.5f, ckf.getTime(), 1e-4f);
    }
}
