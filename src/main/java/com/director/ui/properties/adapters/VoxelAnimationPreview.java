package com.director.ui.properties.adapters;

import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelEffects;
import com.director.timeline.model.TimelineModel;

/** Ephemeral editor state. Nothing here is installed on a clip or copied into an export. */
public record VoxelAnimationPreview(VoxelClip clip, VoxelEffects original, VoxelEffects draft,
                                    Mode mode, long started) {
    public enum Mode { LIVE, ENTRANCE, EXIT }

    private static VoxelAnimationPreview current;
    private static boolean refreshed;

    public static void beginPanelPass() { refreshed = false; }
    public static void endPanelPass() { if (!refreshed) clear(); }
    public static void clear() { current = null; }
    public static VoxelAnimationPreview forClip(VoxelClip clip) {
        return current!=null && current.clip==clip && clip.effects()==current.original ? current : null;
    }

    static void update(VoxelClip clip,VoxelEffects draft,Mode mode,long now) {
        var last = forClip(clip);
        long start = last!=null && last.mode==mode ? last.started : now;
        current = new VoxelAnimationPreview(clip,clip.effects(),draft,mode,start);
        refreshed = true;
    }

    public static boolean available(TimelineModel model,VoxelClip clip) {
        var track = clip.getParentTrack();
        return track!=null && !track.isLocked() && track.isVisible() && !track.isMuted()
                && !model.isPlaying() && !model.isScrubbing()
                && model.getCurrentTime()>=clip.getStartTime() && model.getCurrentTime()<clip.getEndTime()
                && (track.isSolo() || model.getTracks().stream().noneMatch(t -> t.getType()==track.getType()
                        && t.isVisible() && !t.isMuted() && t.isSolo()));
    }

    public VoxelEffects.Frame frame(float time,long now) {
        if (mode==Mode.LIVE) return draft.frame(clip,time);
        boolean leaving = mode==Mode.EXIT;
        var phase = leaving ? draft.exit() : draft.entrance();
        if (phase.duration()==0) return null;
        long duration = Math.round(phase.duration()*1_000_000_000d);
        double progress = (Math.max(0L,now-started)%duration)/(double)duration;
        return new VoxelEffects.Frame(clip,phase,progress,leaving,draft.seed());
    }
}
