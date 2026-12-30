package com.director.ui.timeline.audio;

import com.director.core.DirectorServices;
import com.director.timeline.container.ContainerClipAudioSync;
import com.director.timeline.audio.TimelineAudioLoadHook;
import com.director.timeline.audio.TimelineClipSoundCollector;
import com.director.core.animation.AnimationSoundCollector;
import com.director.core.animation.sequence.BlockSequenceEntry;
import com.director.core.animation.sequence.BlockSequenceGenerator;
import com.director.core.container.Container;
import com.director.core.container.ContainerType;
import com.director.core.animation.ClipAnimationConfig;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioClipKeyframe;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTrack;
import com.director.timeline.model.audio.AudioTimelineClip;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 时间线音频服务
 * 
 * <p>负责自动收集容器片段的声音事件，并将它们添加到音频轨道中。
 * 
 * <p>核心功能：
 * <ul>
 *   <li>当容器片段添加到时间线时，自动收集声音事件</li>
 *   <li>将声音事件添加到音频轨道（仅当音频轨道已存在）</li>
 *   <li>当片段移动或调整时，自动更新声音事件的时间</li>
 * </ul>
 * 
 * @author Director Team
 * @version 1.0
 */
public class TimelineAudioService implements ContainerClipAudioSync, TimelineClipSoundCollector, TimelineAudioLoadHook {
    private static final Logger LOGGER = LoggerFactory.getLogger(TimelineAudioService.class);
    
    private static TimelineAudioService instance;
    private TimelineModel timelineModel;
    // ⭐ 默认禁用自动生成音频：用户需要通过右键菜单手动生成
    private boolean suppressAutoCreate = true;

    /**
     * 自动生成音频事件与其所属 Clip 的链接关系（内存态）。
     *
     * <p>需求：容器片段移动时，自动生成的音频默认应跟随片段整体平移；用户可对单个事件“取消链接”。</p>
     *
     * <p>注意：当前时间线持久化未保存 AudioEvent，因此该链接关系也只在本次运行期间有效。</p>
     */
    private final Map<TimelineClip, Set<UUID>> linkedEventIdsByClip = new IdentityHashMap<>();
    private final Map<UUID, TimelineClip> linkedClipByEventId = new HashMap<>();
    private record BlockSoundTiming(net.minecraft.util.math.BlockPos pos, float actionOffset) {}
    private final Map<UUID, BlockSoundTiming> blockSoundTimingByEventId = new HashMap<>();

    private Map<net.minecraft.util.math.BlockPos, Float> perBlockStartTimes(TimelineClip clip, float start, float end) {
        if (clip == null || clip.getAnimationConfigForEditing().isWholeContainer() || clip.getBoundContainerId() == null) return Map.of();
        var container = DirectorServices.get().containers().getContainer(clip.getBoundContainerId());
        if (container == null) return Map.of();
        var config = clip.getAnimationConfigForEditing();
        float totalDelay = Math.max(0.0f, config.getDelay());
        var sequenceParameters = config.getSequenceParameters();
        if (sequenceParameters != null) {
            totalDelay += Math.max(0.0f, sequenceParameters.getGlobalDelay());
        }
        var entries = BlockSequenceGenerator.generate(
                new ArrayList<>(container.getBlocks()),
                container,
                sequenceParameters,
                Math.max(0.05f, end - start),
                config.getDuration(),
                totalDelay,
                config.getMode() == com.director.core.container.AnimationMode.INSTANT
        );
        var clock = com.director.core.animation.PerBlockAnimationTiming.layout(config, start, end);
        Map<net.minecraft.util.math.BlockPos, Float> times = new HashMap<>();
        for (var entry : entries) times.put(entry.getPos(), clock.window(entry.getNormalizedTime()).start());
        return times;
    }

    private final Map<TimelineClip, TimelineClip> linkedAudioClipsByClip = new IdentityHashMap<>();
    private final Map<TimelineClip, TimelineClip> linkedContainerClipsByAudioClip = new IdentityHashMap<>();
    /**
     * 自动音效生成签名：用于避免属性面板每帧刷新时重复重建事件。
     * key = 容器片段（CONTAINER），value = 与动画/序列相关的 hash。
     */
    private final Map<TimelineClip, Integer> autoSoundSignatureByClip = new IdentityHashMap<>();

    // =========================
    // 实时预览（拖动/缩放时）
    // =========================

    private static final class ClipAudioPreviewState {
        final float oldStart;
        final float oldEnd;
        final Map<UUID, Float> originalTimesByEventId;
        final Map<UUID, Float> previewTimesByEventId = new java.util.HashMap<>();

        ClipAudioPreviewState(float oldStart, float oldEnd, Map<UUID, Float> originalTimesByEventId) {
            this.oldStart = oldStart;
            this.oldEnd = oldEnd;
            this.originalTimesByEventId = originalTimesByEventId;
        }
    }

    /**
     * 当前正在预览的 clip -> 预览状态。
     * 只用于 UI 拖动时的实时显示，不落盘、不改变事件真实时间。
     */
    private final Map<TimelineClip, ClipAudioPreviewState> clipPreviewStates = new IdentityHashMap<>();
    
    private TimelineAudioService() {
    }
    
    /**
     * 获取单例实例
     */
    public static TimelineAudioService getInstance() {
        if (instance == null) {
            instance = new TimelineAudioService();
        }
        return instance;
    }
    
    /**
     * 设置时间线模型
     */
    public void setTimelineModel(TimelineModel model) {
        this.timelineModel = model;
        rebuildAudioLinksFromTimeline();
    }

    @Override
    public boolean isBoundTo(TimelineModel model) {
        return model != null && timelineModel == model;
    }

    public TimelineModel getTimelineModel() {
        return timelineModel;
    }

    /**
     * 释放面板关闭时持有的运行态资源（单例本身不销毁）。
     */
    public void dispose() {
        endAllClipTimeRangePreviews();
        setTimelineModel(null);
    }

    public void setSuppressAutoCreate(boolean suppress) {
        this.suppressAutoCreate = suppress;
    }

    public boolean isSuppressAutoCreate() {
        return suppressAutoCreate;
    }

    /**
     * ⭐ 手动为容器片段生成音频
     *
     * <p>用户通过右键菜单触发，在容器片段下方生成音频轨道和对应的音频片段。
     *
     * @param containerClip 容器片段
     * @return 是否成功生成
     */
    public boolean generateAudioForClip(TimelineClip containerClip) {
        if (containerClip == null || timelineModel == null) {
            LOGGER.warn("[TimelineAudio] 无法生成音频：片段或时间线模型为空");
            return false;
        }

        if (!isContainerClip(containerClip)) {
            LOGGER.warn("[TimelineAudio] 无法生成音频：不是容器片段");
            return false;
        }

        UUID containerId = containerClip.getBoundContainerId();
        if (containerId == null) {
            LOGGER.warn("[TimelineAudio] 无法生成音频：片段未绑定容器");
            return false;
        }

        Container container = DirectorServices.get().containers().getContainer(containerId);
        if (container == null) {
            LOGGER.warn("[TimelineAudio] 无法生成音频：容器不存在");
            return false;
        }

        // 1. 查找或创建无重叠音频轨道（A2：优先复用空闲轨道，全部冲突时自动新建并提示）
        AudioTrack audioTrack = resolveAudioTrackForContainerClip(containerClip, true, true);
        if (audioTrack == null) {
            LOGGER.warn("[TimelineAudio] 无法生成音频：无法创建音频轨道");
            return false;
        }

        // 2. 判断容器类型
        boolean isDemolition = container.getType() == ContainerType.DEMOLITION;

        // 3. 创建音频片段（临时禁用 suppressAutoCreate）
        boolean oldSuppress = suppressAutoCreate;
        try {
            suppressAutoCreate = false;
            TimelineClip audioClip = ensureAudioClipForContainerClip(containerClip, audioTrack, true, isDemolition);
            if (audioClip == null) {
                LOGGER.warn("[TimelineAudio] 无法生成音频：音频片段创建失败");
                return false;
            }

            // 4. 先清理旧的自动关联事件，再按当前容器与动画参数重新生成（保留用户手动取消链接的事件）
            removeSoundEventsForClip(containerClip);
            collectAndAddSoundEvents(containerClip, true, true);
            autoSoundSignatureByClip.put(containerClip, computeAutoSoundSignature(containerClip));
            if (timelineModel != null) {
                timelineModel.notifyModelChanged("audio_generated");
            }

            LOGGER.info("[TimelineAudio] 成功为容器片段 '{}' 生成音频", containerClip.getLabel());
            return true;
        } finally {
            suppressAutoCreate = oldSuppress;
        }
    }

