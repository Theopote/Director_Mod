package com.director.lighting;

import com.director.timeline.model.TimelineModel;

import java.util.List;

/**
 * Phase 2.10-E.1 (E1-05): Scoped confirmation state for replacing existing keyframes via an animation preset.
 * <p>
 * Binds confirmation strictly to a specific {@code (TimelineModel, LightTimelineClip, Preset, keyframeSignature)}
 * tuple so switching clips, switching presets, mutating keyframes, deleting the clip, switching projects,
 * or closing Director can never apply a stale confirmation to a new target.
 * Clearing or invalidating this state never mutates project data, Dirty state, or Undo history.
 */
public final class LightPresetConfirmation {
    private TimelineModel model;
    private LightTimelineClip clip;
    private LightAnimationPresets.Preset preset;
    private long keyframeSignature;
    private boolean active;

    public void arm(TimelineModel model, LightTimelineClip clip, LightAnimationPresets.Preset preset) {
        if (model == null || clip == null || preset == null || !LightLifecycle.containsClip(model, clip)) {
            clear();
            return;
        }
        this.model = model;
        this.clip = clip;
        this.preset = preset;
        this.keyframeSignature = computeKeyframeSignature(clip);
        this.active = true;
    }

    public boolean isValidFor(TimelineModel model, LightTimelineClip clip, LightAnimationPresets.Preset preset) {
        if (!active) return false;
        if (model == null || clip == null || preset == null) {
            clear();
            return false;
        }
        if (this.model != model || this.clip != clip || this.preset != preset) {
            clear();
            return false;
        }
        if (!LightLifecycle.containsClip(model, clip)) {
            clear();
            return false;
        }
        if (computeKeyframeSignature(clip) != this.keyframeSignature) {
            clear();
            return false;
        }
        return true;
    }

    public boolean isActive() {
        return active;
    }

    public void clear() {
        this.model = null;
        this.clip = null;
        this.preset = null;
        this.keyframeSignature = 0L;
        this.active = false;
    }

    static long computeKeyframeSignature(LightTimelineClip clip) {
        if (clip == null) return 0L;
        List<?> keys = clip.getClipKeyframes();
        long sig = 1469598103934665603L;
        sig = (sig ^ keys.size()) * 1099511628211L;
        for (Object item : keys) {
            if (item instanceof LightKeyframe kf) {
                sig = (sig ^ kf.getId().getMostSignificantBits()) * 1099511628211L;
                sig = (sig ^ kf.getId().getLeastSignificantBits()) * 1099511628211L;
                sig = (sig ^ Float.floatToIntBits(kf.getTime())) * 1099511628211L;
            }
        }
        return sig;
    }
}
