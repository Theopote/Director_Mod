package com.director.core.container.commands;

/**
 * 容器命令接口
 * 支持撤销/重做功能
 * 
 * @author Director Team
 * @version 4.0
 */
public interface ContainerCommand {
    enum Result {
        APPLIED,
        NO_CHANGE,
        REJECTED
    }

    /**
     * 执行命令
     */
    void execute();

    default Result executeResult() {
        execute();
        return Result.APPLIED;
    }
    
    /**
     * 撤销命令
     */
    void undo();

    default Result undoResult() {
        undo();
        return Result.APPLIED;
    }
    
    /**
     * 获取命令描述
     */
    String getDescription();
}

