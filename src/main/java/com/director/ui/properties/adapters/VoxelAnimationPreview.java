package com.director.ui.properties.adapters;

import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelGraphic;
import com.director.core.voxel.VoxelEffects;
import com.director.timeline.model.TimelineModel;

/** Ephemeral editor state. Nothing here is installed on a clip or copied into an export. */
public record VoxelAnimationPreview(VoxelClip clip, VoxelGraphic graphic, VoxelEffects original, VoxelEffects draft,
                                    Mode mode, long started) {
    public enum Mode { LIVE, ENTRANCE, EXIT }

    private static VoxelAnimationPreview current;
    private static boolean refreshed;
    private static VoxelClip geometryOwner, geometryDraft;
    private static VoxelGraphic geometrySource;
    private static boolean geometryShown;

    static void showGeometry(VoxelClip owner,VoxelClip draft) {
        if (forClip(owner)!=null) return;
        geometrySource = owner.graphic();
        geometryOwner = owner;
        geometryDraft = draft;
        geometryShown = true;
    }

    public static VoxelClip geometryFor(VoxelClip clip) {
        if (geometryOwner==null || geometryOwner!=clip) return null;
        if (clip.graphic()!=geometrySource) clearGeometry();
        return geometryDraft;
    }

    public static void clearGeometry() {
        geometrySource = null;
        geometryOwner = geometryDraft = null;
        geometryShown = false;
    }

    public static void beginPanelPass() { refreshed = geometryShown = false; }
    public static void endPanelPass() { if (!refreshed) clear(); if (!geometryShown) clearGeometry(); }
    public static void clear() { current = null; }
    public static VoxelAnimationPreview forClip(VoxelClip clip) {
        if (current==null || current.clip!=clip) return null;
        if (clip.effects()!=current.original || clip.graphic()!=current.graphic) clear();
        return current;
    }

    static void update(VoxelClip clip,VoxelEffects draft,Mode mode,long now) {
        var last = forClip(clip);
        long start = last!=null && last.mode==mode ? last.started : now;
        clearGeometry();
        current = new VoxelAnimationPreview(clip,clip.graphic(),clip.effects(),draft,mode,start);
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
