package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.ui.timeline.interaction.TimelineKeyframeMoves;

import java.util.ArrayList;
import java.util.List;

/**
 * Atomic single-Undo command moving multiple selected clips and/or keyframes horizontally together.
 */
public final class BatchMoveSelectionCommand extends BaseTimelineCommand {

    public record ClipShift(
            TimelineTrack track,
            TimelineClip clip,
            float oldStart,
            float oldEnd,
            float newStart,
            float newEnd,
            TimelineClip beforeState
    ) {}

    public record PathClipShift(
            TimelineTrack sourceTrack,
            TimelineTrack targetTrack,
            com.director.timeline.model.camera.path.CameraPathClip clip,
            float oldStart,
            float oldEnd,
            float newStart,
            float newEnd
    ) {}

    private final List<ClipShift> clipShifts;
    private final List<PathClipShift> pathClipShifts;
    private final List<TimelineKeyframeMoves.Move> keyframeMoves;
    private final float deltaSeconds;
    private final List<TimelineCommand> executed = new ArrayList<>();

    public BatchMoveSelectionCommand(
            TimelineModel model,
            List<ClipShift> clipShifts,
            List<TimelineKeyframeMoves.Move> keyframeMoves,
            float deltaSeconds) {
        this(model, clipShifts, List.of(), keyframeMoves, deltaSeconds);
    }

    public BatchMoveSelectionCommand(
            TimelineModel model,
            List<ClipShift> clipShifts,
            List<PathClipShift> pathClipShifts,
            List<TimelineKeyframeMoves.Move> keyframeMoves,
            float deltaSeconds) {
        super(model, "selection_moved_batch");
        this.clipShifts = clipShifts == null ? List.of() : List.copyOf(clipShifts);
        this.pathClipShifts = pathClipShifts == null ? List.of() : List.copyOf(pathClipShifts);
        this.keyframeMoves = keyframeMoves == null ? List.of() : List.copyOf(keyframeMoves);
        this.deltaSeconds = deltaSeconds;
    }

    @Override
    protected void doExecute() {
        executed.clear();
        if (model == null || (clipShifts.isEmpty() && pathClipShifts.isEmpty() && keyframeMoves.isEmpty())) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        try {
            if (!clipShifts.isEmpty()) {
                // Sort same-track shifts in movement direction so adjacent clips moving together don't collide mid-batch
                List<ClipShift> orderedClips = new ArrayList<>(clipShifts);
                orderedClips.sort((a, b) -> deltaSeconds >= 0f
                        ? Float.compare(b.oldStart(), a.oldStart())
                        : Float.compare(a.oldStart(), b.oldStart()));
                for (ClipShift shift : orderedClips) {
                    if (shift.track() != null && shift.track().isLocked()) continue;
                    if (Math.abs(shift.newStart() - shift.oldStart()) < 1e-4f
                            && Math.abs(shift.newEnd() - shift.oldEnd()) < 1e-4f) {
                        continue;
                    }
                    MoveClipCommand cmd = new MoveClipCommand(model, shift.clip(), shift.track(), shift.track(),
                            shift.oldStart(), shift.oldEnd(), shift.newStart(), shift.newEnd());
                    TimelineCommand.Result res = cmd.executeResult();
                    if (res == TimelineCommand.Result.APPLIED) {
                        executed.add(cmd);
                    } else if (res == TimelineCommand.Result.REJECTED) {
                        compensateExecute();
                        setResult(TimelineCommand.Result.REJECTED);
                        return;
                    }
                }
            }
            if (!pathClipShifts.isEmpty()) {
                // Sort same-track shifts in movement direction so adjacent clips moving together don't collide mid-batch
                List<PathClipShift> ordered = new ArrayList<>(pathClipShifts);
                ordered.sort((a, b) -> deltaSeconds >= 0f
                        ? Float.compare(b.oldStart(), a.oldStart())
                        : Float.compare(a.oldStart(), b.oldStart()));
                for (PathClipShift shift : ordered) {
                    MovePathClipCommand cmd = new MovePathClipCommand(model, shift.sourceTrack(), shift.targetTrack(),
                            shift.clip(), shift.oldStart(), shift.oldEnd(), shift.newStart(), shift.newEnd());
                    TimelineCommand.Result res = cmd.executeResult();
                    if (res == TimelineCommand.Result.APPLIED) {
                        executed.add(cmd);
                    } else if (res == TimelineCommand.Result.REJECTED) {
                        compensateExecute();
                        setResult(TimelineCommand.Result.REJECTED);
                        return;
                    }
                }
            }
            if (!keyframeMoves.isEmpty()) {
                BatchMoveKeyframeTimesCommand kfCmd = new BatchMoveKeyframeTimesCommand(model, keyframeMoves, deltaSeconds);
                if (kfCmd.executeResult() == TimelineCommand.Result.APPLIED) {
                    executed.add(kfCmd);
                }
            }
        } catch (RuntimeException | Error failure) {
            rollbackExecute(failure);
            throw failure;
        }
        if (executed.isEmpty()) {
            setResult(TimelineCommand.Result.NO_CHANGE);
        } else {
            model.markDurationDirty();
        }
    }

    @Override
    protected void doUndo() {
        if (executed.isEmpty()) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        for (int i = executed.size() - 1; i >= 0; i--) {
            executed.get(i).undoResult();
        }
        model.markDurationDirty();
    }

    @Override
    protected void compensateExecute() {
        for (int i = executed.size() - 1; i >= 0; i--) {
            executed.get(i).undoResult();
        }
        executed.clear();
    }

    private void rollbackExecute(Throwable failure) {
        for (int i = executed.size() - 1; i >= 0; i--) {
            try {
                executed.get(i).undoResult();
            } catch (RuntimeException | Error rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            }
        }
        executed.clear();
    }

    @Override
    public String getDescription() {
        return String.format("批量移动 %d 个片段 / %d 个关键帧 (%+.2fs)",
                clipShifts.size() + pathClipShifts.size(), keyframeMoves.size(), deltaSeconds);
    }
}
