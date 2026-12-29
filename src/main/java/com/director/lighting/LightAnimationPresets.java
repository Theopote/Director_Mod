package com.director.lighting;

import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.ui.lighting.PointLightParameterEditing;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;

import java.util.ArrayList;
import java.util.List;

/**
 * Phase 2.10-D.2: Lightweight lighting animation presets built strictly on top of existing
 * {@link LightTimelineClip} fades, {@link LightEffect}, and standard {@link LightKeyframe}s.
 * No separate runtime or serialization schema is introduced.
 */
public final class LightAnimationPresets {

    public enum Preset {
        FADE_IN("preset_fade_in", false, false, false, 1.5f, 0.1f, 30f),
        FADE_OUT("preset_fade_out", false, false, false, 1.5f, 0.1f, 30f),
        BREATH("preset_breath", false, false, false, 0.55f, 0.1f, 1f),
        FLICKER("preset_flicker", false, false, false, 0.65f, 0.1f, 1f),
        PULSE("preset_pulse", false, false, false, 0.85f, 0.1f, 1f),
        HORIZONTAL_SWEEP("preset_horizontal_sweep", true, true, true, 60f, 5f, 175f),
        VERTICAL_SWEEP("preset_vertical_sweep", true, true, true, 50f, 5f, 170f),
        CONE_EXPAND("preset_cone_expand", true, true, false, 35f, 5f, 160f),
        CONE_CONTRACT("preset_cone_contract", true, true, false, 35f, 5f, 160f);

        private final String langKey;
        private final boolean requiresSpotlight;
        private final boolean modifiesKeyframes;
        private final boolean supportsReverse;
        private final float defaultMagnitude;
        private final float minMagnitude;
        private final float maxMagnitude;

        Preset(String langKey, boolean requiresSpotlight, boolean modifiesKeyframes, boolean supportsReverse,
               float defaultMagnitude, float minMagnitude, float maxMagnitude) {
            this.langKey = langKey;
            this.requiresSpotlight = requiresSpotlight;
            this.modifiesKeyframes = modifiesKeyframes;
            this.supportsReverse = supportsReverse;
            this.defaultMagnitude = defaultMagnitude;
            this.minMagnitude = minMagnitude;
            this.maxMagnitude = maxMagnitude;
        }

        public String langKey() { return langKey; }
        public boolean requiresSpotlight() { return requiresSpotlight; }
        public boolean modifiesKeyframes() { return modifiesKeyframes; }
        public boolean supportsReverse() { return supportsReverse; }
        public float defaultMagnitude() { return defaultMagnitude; }
        public float minMagnitude() { return minMagnitude; }
        public float maxMagnitude() { return maxMagnitude; }

        public boolean isApplicableTo(PointLight light) {
            if (light == null) return false;
            return !requiresSpotlight || (light.type() != LightType.LINE && light.rig().spotlight());
        }
    }

    public record Options(float magnitude, boolean reverse, TimelineInterpolation interpolation) {
        public static Options defaultsFor(Preset preset) {
            float mag = preset != null ? preset.defaultMagnitude() : 60f;
            return new Options(mag, false, TimelineInterpolation.SMOOTH);
        }

        public TimelineInterpolation safeInterpolation() {
            return interpolation != null ? interpolation : TimelineInterpolation.SMOOTH;
        }
    }

    public enum ApplyResult {
        APPLIED,
        REQUIRES_CONFIRMATION,
        BLOCKED_LOCKED,
        BLOCKED_INVALID,
        BLOCKED_UNSUPPORTED_LIGHT,
        NO_CHANGE
    }

    private static final float MIN_CLIP_LENGTH = 0.05f;

    private LightAnimationPresets() {}

    public static List<Preset> applicablePresets(PointLight light) {
        List<Preset> list = new ArrayList<>();
        for (Preset p : Preset.values()) {
            if (p.isApplicableTo(light)) list.add(p);
        }
        return List.copyOf(list);
    }

    /**
     * Applies a preset to {@code clip} as a single atomic Undoable {@link StateChangeCommand}.
     * Never modifies the base {@link PointLight} asset or any other clip referencing the same light.
     */
    public static ApplyResult apply(
            TimelineModel model,
            TimelineTrack track,
            LightTimelineClip clip,
            Preset preset,
            Options options,
            boolean allowReplaceExistingKeyframes) {
        return applyInternal(model, track, clip, preset, options, allowReplaceExistingKeyframes, isVideoExportActive());
    }

