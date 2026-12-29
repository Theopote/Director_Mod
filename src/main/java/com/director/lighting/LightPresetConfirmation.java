package com.director.lighting;

import com.director.timeline.model.TimelineModel;

import java.util.List;
import java.util.Objects;

/**
 * Phase 2.10-E.1 (E1-05) & Phase 2.10-E.2 (E1-R01): Scoped confirmation state for replacing existing
 * keyframes via an animation preset.
 * <p>
 * Binds confirmation strictly to a specific {@code (TimelineModel, LightTimelineClip, Preset, Options, keyStates)}
 * snapshot so switching clips, switching presets, changing preset options, mutating keyframe values/times/interpolation,
 * deleting the clip, switching projects, or closing Director can never apply a stale confirmation to a new target.
 * Clearing or invalidating this state never mutates project data, Dirty state, or Undo history.
 */
public final class LightPresetConfirmation {
    private TimelineModel model;
    private LightTimelineClip clip;
    private LightAnimationPresets.Preset preset;
    private LightAnimationPresets.Options options;
    private List<LightTimelineClip.KeyState> keySnapshot;
    private boolean active;

    public void arm(TimelineModel model, LightTimelineClip clip, LightAnimationPresets.Preset preset) {
        arm(model, clip, preset, preset != null ? LightAnimationPresets.Options.defaultsFor(preset) : null);
    }

    public void arm(
            TimelineModel model,
            LightTimelineClip clip,
            LightAnimationPresets.Preset preset,
            LightAnimationPresets.Options options) {
        if (model == null || clip == null || preset == null || !LightLifecycle.containsClip(model, clip)) {
            clear();
            return;
        }
        this.model = model;
        this.clip = clip;
        this.preset = preset;
        this.options = options != null ? options : LightAnimationPresets.Options.defaultsFor(preset);
        this.keySnapshot = clip.captureState().keys();
        this.active = true;
    }

    public boolean isValidFor(TimelineModel model, LightTimelineClip clip, LightAnimationPresets.Preset preset) {
        return isValidFor(model, clip, preset, preset != null ? LightAnimationPresets.Options.defaultsFor(preset) : null);
    }

    public boolean isValidFor(
            TimelineModel model,
            LightTimelineClip clip,
            LightAnimationPresets.Preset preset,
            LightAnimationPresets.Options currentOptions) {
        if (!active) return false;
        if (model == null || clip == null || preset == null) {
            clear();
            return false;
        }
        LightAnimationPresets.Options normalized = currentOptions != null
                ? currentOptions : LightAnimationPresets.Options.defaultsFor(preset);
        if (this.model != model || this.clip != clip || this.preset != preset
                || !Objects.equals(this.options, normalized)) {
            clear();
            return false;
        }
        if (!LightLifecycle.containsClip(model, clip)) {
            clear();
            return false;
        }
        List<LightTimelineClip.KeyState> currentKeys = clip.captureState().keys();
        if (!Objects.equals(this.keySnapshot, currentKeys)) {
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
        this.options = null;
        this.keySnapshot = null;
        this.active = false;
    }
}
