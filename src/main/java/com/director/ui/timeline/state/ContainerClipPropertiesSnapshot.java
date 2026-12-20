package com.director.ui.timeline.state;

import com.director.core.DirectorServices;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.container.Container;
import com.director.core.container.ContainerType;
import com.director.timeline.model.TimelineClip;

import java.util.Objects;
import java.util.UUID;

/**
 * DIR-053-02: Immutable, deep-copied property whitelist snapshot for container timeline clips.
 *
 * <p>Whitelisted fields ONLY:
 * <ul>
 *   <li>{@link ClipAnimationConfig} (animation mode, scope, phase, duration, delay, easing,
 *       params, wholeContainer config, sequenceMode, sequenceParameters,
 *       occlusionTransparencyEnabled, effects)</li>
 *   <li>Auto-fade parameters (autoFadePreviousClips, autoFadeOpacity, autoFadeOnlyOccluding)</li>
 *   <li>Post-animation fade parameters (postAnimationFadeEnabled, postAnimationFadeStart, postAnimationFadeEnd)</li>
 * </ul>
 *
 * <p>Explicitly EXCLUDED: clip identity, bound container UUID/name, block set, geometry,
 * startTime/endTime, parent track, keyframes, and runtime animation caches.
 */
public final class ContainerClipPropertiesSnapshot {

    public record CompatibilityResult(boolean compatible, String reason) {
        public static final CompatibilityResult OK = new CompatibilityResult(true, null);

        public static CompatibilityResult incompatible(String reason) {
            return new CompatibilityResult(false, reason);
        }
    }

    private final ClipAnimationConfig animationConfig;
    private final boolean autoFadePreviousClips;
    private final float autoFadeOpacity;
    private final boolean autoFadeOnlyOccluding;
    private final boolean postAnimationFadeEnabled;
    private final float postAnimationFadeStart;
    private final float postAnimationFadeEnd;

    private ContainerClipPropertiesSnapshot(
            ClipAnimationConfig animationConfig,
            boolean autoFadePreviousClips,
            float autoFadeOpacity,
            boolean autoFadeOnlyOccluding,
            boolean postAnimationFadeEnabled,
            float postAnimationFadeStart,
            float postAnimationFadeEnd) {
        this.animationConfig = animationConfig != null ? animationConfig.copy() : ClipAnimationConfig.defaultConfig();
        this.autoFadePreviousClips = autoFadePreviousClips;
        this.autoFadeOpacity = autoFadeOpacity;
        this.autoFadeOnlyOccluding = autoFadeOnlyOccluding;
        this.postAnimationFadeEnabled = postAnimationFadeEnabled;
        this.postAnimationFadeStart = postAnimationFadeStart;
        this.postAnimationFadeEnd = postAnimationFadeEnd;
    }

    public static ContainerClipPropertiesSnapshot capture(TimelineClip source) {
        Objects.requireNonNull(source, "source clip cannot be null");
        ClipAnimationConfig srcConfig = source.getAnimationConfigForEditing();
        return new ContainerClipPropertiesSnapshot(
                srcConfig != null ? srcConfig.copy() : ClipAnimationConfig.defaultConfig(),
                source.isAutoFadePreviousClips(),
                source.getAutoFadeOpacity(),
                source.isAutoFadeOnlyOccluding(),
                source.isPostAnimationFadeEnabled(),
                source.getPostAnimationFadeStart(),
                source.getPostAnimationFadeEnd());
    }

    public ClipAnimationConfig.AnimationPhase getPhase() {
        return animationConfig.getPhase();
    }

    /**
     * Checks whether this property snapshot is compatible with {@code targetClip}.
     * Construction containers require ENTER phase; DEMOLITION containers require EXIT phase.
     * Never silently mutates the target container type.
     */
    public CompatibilityResult checkCompatibility(TimelineClip targetClip) {
        if (targetClip == null) {
            return CompatibilityResult.incompatible("目标片段为空");
        }
        ClipAnimationConfig.AnimationPhase sourcePhase = animationConfig.getPhase();
        ClipAnimationConfig targetConfig = targetClip.getAnimationConfigForEditing();
        ClipAnimationConfig.AnimationPhase expectedPhase = resolveExpectedPhase(targetClip, targetConfig);
        if (sourcePhase != expectedPhase) {
            String srcLabel = sourcePhase == ClipAnimationConfig.AnimationPhase.EXIT ? "拆除动画(EXIT)" : "建造动画(ENTER)";
            String dstLabel = expectedPhase == ClipAnimationConfig.AnimationPhase.EXIT ? "拆除容器(EXIT)" : "建造容器(ENTER)";
            return CompatibilityResult.incompatible("动画类型不兼容：无法将" + srcLabel + "属性粘贴到" + dstLabel);
        }
        return CompatibilityResult.OK;
    }

    private static ClipAnimationConfig.AnimationPhase resolveExpectedPhase(
            TimelineClip targetClip, ClipAnimationConfig targetConfig) {
        UUID containerId = targetClip.getBoundContainerId();
        if (containerId != null && DirectorServices.isInitialized()) {
            Container container = DirectorServices.get().containers().getContainer(containerId);
            if (container != null) {
                return container.getType() == ContainerType.DEMOLITION
                        ? ClipAnimationConfig.AnimationPhase.EXIT
                        : ClipAnimationConfig.AnimationPhase.ENTER;
            }
        }
        return targetConfig != null && targetConfig.getPhase() != null
                ? targetConfig.getPhase()
                : ClipAnimationConfig.AnimationPhase.ENTER;
    }

    /**
     * Applies a fresh deep copy of the whitelisted properties onto {@code targetClip}.
     * Never alters target clip binding, timing, track membership, label, or keyframes.
     */
    public void applyTo(TimelineClip targetClip) {
        Objects.requireNonNull(targetClip, "targetClip cannot be null");
        // Fresh deep copy so multiple pastes never share mutable params/effects/sequenceParameters/wholeContainer.
        ClipAnimationConfig deepCopy = this.animationConfig.copy();
        targetClip.setAnimationConfig(deepCopy);
        targetClip.setAutoFadePreviousClips(this.autoFadePreviousClips);
        targetClip.setAutoFadeOpacity(this.autoFadeOpacity);
        targetClip.setAutoFadeOnlyOccluding(this.autoFadeOnlyOccluding);
        targetClip.setPostAnimationFadeEnabled(this.postAnimationFadeEnabled);
        targetClip.setPostAnimationFadeStart(this.postAnimationFadeStart);
        targetClip.setPostAnimationFadeEnd(this.postAnimationFadeEnd);
    }

    /** Returns an independent copy of this snapshot. */
    public ContainerClipPropertiesSnapshot copy() {
        return new ContainerClipPropertiesSnapshot(
                this.animationConfig.copy(),
                this.autoFadePreviousClips,
                this.autoFadeOpacity,
                this.autoFadeOnlyOccluding,
                this.postAnimationFadeEnabled,
                this.postAnimationFadeStart,
                this.postAnimationFadeEnd);
    }
}
