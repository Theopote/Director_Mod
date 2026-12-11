package com.director.ui.timeline.interaction;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineSelectable;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.clip.ClipKeyframe;

import java.util.ArrayList;
import java.util.List;

/** Plans a same-delta move for the key under the pointer and the other selected keys of the same kind. */
public final class TimelineKeyframeMoves {
    public enum Kind { CLIP, AUTOMATION, CAMERA_PATH }

    public record Move(Kind kind, TimelineTrack track, TimelineClip clip, CustomPathClip path,
                       Object key, float oldTime, float newTime) {}

    private static final float EDGE = 0.001f;
    private static final int TICKS_PER_SECOND = 20;

    private TimelineKeyframeMoves() {}

    public static List<Move> clipMoves(TimelineModel model, TimelineClip anchorClip, ClipKeyframe anchor,
                                       float anchorOld, float anchorNew) {
        List<Move> moves = new ArrayList<>();
        if (model == null || anchorClip == null || anchor == null) return moves;
        for (Object item : model.getSelectedItems()) {
            if (!(item instanceof ClipKeyframe key)) continue;
            Owner owner = findClip(model, key);
            if (owner == null || owner.track.isLocked()) continue;
            addClip(moves, owner, key, key == anchor ? anchorOld : key.getTime(), anchorOld, anchorNew);
        }
        if (moves.stream().noneMatch(move -> move.key == anchor)) {
            Owner owner = findClip(model, anchor);
            if (owner != null && !owner.track.isLocked()) {
                addClip(moves, owner, anchor, anchorOld, anchorOld, anchorNew);
            }
        }
        return moves;
    }

    public static List<Move> automationMoves(TimelineModel model, TimelineTrack track, TimelineSelectable anchor,
                                             float anchorOld, float anchorNew) {
        List<Move> moves = new ArrayList<>();
        if (model == null || track == null || track.isLocked() || anchor == null || anchor instanceof AudioEvent) {
            return moves;
        }
        CustomPathClip path = anchor instanceof CameraKeyframe camera ? track.findCustomPathClipForKeyframe(camera) : null;
        for (Object item : model.getSelectedItems()) {
            if (item instanceof TimelineSelectable selectable) addAutomation(moves, model, track, path, selectable, anchor, anchorOld, anchorNew);
        }
        if (moves.stream().noneMatch(move -> move.key == anchor)) {
            addAutomation(moves, model, track, path, anchor, anchor, anchorOld, anchorNew);
        }
        return moves;
    }

    public static String describe(int count, float deltaSeconds) {
        int ticks = Math.round(deltaSeconds * TICKS_PER_SECOND);
        String signed = (ticks > 0 ? "+" : "") + ticks;
        if (count <= 1) return "移动关键帧 " + signed + " tick";
        return "成组移动 " + count + " 个关键帧 " + signed + " tick";
    }

    public static float shift(float origin, float anchorOld, float anchorNew, float min, float max) {
        float time = origin + (anchorNew - anchorOld);
        if (!(max >= min)) return origin;
        return Math.max(min, Math.min(max, time));
    }

    private static void addClip(List<Move> moves, Owner owner, ClipKeyframe key, float oldTime, float anchorOld, float anchorNew) {
        float min = owner.clip.getStartTime() + EDGE;
        float max = owner.clip.getEndTime() - EDGE;
        float next = shift(oldTime, anchorOld, anchorNew, min, max);
        moves.add(new Move(Kind.CLIP, owner.track, owner.clip, null, key, oldTime, next));
    }

    private static void addAutomation(List<Move> moves, TimelineModel model, TimelineTrack track, CustomPathClip path,
                                      TimelineSelectable key, TimelineSelectable anchor, float anchorOld, float anchorNew) {
        if (key instanceof AudioEvent) return;
        float oldTime = key == anchor ? anchorOld : key.getStartTime();
        if (path != null) {
            if (!(key instanceof CameraKeyframe camera) || !path.containsKeyframe(camera)) return;
            float next = shift(oldTime, anchorOld, anchorNew, path.getStartTime() + EDGE, path.getEndTime() - EDGE);
            moves.add(new Move(Kind.CAMERA_PATH, track, null, path, key, oldTime, next));
            return;
        }
        if (!track.getAutomationKeyframes().contains(key)) return;
        if (key instanceof CameraKeyframe camera && track.findCustomPathClipForKeyframe(camera) != null) return;
        float next = shift(oldTime, anchorOld, anchorNew, 0f, model.getDuration());
        moves.add(new Move(Kind.AUTOMATION, track, null, null, key, oldTime, next));
    }

    private static Owner findClip(TimelineModel model, ClipKeyframe key) {
        for (TimelineTrack track : model.getTracks()) {
            if (track == null) continue;
            for (TimelineClip clip : track.getClips()) {
                if (clip != null && clip.getClipKeyframes().contains(key)) return new Owner(track, clip);
            }
        }
        return null;
    }

    private record Owner(TimelineTrack track, TimelineClip clip) {}
}
