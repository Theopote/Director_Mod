package com.director.ui.timeline.state;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.director.config.DirectorConfig;
import com.director.timeline.model.TimelineModel;

/**
 * 时间线自动保存管理器
 */
public final class AutoSaveManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(AutoSaveManager.class);

    private final TimelineModel model;
    private long lastSaveTime = System.currentTimeMillis();
    private boolean dirty = false;

    public AutoSaveManager(TimelineModel model) {
        this.model = model;
    }

    /**
     * 每帧调用，检查是否需要自动保存
     */
    public void tick() {
        if (!dirty || !DirectorConfig.isAutoSaveEnabled()) {
            return;
        }

        long currentTime = System.currentTimeMillis();
        long intervalMillis = DirectorConfig.getAutoSaveIntervalSeconds() * 1000L;
        if (currentTime - lastSaveTime >= intervalMillis && flushNow()) {
            LOGGER.debug("[Timeline] 自动保存时间线数据");
        }
    }

    /**
     * 标记数据已改变
     */
    public void markDirty() {
        dirty = true;
    }

    public boolean isDirty() {
        return dirty;
    }

    public void clearDirty() {
        dirty = false;
        lastSaveTime = System.currentTimeMillis();
    }

    /**
     * 立即落盘（用于关闭界面等需要强制保存的场景）。
     *
     * @return 是否成功写入存档
     */
    public boolean flushNow() {
        if (!dirty) {
            return true;
        }
        // Failed attempts keep dirty state, but must not retry on every render frame.
        boolean saved = model.save();
        lastSaveTime = System.currentTimeMillis();
        if (saved) {
            dirty = false;
            return true;
        }
        return false;
    }
}
