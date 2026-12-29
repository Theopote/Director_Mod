package com.director.ui.properties.adapters;

import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.WholeContainerAnimationConfig;
import com.director.core.animation.effect.BlockEffectRegistry;
import com.director.core.animation.effect.EffectInstance;
import com.director.core.animation.effect.EffectType;
import com.director.core.animation.effect.IBlockEffect;
import com.director.core.animation.effect.preset.EffectPreset;
import com.director.export.video.VideoExportManager;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.util.EffectClipboardManager;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Backend-guarded, atomic Undo/Redo editing operations for container clip visual effects.
 * <p>
 * Enforces track-lock and video-export protection (fail-closed) independent of ImGui disabled
 * state, guarantees one atomic {@link StateChangeCommand} per user action, and prevents no-op
 * mutations from polluting Undo history or project Dirty state.
 */
public final class ClipEffectEditOperations {

    private static volatile BooleanSupplier exportCheck =
            () -> VideoExportManager.getInstance().isExporting();

    private ClipEffectEditOperations() {}

    /** Package-private test hook to simulate active video export without starting FFmpeg. */
    static void setExportCheckForTest(BooleanSupplier check) {
        exportCheck = check != null
                ? check
                : () -> VideoExportManager.getInstance().isExporting();
    }

    /** Fail-closed export check: treats unexpected query failures as exporting (blocks edits). */
    public static boolean isExporting() {
        try {
            return exportCheck.getAsBoolean();
        } catch (Throwable failure) {
            return true;
        }
    }

    public static boolean isTrackLocked(TimelineClip clip) {
        if (clip == null) {
            return false;
        }
        TimelineTrack parent = clip.getParentTrack();
        return parent != null && parent.isLocked();
    }

    public static boolean isClipReadOnly(TimelineClip clip) {
        return clip == null
                || clip.getAnimationConfigForEditing() == null
                || isTrackLocked(clip)
                || isExporting();
    }

    public static boolean isClipReadOnly(TimelineModel model, TimelineClip clip) {
        if (isClipReadOnly(clip)) {
            return true;
        }
        if (model != null) {
            TimelineTrack owner = model.findTrackForClip(clip);
            if (owner == null || owner.isLocked()) {
                return true;
            }
        }
        return false;
    }

    public static boolean toggleQuickEffect(TimelineModel model, TimelineClip clip, EffectType type,
                                            boolean enable, float defaultStart, float defaultDuration) {
        if (type == null || isClipReadOnly(model, clip)) {
            return false;
        }
        return applyAtomic(model, clip, "Toggle effect " + type.name(), config -> {
            if (enable) {
                TimelineClipPropertyUi.ensureEffect(config, type, defaultStart, defaultDuration);
            } else {
                TimelineClipPropertyUi.disableEffects(config, type);
            }
        });
    }

    public static boolean addEffect(TimelineModel model, TimelineClip clip, EffectInstance instance) {
        if (instance == null || isClipReadOnly(model, clip)) {
            return false;
        }
        EffectInstance toAdd = instance.copy();
        return applyAtomic(model, clip, "Add effect " + toAdd.getType().name(), config -> config.addEffect(toAdd));
    }

    public static boolean removeEffect(TimelineModel model, TimelineClip clip, UUID effectId) {
        if (effectId == null || isClipReadOnly(model, clip)) {
            return false;
        }
        return applyAtomic(model, clip, "Remove effect",
                config -> config.getEffects().removeIf(e -> e != null && effectId.equals(e.getId())));
    }

    public static boolean setEffectEnabled(TimelineModel model, TimelineClip clip, UUID effectId, boolean enabled) {
        if (effectId == null || isClipReadOnly(model, clip)) {
            return false;
        }
        return applyAtomic(model, clip, enabled ? "Enable effect" : "Disable effect", config -> {
            EffectInstance inst = findById(config, effectId);
            if (inst != null) {
                inst.setEnabled(enabled);
            }
        });
    }

    public static boolean setEffectParam(TimelineModel model, TimelineClip clip, UUID effectId, String key, Object value) {
        if (effectId == null || key == null || isClipReadOnly(model, clip)) {
            return false;
        }
        return applyAtomic(model, clip, "Edit effect parameter " + key, config -> {
            EffectInstance inst = findById(config, effectId);
            if (inst != null) {
                if (value == null) {
                    inst.getParams().remove(key);
                } else {
                    inst.getParams().put(key, value);
                }
            }
        });
    }

