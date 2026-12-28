package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineSelectable;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.clip.ClipKeyframe;
import com.director.timeline.model.season.SeasonKeyframe;
import com.director.timeline.model.time.TimeKeyframe;
import com.director.timeline.model.weather.WeatherKeyframe;
import com.director.ui.timeline.interaction.TimelineKeyframeMoves;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Moves several selected keys by one drag, as a single undo step. */
public final class BatchMoveKeyframeTimesCommand extends BaseTimelineCommand {
    private final List<TimelineKeyframeMoves.Move> moves;
    private final float anchorDelta;
    private boolean applied;

    public BatchMoveKeyframeTimesCommand(TimelineModel model, List<TimelineKeyframeMoves.Move> moves, float anchorDelta) {
        super(model, "keyframes_moved_batch");
        this.moves = moves == null ? List.of() : List.copyOf(moves);
        this.anchorDelta = anchorDelta;
    }

    @Override
    protected void doExecute() {
        List<TimelineKeyframeMoves.Move> changed = changedMoves();
        if (changed.isEmpty() || !unique(changed, true)) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        apply(changed, true);
        applied = true;
        notifyPlayback(changed);
    }

    @Override
    protected void doUndo() {
        if (!applied) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        apply(changedMoves(), false);
        applied = false;
        notifyPlayback(changedMoves());
    }

    @Override
    protected void compensateExecute() {
        if (!applied) return;
        apply(changedMoves(), false);
        applied = false;
    }

    @Override
    public boolean canUndo() {
        return applied;
    }

    @Override
    public String getDescription() {
        return TimelineKeyframeMoves.describe(changedMoves().size(), anchorDelta);
    }

    private List<TimelineKeyframeMoves.Move> changedMoves() {
        List<TimelineKeyframeMoves.Move> changed = new ArrayList<>();
        for (TimelineKeyframeMoves.Move move : moves) {
            if (move != null && move.key() != null && Float.compare(move.oldTime(), move.newTime()) != 0) changed.add(move);
        }
        return changed;
    }

    private boolean unique(List<TimelineKeyframeMoves.Move> changed, boolean forward) {
        Set<String> seen = new HashSet<>();
        for (TimelineKeyframeMoves.Move move : changed) {
            if (move.track() != null && move.track().isLocked()) return false;
            if (!present(move)) return false;
            float time = forward ? move.newTime() : move.oldTime();
            if (!Float.isFinite(time) || !inside(move, time, model == null ? 0f : model.getDuration())) return false;
            if (!seen.add(ownerKey(move) + "@" + Float.floatToIntBits(time))) return false;
            if (occupies(move, time, changed)) return false;
        }
        return true;
    }

    private void apply(List<TimelineKeyframeMoves.Move> changed, boolean forward) {
        for (TimelineKeyframeMoves.Move move : changed) {
            float time = forward ? move.newTime() : move.oldTime();
            switch (move.kind()) {
                case CLIP -> move.clip().moveKeyframe((ClipKeyframe) move.key(), time);
                case CAMERA_PATH -> {
                    ((CameraKeyframe) move.key()).setTime(time);
                    move.path().onKeyframeChanged();
                }
                case AUTOMATION -> setAutomationTime((TimelineSelectable) move.key(), time);
            }
        }
    }

    private static boolean present(TimelineKeyframeMoves.Move move) {
        return switch (move.kind()) {
            case CLIP -> move.clip() != null && move.clip().getClipKeyframes().contains(move.key());
            case CAMERA_PATH -> move.path() != null && move.key() instanceof CameraKeyframe camera && move.path().containsKeyframe(camera);
            case AUTOMATION -> move.track() != null && move.track().getAutomationKeyframes().contains(move.key());
        };
    }

    private static boolean inside(TimelineKeyframeMoves.Move move, float time, float duration) {
        return switch (move.kind()) {
            case CLIP -> move.clip().containsTime(time);
            case CAMERA_PATH -> time >= move.path().getStartTime() - 1e-4f && time <= move.path().getEndTime() + 1e-4f;
            case AUTOMATION -> time >= 0f && time <= duration;
        };
    }

    private static boolean occupies(TimelineKeyframeMoves.Move move, float time, List<TimelineKeyframeMoves.Move> changed) {
        Set<Object> moving = new HashSet<>();
        for (TimelineKeyframeMoves.Move candidate : changed) {
            if (ownerKey(candidate).equals(ownerKey(move))) moving.add(candidate.key());
        }
        return switch (move.kind()) {
            case CLIP -> move.clip().getClipKeyframes().stream().anyMatch(key -> !moving.contains(key) && Float.compare(key.getTime(), time) == 0);
            case CAMERA_PATH -> move.path().getKeyframes().stream().anyMatch(key -> key != null && !moving.contains(key) && Float.compare(key.getTime(), time) == 0);
            case AUTOMATION -> move.track().getAutomationKeyframes().stream().anyMatch(key -> !moving.contains(key) && Float.compare(key.getStartTime(), time) == 0);
        };
    }

    private static String ownerKey(TimelineKeyframeMoves.Move move) {
        Object owner = switch (move.kind()) {
            case CLIP -> move.clip();
            case CAMERA_PATH -> move.path();
            case AUTOMATION -> move.track();
        };
        return move.kind() + ":" + System.identityHashCode(owner);
    }

    private static void setAutomationTime(TimelineSelectable keyframe, float time) {
        switch (keyframe) {
            case CameraKeyframe camera -> camera.setTime(time);
            case com.director.timeline.model.TimelineMarker marker -> marker.setTime(time);
            case TimeKeyframe timeKeyframe -> timeKeyframe.setTime(time);
            case SeasonKeyframe season -> season.setTime(time);
            case WeatherKeyframe weather -> weather.setTime(time);
            case AudioEvent audio -> audio.setTime(time);
            default -> throw new IllegalStateException("Unsupported keyframe: " + keyframe.getClass().getSimpleName());
        }
    }

    private void notifyPlayback(List<TimelineKeyframeMoves.Move> changed) {
        boolean camera = false;
        boolean time = false;
        boolean season = false;
        boolean weather = false;
        for (TimelineKeyframeMoves.Move move : changed) {
            Object key = move.key();
            camera |= key instanceof CameraKeyframe;
            time |= key instanceof TimeKeyframe;
            season |= key instanceof SeasonKeyframe;
            weather |= key instanceof WeatherKeyframe;
        }
        if (camera) com.director.timeline.playback.camera.TimelineCameraController.getInstance().onKeyframeChanged();
        if (time) com.director.timeline.playback.time.TimelineWorldController.getInstance().rebuildFromActiveTrack();
        if (season) com.director.timeline.playback.season.TimelineSeasonController.getInstance().rebuildFromActiveTrack();
        if (weather) com.director.timeline.playback.weather.TimelineWeatherController.getInstance().rebuildFromActiveTrack();
    }
}
