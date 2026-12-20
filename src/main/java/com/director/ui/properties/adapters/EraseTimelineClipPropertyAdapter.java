package com.director.ui.properties.adapters;

import com.director.ui.feedback.InlineNotice;
import com.director.core.DirectorServices;
import com.director.core.animation.effect.EffectInstance;
import com.director.core.container.Container;
import com.director.i18n.DirectorLang;
import com.director.i18n.TimelinePropertyAdapterI18n;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.Card;

import com.director.timeline.model.TimelineClip;
import com.director.ui.theme.Icons;
import imgui.ImGui;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * 拆除片段属性面板适配器（DEMOLITION 容器 / 消失动画）
 */
public class EraseTimelineClipPropertyAdapter implements IPropertyAdapter<TimelineClip> {

    private static final Logger LOGGER = LoggerFactory.getLogger(EraseTimelineClipPropertyAdapter.class);

    private final TimelineClipPropertyUi propertyUi = new TimelineClipPropertyUi();

    @Override
    public Class<TimelineClip> getTargetType() {
        return TimelineClip.class;
    }

    @Override
    public String getAdapterName() {
        return "拆除片段属性";
    }

    @Override
    public int getPriority() {
        return 100;
    }

    @Override
    public boolean supports(Object target) {
        if (!(target instanceof TimelineClip clip)) {
            return false;
        }
        try {
            UUID containerId = clip.getBoundContainerId();
            if (containerId == null) {
                return false;
            }
            Container container = DirectorServices.get().containers().getContainer(containerId);
            return container != null && container.getType() == com.director.core.container.ContainerType.DEMOLITION;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public boolean renderProperties(TimelineClip clip) {
        if (clip == null) {
            ImGui.textDisabled(TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineClip.NO_SELECTION));
            return false;
        }

        try {
            return renderPropertiesInternal(clip);
        } catch (Exception e) {
            propertyUi.cancelClipEdit();
            LOGGER.error("渲染拆除片段属性时发生异常: {}", e.getMessage(), e);
            InlineNotice.draw(InlineNotice.Level.ERROR,
                    TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineCommon.RENDER_ERROR, e.getMessage()));
            return false;
        }
    }

    private boolean renderPropertiesInternal(TimelineClip clip) {
        boolean modified = false;
        propertyUi.beginClipEdit(clip);

        final float oldStartTime = clip.getStartTime();
        final float oldEndTime = clip.getEndTime();

        var config = clip.getAnimationConfigForEditing();
        boolean wholeContainer = config != null && config.isWholeContainer();
        List<EffectInstance> effects = config != null
                ? config.getEffects() : Collections.emptyList();
        TimelineClipPropertyUi.SectionFilter section = propertyUi.renderSectionFilterBar(
                clip, effects.size(), TimelineClipUiVariant.DEMOLITION);

        boolean trackLocked = clip.getParentTrack() != null && clip.getParentTrack().isLocked();
        if (trackLocked) {
            InlineNotice.draw(InlineNotice.Level.INFO,
                    com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.track_locked_readonly"));
        }

        if (trackLocked) ImGui.beginDisabled(true);
        try {
        if (section == TimelineClipPropertyUi.SectionFilter.ALL || section == TimelineClipPropertyUi.SectionFilter.BASIC) {
            if (Card.begin("erase_timeline_clip.basic", TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineClip.SECTION_BASIC))) {
                modified |= propertyUi.renderBasicProperties(clip, TimelineClipUiVariant.DEMOLITION);
            }
            Card.end();
        }

        boolean sequenceModified = false;
        boolean animationModified = false;

        if (section == TimelineClipPropertyUi.SectionFilter.ALL || section == TimelineClipPropertyUi.SectionFilter.ANIMATION) {
            if (Card.begin("erase_timeline_clip.animation", TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineClip.SECTION_ANIMATION))) {
                animationModified = propertyUi.renderAnimationSettings(clip, TimelineClipUiVariant.DEMOLITION);
                modified |= animationModified;
            }
            Card.end();
        }

        if (!wholeContainer
                && (section == TimelineClipPropertyUi.SectionFilter.ALL || section == TimelineClipPropertyUi.SectionFilter.SEQUENCE)) {
            if (Card.begin("erase_timeline_clip.sequence", TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineClip.SECTION_SEQUENCE))) {
                sequenceModified = propertyUi.renderSequenceBehavior(clip, TimelineClipUiVariant.DEMOLITION);
                modified |= sequenceModified;
            }
            Card.end();
        }

        if (section == TimelineClipPropertyUi.SectionFilter.ALL || section == TimelineClipPropertyUi.SectionFilter.BASIC) {
            boolean defaultOpenFade = clip.isAutoFadePreviousClips();
            if (Card.begin("erase_timeline_clip.fade",
                    com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.occlusion_fade_subheading"),
                    defaultOpenFade)) {
                modified |= propertyUi.renderFadeAndVisibilitySection(clip, TimelineClipUiVariant.DEMOLITION);
            }
            Card.end();
        }

        if (section == TimelineClipPropertyUi.SectionFilter.ALL || section == TimelineClipPropertyUi.SectionFilter.EFFECTS) {
            String effectsHeader = Icons.PARTICLE + " "
                    + (wholeContainer || effects.isEmpty()
                    ? TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineClip.EFFECTS_HEADER)
                    : TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineClip.EFFECTS_HEADER_COUNT, effects.size()));
            boolean defaultOpenEffects = section == TimelineClipPropertyUi.SectionFilter.EFFECTS || !effects.isEmpty();
            if (Card.begin("erase_timeline_clip.effects", effectsHeader, defaultOpenEffects)) {
                modified |= propertyUi.renderEffectsSection(clip);
            }
            Card.end();
        }

        if (trackLocked) {
            modified = false;
            sequenceModified = false;
            animationModified = false;
        }

        propertyUi.queueSoundRefresh(clip, sequenceModified || animationModified);

        float newStart = clip.getStartTime();
        float newEnd = clip.getEndTime();
        boolean timeChanged = !trackLocked && (Math.abs(newStart - oldStartTime) > 0.0005f
                || Math.abs(newEnd - oldEndTime) > 0.0005f);
        if (timeChanged) {
            com.director.ui.timeline.audio.TimelineAudioService.getInstance()
                    .onClipTimeRangeChanged(clip, oldStartTime, oldEndTime, newStart, newEnd);
        }
        if (modified || timeChanged) {
            var timelineModel = DirectorServices.get().containerTimeline()
                    .getTimelineModel();
            if (timelineModel != null) {
                timelineModel.markDirty();
                timelineModel.markDurationDirty();
            }
            com.director.timeline.playback.block.TimelineClipBlockController.getInstance().requestPreviewResync();
        }
        } finally {
            if (trackLocked) ImGui.endDisabled();
        }

        propertyUi.endClipEdit(clip, modified);
        propertyUi.finishClipEditIfIdle(clip);

        return modified;
    }
}
