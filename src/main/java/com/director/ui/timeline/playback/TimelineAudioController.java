package com.director.ui.timeline.playback;

import com.director.timeline.audio.TimelineTrackPlaybackListener;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioTrack;
import com.director.ui.timeline.playback.audio.AudioTrackSampler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * 时间线音频控制器 v2.0
 * 
 * <p>负责管理所有音频轨道的采样器，并在时间线播放时协调它们。
 * 
 * <p>核心功能：
 * <ul>
 *   <li>管理所有 AudioTrack 的采样器实例</li>
 *   <li>在播放时调用采样器进行采样</li>
 *   <li>处理轨道添加/删除时的采样器生命周期</li>
 *   <li>处理静音/独奏轨道</li>
 *   <li>支持播放状态变化（播放/暂停/重置）</li>
 * </ul>
 * 
 * <p>设计特点：
 * <ul>
 *   <li>每个 AudioTrack 对应一个 AudioTrackSampler</li>
 *   <li>采样器负责具体的声音触发逻辑</li>
 *   <li>控制器只负责协调和管理</li>
 * </ul>
 * 
 * @author Director Team
 * @version 2.0
 */
public class TimelineAudioController implements TimelineTrackPlaybackListener {
    private static final Logger LOGGER = LoggerFactory.getLogger(TimelineAudioController.class);
    
    private static TimelineAudioController instance;
    
    private TimelineModel timelineModel;
    
    /** 音频轨道采样器映射（轨道对象 -> 采样器） */
    private final Map<AudioTrack, AudioTrackSampler> samplers = new HashMap<>();
    
    /** 是否正在播放 */
    private boolean playing = false;
    private long seekRevision;
    /** DIR-072-01: Dirty flag + lightweight structural stamp to avoid per-frame rebuildSamplers(). */
    private boolean samplersDirty = true;
    private int lastTrackCount = -1;
    private long lastProjectRevision = Long.MIN_VALUE;
    private long samplerRebuildCount = 0L;
    private final TimelineModel.ModelChangeListener structureListener = change -> {
        if (change != null && (change.startsWith("track_") || change.equals("timeline_reset")
                || change.equals("project_restored"))) {
            samplersDirty = true;
            rebuildSamplers();
        }
    };
    
    private TimelineAudioController() {
    }
    
    /**
     * 获取单例实例
     */
    public static TimelineAudioController getInstance() {
        if (instance == null) {
            instance = new TimelineAudioController();
        }
        return instance;
    }
    
    /**
     * 设置时间线模型
     */
    public void setTimelineModel(TimelineModel model) {
        if (this.timelineModel != null) this.timelineModel.removeModelChangeListener(structureListener);
        this.timelineModel = model;
        if (model != null) model.addModelChangeListener(structureListener);
        this.playing = false;
        samplers.clear();
        samplersDirty = true;
        lastTrackCount = -1;
        lastProjectRevision = Long.MIN_VALUE;
        seekRevision = model != null ? model.getAudioSeekRevision() : 0;
        
        // 重新构建采样器映射
        rebuildSamplers();
    }

    /** Observability/test counter for DIR-072-01/07. */
    public long getSamplerRebuildCount() {
        return samplerRebuildCount;
    }

    /** Ensure samplers are synchronized only when track structure or project changed (DIR-072-01). */
    private void ensureSamplersSynced() {
        if (timelineModel == null) {
            if (!samplers.isEmpty()) {
                samplers.clear();
            }
            samplersDirty = false;
            lastTrackCount = -1;
            lastProjectRevision = Long.MIN_VALUE;
            return;
        }
        int trackCount = timelineModel.getTrackCount();
        long projectRev = timelineModel.getProjectRevision();
        if (!samplersDirty && trackCount == lastTrackCount && projectRev == lastProjectRevision) {
            return;
        }
        rebuildSamplers();
    }
    