    /**
     * 为容器片段解析目标音频轨道（方案 A2）：
     * <ol>
     *   <li>若该容器片段已关联音频片段，直接返回其所在音频轨道；</li>
     *   <li>否则遍历现有音频轨道，优先复用第一条在目标时间段无重叠的轨道；</li>
     *   <li>若所有现有音频轨道在该时间段均有重叠（或尚无音频轨道），在允许创建时自动新建音频轨道并提示。</li>
     * </ol>
     */
    private AudioTrack resolveAudioTrackForContainerClip(TimelineClip containerClip, boolean allowCreate, boolean placeBelowContainer) {
        if (timelineModel == null) {
            return null;
        }

        // 1. 已有链接或已存在匹配音频片段时，沿用其所在音频轨道
        TimelineClip existingLinked = linkedAudioClipsByClip.get(containerClip);
        if (existingLinked != null && existingLinked.getParentTrack() instanceof AudioTrack linkedTrack
                && timelineModel.getAllTracks().contains(linkedTrack)) {
            return linkedTrack;
        }
        List<AudioTrack> allAudioTracks = getAllAudioTracks();
        if (containerClip != null) {
            for (AudioTrack track : allAudioTracks) {
                if (findAudioClipForContainerClip(track, containerClip) != null) {
                    return track;
                }
            }
        }

        // 2. 优先复用第一条在目标时间段无重叠的现有音频轨道
        float targetStart = containerClip != null ? containerClip.getStartTime() : 0f;
        float targetEnd = containerClip != null
                ? com.director.core.animation.PerBlockAnimationTiming.completionLimit(
                        containerClip.getAnimationConfigForEditing(), containerClip.getStartTime(), containerClip.getEndTime())
                : 0f;
        for (AudioTrack track : allAudioTracks) {
            if (!track.hasClipOverlap(targetStart, targetEnd, null)) {
                return track;
            }
        }

        // 3. 全部现有音频轨道均存在重叠（或尚无音频轨道）
        if (!allowCreate) {
            return allAudioTracks.isEmpty() ? null : allAudioTracks.getFirst();
        }

        boolean createdDueToOverlap = !allAudioTracks.isEmpty();
        String trackName = nextAudioTrackName(allAudioTracks);
        AudioTrack newTrack = new AudioTrack(trackName);

        if (createdDueToOverlap) {
            AudioTrack lastAudio = allAudioTracks.getLast();
            int lastAudioIndex = timelineModel.getTrackIndex(lastAudio);
            if (lastAudioIndex >= 0) {
                timelineModel.insertTrack(lastAudioIndex + 1, newTrack);
            } else {
                timelineModel.addTrack(newTrack);
            }
            com.director.core.container.ContainerStatusFeedback.show(
                    "检测到音频片段重叠，已自动新建音频轨道：" + newTrack.getName());
            LOGGER.info("[TimelineAudio] 音频区段 [{}, {}] 在现有轨道均存在重叠，已自动新建音频轨道 '{}'",
                    targetStart, targetEnd, newTrack.getName());
            return newTrack;
        }

        if (placeBelowContainer && containerClip != null) {
            TimelineTrack containerTrack = timelineModel.findTrackForClip(containerClip);
            if (containerTrack != null) {
                int containerTrackIndex = timelineModel.getTrackIndex(containerTrack);
                if (containerTrackIndex >= 0) {
                    timelineModel.insertTrack(containerTrackIndex + 1, newTrack);
                    LOGGER.info("[TimelineAudio] 在容器轨道 '{}' 下方创建音频轨道", containerTrack.getName());
                    return newTrack;
                }
            }
        }

        timelineModel.addTrack(newTrack);
        LOGGER.info("[TimelineAudio] 在时间线末尾创建音频轨道 '{}'", newTrack.getName());
        return newTrack;
    }

    private String nextAudioTrackName(List<AudioTrack> existingAudioTracks) {
        if (existingAudioTracks == null || existingAudioTracks.isEmpty()) {
            return "Audio";
        }
        Set<String> usedNames = new java.util.HashSet<>();
        for (AudioTrack track : existingAudioTracks) {
            if (track != null && track.getName() != null) {
                usedNames.add(track.getName());
            }
        }
        int index = existingAudioTracks.size() + 1;
        while (usedNames.contains("Audio " + index)) {
            index++;
        }
        return "Audio " + index;
    }

    private void rebuildAudioLinksFromTimeline() {
        linkedEventIdsByClip.clear();
        linkedClipByEventId.clear();
        blockSoundTimingByEventId.clear();
        linkedAudioClipsByClip.clear();
        linkedContainerClipsByAudioClip.clear();
        clipPreviewStates.clear();
        autoSoundSignatureByClip.clear();

        if (timelineModel == null) {
            return;
        }

        AudioTrack audioTrack = findAudioTrack();
        if (audioTrack == null) {
            // å¦‚æžœè¿˜æ²¡æœ‰éŸ³é¢‘è½¨é“ï¼Œä¸è‡ªåŠ¨åˆ›å»ºï¼Œä¿æŒç”¨æˆ·æ‰‹åŠ¨åˆ†é…è¯­ä¹‰
            return;
        }

        List<AudioTrack> allAudioTracks = getAllAudioTracks();
        if (allAudioTracks.isEmpty()) {
            return;
        }

        // 收集所有容器片段（按时间线顺序，保持确定性）
        List<TimelineClip> containerClips = new ArrayList<>();
        for (TimelineTrack track : timelineModel.getAllTracks()) {
            if (track == null || track.getType() != TrackType.CONTAINER) {
                continue;
            }
            for (TimelineClip clip : track.getClips()) {
                if (clip != null) {
                    containerClips.add(clip);
                }
            }
        }

        // 1) 第一轮：优先按稳定 sourceClipId 精确恢复一对一绑定（DIR-073-R3-01）
        for (TimelineClip containerClip : containerClips) {
            UUID sourceId = containerClip.getClipId();
            if (sourceId == null) {
                continue;
            }
            for (AudioTrack track : allAudioTracks) {
                TimelineClip matched = findAudioClipBySourceClipId(track, sourceId);
                if (matched != null && !linkedContainerClipsByAudioClip.containsKey(matched)) {
                    matched = upgradeToAudioTimelineClipIfNeeded(track, matched);
                    linkAudioClip(containerClip, matched);
                    break;
                }
            }
        }

        // 2) 第二轮：对旧版本存档（无 sourceClipId）按一对一安全回退恢复绑定，绝不抢占已被占用的音频片段
        for (TimelineClip containerClip : containerClips) {
            if (linkedAudioClipsByClip.containsKey(containerClip)) {
                continue;
            }
            for (AudioTrack track : allAudioTracks) {
                TimelineClip legacy = findAudioClipForContainerClip(track, containerClip);
                if (legacy != null) {
                    legacy = upgradeToAudioTimelineClipIfNeeded(track, legacy);
                    linkAudioClip(containerClip, legacy);
                    break;
                }
            }
        }

        // 3) 第三轮：按各条音频轨道独立恢复事件到片段的链接（DIR-073-R3-03）
        // 不再依赖全局 hasPersistedEvents，也不在事件为空时擅自重新生成用户已清除的声音。
        for (AudioTrack persistedTrack : allAudioTracks) {
            if (!persistedTrack.hasEvents()) {
                continue;
            }
            List<TimelineClip> audioClips = persistedTrack.getClips();
            if (audioClips == null || audioClips.isEmpty()) {
                continue;
            }
            for (TimelineClip ac : audioClips) {
                if (ac == null) {
                    continue;
                }
                TimelineClip cc = linkedContainerClipsByAudioClip.get(ac);
                if (cc == null && ac instanceof AudioTimelineClip) {
                    cc = ac;
                }
                if (cc == null) {
                    continue;
                }
                float a0 = ac.getStartTime();
                float a1 = ac.getEndTime();
                for (AudioEvent ev : persistedTrack.getEvents()) {
                    if (ev == null) {
                        continue;
                    }
                    float t = ev.getTime();
                    if (t >= a0 - 0.0005f && t <= a1 + 0.0005f) {
                        linkEventToClip(cc, ev);
                    }
                }
            }
        }
    }
    
    /**
     * 为容器片段收集并添加声音事件到音频轨道
     * 
     * <p>当片段添加到时间线时调用此方法，自动收集该片段的声音事件。
     * 
     * @param clip 时间线片段
     */
    public void collectAndAddSoundEvents(TimelineClip clip) {
        collectAndAddSoundEvents(clip, true, false);
    }

    private void collectAndAddSoundEvents(TimelineClip clip, boolean allowAutoCreate) {
        collectAndAddSoundEvents(clip, allowAutoCreate, false);
    }

