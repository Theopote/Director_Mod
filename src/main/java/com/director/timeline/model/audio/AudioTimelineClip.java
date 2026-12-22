package com.director.timeline.model.audio;

import com.director.timeline.model.TimelineClip;

import java.util.Objects;
import java.util.UUID;

/**
 * AudioTimelineClip
 *
 * <p>用于表示音频轨道上的“音频片段”（用于承载音量自动化/与容器片段的链接信息）。</p>
 *
 * <p>它本质仍是 {@link TimelineClip}，但通过子类型让 UI（属性面板/渲染）能够区分音频片段
 * 与容器片段，避免错误走 {@code TimelineClipPropertyAdapter} 的“序列/动画”编辑器。</p>
 */
public class AudioTimelineClip extends TimelineClip {

    /** 关联的源容器动画片段稳定 ID（区分同一容器的多个动画片段，DIR-073-R3-01）。 */
    private UUID sourceClipId;

    public AudioTimelineClip(String label, float startTime, float endTime, int color) {
        super(label, startTime, endTime, color);
    }

    public AudioTimelineClip(TimelineClip other) {
        super(other);
        // Detached copy must not inherit sourceClipId (only snapshot/restoreStateFrom preserve ownership).
    }

    public UUID getSourceClipId() {
        return sourceClipId;
    }

    public void setSourceClipId(UUID sourceClipId) {
        this.sourceClipId = sourceClipId;
    }

    @Override
    public AudioTimelineClip snapshot() {
        AudioTimelineClip copy = new AudioTimelineClip(this);
        copy.restoreStateFrom(this);
        return copy;
    }

    @Override
    public void restoreStateFrom(TimelineClip source) {
        super.restoreStateFrom(source);
        if (source instanceof AudioTimelineClip audioSource) {
            this.sourceClipId = audioSource.sourceClipId;
        }
    }

    @Override
    public boolean hasSameStateAs(TimelineClip other) {
        if (!(other instanceof AudioTimelineClip audioOther)) {
            return false;
        }
        return Objects.equals(this.sourceClipId, audioOther.sourceClipId) && super.hasSameStateAs(other);
    }
}