    /** Package-private overload enabling deterministic export-state guard tests without launching MinecraftClient. */
    static ApplyResult applyInternal(
            TimelineModel model,
            TimelineTrack track,
            LightTimelineClip clip,
            Preset preset,
            Options options,
            boolean allowReplaceExistingKeyframes,
            boolean exporting) {
        if (exporting) {
            return ApplyResult.BLOCKED_LOCKED;
        }
        if (model == null || clip == null || preset == null || !LightLifecycle.containsClip(model, clip)) {
            return ApplyResult.BLOCKED_INVALID;
        }
        // DR-01: Always resolve the authoritative owning track from model and reject mismatched/foreign tracks.
        TimelineTrack actualTrack = model.findTrackForClip(clip);
        if (actualTrack == null || (track != null && track != actualTrack)) {
            return ApplyResult.BLOCKED_INVALID;
        }
        if (LightEditContext.isClipEditLocked(model, actualTrack, clip)) {
            return ApplyResult.BLOCKED_LOCKED;
        }
        PointLight base = model.getPointLight(clip.lightId());
        if (base == null) {
            return ApplyResult.BLOCKED_INVALID;
        }
        if (!preset.isApplicableTo(base)) {
            return ApplyResult.BLOCKED_UNSUPPORTED_LIGHT;
        }
        float start = clip.getStartTime();
        float end = clip.getEndTime();
        float length = end - start;
        if (!Float.isFinite(start) || !Float.isFinite(end) || !Float.isFinite(length) || length < MIN_CLIP_LENGTH) {
            return ApplyResult.BLOCKED_INVALID;
        }
        Options opt = options != null ? options : Options.defaultsFor(preset);
        if (!Float.isFinite(opt.magnitude())) {
            return ApplyResult.BLOCKED_INVALID;
        }

        if (preset.modifiesKeyframes() && !clip.getClipKeyframes().isEmpty() && !allowReplaceExistingKeyframes) {
            return ApplyResult.REQUIRES_CONFIRMATION;
        }

        // Flush any in-flight parameter edits cleanly before creating the atomic preset command
        PointLightParameterEditing.finish();

        // Re-verify clip/track validity after flushing pending edits (guards stale targets mid-confirmation)
        if (!LightLifecycle.containsClip(model, clip)
                || model.findTrackForClip(clip) != actualTrack
                || LightEditContext.isClipEditLocked(model, actualTrack, clip)) {
            return ApplyResult.BLOCKED_LOCKED;
        }

        LightTimelineClip.State before = clip.captureState();
        LightTimelineClip.State after = buildTargetState(clip, base, preset, opt, before);
        if (after == null) {
            return ApplyResult.BLOCKED_INVALID;
        }
        if (before.equals(after)) {
            return ApplyResult.NO_CHANGE;
        }

        TimelineCommand.Result result = TimelineCommandBridge.execute(
                new StateChangeCommand(model, "Apply light preset: " + preset.name(),
                        () -> {
                            clip.restoreState(before);
                            PointLightRuntime.invalidateLogicCache();
                            PointLightRuntime.update(model);
                        },
                        () -> {
                            clip.restoreState(after);
                            PointLightRuntime.invalidateLogicCache();
                            PointLightRuntime.update(model);
                        }));
        return result == TimelineCommand.Result.APPLIED ? ApplyResult.APPLIED : ApplyResult.NO_CHANGE;
    }

    private static boolean isVideoExportActive() {
        return evaluateExportGuard(() -> com.director.export.video.VideoExportManager.getInstance().isExporting());
    }

    /**
     * Phase 2.10-E.2 (E2-06 / DR-R01): Fail-closed export guard.
     * Directly reads {@code VideoExportManager.getInstance().isExporting()}; if an unexpected exception occurs,
     * blocks editing ({@code true}) rather than failing open.
     */
    static boolean evaluateExportGuard(java.util.function.BooleanSupplier exportCheck) {
        if (exportCheck == null) return true;
        try {
            return exportCheck.getAsBoolean();
        } catch (RuntimeException | Error ex) {
            return true;
        }
    }

