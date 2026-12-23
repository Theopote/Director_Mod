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

    private static volatile java.util.function.BooleanSupplier exportActiveChecker =
            () -> com.director.export.video.VideoExportManager.getInstance().isExporting();

    private final TimelineModel model;
    private long lastSaveTime = System.currentTimeMillis();
    private boolean dirty = false;

    /** 仅供自动化回归测试注入导出状态检测器（传 null 恢复默认 VideoExportManager 检测）。 */
    public static void setExportActiveCheckerForTests(java.util.function.BooleanSupplier checker) {
        exportActiveChecker = checker != null
                ? checker
                : () -> com.director.export.video.VideoExportManager.getInstance().isExporting();
    }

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
        // 工程切换事务或视频导出进行中：暂缓自动保存但不清除 dirty，结束后自动恢复（LC-F03）
        if (com.director.persistence.ProjectLoadTransaction.isTransactionActive()
                || exportActiveChecker.getAsBoolean()) {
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
     * C3-01: 仅当保存期间未产生新的持久化编辑时清除工作区 dirty，防止保存期间的新修改被旧保存结果抹掉。
     */
    public void clearDirtyIfRevisionMatches(long expectedEditRevision) {
        lastSaveTime = System.currentTimeMillis();
        if (model == null || model.getEditRevision() == expectedEditRevision) {
            dirty = false;
        }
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
        if (com.director.persistence.ProjectLoadTransaction.isTransactionActive()
                || exportActiveChecker.getAsBoolean()) {
            return false;
        }
        long revisionBeforeSave = model != null ? model.getEditRevision() : 0L;
        // Failed attempts keep dirty state, but must not retry on every render frame.
        boolean saved = model.save();
        lastSaveTime = System.currentTimeMillis();
        if (saved) {
            if (model == null || model.getEditRevision() == revisionBeforeSave) {
                dirty = false;
            }
            return true;
        }
        return false;
    }
}
