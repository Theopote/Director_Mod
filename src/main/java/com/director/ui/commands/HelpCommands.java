package com.director.ui.commands;

/**
 * 帮助命令接口 - 辅助功能
 * 
 * <p>职责：管理帮助文档、教程、反馈等
 * 
 * @author Director Team
 * @version 1.0
 */
public interface HelpCommands {
    
    /**
     * 显示快捷键帮助
     */
    void showShortcutHelp();
    
    /**
     * 打开用户手册
     */
    void openUserManual();
    
    /**
     * 打开视频教程
     */
    void openVideoTutorial();
    
    /**
     * 报告 Bug
     */
    void reportBug();
    
    /**
     * 显示关于对话框
     */
    void showAboutDialog();

    /**
     * 切换性能诊断浮动窗口（默认关闭，关闭后零额外开销）
     */
    default void togglePerformanceDiagnostics() {}

    default boolean isPerformanceDiagnosticsOpen() {
        return false;
    }
}