    public static boolean resetEffectParamToDefault(TimelineModel model, TimelineClip clip, UUID effectId, String key) {
        if (effectId == null || key == null || isClipReadOnly(model, clip)) {
            return false;
        }
        return applyAtomic(model, clip, "Reset effect parameter " + key, config -> {
            EffectInstance inst = findById(config, effectId);
            if (inst == null) {
                return;
            }
            IBlockEffect impl = BlockEffectRegistry.get(inst.getType());
            if (impl == null) {
                return;
            }
            Map<String, Object> defaults = impl.getDefaultParams();
            if (defaults != null && defaults.containsKey(key)) {
                Object def = defaults.get(key);
                if (!Objects.equals(inst.getParams().get(key), def)) {
                    inst.getParams().put(key, def);
                }
            }
        });
    }

    public static boolean applyPreset(TimelineModel model, TimelineClip clip, EffectPreset preset) {
        if (preset == null || isClipReadOnly(model, clip)) {
            return false;
        }
        return applyAtomic(model, clip, "Apply effect preset " + preset.getName(), config -> {
            config.getEffects().clear();
            preset.applyTo(config);
        });
    }

    public static boolean clearAllEffects(TimelineModel model, TimelineClip clip) {
        if (isClipReadOnly(model, clip)) {
            return false;
        }
        ClipAnimationConfig cfg = clip.getAnimationConfigForEditing();
        if (cfg == null || cfg.getEffects().isEmpty()) {
            return false;
        }
        return applyAtomic(model, clip, "Clear all block effects", config -> config.getEffects().clear());
    }

    public static boolean pasteEffect(TimelineModel model, TimelineClip clip) {
        if (isClipReadOnly(model, clip) || !EffectClipboardManager.hasCopiedEffect()) {
            return false;
        }
        EffectInstance copied = EffectClipboardManager.getCopiedEffect();
        if (copied == null) {
            return false;
        }
        return applyAtomic(model, clip, "Paste effect " + copied.getType().name(), config -> config.addEffect(copied));
    }

    public static boolean updateWholeContainerEffects(TimelineModel model, TimelineClip clip,
                                                      WholeContainerAnimationConfig.DustPreset preset,
                                                      boolean debris3dEnabled,
                                                      boolean cameraShakeEnabled) {
        if (isClipReadOnly(model, clip)) {
            return false;
        }
        return applyAtomic(model, clip, "Edit whole-container effects", config -> {
            WholeContainerAnimationConfig wc = config.getWholeContainer();
            if (wc == null) {
                return;
            }
            if (preset != null) {
                wc.setDustPreset(preset);
            }
            wc.setDebris3dEnabled(debris3dEnabled);
            wc.setCameraShakeEnabled(cameraShakeEnabled);
        });
    }

    private static EffectInstance findById(ClipAnimationConfig config, UUID effectId) {
        for (EffectInstance e : config.getEffects()) {
            if (e != null && effectId.equals(e.getId())) {
                return e;
            }
        }
        return null;
    }

    @FunctionalInterface
    private interface ConfigMutator {
        void mutate(ClipAnimationConfig config);
    }

    private static boolean applyAtomic(TimelineModel model, TimelineClip clip, String description, ConfigMutator mutator) {
        ClipAnimationConfig config = clip.getAnimationConfigForEditing();
        if (config == null) {
            return false;
        }
        TimelineClip before = clip.snapshot();
        mutator.mutate(config);
        TimelineClip after = clip.snapshot();
        if (before.hasSameStateAs(after)) {
            return false;
        }
        if (model != null) {
            TimelineCommand.Result result = TimelineCommandBridge.execute(new StateChangeCommand(
                    model,
                    description,
                    () -> {
                        if (model.findTrackForClip(clip) == null) {
                            throw new IllegalStateException("Edited clip is no longer in this timeline");
                        }
                        clip.restoreStateFrom(before);
                    },
                    () -> {
                        if (model.findTrackForClip(clip) == null) {
                            throw new IllegalStateException("Edited clip is no longer in this timeline");
                        }
                        clip.restoreStateFrom(after);
                    }
            ));
            if (result != TimelineCommand.Result.APPLIED) {
                clip.restoreStateFrom(before);
                return false;
            }
            model.markDirty();
        }
        return true;
    }
}
