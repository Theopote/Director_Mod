package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.VisibilityKeyframe;
import com.director.ui.actor.model.BbModelAssetEditing;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.5.1: DIR-020-R01…R07 transaction / visibility / notify safety. */
class Phase251EditTransactionSafetyTest {
    private TimelineCommandHistory history;
    private TimelineModel model;
    private TimelineTrack track;
    private TimelineClip clip;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        history = new TimelineCommandHistory();
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        history.setModel(model);
        TimelineCommandBridge.bind(history);
        track = new TimelineTrack("blocks", TrackType.CONTAINER);
        model.addTrack(track);
        clip = new TimelineClip("c", 0f, 10f, 0);
        track.addClip(clip);
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
    }

    @Test
    void visibilityInputMutationDoesNotPolluteHistory() {
        var mutable = VisibilityKeyframe.ghost(2f, 0.2f);
        assertEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new AddVisibilityKeyframeCommand(model, clip, mutable)));
        mutable.setAlpha(0.99f);

        assertTrue(history.undo());
        assertEquals(1f, clip.computeAlphaAt(2f), 1e-5f); // empty → default opaque

        assertTrue(history.redo());
        assertEquals(0.2f, clip.computeAlphaAt(2f), 1e-5f);
    }

    @Test
    void visibilityModelMutationDoesNotPolluteRedoSnapshot() {
        assertEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new AddVisibilityKeyframeCommand(model, clip,
                        VisibilityKeyframe.ghost(3f, 0.4f))));
        // Mutate live model key after commit.
        clip.getVisibilityKeyframes().first().setAlpha(0.1f);
        assertEquals(0.1f, clip.computeAlphaAt(3f), 1e-5f);

        assertTrue(history.undo());
        assertTrue(history.redo());
        assertEquals(0.4f, clip.computeAlphaAt(3f), 1e-5f, "redo must use command snapshot");
    }

    @Test
    void multiCandidateEpsilonSlotCollapsesToOneKey() {
        assertTrue(clip.addVisibilityKeyframe(VisibilityKeyframe.ghost(1.000f, 0.2f)));
        assertTrue(clip.addVisibilityKeyframe(VisibilityKeyframe.ghost(1.0015f, 0.3f)));
        assertEquals(2, clip.getVisibilityKeyframes().size());

        assertTrue(clip.addVisibilityKeyframe(VisibilityKeyframe.ghost(1.00075f, 0.8f)));
        assertEquals(1, clip.getVisibilityKeyframes().size());
        assertEquals(0.8f, clip.computeAlphaAt(1.00075f), 1e-5f);
    }

    @Test
    void sameValuesWithinEpsilonSlotAreNoChangeEvenIfExactTimesDiffer() {
        TimelineCommandBridge.execute(new AddVisibilityKeyframeCommand(model, clip,
                VisibilityKeyframe.ghost(1.0f, 0.5f)));
        int undoSize = history.getUndoSize();
        assertEquals(TimelineCommand.Result.NO_CHANGE,
                TimelineCommandBridge.execute(new AddVisibilityKeyframeCommand(model, clip,
                        VisibilityKeyframe.ghost(1.0005f, 0.5f))));
        assertEquals(undoSize, history.getUndoSize());
    }

    @Test
    void lockedTrackRejectsVisibilityCommand() {
        track.setLocked(true);
        assertEquals(TimelineCommand.Result.REJECTED,
                TimelineCommandBridge.execute(new AddVisibilityKeyframeCommand(model, clip,
                        VisibilityKeyframe.ghost(1f, 0.5f))));
        assertTrue(clip.getVisibilityKeyframes().isEmpty());
        assertEquals(0, history.getUndoSize());
    }

    @Test
    void orphanClipRejectsVisibilityCommand() {
        var orphan = new TimelineClip("orphan", 0f, 5f, 0);
        assertEquals(TimelineCommand.Result.REJECTED,
                TimelineCommandBridge.execute(new AddVisibilityKeyframeCommand(model, orphan,
                        VisibilityKeyframe.ghost(1f, 0.5f))));
        assertEquals(0, history.getUndoSize());
    }

    @Test
    void postNotifyFailureKeepsAppliedHistory() {
        var boom = new AddTrackCommand(model, new TimelineTrack("cam", TrackType.CAMERA)) {
            @Override
            protected void notifyModelChanged() {
                throw new RuntimeException("notify boom");
            }
        };
        assertEquals(TimelineCommand.Result.APPLIED, TimelineCommandBridge.execute(boom));
        assertEquals(1, history.getUndoSize());
        assertEquals(2, model.getTracks().size());
        assertTrue(history.undo());
    }

    @Test
    void redoTextureFailureRestoresExecutionTimeBytesNotStaleImportPrior() throws Exception {
        Path target = tempDir.resolve("skin.png");
        byte[] beforeRedo = new byte[] {7, 7, 7};
        Files.write(target, beforeRedo);

        Map<Path, byte[]> payload = new LinkedHashMap<>();
        payload.put(target, new byte[] {9, 9, 9});

        // Simulate Redo applyImport path: null priors ⇒ snapshot current disk (C / beforeRedo).
        Path blocker = tempDir.resolve("missing-parent");
        Files.writeString(blocker, "not-a-directory");
        Path second = blocker.resolve("nested").resolve("b.png");
        payload.put(second, new byte[] {1});

        assertThrows(java.io.UncheckedIOException.class, () -> BbModelAssetEditing.restoreTextures(payload, null));
        assertArrayEquals(beforeRedo, Files.readAllBytes(target),
                "failed redo write must restore execution-time bytes");
    }

    @Test
    void rollbackFailureIsVisibleToCaller() throws Exception {
        Path target = tempDir.resolve("owned.png");
        Files.write(target, new byte[] {1});
        // Turn target into a directory so restoring bytes via write fails / delete path conflicts.
        // Use a file that cannot be overwritten: replace with directory after capturing prior.
        Path priorPath = tempDir.resolve("prior.png");
        byte[] prior = new byte[] {5, 5};
        Files.write(priorPath, prior);

        // Make rollback attempt write into a path that is a directory.
        Path dirAsFile = tempDir.resolve("not-a-file");
        Files.createDirectories(dirAsFile);
        Map<Path, byte[]> priors = Map.of(dirAsFile, prior);
        assertThrows(java.io.UncheckedIOException.class,
                () -> BbModelAssetEditing.rollbackTextureWrites(List.of(dirAsFile), priors));
    }
}