    private static LightTimelineClip.State buildTargetState(
            LightTimelineClip clip, PointLight base, Preset preset, Options opt, LightTimelineClip.State before) {
        float start = before.start();
        float end = before.end();
        float length = end - start;

        return switch (preset) {
            case FADE_IN -> {
                float fadeDur = Math.max(0.05f, Math.min(length, 1.5f));
                yield new LightTimelineClip.State(
                        start, end, before.keys(), before.turnOn(), before.effect(), fadeDur, before.fadeOut());
            }
            case FADE_OUT -> {
                float fadeDur = Math.max(0.05f, Math.min(length, 1.5f));
                yield new LightTimelineClip.State(
                        start, end, before.keys(), before.turnOn(), before.effect(), before.fadeIn(), fadeDur);
            }
            case BREATH -> new LightTimelineClip.State(
                    start, end, before.keys(), before.turnOn(),
                    new LightEffect(LightEffect.Mode.BREATH, 0.55f, 0.5f, 0),
                    before.fadeIn(), before.fadeOut());
            case FLICKER -> new LightTimelineClip.State(
                    start, end, before.keys(), before.turnOn(),
                    new LightEffect(LightEffect.Mode.FLICKER, 0.65f, 6.0f, 7),
                    before.fadeIn(), before.fadeOut());
            case PULSE -> new LightTimelineClip.State(
                    start, end, before.keys(), before.turnOn(),
                    new LightEffect(LightEffect.Mode.PULSE, 0.85f, 1.5f, 0),
                    before.fadeIn(), before.fadeOut());
            case HORIZONTAL_SWEEP -> {
                float amp = clamp(opt.magnitude(), preset.minMagnitude(), preset.maxMagnitude());
                float half = amp * 0.5f;
                float startYaw = wrapYaw(base.yaw() - half);
                float endYaw = wrapYaw(base.yaw() + half);
                if (opt.reverse()) {
                    float tmp = startYaw; startYaw = endYaw; endYaw = tmp;
                }
                // Avoid gimbal lock when spotlight points nearly straight down (+90) or straight up (-90):
                // cos(+-90) == 0 makes pure yaw rotation invisible, so tilt to a +-45 deg sweep pitch.
                float sweepPitch = Math.abs(base.pitch()) > 75f
                        ? Math.copySign(45f, base.pitch())
                        : base.pitch();
                PointLight startPose = base.area(base.width(), base.height(), startYaw, sweepPitch);
                PointLight endPose = base.area(base.width(), base.height(), endYaw, sweepPitch);
                yield twoKeyState(before, startPose, endPose, opt.safeInterpolation());
            }
            case VERTICAL_SWEEP -> {
                float amp = clamp(opt.magnitude(), preset.minMagnitude(), preset.maxMagnitude());
                float half = amp * 0.5f;
                float startPitch = base.pitch() - half;
                float endPitch = base.pitch() + half;
                if (startPitch < -90f) {
                    endPitch = Math.min(90f, endPitch + (-90f - startPitch));
                    startPitch = -90f;
                }
                if (endPitch > 90f) {
                    startPitch = Math.max(-90f, startPitch - (endPitch - 90f));
                    endPitch = 90f;
                }
                startPitch = clamp(startPitch, -90f, 90f);
                endPitch = clamp(endPitch, -90f, 90f);
                if (opt.reverse()) {
                    float tmp = startPitch; startPitch = endPitch; endPitch = tmp;
                }
                PointLight startPose = base.area(base.width(), base.height(), base.yaw(), startPitch);
                PointLight endPose = base.area(base.width(), base.height(), base.yaw(), endPitch);
                yield twoKeyState(before, startPose, endPose, opt.safeInterpolation());
            }
            case CONE_EXPAND -> {
                float delta = clamp(opt.magnitude(), preset.minMagnitude(), preset.maxMagnitude());
                float startAngle = clamp(base.rig().angle(), 1f, 175f);
                float endAngle = clamp(startAngle + delta, 1f, 175f);
                if (endAngle - startAngle < 1f) {
                    endAngle = 175f;
                    startAngle = Math.max(1f, 175f - delta);
                }
                PointLight startPose = base.withRig(base.rig().withCone(startAngle, base.rig().softness()));
                PointLight endPose = base.withRig(base.rig().withCone(endAngle, base.rig().softness()));
                yield twoKeyState(before, startPose, endPose, opt.safeInterpolation());
            }
            case CONE_CONTRACT -> {
                float delta = clamp(opt.magnitude(), preset.minMagnitude(), preset.maxMagnitude());
                float startAngle = clamp(base.rig().angle(), 1f, 175f);
                float endAngle = clamp(startAngle - delta, 1f, 175f);
                if (startAngle - endAngle < 1f) {
                    endAngle = 1f;
                    startAngle = Math.min(175f, 1f + delta);
                }
                PointLight startPose = base.withRig(base.rig().withCone(startAngle, base.rig().softness()));
                PointLight endPose = base.withRig(base.rig().withCone(endAngle, base.rig().softness()));
                yield twoKeyState(before, startPose, endPose, opt.safeInterpolation());
            }
        };
    }

    private static LightTimelineClip.State twoKeyState(
            LightTimelineClip.State before, PointLight startPose, PointLight endPose, TimelineInterpolation interp) {
        LightKeyframe k0 = new LightKeyframe(before.start(), startPose);
        k0.setInterpolation(interp);
        LightKeyframe k1 = new LightKeyframe(before.end(), endPose);
        k1.setInterpolation(interp);
        List<LightTimelineClip.KeyState> keys = List.of(
                new LightTimelineClip.KeyState(k0, before.start(), startPose, interp),
                new LightTimelineClip.KeyState(k1, before.end(), endPose, interp));
        return new LightTimelineClip.State(
                before.start(), before.end(), keys, before.turnOn(), before.effect(), before.fadeIn(), before.fadeOut());
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private static float wrapYaw(float deg) {
        float w = ((deg + 180f) % 360f + 360f) % 360f - 180f;
        return w == -180f && deg > 0 ? 180f : w;
    }
}
