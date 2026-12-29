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
import com.director.timeline.model.TimelineTrack;
import com.director.ui.theme.Icons;
import com.director.timeline.model.TrackType;
import imgui.ImGui;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.UUID;

/**
 * TimelineClip 属性面板适配器（容器片段 / 出现动画）
 */
public class TimelineClipPropertyAdapter implements IPropertyAdapter<TimelineClip> {

    private static final Logger LOGGER = LoggerFactory.getLogger(TimelineClipPropertyAdapter.class);

    private final TimelineClipPropertyUi propertyUi = new TimelineClipPropertyUi();

    @Override
    public Class<TimelineClip> getTargetType() {
        return TimelineClip.class;
    }

    @Override
    public String getAdapterName() {
        return TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineClip.ADAPTER_NAME);
    }

    @Override
    public int getPriority() {
        return 80;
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
            if (container == null) {
                return false;
            }
            return container.getType() != com.director.core.container.ContainerType.DEMOLITION;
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
            LOGGER.error("渲染片段属性时发生异常: {}", e.getMessage(), e);
            InlineNotice.draw(InlineNotice.Level.ERROR,
                    TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineCommon.RENDER_ERROR, e.getMessage()));
            if (ImGui.button(TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineClip.VIEW_DETAILS))) {
                LOGGER.error("详细堆栈:", e);
            }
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
        List<EffectInstance> effects = config != null ? config.getEffects()
                : java.util.Collections.emptyList();
        TimelineClipPropertyUi.SectionFilter section = propertyUi.renderSectionFilterBar(
                clip, effects.size(), TimelineClipUiVariant.CONTAINER);

        TimelineTrack parentTrack = clip.getParentTrack();
        boolean trackLocked = parentTrack != null && parentTrack.isLocked();
        boolean exporting = ClipEffectEditOperations.isExporting();
        boolean readOnly = trackLocked || exporting;
        if (exporting) {
            InlineNotice.draw(InlineNotice.Level.WARNING,
                    com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.exporting_readonly"));
        } else if (trackLocked) {
            InlineNotice.draw(InlineNotice.Level.INFO,
                    com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.track_locked_readonly"));
        }

        boolean sequenceModified = false;
        boolean animationModified = false;

        if (readOnly) ImGui.beginDisabled(true);
        try {
            if (section == TimelineClipPropertyUi.SectionFilter.ALL || section == TimelineClipPropertyUi.SectionFilter.BASIC) {
                boolean open = Card.begin("timeline_clip.section_basic", TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineClip.SECTION_BASIC));
                try {
                    if (open) {
                        modified |= propertyUi.renderBasicProperties(clip, TimelineClipUiVariant.CONTAINER);
                    }
                } finally {
                    Card.end();
                }
            }

            if (section == TimelineClipPropertyUi.SectionFilter.ALL || section == TimelineClipPropertyUi.SectionFilter.ANIMATION) {
                boolean open = Card.begin("timeline_clip.section_animation", TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineClip.SECTION_ANIMATION));
                try {
                    if (open) {
                        animationModified = propertyUi.renderAnimationSettings(clip, TimelineClipUiVariant.CONTAINER);
                        modified |= animationModified;
                    }
                } finally {
                    Card.end();
                }
            }

            if (!wholeContainer
                    && (section == TimelineClipPropertyUi.SectionFilter.ALL || section == TimelineClipPropertyUi.SectionFilter.SEQUENCE)) {
                boolean open = Card.begin("timeline_clip.section_sequence", TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineClip.SECTION_SEQUENCE));
                try {
                    if (open) {
                        sequenceModified = propertyUi.renderSequenceBehavior(clip, TimelineClipUiVariant.CONTAINER);
                        modified |= sequenceModified;
                    }
                } finally {
                    Card.end();
                }
            }

            if (section == TimelineClipPropertyUi.SectionFilter.ALL || section == TimelineClipPropertyUi.SectionFilter.BASIC) {
                boolean defaultOpenFade = clip.isAutoFadePreviousClips() || clip.isPostAnimationFadeEnabled();
                boolean open = Card.begin("timeline_clip.section_fade",
                        com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.section_fade"),
                        defaultOpenFade);
                try {
                    if (open) {
                        modified |= propertyUi.renderFadeAndVisibilitySection(clip, TimelineClipUiVariant.CONTAINER);
                    }
                } finally {
                    Card.end();
                }
            }
        } finally {
            if (readOnly) ImGui.endDisabled();
        }

        // Effects card stays expandable in read-only mode (locked track / exporting) so users can inspect all parameters.
        if (section == TimelineClipPropertyUi.SectionFilter.ALL || section == TimelineClipPropertyUi.SectionFilter.EFFECTS) {
            String effectsHeader = Icons.PARTICLE + " "
                    + (wholeContainer || effects.isEmpty()
                    ? TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineClip.EFFECTS_HEADER)
                    : TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineClip.EFFECTS_HEADER_COUNT, effects.size()));
            boolean defaultOpenEffects = section == TimelineClipPropertyUi.SectionFilter.EFFECTS || !effects.isEmpty();
            boolean open = Card.begin("timeline_clip.effects", effectsHeader, defaultOpenEffects);
            try {
                if (open) {
                    modified |= propertyUi.renderEffectsSection(clip, readOnly);
                }
            } finally {
                Card.end();
            }
        }

        if (readOnly) {
            modified = false;
            sequenceModified = false;
            animationModified = false;
        }

        TimelineTrack parent = clip.getParentTrack();
        TrackType type = parent != null ? parent.getType() : null;
        boolean isBlockClip = type == TrackType.CONTAINER;
        propertyUi.queueSoundRefresh(clip, isBlockClip && (sequenceModified || animationModified));
        if (isBlockClip) {
            float newStart = clip.getStartTime();
            float newEnd = clip.getEndTime();
            boolean timeChanged = !readOnly && (Math.abs(newStart - oldStartTime) > 0.0005f
                    || Math.abs(newEnd - oldEndTime) > 0.0005f);
            if (timeChanged) {
                com.director.ui.timeline.audio.TimelineAudioService.getInstance()
                        .onClipTimeRangeChanged(clip, oldStartTime, oldEndTime, newStart, newEnd);
            }
            if (modified) {
                var timelineModel = DirectorServices.get().containerTimeline()
                        .getTimelineModel();
                if (timelineModel != null) {
                    timelineModel.markDirty();
                    timelineModel.markDurationDirty();
                }
                com.director.timeline.playback.block.TimelineClipBlockController.getInstance().requestPreviewResync();
            }
        }

        propertyUi.endClipEdit(clip, modified);
        propertyUi.finishClipEditIfIdle(clip);

        return modified;
    }
}
