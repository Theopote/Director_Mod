package com.director.ui.properties.adapters;

import com.director.ui.feedback.InlineNotice;
import com.director.ui.theme.UITheme;
import com.director.core.DirectorServices;
import com.director.core.animation.effect.EffectInstance;
import com.director.core.container.Container;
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
            ImGui.textDisabled("未选中片段");
            return false;
        }

        try {
            return renderPropertiesInternal(clip);
        } catch (Exception e) {
            propertyUi.cancelClipEdit();
            LOGGER.error("渲染拆除片段属性时发生异常: {}", e.getMessage(), e);
            InlineNotice.draw(InlineNotice.Level.ERROR, "渲染错误: " + e.getMessage());
            return false;
        }
    }

    private boolean renderPropertiesInternal(TimelineClip clip) {
        boolean modified = false;
        propertyUi.beginClipEdit(clip);

        final float oldStartTime = clip.getStartTime();
        final float oldEndTime = clip.getEndTime();

        List<EffectInstance> effects = clip.getAnimationConfigForEditing() != null
                ? clip.getAnimationConfigForEditing().getEffects() : Collections.emptyList();
        TimelineClipPropertyUi.SectionFilter section = propertyUi.renderSectionFilterBar(clip, effects.size());

        if (section == TimelineClipPropertyUi.SectionFilter.ALL || section == TimelineClipPropertyUi.SectionFilter.BASIC) {
            if (Card.begin("erase_timeline_clip.basic", "基础设置")) {
                modified |= propertyUi.renderBasicProperties(clip, TimelineClipUiVariant.DEMOLITION);
            }
            Card.end();
        }

        boolean sequenceModified = false;
        boolean animationModified = false;

        if ((section == TimelineClipPropertyUi.SectionFilter.ALL || section == TimelineClipPropertyUi.SectionFilter.SEQUENCE)
                && Card.beginIf(!clip.getAnimationConfigForEditing().isWholeContainer(), "erase_timeline_clip.sequence", "序列行为")) {
            sequenceModified = propertyUi.renderSequenceBehavior(clip, TimelineClipUiVariant.DEMOLITION);
            modified |= sequenceModified;
            Card.end();
        } else if (section == TimelineClipPropertyUi.SectionFilter.ALL || section == TimelineClipPropertyUi.SectionFilter.SEQUENCE) {
            Card.end();
        }

        if (section == TimelineClipPropertyUi.SectionFilter.ALL || section == TimelineClipPropertyUi.SectionFilter.ANIMATION) {
            if (Card.begin("erase_timeline_clip.animation", "动画设置")) {
                animationModified = propertyUi.renderAnimationSettings(clip, TimelineClipUiVariant.DEMOLITION);
                modified |= animationModified;
            }
            Card.end();
        }

        if (section == TimelineClipPropertyUi.SectionFilter.ALL || section == TimelineClipPropertyUi.SectionFilter.EFFECTS) {
            String effectsHeader = Icons.PARTICLE + " 特效 (Effects)";
            if (!clip.getAnimationConfigForEditing().isWholeContainer() && !effects.isEmpty()) {
                effectsHeader += " (" + effects.size() + ")";
            }
            boolean defaultOpenEffects = section == TimelineClipPropertyUi.SectionFilter.EFFECTS || !effects.isEmpty();
            if (Card.begin("erase_timeline_clip.effects", effectsHeader, defaultOpenEffects)) {
                modified |= propertyUi.renderEffectsSection(clip);
            }
            Card.end();
        }

        propertyUi.queueSoundRefresh(clip, sequenceModified || animationModified);

        float newStart = clip.getStartTime();
        float newEnd = clip.getEndTime();
        boolean timeChanged = Math.abs(newStart - oldStartTime) > 0.0005f
                || Math.abs(newEnd - oldEndTime) > 0.0005f;
        if (timeChanged) {
            com.director.ui.timeline.audio.TimelineAudioService.getInstance()
                    .onClipTimeRangeChanged(clip, oldStartTime, oldEndTime, newStart, newEnd);

            var timelineModel = DirectorServices.get().containerTimeline()
                    .getTimelineModel();
            if (timelineModel != null) {
                timelineModel.markDirty();
            }
        }

        propertyUi.endClipEdit(clip, modified);
        propertyUi.finishClipEditIfIdle(clip);

        return modified;
    }
}
