package com.director.ui.commands;

import com.director.timeline.model.camera.path.CameraPathType;

/**
 * 时间线命令接口 - 时间线结构与视图管理
 * 
 * <p>职责：管理时间线设置、视图操作、轨道管理等
 * 
 * @author Director Team
 * @version 1.0
 */
public interface TimelineCommands {
    
    /**
     * 打开时间线设置对话框
     */
    void openTimelineSettings();
    
    /**
     * 缩放到全部内容
     */
    void zoomToFit();

    /** 围绕当前视图中心缩放。正值放大，负值缩小。 */
    void zoomBy(float wheel);
    
    /**
     * 滚动到播放头
     */
    void scrollToPlayhead();
    
    /**
     * 添加摄像机轨道
     * @param type 摄像机路径类型（Orbit / Dolly / Crane / Free）
     */
    void addCameraTrack(CameraPathType type);
    
    /**
     * 添加演员轨道（为未来预留）
     */
    void addActorTrack();
    
    /**
     * 添加天气轨道（为未来预留）
     */
    void addWeatherTrack();
    
    /**
     * 添加音频轨道（为未来预留）
     */
    void addAudioTrack();
    
    // ==================== 编辑操作 ====================
    
    /**
     * 撤销最近一次操作
     */
    void undo();
    
    /**
     * 重做上一次撤销的操作
     */
    void redo();
    
    /**
     * 删除选中的项
     */
    void deleteSelected();

    /** 剪切选中的片段 */
    void cutSelected();

    /** 复制选中的片段 */
    void copySelected();

    /** 粘贴片段 */
    void paste();

    /** 取消进行中的时间线交互 */
    void cancelInteraction();

    /** Key selected body parts while the pose tool is active. */
    void keyActorPose();

    /** Seek the selected parts' nearest key occurrence in the current clip. */
    void seekActorKey(boolean forward);

    /** Move the track that owns the current selection. */
    void moveSelectedTrack(boolean up);

    /** Split the selected ordinary clip at the playhead. */
    void splitSelectedClip();

    /** Add a marker at the playhead. */
    void addMarkerAtPlayhead();
}