    /**
     * 更新音频播放（每帧调用）
     * 
     * <p>检查当前时间是否有需要播放的声音事件，并播放它们。
     */
    public void update() {
        if (timelineModel == null) {
            return;
        }
        
        float currentTime = timelineModel.getCurrentTime();
        boolean isPlaying = timelineModel.isPlaying();
        
        // 更新播放状态
        if (isPlaying != playing) {
            setPlaying(isPlaying);
        }
        
        ensureSamplersSynced();
        boolean seek = seekRevision != timelineModel.getAudioSeekRevision();
        seekRevision = timelineModel.getAudioSeekRevision();
        if (seek || !isPlaying) {
            for (AudioTrackSampler sampler : samplers.values()) sampler.seek(currentTime);
            return;
        }
        

        // 遍历所有采样器并采样
        for (AudioTrackSampler sampler : samplers.values()) {
            AudioTrack track = sampler.getTrack();
            
            // 锁定只限制编辑，发声规则与导出共享
            if (!com.director.timeline.audio.TimelineAudioPlaybackPolicy.isAudible(timelineModel.getTracks(), track)) {
                sampler.seek(currentTime);
                continue;
            }
            
            // 采样当前时间点
            sampler.sample(currentTime);
        }
    }
    
    /**
     * 设置播放状态
     * 
     * @param playing 是否正在播放
     */
    private void setPlaying(boolean playing) {
        this.playing = playing;
        
        // 通知所有采样器播放状态变化
        for (AudioTrackSampler sampler : samplers.values()) {
            sampler.setPlaying(playing);
        }
    }
    
    /**
     * 重建采样器映射
     * 
     * <p>当轨道添加/删除时调用，确保采样器与轨道同步。
     */
    private void rebuildSamplers() {
        if (timelineModel == null) {
            samplers.clear();
            samplersDirty = false;
            lastTrackCount = -1;
            lastProjectRevision = Long.MIN_VALUE;
            return;
        }
        samplerRebuildCount++;
        
        // 收集当前所有音频轨道
        Set<AudioTrack> currentTracks = new HashSet<>();
        for (TimelineTrack track : timelineModel.getAllTracks()) {
            if (track != null && track.getType() == TrackType.AUDIO && track instanceof AudioTrack) {
                currentTracks.add((AudioTrack) track);
            }
        }
        
        // 移除已删除轨道的采样器
        samplers.entrySet().removeIf(entry -> !currentTracks.contains(entry.getKey()));
        
        // 添加新轨道的采样器
        for (AudioTrack audioTrack : currentTracks) {
            if (!samplers.containsKey(audioTrack)) {
                AudioTrackSampler sampler = new AudioTrackSampler(audioTrack);
                sampler.setPlaying(playing);
                samplers.put(audioTrack, sampler);
                
                if (LOGGER.isDebugEnabled()) {
                    LOGGER.debug("[TimelineAudioController] 为音频轨道 {} 创建采样器", audioTrack.getName());
                }
            }
        }
        samplersDirty = false;
        lastTrackCount = timelineModel.getTrackCount();
        lastProjectRevision = timelineModel.getProjectRevision();
    }
    
    /** Samples a forward playback window, including loop boundaries when requested. */
    public void playWindow(float from, float to, boolean includeStart) {
        if (timelineModel == null) return;
        ensureSamplersSynced();
        setPlaying(true);
        for (AudioTrackSampler sampler : samplers.values()) {
            if (com.director.timeline.audio.TimelineAudioPlaybackPolicy.isAudible(timelineModel.getTracks(), sampler.getTrack()))
                sampler.sampleWindow(from, to, includeStart);
            else sampler.seek(to);
        }
    }

    /** Resets sampler clocks when playback stops or the workspace changes. */
    public void reset() {
        // 重置所有采样器
        for (AudioTrackSampler sampler : samplers.values()) {
            sampler.reset();
        }
        
        playing = false;
    }

    /**
     * 断连或离开世界时的幂等清理（LC-F05）：
     * 立即停止音频播放、重置并释放全部采样器、解除旧时间线模型监听器绑定；
     * 绝不触发音频事件重新生成，也不影响用户已删除的音频。
     */
    public void onWorldDisconnected() {
        setPlaying(false);
        reset();
        setTimelineModel(null);
    }

    public boolean isPlaying() {
        return playing;
    }

    public int getSamplerCount() {
        return samplers.size();
    }

    public boolean hasBoundTimelineModel() {
        return timelineModel != null;
    }
    
    /**
     * 通知轨道已添加（用于更新采样器映射）
     */
    public void onTrackAdded(TimelineTrack track) {
        if (track != null && track.getType() == TrackType.AUDIO && track instanceof AudioTrack) {
            samplersDirty = true;
            rebuildSamplers();
        }
    }
    
    /**
     * 通知轨道已删除（用于更新采样器映射）
     */
    public void onTrackRemoved(TimelineTrack track) {
        if (track != null && track.getType() == TrackType.AUDIO) {
            samplersDirty = true;
            rebuildSamplers();
        }
    }
}