    private void collectAndAddSoundEvents(TimelineClip clip, boolean allowAutoCreate, boolean allowWhenSuppressed) {
        if (clip == null || timelineModel == null) {
            return;
        }

        if (suppressAutoCreate && !allowWhenSuppressed) {
            return;
        }

        if (!isContainerClip(clip)) {
            return;
        }

        UUID containerId = clip.getBoundContainerId();
        if (containerId == null) {
            return;
        }

        Container container = DirectorServices.get().containers().getContainer(containerId);
        if (container == null) {
            return;
        }

        Set<UUID> existing = linkedEventIdsByClip.get(clip);
        if (existing != null && !existing.isEmpty()) {
            return;
        }

        boolean allowCreate = allowAutoCreate && (!suppressAutoCreate || allowWhenSuppressed);

        AudioTrack audioTrack = resolveAudioTrackForContainerClip(clip, allowCreate, false);
        if (audioTrack == null) {
            return;
        }

        boolean isEraseTrack = isDemolitionContainer(clip.getBoundContainerId());
        
        TimelineClip audioClip = ensureAudioClipForContainerClip(clip, audioTrack, allowCreate, isEraseTrack);
        if (audioClip == null) {
            return;
        }
        if (audioClip.getParentTrack() instanceof AudioTrack actualTrack) {
            audioTrack = actualTrack;
        }

        ClipAnimationConfig config = clip.getAnimationConfigForEditing();
        if (config == null) {
            config = ClipAnimationConfig.defaultConfig();
        }
        
        // 确保擦除轨道的片段使用 EXIT 阶段
        if (isEraseTrack && config.getPhase() != ClipAnimationConfig.AnimationPhase.EXIT) {
            config.setPhase(ClipAnimationConfig.AnimationPhase.EXIT);
        }

        if (config.isWholeContainer()) {
            List<AudioEvent> events = AnimationSoundCollector.getInstance().collectFromClip(clip, container, List.of());
            audioTrack.addEvents(events);
            for (AudioEvent event : events) {
                linkEventToClip(clip, event);
            }
            return;
        }

        float clipDuration = Math.max(0.05f, clip.getLength());
        float animDuration = config.getDuration();
        float totalDelay = Math.max(0.0f, config.getDelay());
        com.director.core.animation.sequence.SequenceParameters sequenceParameters = config.getSequenceParameters();
        if (sequenceParameters != null) {
            totalDelay += Math.max(0.0f, sequenceParameters.getGlobalDelay());
        }

        List<BlockSequenceEntry> sequenceEntries = BlockSequenceGenerator.generate(
                new ArrayList<>(container.getBlocks()),
                container,
                config.getSequenceParameters(),
                clipDuration,
                animDuration,
                totalDelay, config.getMode() == com.director.core.container.AnimationMode.INSTANT
        );

        if (sequenceEntries == null || sequenceEntries.isEmpty()) {
            return;
        }

        AnimationSoundCollector collector = AnimationSoundCollector.getInstance();
        List<AudioEvent> events = collector.collectFromClip(clip, container, sequenceEntries);

        var clock = com.director.core.animation.PerBlockAnimationTiming.layout(config, clip.getStartTime(), clip.getEndTime());
        for (int i = 0; i < events.size(); i++) {
            AudioEvent event = events.get(i);
            linkEventToClip(clip, event);
            var entry = sequenceEntries.get(i);
            blockSoundTimingByEventId.put(event.getId(), new BlockSoundTiming(entry.getPos(),
                    event.getTime() - clock.window(entry.getNormalizedTime()).start()));
        }
        audioTrack.addEvents(events);

        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[TimelineAudioService] ?????????{} ?????????????????? {} ???????????????",
                    clip.getLabel(), events.size());
        }
    }

    public void onClipTimeRangeChanged(TimelineClip clip, float oldStartTime, float oldEndTime, float newStartTime, float newEndTime) {
        onClipTimeRangeChanged(clip, oldStartTime, oldEndTime, newStartTime, newEndTime, true);
    }

    public void onClipTimeRangeChanged(TimelineClip clip, float oldStartTime, float oldEndTime,
                                       float newStartTime, float newEndTime, boolean remapClipKeyframes) {
        if (clip == null) {
            return;
        }

        boolean isContainer = isContainerClip(clip);
        boolean isAudio = !isContainer && isAudioClip(clip);
        if (!isContainer && !isAudio) {
            return;
        }

        float oldLen = oldEndTime - oldStartTime;
        float newLen = newEndTime - newStartTime;
        if (oldLen < 0.0005f || newLen < 0.0005f) {
            return;
        }

        TimelineClip containerClip = isContainer ? clip : resolveContainerClipForClip(clip);
        if (containerClip == null) {
            containerClip = clip;
        }

        Set<UUID> ids = linkedEventIdsByClip.getOrDefault(containerClip, Collections.emptySet());
        var blockStarts = isContainer && !ids.isEmpty()
                ? perBlockStartTimes(containerClip, newStartTime, newEndTime)
                : Map.<net.minecraft.util.math.BlockPos, Float>of();
        for (AudioTrack audioTrack : getAllAudioTracks()) {
            if (!ids.isEmpty()) {
                for (UUID id : ids) {
                    AudioEvent ev = audioTrack.getEventById(id);
                    if (ev == null) {
                        continue;
                    }
                    if (isContainer && containerClip.getAnimationConfigForEditing().isWholeContainer()) {
                        var config = containerClip.getAnimationConfigForEditing();
                        float oldAnchor = AnimationSoundCollector.wholeContainerEventTime(config, oldStartTime, oldEndTime);
                        float newAnchor = AnimationSoundCollector.wholeContainerEventTime(config, newStartTime, newEndTime);
                        ev.setTime(Math.max(0, newAnchor + ev.getTime() - oldAnchor));
                        continue;
                    }
                    var timing = blockSoundTimingByEventId.get(id);
                    if (timing != null && blockStarts.containsKey(timing.pos())) {
                        ev.setTime(Math.max(0, blockStarts.get(timing.pos()) + timing.actionOffset()));
                        continue;
                    }
                    float t = ev.getTime();
                    float u = (t - oldStartTime) / oldLen;
                    u = Math.clamp(u, 0f, 1f);
                    ev.setTime(newStartTime + u * newLen);
                }

                audioTrack.sortEvents();
            }
        }

        if (isAudio && remapClipKeyframes) {
            updateAudioClipKeyframes(clip, oldStartTime, oldEndTime, newStartTime, newEndTime);
        }
        if (isAudio) {
            reconcileAudioClipTrackAfterTimeChange(clip, containerClip);
        }

        if (isContainer) {
            updateLinkedAudioClipTimeRange(clip, oldStartTime, oldEndTime, newStartTime, newEndTime);
        }
    }

    // =========================
    // Preview API
    // =========================

    public void beginClipTimeRangePreview(TimelineClip clip, float oldStartTime, float oldEndTime) {
        if (clip == null) {
            return;
        }
        if (clipPreviewStates.containsKey(clip)) {
            return;
        }

        TimelineClip containerClip = resolveContainerClipForClip(clip);
        if (containerClip == null && isAudioClip(clip)) {
            containerClip = clip;
        }
        if (containerClip == null) {
            return;
        }

        Set<UUID> ids = linkedEventIdsByClip.getOrDefault(containerClip, Collections.emptySet());
        if (ids.isEmpty()) {
            return;
        }

        AudioTrack audioTrack = findAudioTrack();
        if (audioTrack == null) {
            return;
        }

        Map<UUID, Float> original = new java.util.HashMap<>();
        for (AudioTrack previewTrack : getAllAudioTracks()) {
            for (UUID id : ids) {
                AudioEvent ev = previewTrack.getEventById(id);
                if (ev != null) {
                    original.put(id, ev.getTime());
                }
            }
        }
        if (original.isEmpty()) {
            return;
        }

        clipPreviewStates.put(clip, new ClipAudioPreviewState(oldStartTime, oldEndTime, original));
        updateClipTimeRangePreview(clip, clip.getStartTime(), clip.getEndTime());
    }

    public void updateClipTimeRangePreview(TimelineClip clip, float newStartTime, float newEndTime) {
        if (clip == null) {
            return;
        }
        ClipAudioPreviewState state = clipPreviewStates.get(clip);
        if (state == null) {
            return;
        }

        float oldLen = state.oldEnd - state.oldStart;
        float newLen = newEndTime - newStartTime;
        if (oldLen < 0.0005f || newLen < 0.0005f) {
            state.previewTimesByEventId.clear();
            return;
        }

        state.previewTimesByEventId.clear();
        var containerClip = isContainerClip(clip) ? clip : null;
        var blockStarts = perBlockStartTimes(containerClip, newStartTime, newEndTime);
        for (Map.Entry<UUID, Float> e : state.originalTimesByEventId.entrySet()) {
            if (containerClip != null && containerClip.getAnimationConfigForEditing().isWholeContainer()) {
                var config = containerClip.getAnimationConfigForEditing();
                float oldAnchor = AnimationSoundCollector.wholeContainerEventTime(config, state.oldStart, state.oldEnd);
                float newAnchor = AnimationSoundCollector.wholeContainerEventTime(config, newStartTime, newEndTime);
                state.previewTimesByEventId.put(e.getKey(), Math.max(0, newAnchor + e.getValue() - oldAnchor));
                continue;
            }
            var timing = blockSoundTimingByEventId.get(e.getKey());
            if (timing != null && blockStarts.containsKey(timing.pos())) {
                state.previewTimesByEventId.put(e.getKey(), Math.max(0, blockStarts.get(timing.pos()) + timing.actionOffset()));
                continue;
            }
            float t0 = e.getValue();
            float u = (t0 - state.oldStart) / oldLen;
            u = Math.clamp(u, 0f, 1f);
            state.previewTimesByEventId.put(e.getKey(), newStartTime + u * newLen);
        }
    }

    public void endClipTimeRangePreview(TimelineClip clip) {
        if (clip == null) {
            return;
        }
        clipPreviewStates.remove(clip);
    }

    public void endAllClipTimeRangePreviews() {
        clipPreviewStates.clear();
    }

    /**
     * 获取某个音频事件的“预览时间”，用于拖动/缩放过程中实时渲染。
     * @return 预览时间；若当前未处于预览，则返回 -1。
     */
    public float getPreviewTimeForEvent(AudioEvent event) {
        if (event == null || event.getId() == null) {
            return -1f;
        }
        UUID id = event.getId();
        for (ClipAudioPreviewState state : clipPreviewStates.values()) {
            Float t = state.previewTimesByEventId.get(id);
            if (t != null) {
                return t;
            }
        }
        return -1f;
    }

    /**
     * 取消某个事件与片段的链接：之后片段移动不再影响该事件。
     */
    public void unlinkEvent(AudioEvent event) {
        if (event == null) {
            return;
        }
        UUID id = event.getId();
        if (id == null) {
            return;
        }

        linkedClipByEventId.remove(id);
        blockSoundTimingByEventId.remove(id);

        linkedEventIdsByClip.entrySet().removeIf(e -> {
            e.getValue().removeIf(id::equals);
            return e.getValue().isEmpty();
        });
    }

    public boolean isEventLinked(AudioEvent event) {
        return getLinkedClip(event).isPresent();
    }

    public Optional<TimelineClip> getLinkedClip(AudioEvent event) {
        if (event == null || event.getId() == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(linkedClipByEventId.get(event.getId()));
    }

    private void linkEventToClip(TimelineClip clip, AudioEvent event) {
        if (clip == null || event == null || event.getId() == null) {
            return;
        }
        TimelineClip previous = linkedClipByEventId.get(event.getId());
        if (previous != null && previous != clip) {
            var ids = linkedEventIdsByClip.get(previous);
            if (ids != null) ids.remove(event.getId());
        }
        linkedEventIdsByClip.computeIfAbsent(clip, c -> new LinkedHashSet<>()).add(event.getId());
        linkedClipByEventId.put(event.getId(), clip);
    }

    public void moveLinkedEventsToTrack(TimelineClip audioClip, TimelineTrack targetTrack) {
        if (audioClip == null || targetTrack == null) {
            return;
        }
        TimelineClip containerClip = resolveContainerClipForClip(audioClip);
        if (containerClip == null && isAudioClip(audioClip)) {
            containerClip = audioClip;
        }
        if (containerClip == null) {
            return;
        }

        Set<UUID> ids = linkedEventIdsByClip.getOrDefault(containerClip, Collections.emptySet());
        if (ids.isEmpty()) {
            return;
        }

        AudioTrack targetAudioTrack = resolveAudioTrack(targetTrack);
        if (targetAudioTrack == null) {
            return;
        }

        List<AudioTrack> audioTracks = getAllAudioTracks();
        if (audioTracks.isEmpty()) {
            return;
        }

        Map<UUID, AudioEvent> eventsToMove = new HashMap<>();
        for (AudioTrack track : audioTracks) {
            for (UUID id : ids) {
                AudioEvent ev = track.getEventById(id);
                if (ev == null) {
                    continue;
                }
                if (track != targetAudioTrack) {
                    track.removeEvent(ev);
                }
                eventsToMove.put(id, ev);
            }
        }

        if (!eventsToMove.isEmpty()) {
            targetAudioTrack.addEvents(eventsToMove.values());
        }
    }

    private AudioTrack resolveAudioTrack(TimelineTrack track) {
        if (track instanceof AudioTrack audioTrack) {
            return audioTrack;
        }
        if (track != null && track.getType() == TrackType.AUDIO && timelineModel != null) {
            return convertToAudioTrack(track);
        }
        return null;
    }

    private List<AudioTrack> getAllAudioTracks() {
        if (timelineModel == null) {
            return Collections.emptyList();
        }
        List<AudioTrack> tracks = new ArrayList<>();
        for (TimelineTrack track : timelineModel.getAllTracks()) {
            if (track == null || track.getType() != TrackType.AUDIO) {
                continue;
            }
            AudioTrack audioTrack = resolveAudioTrack(track);
            if (audioTrack != null && !tracks.contains(audioTrack)) {
                tracks.add(audioTrack);
            }
        }
        return tracks;
    }

    private TimelineClip resolveContainerClipForClip(TimelineClip clip) {
        if (clip == null) {
            return null;
        }
        if (isContainerClip(clip)) {
            return clip;
        }
        if (isAudioClip(clip)) {
            TimelineClip containerClip = linkedContainerClipsByAudioClip.get(clip);
            if (containerClip != null) {
                return containerClip;
            }
            return getContainerClipForAudioClip(clip).orElse(null);
        }
        return null;
    }

    public boolean isAudioClipBound(TimelineClip clip) {
        if (!isAudioClip(clip)) {
            return false;
        }
        return resolveContainerClipForClip(clip) != null;
    }

    public void onAudioClipBindingChanged(TimelineClip audioClip, UUID oldContainerId, UUID newContainerId) {
        if (!isAudioClip(audioClip)) {
            return;
        }

        TimelineClip oldContainerClip = linkedContainerClipsByAudioClip.get(audioClip);
        if (oldContainerClip == null && oldContainerId != null) {
            oldContainerClip = findContainerClipForAudioClip(audioClip, oldContainerId);
        }

        if (newContainerId == null) {
            if (oldContainerClip != null) {
                linkedAudioClipsByClip.remove(oldContainerClip);
                linkedContainerClipsByAudioClip.remove(audioClip);
                transferLinkedEvents(oldContainerClip, audioClip);
            }
            return;
        }

        TimelineClip newContainerClip = findContainerClipForAudioClip(audioClip, newContainerId);
        if (newContainerClip == null) {
            if (oldContainerClip != null) {
                linkedAudioClipsByClip.remove(oldContainerClip);
                linkedContainerClipsByAudioClip.remove(audioClip);
                transferLinkedEvents(oldContainerClip, audioClip);
            }
            return;
        }

        if (oldContainerClip != null && oldContainerClip != newContainerClip) {
            linkedAudioClipsByClip.remove(oldContainerClip);
            transferLinkedEvents(oldContainerClip, newContainerClip);
        }

        linkAudioClip(newContainerClip, audioClip);
        syncAudioClipRange(audioClip, newContainerClip);
        transferLinkedEvents(audioClip, newContainerClip);
    }

    private void transferLinkedEvents(TimelineClip fromClip, TimelineClip toClip) {
        if (fromClip == null || toClip == null || fromClip == toClip) {
            return;
        }
        Set<UUID> ids = linkedEventIdsByClip.remove(fromClip);
        if (ids == null || ids.isEmpty()) {
            return;
        }
        linkedEventIdsByClip.computeIfAbsent(toClip, c -> new LinkedHashSet<>()).addAll(ids);
        for (UUID id : ids) {
            linkedClipByEventId.put(id, toClip);
        }
    }

    private TimelineClip findContainerClipForAudioClip(TimelineClip audioClip, UUID containerId) {
        if (audioClip == null || containerId == null || timelineModel == null) {
            return null;
        }

        TimelineClip best = null;
        float bestScore = Float.MAX_VALUE;
        for (TimelineTrack track : timelineModel.getAllTracks()) {
            if (track == null || track.getType() != TrackType.CONTAINER) {
                continue;
            }
            for (TimelineClip clip : track.getClips()) {
                if (clip == null || !containerId.equals(clip.getBoundContainerId())) {
                    continue;
                }
                float score = Math.abs(clip.getStartTime() - audioClip.getStartTime())
                        + Math.abs(clip.getEndTime() - audioClip.getEndTime());
                if (score < bestScore) {
                    bestScore = score;
                    best = clip;
                }
            }
        }
        return best;
    }

    
    private boolean isContainerClip(TimelineClip clip) {
        if (clip == null) {
            return false;
        }
        TimelineTrack track = clip.getParentTrack();
        if (track == null && timelineModel != null) {
            track = timelineModel.findTrackForClip(clip);
        }
        if (track == null) {
            return false;
        }
        TrackType type = track.getType();
        return type == TrackType.CONTAINER;
    }

    private boolean isAudioClip(TimelineClip clip) {
        if (clip == null) {
            return false;
        }
        TimelineTrack track = clip.getParentTrack();
        if (track == null && timelineModel != null) {
            track = timelineModel.findTrackForClip(clip);
        }
        return track != null && track.getType() == TrackType.AUDIO;
    }

    private AudioTrack getOrCreateAudioTrack(boolean allowCreate) {
        AudioTrack audioTrack = findAudioTrack();
        if (audioTrack != null) {
            return audioTrack;
        }
        if (!allowCreate || timelineModel == null) {
            return null;
        }
        AudioTrack created = new AudioTrack("Audio");
        timelineModel.addTrack(created);
        return created;
    }

    private TimelineClip ensureAudioClipForContainerClip(TimelineClip containerClip, AudioTrack audioTrack, boolean allowCreate, boolean isEraseTrack) {
        if (containerClip == null || audioTrack == null) {
            return null;
        }

        TimelineClip linked = linkedAudioClipsByClip.get(containerClip);
        if (linked != null) {
            linked = upgradeToAudioTimelineClipIfNeeded(audioTrack, linked);
            syncAudioClipRange(linked, containerClip);
            // 更新标签以反映擦除状态
            if (isEraseTrack) {
                linked.setLabel(formatAudioClipLabel(containerClip.getLabel(), true));
            }
            return linked;
        }

        TimelineClip existing = findAudioClipForContainerClip(audioTrack, containerClip);
        if (existing != null) {
            existing = upgradeToAudioTimelineClipIfNeeded(audioTrack, existing);
            linkAudioClip(containerClip, existing);
            syncAudioClipRange(existing, containerClip);
            // 更新标签以反映擦除状态
            if (isEraseTrack) {
                existing.setLabel(formatAudioClipLabel(containerClip.getLabel(), true));
            }
            return existing;
        }

        if (!allowCreate) {
            return null;
        }

        int clipColor = TrackType.AUDIO.getClipColor();
        TimelineClip audioClip = new AudioTimelineClip(
                formatAudioClipLabel(containerClip.getLabel(), isEraseTrack),
                containerClip.getStartTime(),
                com.director.core.animation.PerBlockAnimationTiming.completionLimit(containerClip.getAnimationConfigForEditing(), containerClip.getStartTime(), containerClip.getEndTime()),
                clipColor
        );
        audioClip.bindToContainer(containerClip.getBoundContainerId(), containerClip.getBoundContainerName());
        audioTrack.addClip(audioClip);
        linkAudioClip(containerClip, audioClip);
        return audioClip;
    }

    /**
     * 生成音频片段的显示名称（避免与容器片段混淆）。
     * 
     * @param containerLabel 容器片段标签
     * @param isEraseTrack 是否为擦除轨道
     */
    private String formatAudioClipLabel(String containerLabel, boolean isEraseTrack) {
        String base = (containerLabel == null || containerLabel.isBlank()) 
                ? (isEraseTrack ? "清除音频" : "Audio") 
                : containerLabel.trim();
        String prefix = TrackType.AUDIO.getIcon() + " ";
        if (base.startsWith(prefix)) {
            return base;
        }
        // 如果是擦除轨道，添加"清除"标识
        if (isEraseTrack && !base.contains("清除") && !base.contains("擦除")) {
            base = "清除: " + base;
        }
        return prefix + base;
    }
    
    /**
     * 生成音频片段的显示名称（避免与容器片段混淆）。
     * 兼容旧版本调用（默认非擦除轨道）。
     */
    private String formatAudioClipLabel(String containerLabel) {
        return formatAudioClipLabel(containerLabel, false);
    }

    /**
     * 当容器重命名时，同步更新其关联的音频片段标题（保留音频前缀）。
     */
    public void updateLinkedAudioClipLabel(UUID containerId, String containerName) {
        if (containerId == null || containerName == null || containerName.isBlank()) {
            return;
        }
        if (timelineModel == null) {
            return;
        }
        for (AudioTrack audioTrack : getAllAudioTracks()) {
            for (TimelineClip clip : audioTrack.getClips()) {
                if (clip == null) {
                    continue;
                }
                if (containerId.equals(clip.getBoundContainerId())) {
                    clip.setLabel(formatAudioClipLabel(containerName));
                    clip.setBoundContainerName(containerName);
                }
            }
        }
    }

    private TimelineClip findAudioClipBySourceClipId(AudioTrack audioTrack, UUID sourceClipId) {
        if (audioTrack == null || sourceClipId == null) {
            return null;
        }
        for (TimelineClip clip : audioTrack.getClips()) {
            if (clip instanceof AudioTimelineClip audioClip
                    && sourceClipId.equals(audioClip.getSourceClipId())) {
                return clip;
            }
        }
        return null;
    }

    private int countContainerClipsForContainer(UUID containerId) {
        if (containerId == null || timelineModel == null) {
            return 0;
        }
        int count = 0;
        for (TimelineTrack track : timelineModel.getAllTracks()) {
            if (track == null || track.getType() != TrackType.CONTAINER) {
                continue;
            }
            for (TimelineClip clip : track.getClips()) {
                if (clip != null && containerId.equals(clip.getBoundContainerId())) {
                    count++;
                }
            }
        }
        return count;
    }

    private TimelineClip findAudioClipForContainerClip(AudioTrack audioTrack, TimelineClip containerClip) {
        if (audioTrack == null || containerClip == null) {
            return null;
        }

        // 1. 优先按源动画片段稳定 ID 精确匹配（DIR-073-R3-01）
        UUID sourceClipId = containerClip.getClipId();
        if (sourceClipId != null) {
            TimelineClip exact = findAudioClipBySourceClipId(audioTrack, sourceClipId);
            if (exact != null) {
                TimelineClip existingOwner = linkedContainerClipsByAudioClip.get(exact);
                if (existingOwner == null || existingOwner == containerClip) {
                    return exact;
                }
            }
        }

        UUID containerId = containerClip.getBoundContainerId();
        if (containerId == null) {
            return null;
        }

        float expectedEnd = com.director.core.animation.PerBlockAnimationTiming.completionLimit(
                containerClip.getAnimationConfigForEditing(), containerClip.getStartTime(), containerClip.getEndTime());

        int matchCount = 0;
        float bestScore = Float.MAX_VALUE;
        TimelineClip best = null;
        for (TimelineClip clip : audioTrack.getClips()) {
            if (clip == null) {
                continue;
            }
            // 严格一对一保护：不得抢占已属于其他动画片段或绑定了不同 sourceClipId 的音频片段
            TimelineClip existingOwner = linkedContainerClipsByAudioClip.get(clip);
            if (existingOwner != null && existingOwner != containerClip) {
                continue;
            }
            if (clip instanceof AudioTimelineClip audioClip
                    && audioClip.getSourceClipId() != null
                    && !audioClip.getSourceClipId().equals(sourceClipId)) {
                continue;
            }
            if (!containerId.equals(clip.getBoundContainerId())) {
                continue;
            }
            matchCount++;
            float score = Math.abs(clip.getStartTime() - containerClip.getStartTime())
                    + Math.abs(clip.getEndTime() - expectedEnd);
            if (score < bestScore) {
                bestScore = score;
                best = clip;
            }
        }

        if (best != null && bestScore <= 0.01f) {
            return best;
        }
        // 仅当整个时间线上该容器只有一个动画片段时，才允许旧数据按唯一容器 ID 回退匹配
        if (matchCount == 1 && countContainerClipsForContainer(containerId) <= 1) {
            return best;
        }

        return null;
    }

    /**
     * 兼容旧数据：如果音频轨道上历史上创建的是普通 TimelineClip，这里将其升级为 AudioTimelineClip。
     */
    private TimelineClip upgradeToAudioTimelineClipIfNeeded(AudioTrack audioTrack, TimelineClip clip) {
        if (audioTrack == null || clip == null) {
            return clip;
        }
        if (clip instanceof AudioTimelineClip) {
            return clip;
        }
        try {
            AudioTimelineClip upgraded = new AudioTimelineClip(clip);
            // 保留“音频前缀”显示
            upgraded.setLabel(formatAudioClipLabel(clip.getLabel()));
            // 维护绑定信息（拷贝构造已复制，但这里再确保一次）
            upgraded.bindToContainer(clip.getBoundContainerId(), clip.getBoundContainerName());

            TimelineTrack parent = clip.getParentTrack();
            if (parent != null) {
                parent.removeClip(clip);
                parent.addClip(upgraded);
            } else {
                // 回退：仅在 audioTrack 中替换
                audioTrack.removeClip(clip);
                audioTrack.addClip(upgraded);
            }
            return upgraded;
        } catch (RuntimeException e) {
            LOGGER.warn("[TimelineAudio] 升级 AudioTimelineClip 失败，保留原片段: {}", clip.getLabel(), e);
            return clip;
        }
    }

    private boolean isDemolitionContainer(UUID containerId) {
        if (containerId == null) {
            return false;
        }
        Container container = DirectorServices.get().containers().getContainer(containerId);
        return container != null && container.getType() == ContainerType.DEMOLITION;
    }

    private void linkAudioClip(TimelineClip containerClip, TimelineClip audioClip) {
        if (containerClip == null || audioClip == null) {
            return;
        }
        TimelineClip previousAudio = linkedAudioClipsByClip.get(containerClip);
        if (previousAudio != null && previousAudio != audioClip) {
            linkedContainerClipsByAudioClip.remove(previousAudio);
        }
        TimelineClip previousContainer = linkedContainerClipsByAudioClip.get(audioClip);
        if (previousContainer != null && previousContainer != containerClip) {
            linkedAudioClipsByClip.remove(previousContainer);
        }
        linkedAudioClipsByClip.put(containerClip, audioClip);
        linkedContainerClipsByAudioClip.put(audioClip, containerClip);
        if (audioClip instanceof AudioTimelineClip atc && containerClip.getClipId() != null) {
            atc.setSourceClipId(containerClip.getClipId());
        }
    }

    private void syncAudioClipRange(TimelineClip audioClip, TimelineClip containerClip) {
        if (audioClip == null || containerClip == null) {
            return;
        }
        float newStart = containerClip.getStartTime();
        float newEnd = com.director.core.animation.PerBlockAnimationTiming.completionLimit(containerClip.getAnimationConfigForEditing(), containerClip.getStartTime(), containerClip.getEndTime());
        float oldStart = audioClip.getStartTime();
        float oldEnd = audioClip.getEndTime();
        if (Math.abs(oldStart - newStart) >= 0.0005f || Math.abs(oldEnd - newEnd) >= 0.0005f) {
            updateAudioClipKeyframes(audioClip, oldStart, oldEnd, newStart, newEnd);
            audioClip.setTimeRange(newStart, newEnd);
        }
        reconcileAudioClipTrackAfterTimeChange(audioClip, containerClip);
    }

    private void updateLinkedAudioClipTimeRange(TimelineClip containerClip,
                                                float oldStartTime,
                                                float oldEndTime,
                                                float newStartTime,
                                                float newEndTime) {
        TimelineClip audioClip = linkedAudioClipsByClip.get(containerClip);
        if (audioClip == null) {
            return;
        }
        float audioOldStart = audioClip.getStartTime();
        float audioOldEnd = audioClip.getEndTime();
        float audioNewEnd = com.director.core.animation.PerBlockAnimationTiming.completionLimit(
                containerClip.getAnimationConfigForEditing(), newStartTime, newEndTime);
        // Remap key times into the new range before setTimeRange prunes orphans.
        updateAudioClipKeyframes(audioClip, audioOldStart, audioOldEnd, newStartTime, audioNewEnd);
        audioClip.setTimeRange(newStartTime, audioNewEnd);
        reconcileAudioClipTrackAfterTimeChange(audioClip, containerClip);
    }

    /**
     * DIR-073-R3-02：音频/容器时间编辑正式提交后，若当前音频轨道出现片段重叠，
     * 优先迁移至其他无冲突且混音属性一致的音频轨道；否则自动新建继承相同混音属性的音频轨道。
     * 不在拖动预览阶段触发，不自动删除空轨道，保持片段实例、关键帧、事件与双向绑定完整。
     */
    private void reconcileAudioClipTrackAfterTimeChange(TimelineClip audioClip, TimelineClip ownerClip) {
        if (audioClip == null || timelineModel == null) {
            return;
        }
        if (!(audioClip.getParentTrack() instanceof AudioTrack currentTrack)) {
            return;
        }
        float start = audioClip.getStartTime();
        float end = audioClip.getEndTime();
        if (!currentTrack.hasClipOverlap(start, end, audioClip)) {
            return;
        }

        List<AudioTrack> allAudioTracks = getAllAudioTracks();
        AudioTrack targetTrack = null;
        for (AudioTrack candidate : allAudioTracks) {
            if (candidate == currentTrack) {
                continue;
            }
            if (isMixCompatible(currentTrack, candidate) && !candidate.hasClipOverlap(start, end, audioClip)) {
                targetTrack = candidate;
                break;
            }
        }

        boolean createdNew = false;
        if (targetTrack == null) {
            targetTrack = new AudioTrack(nextAudioTrackName(allAudioTracks));
            copyMixProperties(currentTrack, targetTrack);
            AudioTrack lastAudio = allAudioTracks.isEmpty() ? currentTrack : allAudioTracks.getLast();
            int lastAudioIndex = timelineModel.getTrackIndex(lastAudio);
            if (lastAudioIndex >= 0) {
                timelineModel.insertTrack(lastAudioIndex + 1, targetTrack);
            } else {
                timelineModel.addTrack(targetTrack);
            }
            createdNew = true;
        }

        migrateAudioClipToTrack(audioClip, ownerClip != null ? ownerClip : audioClip, currentTrack, targetTrack);
        com.director.core.container.ContainerStatusFeedback.show(createdNew
                ? "检测到音频片段重叠，已自动新建音频轨道：" + targetTrack.getName()
                : "检测到音频片段重叠，已自动迁移至音频轨道：" + targetTrack.getName());
        LOGGER.info("[TimelineAudio] 音频片段 '{}' [{}, {}] 在 '{}' 存在重叠，已迁移至 '{}'",
                audioClip.getLabel(), start, end, currentTrack.getName(), targetTrack.getName());
    }

    private static boolean isMixCompatible(AudioTrack source, AudioTrack target) {
        if (source == null || target == null) {
            return false;
        }
        return source.isMuted() == target.isMuted()
                && source.isVisible() == target.isVisible()
                && source.isSolo() == target.isSolo()
                && Math.abs(source.getTrackVolume() - target.getTrackVolume()) < 1e-4f;
    }

    private static void copyMixProperties(AudioTrack source, AudioTrack target) {
        target.setTrackVolume(source.getTrackVolume());
        target.setMuted(source.isMuted());
        target.setVisible(source.isVisible());
        target.setSolo(source.isSolo());
    }

    private void migrateAudioClipToTrack(TimelineClip audioClip,
                                         TimelineClip ownerClip,
                                         AudioTrack fromTrack,
                                         AudioTrack toTrack) {
        if (fromTrack == toTrack) {
            return;
        }
        fromTrack.removeClip(audioClip);
        toTrack.addClip(audioClip);

        Set<UUID> eventIds = linkedEventIdsByClip.get(ownerClip);
        if (eventIds != null && !eventIds.isEmpty()) {
            List<AudioEvent> moved = new ArrayList<>();
            for (UUID id : eventIds) {
                AudioEvent ev = fromTrack.getEventById(id);
                if (ev != null) {
                    fromTrack.removeEvent(ev);
                    moved.add(ev);
                }
            }
            if (!moved.isEmpty()) {
                toTrack.addEvents(moved);
                toTrack.sortEvents();
            }
        }
        timelineModel.markDurationDirty();
        timelineModel.notifyModelChanged("audio_track_migrated");
    }

    public void remapAudioClipKeyframes(TimelineClip audioClip,
                                        float oldStartTime,
                                        float oldEndTime,
                                        float newStartTime,
                                        float newEndTime) {
        if (isAudioClip(audioClip)) {
            updateAudioClipKeyframes(audioClip, oldStartTime, oldEndTime, newStartTime, newEndTime);
        }
    }

    private void updateAudioClipKeyframes(TimelineClip audioClip,
                                          float oldStartTime,
                                          float oldEndTime,
                                          float newStartTime,
                                          float newEndTime) {
        if (audioClip == null) {
            return;
        }
        float oldLen = oldEndTime - oldStartTime;
        float newLen = newEndTime - newStartTime;
        if (oldLen < 0.0005f || newLen < 0.0005f) {
            return;
        }

        List<com.director.timeline.model.clip.ClipKeyframe> keyframes =
                new ArrayList<>(audioClip.getClipKeyframes());
        for (com.director.timeline.model.clip.ClipKeyframe kf : keyframes) {
            if (kf == null) {
                continue;
            }
            float t = kf.getTime();
            float u = (t - oldStartTime) / oldLen;
            u = Math.clamp(u, 0f, 1f);
            // setTime directly: moveKeyframe would clamp against the still-old clip range.
            kf.setTime(newStartTime + u * newLen);
        }
    }

    public float getVolumeMultiplierForEvent(AudioEvent event) {
        if (event == null || event.getId() == null) {
            return 1.0f;
        }
        TimelineClip containerClip = linkedClipByEventId.get(event.getId());
        if (containerClip == null) {
            return 1.0f;
        }
        TimelineClip audioClip = isAudioClip(containerClip) ? containerClip : linkedAudioClipsByClip.get(containerClip);
        if (audioClip == null) {
            return 1.0f;
        }
        return computeVolumeForClipAtTime(audioClip, event.getTime());
    }

    public float getVolumeAtTimeForClip(TimelineClip clip, float time) {
        if (!isAudioClip(clip)) {
            return 1.0f;
        }
        return computeVolumeForClipAtTime(clip, time);
    }

    private float computeVolumeForClipAtTime(TimelineClip clip, float time) {
        return com.director.timeline.audio.AudioClipVolumeSampler.sampleClipVolume(clip, time);
    }

    private AudioTrack findAudioTrack() {
        if (timelineModel == null) {
            return null;
        }
        for (TimelineTrack track : timelineModel.getAllTracks()) {
            if (track != null && track.getType() == TrackType.AUDIO) {
                if (track instanceof AudioTrack at) {
                    return at;
                }
                return convertToAudioTrack(track);
            }
        }
        return null;
    }
    
    /**
     * 将旧的 TimelineTrack 转换为 AudioTrack
     * 
     * @param track 旧的轨道
     * @return 新的 AudioTrack
     */
    private AudioTrack convertToAudioTrack(TimelineTrack track) {
        AudioTrack audioTrack = new AudioTrack(track.getName());
        
        // 复制属性
        audioTrack.setLocked(track.isLocked());
        audioTrack.setVisible(track.isVisible());
        audioTrack.setMuted(track.isMuted());
        audioTrack.setSolo(track.isSolo());
        audioTrack.setZOrder(track.getZOrder());
        
        if (track instanceof AudioTrack sourceTrack) {
            audioTrack.addEvents(sourceTrack.getEvents());
        }
        
        // 替换轨道（必须走 insertTrack，不得直接改 getAllTracks 返回的列表）
        int index = timelineModel.getAllTracks().indexOf(track);
        if (index >= 0) {
            timelineModel.removeTrack(track);
            timelineModel.insertTrack(index, audioTrack);
        }
        
        return audioTrack;
    }
    
    /**
     * 移除片段关联的声音事件
     * 
     * <p>当片段从时间线移除时调用此方法，清理该片段的声音事件。
     * 
     * @param clip 时间线片段
     */
    
    public Runnable captureRemovalState(TimelineClip clip) {
        TimelineClip linkedContainer = linkedContainerClipsByAudioClip.get(clip);
        TimelineClip owner = linkedContainer != null ? linkedContainer : clip;
        TimelineClip audio = linkedAudioClipsByClip.get(owner);
        TimelineTrack audioTrack = audio != null ? audio.getParentTrack() : null;
        List<UUID> ids = new ArrayList<>(linkedEventIdsByClip.getOrDefault(owner, Set.of()));
        Map<AudioTrack, List<AudioEvent>> events = new IdentityHashMap<>();
        Map<UUID, BlockSoundTiming> timings = new HashMap<>();
        for (AudioTrack track : getAllAudioTracks()) {
            List<AudioEvent> found = new ArrayList<>();
            for (UUID id : ids) {
                AudioEvent event = track.getEventById(id);
                if (event != null) found.add(event);
                if (blockSoundTimingByEventId.containsKey(id)) timings.put(id, blockSoundTimingByEventId.get(id));
            }
            if (!found.isEmpty()) events.put(track, found);
        }
        Integer signature = autoSoundSignatureByClip.get(owner);
        return () -> {
            if (audio != null) {
                if (audioTrack != null && !audioTrack.getClips().contains(audio)) audioTrack.addClip(audio);
                linkedAudioClipsByClip.put(owner, audio);
                linkedContainerClipsByAudioClip.put(audio, owner);
            }
            if (!ids.isEmpty()) linkedEventIdsByClip.put(owner, new LinkedHashSet<>(ids));
            for (UUID id : ids) linkedClipByEventId.put(id, owner);
            blockSoundTimingByEventId.putAll(timings);
            if (signature != null) autoSoundSignatureByClip.put(owner, signature);
            events.forEach((track, saved) -> track.addEvents(saved));
        };
    }

    public java.util.function.Consumer<TimelineClip> captureAudioCopy(TimelineClip source) {
        return captureAudioCopy(source, false);
    }

    public java.util.function.Consumer<TimelineClip> captureAudioCopy(TimelineClip source, boolean preserveContainerLink) {
        TimelineModel sourceModel = timelineModel;
        float sourceStart = source.getStartTime();
        List<AudioEvent> events = captureClipEvents(source);
        TimelineClip linkedContainer = linkedContainerClipsByAudioClip.get(source);
        TimelineClip owner = linkedContainer != null ? linkedContainer : source;
        boolean sourceIsAudio = isAudioClip(source);
        TimelineClip linkedAudio = sourceIsAudio ? source : linkedAudioClipsByClip.get(owner);
        TimelineTrack linkedTrack = linkedAudio != null ? linkedAudio.getParentTrack() : null;
        TimelineClip template = linkedAudio != null ? new AudioTimelineClip(linkedAudio) : null;
        if (sourceModel == null && events.isEmpty() && template == null) {
            return ignored -> {};
        }
        return destination -> {
            if (timelineModel != sourceModel || !isAttachedToTimeline(destination)) {
                throw new IllegalStateException("Audio contents cannot be pasted into another timeline");
            }
            float delta = destination.getStartTime() - sourceStart;
            TimelineTrack target = destination.getParentTrack();
            if (sourceIsAudio) {
                if (preserveContainerLink) {
                    TimelineClip containerClip = isAttachedToTimeline(owner)
                            ? owner : findContainerClipForAudioClip(destination, source.getBoundContainerId());
                    if (!(destination instanceof AudioTimelineClip) || containerClip == null
                            || !java.util.Objects.equals(destination.getBoundContainerId(), containerClip.getBoundContainerId())) {
                        throw new IllegalStateException("Audio clip no longer has a matching container clip: destination="
                                + destination.getClass().getSimpleName() + ", owner=" + containerClip
                                + ", destinationContainer=" + destination.getBoundContainerId()
                                + ", sourceContainer=" + source.getBoundContainerId());
                    }
                    linkAudioClip(containerClip, destination);
                }
            } else if (template != null) {
                if (!isAttachedToTimeline(linkedTrack)
                        || !java.util.Objects.equals(destination.getBoundContainerId(), owner.getBoundContainerId())) {
                    throw new IllegalStateException("Linked audio track no longer belongs to this timeline");
                }
                AudioTimelineClip copy = new AudioTimelineClip(template);
                copy.offsetTime(delta);
                copy.setBoundContainerId(destination.getBoundContainerId());
                copy.setBoundContainerName(destination.getBoundContainerName());
                if (!linkedTrack.addClip(copy)) {
                    throw new IllegalStateException("Audio track rejected copied clip");
                }
                linkAudioClip(destination, copy);
                target = linkedTrack;
            }
            insertClipEvents(destination, target, events, delta);
        };
    }

    private boolean isAttachedToTimeline(TimelineClip clip) {
        return clip != null && clip.getParentTrack() != null && timelineModel != null
                && timelineModel.getAllTracks().contains(clip.getParentTrack());
    }

    private boolean isAttachedToTimeline(TimelineTrack track) {
        return track != null && timelineModel != null && timelineModel.getAllTracks().contains(track);
    }

    public List<AudioEvent> captureClipEvents(TimelineClip clip) {
        TimelineClip owner = linkedContainerClipsByAudioClip.getOrDefault(clip, clip);
        List<AudioEvent> copies = new ArrayList<>();
        for (UUID id : linkedEventIdsByClip.getOrDefault(owner, Set.of())) {
            for (AudioTrack track : getAllAudioTracks()) {
                AudioEvent event = track.getEventById(id);
                if (event != null) {
                    AudioEvent copy = new AudioEvent(event.getLabel(), event.getSoundId(), event.getTime());
                    copy.setVolume(event.getVolume()); copy.setPitch(event.getPitch()); copy.setEnabled(event.isEnabled());
                    copies.add(copy);
                }
            }
        }
        return copies;
    }

    public void insertClipEvents(TimelineClip clip, TimelineTrack track, List<AudioEvent> events, float delta) {
        AudioTrack audioTrack = resolveAudioTrack(track);
        if (audioTrack == null) return;
        TimelineClip eventOwner = linkedContainerClipsByAudioClip.getOrDefault(clip, clip);
        for (AudioEvent template : events) {
            AudioEvent event = new AudioEvent(template.getLabel(), template.getSoundId(), template.getTime() + delta);
            event.setVolume(template.getVolume()); event.setPitch(template.getPitch()); event.setEnabled(template.isEnabled());
            audioTrack.addEvent(event);
            linkEventToClip(eventOwner, event);
        }
    }

    public void onClipRemoved(TimelineClip clip) {
        if (clip == null) {
            return;
        }

        clipPreviewStates.remove(clip);
        autoSoundSignatureByClip.remove(clip);

        if (isAudioClip(clip)) {
            TimelineClip containerClip = linkedContainerClipsByAudioClip.remove(clip);
            if (containerClip != null) {
                linkedAudioClipsByClip.remove(containerClip);
                removeSoundEventsForClip(containerClip);
            } else {
                removeSoundEventsForClip(clip);
            }
            return;
        }

        if (!isContainerClip(clip) && !linkedAudioClipsByClip.containsKey(clip)) {
            removeSoundEventsForClip(clip);
            return;
        }

        TimelineClip audioClip = linkedAudioClipsByClip.remove(clip);
        if (audioClip != null) {
            linkedContainerClipsByAudioClip.remove(audioClip);
            TimelineTrack audioTrack = audioClip.getParentTrack();
            if (audioTrack != null) {
                audioTrack.removeClip(audioClip);
            }
        }

        removeSoundEventsForClip(clip);
    }

    /**
     * 当属性面板修改了动画/序列设置后，刷新该容器片段自动生成的音效事件。
     *
     * <p>目标：音效时机始终与“方块出现在目标位置/到位”的时刻一致，避免配置修改后音效仍停留在旧时间。</p>
     */
    public void refreshAutoSoundEventsIfNeeded(TimelineClip clip) {
        if (clip == null || timelineModel == null) {
            return;
        }
        TimelineClip linkedAudio = linkedAudioClipsByClip.get(clip);
        boolean hasLinkedAudio = linkedAudio != null;
        boolean hasLinkedEvents = !linkedEventIdsByClip.getOrDefault(clip, Set.of()).isEmpty();
        if (suppressAutoCreate && !hasLinkedAudio && !hasLinkedEvents) {
            return;
        }
        if (!isContainerClip(clip)) {
            return;
        }
        UUID containerId = clip.getBoundContainerId();
        if (containerId == null) {
            return;
        }

        int sig = computeAutoSoundSignature(clip);
        Integer last = autoSoundSignatureByClip.get(clip);
        if (last != null && last == sig) {
            return;
        }

        // 先同步已关联音频片段的实际动画区间（可能因延迟/时长变化触发 A2 自动拆轨）
        if (linkedAudio != null) {
            syncAudioClipRange(linkedAudio, clip);
        }
        // 只重建“自动生成并仍然链接”的事件；若用户对单个事件取消链接，它会保留在轨道上（不被此处删除）。
        if (!suppressAutoCreate || hasLinkedAudio || hasLinkedEvents) {
            removeSoundEventsForClip(clip);
            collectAndAddSoundEvents(clip, !suppressAutoCreate, hasLinkedAudio || hasLinkedEvents);
            timelineModel.notifyModelChanged("audio_refreshed");
        }
        autoSoundSignatureByClip.put(clip, sig);
    }

    /**
     * 获取某个音频片段绑定的“容器片段”。
     *
     * <p>用于：在音频片段属性面板中修改音效时机/偏移，并刷新自动生成的音效事件。</p>
     */
    public Optional<TimelineClip> getContainerClipForAudioClip(TimelineClip audioClip) {
        if (audioClip == null) {
            return Optional.empty();
        }
        TimelineClip container = linkedContainerClipsByAudioClip.get(audioClip);
        if (container != null) {
            return Optional.of(container);
        }
        if (audioClip instanceof AudioTimelineClip atc && atc.getSourceClipId() != null) {
            UUID sourceId = atc.getSourceClipId();
            for (TimelineClip c : linkedAudioClipsByClip.keySet()) {
                if (c != null && sourceId.equals(c.getClipId())) {
                    return Optional.of(c);
                }
            }
        }
        // 回退：仅在无所有权冲突时按 boundContainerId 查找
        UUID id = audioClip.getBoundContainerId();
        if (id != null) {
            for (TimelineClip c : linkedAudioClipsByClip.keySet()) {
                if (c != null && id.equals(c.getBoundContainerId())) {
                    TimelineClip owned = linkedAudioClipsByClip.get(c);
                    if (owned == null || owned == audioClip) {
                        return Optional.of(c);
                    }
                }
            }
        }
        return Optional.empty();
    }

    private int hashConfigParam(ClipAnimationConfig cfg, String key) {
        if (cfg == null || cfg.getParams() == null) {
            return 0;
        }
        Object value = cfg.getParams().get(key);
        return value != null ? value.toString().hashCode() : 0;
    }

    private int computeAutoSoundSignature(TimelineClip clip) {
        ClipAnimationConfig cfg = clip != null ? clip.getAnimationConfigForEditing() : null;
        if (cfg == null) {
            return 0;
        }
        com.director.core.animation.sequence.SequenceParameters sp = cfg.getSequenceParameters();

        int h = 17;
        h = 31 * h + Float.floatToIntBits(clip.getStartTime());
        h = 31 * h + Float.floatToIntBits(clip.getEndTime());
        h = 31 * h + (cfg.getPhase() != null ? cfg.getPhase().ordinal() : 0);
        h = 31 * h + (cfg.getMode() != null ? cfg.getMode().ordinal() : 0);
        h = 31 * h + cfg.getScope().ordinal();
        h = 31 * h + cfg.getWholeContainer().getEffect().ordinal();
        h = 31 * h + Float.floatToIntBits(cfg.getDuration());
        h = 31 * h + Float.floatToIntBits(cfg.getDelay());
        h = 31 * h + (cfg.getEasing() != null ? cfg.getEasing().hashCode() : 0);
        h = 31 * h + (cfg.getSequenceMode() != null ? cfg.getSequenceMode().ordinal() : 0);
        h = 31 * h + hashConfigParam(cfg, "enterSoundTiming");
        h = 31 * h + hashConfigParam(cfg, "exitSoundTiming");
        h = 31 * h + hashConfigParam(cfg, "enterSoundOffsetSeconds");
        h = 31 * h + hashConfigParam(cfg, "exitSoundOffsetSeconds");
        if (sp != null) {
            h = 31 * h + (sp.getFlowType() != null ? sp.getFlowType().ordinal() : 0);
            h = 31 * h + (sp.getFillType() != null ? sp.getFillType().ordinal() : 0);
            h = 31 * h + (sp.getOriginType() != null ? sp.getOriginType().ordinal() : 0);
            h = 31 * h + Float.floatToIntBits(sp.getPlaneYaw());
            h = 31 * h + Float.floatToIntBits(sp.getPlanePitch());
            h = 31 * h + Float.floatToIntBits(sp.getLayerStep());
            h = 31 * h + sp.getCustomX();
            h = 31 * h + sp.getCustomY();
            h = 31 * h + sp.getCustomZ();
            h = 31 * h + Float.floatToIntBits(sp.getPriorityWeight());
            h = 31 * h + (sp.isReverse() ? 1 : 0);
            h = 31 * h + (sp.isAlternating() ? 1 : 0);
            h = 31 * h + (sp.getFloodSeedMode() != null ? sp.getFloodSeedMode().ordinal() : 0);
            h = 31 * h + (sp.getConcurrencyMode() != null ? sp.getConcurrencyMode().ordinal() : 0);
            h = 31 * h + sp.getBatchSize();
            h = 31 * h + Float.floatToIntBits(sp.getBatchInterval());
            h = 31 * h + (sp.getTimeMappingStrategy() != null ? sp.getTimeMappingStrategy().ordinal() : 0);
            h = 31 * h + Float.floatToIntBits(sp.getPerBlockDuration());
            h = 31 * h + Float.floatToIntBits(sp.getGlobalDelay());
            Map<String, Object> extraParams = sp.getExtraParams();
            if (extraParams != null) {
                h = 31 * h + extraParams.hashCode();
            }
        }
        return h;
    }

    public void removeSoundEventsForClip(TimelineClip clip) {
        if (clip == null || timelineModel == null) {
            return;
        }

        List<AudioTrack> audioTracks = getAllAudioTracks();
        if (audioTracks.isEmpty()) {
            return;
        }

        // 优先：按“链接关系”精确移除（避免仅靠时间范围误删/漏删）
        Set<UUID> linked = linkedEventIdsByClip.remove(clip);
        int removed = 0;
        if (linked != null && !linked.isEmpty()) {
            for (UUID id : linked) {
                linkedClipByEventId.remove(id);
                blockSoundTimingByEventId.remove(id);
                for (AudioTrack audioTrack : audioTracks) {
                    AudioEvent ev = audioTrack.getEventById(id);
                    if (ev != null) {
                        audioTrack.removeEvent(ev);
                        removed++;
                    }
                }
            }
        }

        if (LOGGER.isDebugEnabled() && removed > 0) {
            LOGGER.debug("[TimelineAudioService] 移除了片段 {} 的 {} 个声音事件", clip.getLabel(), removed);
        }
    }
}
