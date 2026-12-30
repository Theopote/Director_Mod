package com.director.ui.properties.adapters;

import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelGraphic;
import com.director.core.voxel.VoxelEffects;
import com.director.timeline.model.TimelineModel;

/** Ephemeral editor state. Nothing here is installed on a clip or copied into an export. */
public record VoxelAnimationPreview(VoxelClip clip, VoxelGraphic graphic, VoxelEffects original, VoxelEffects draft,
                                    Mode mode, long started) {
    public enum Mode { LIVE, ENTRANCE, EXIT, PAINT }

    private static VoxelAnimationPreview current;
    private static boolean refreshed;
    private static VoxelClip geometryOwner, geometryDraft;
    private static VoxelGraphic geometrySource;
    private static boolean geometryShown;
    private static VoxelGraphic.Pose draftFrom,draftTo;

    interface PoseSink { void set(VoxelGraphic.Pose from, VoxelGraphic.Pose to, VoxelKeyDraft keys); }
    private static VoxelKeyDraft draftKeys;
    private static PoseSink sink;
    private static long generation;
    private static VoxelClip liveOwner;
    private static boolean liveShown;

    // Keep ordinary key insertion disabled even while a draft is invalid or rebuilding.
    static void markLive(VoxelClip clip) {
        liveOwner = clip;
        liveShown = true;
    }

    public static boolean canTransform(VoxelClip clip) {
        if (geometryFor(clip) == null) return liveOwner != clip;
        return sink != null && draftKeys.matches(clip);
    }

    public static DraftDrag beginDraftDrag(VoxelClip clip, float time) {
        return geometryFor(clip) != null && canTransform(clip) ? new DraftDrag(clip, time) : null;
    }

    public static final class DraftDrag {
        private final VoxelClip owner;
        private final VoxelKeyDraft keys = draftKeys;
        private VoxelKeyDraft lastKeys = keys;
        private final long session = generation;
        private final VoxelGraphic.Pose from = draftFrom, to = draftTo, initial;
        private VoxelGraphic.Pose lastFrom = from, lastTo = to;

        private DraftDrag(VoxelClip owner, float time) {
            this.owner = owner;
            initial = owner.sample(time, from, to, keys.after());
        }

        public boolean valid() {
            return geometryFor(owner) != null && session == generation && lastKeys.equals(draftKeys) && keys.matches(owner)
                    && lastFrom.equals(draftFrom) && lastTo.equals(draftTo);
        }

        private VoxelGraphic.Pose offset(VoxelGraphic.Pose p, VoxelGraphic.Pose value) {
            return geometryDraft.grid().snap(geometryDraft.graphic(),new VoxelGraphic.Pose(p.x() + (value.x() - initial.x()),
                    p.y() + (value.y() - initial.y()), p.z() + (value.z() - initial.z()),
                    p.yaw() + (value.yaw() - initial.yaw()),
                    (float)(p.scale() * ((double)value.scale() / initial.scale())),
                    p.pitch() + (value.pitch() - initial.pitch()), p.roll() + (value.roll() - initial.roll()),
                    (float)(p.scaleY()*((double)value.scaleY()/initial.scaleY())),
                    (float)(p.scaleZ()*((double)value.scaleZ()/initial.scaleZ()))));
        }

        public boolean apply(VoxelGraphic.Pose value) {
            if (!valid()) return false;
            VoxelGraphic.Pose a, z;
            VoxelKeyDraft updated;
            try {
                a = offset(from, value);
                z = offset(to, value);
                updated = keys.transform(p -> offset(p, value));
            } catch (IllegalArgumentException outsideLimits) {
                return false;
            }
            sink.set(a, z, updated);
            draftKeys = lastKeys = updated;
            draftFrom = lastFrom = a;
            draftTo = lastTo = z;
            return true;
        }

        public void cancel() {
            if (valid()) apply(initial);
        }
    }

    static void showGeometry(VoxelClip owner,VoxelClip draft) {
        showGeometry(owner,draft,owner.graphic().from(),owner.graphic().to());
    }

    static void showGeometry(VoxelClip owner,VoxelClip draft,VoxelGraphic.Pose from,VoxelGraphic.Pose to) {
        showGeometry(owner,draft,from,to,null);
    }

    static void showGeometry(VoxelClip owner,VoxelClip draft,VoxelGraphic.Pose from,VoxelGraphic.Pose to,PoseSink target) {
        var keys = geometryOwner == owner && draftKeys != null && draftKeys.matches(owner)
                && sink == target ? draftKeys : VoxelKeyDraft.capture(owner);
        showGeometry(owner,draft,from,to,target,keys);
    }

    static void showGeometry(VoxelClip owner,VoxelClip draft,VoxelGraphic.Pose from,VoxelGraphic.Pose to,
                             PoseSink target,VoxelKeyDraft keys) {
        if (forClip(owner)!=null) return;
        draftKeys = keys;
        if (geometryOwner != owner || geometrySource != owner.graphic() || target != sink) generation++;
        sink = target;
        draftFrom=from;
        draftTo=to;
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

    /** Shape, occupancy, sides and palette always come from one source. Pose stays on the owner. */
    public static VoxelClip renderSource(VoxelClip owner,boolean allowDraft) {
        var draft=allowDraft ? geometryFor(owner) : null;
        return draft==null ? owner : draft;
    }

    public static VoxelGraphic.Pose renderPose(VoxelClip owner,float time,boolean allowDraft) {
        return allowDraft && geometryFor(owner)!=null
                ? owner.sample(time,draftFrom,draftTo,draftKeys.after()) : owner.sample(time);
    }

    public static void clearGeometry() {
        generation++;
        draftKeys = null;
        sink = null;
        draftFrom=draftTo=null;
        geometrySource = null;
        geometryOwner = geometryDraft = null;
        geometryShown = false;
    }

    public static void beginPanelPass() { liveShown = refreshed = geometryShown = false; }
    public static void endPanelPass() { if (!liveShown) liveOwner = null; if (!refreshed) clear(); if (!geometryShown) clearGeometry(); }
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
        if (last==null || last.mode!=mode || !last.draft.equals(draft))
            current = new VoxelAnimationPreview(clip,clip.graphic(),clip.effects(),draft,mode,start);
        refreshed = true;
    }

    public static boolean available(TimelineModel model,VoxelClip clip) {
        var track = clip.getParentTrack();
        return track!=null && !clip.hidden() && !track.isLocked() && track.isVisible() && !track.isMuted()
                && !model.isPlaying() && !model.isScrubbing()
                && model.getCurrentTime()>=clip.getStartTime() && model.getCurrentTime()<clip.getEndTime()
                && (track.isSolo() || model.getTracks().stream().noneMatch(t -> t.getType()==track.getType()
                        && t.isVisible() && !t.isMuted() && t.isSolo()));
    }

    public com.director.core.voxel.VoxelPaint.Frame paint(float time,long now) {
        if (mode!=Mode.PAINT) return draft.paintAt(clip,time);
        double duration = (double)clip.getEndTime()-clip.getStartTime();
        if (!(duration>0)) return null;
        double elapsed = Math.max(0L,now-started)/1_000_000_000d;
        return draft.paintElapsed(clip,elapsed%duration);
    }

    public VoxelEffects.Frame frame(float time,long now) {
        if (mode==Mode.PAINT) return null;
        if (mode==Mode.LIVE) return draft.frame(clip,time);
        boolean leaving = mode==Mode.EXIT;
        var phase = leaving ? draft.exit() : draft.entrance();
        if (phase.duration()==0) return null;
        long duration = Math.round(phase.duration()*1_000_000_000d);
        double progress = (Math.max(0L,now-started)%duration)/(double)duration;
        return new VoxelEffects.Frame(clip,phase,progress,leaving,draft.seed());
    }
}
