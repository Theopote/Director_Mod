package com.director.core.selection.pipeline;


import java.util.concurrent.*;

/**
 * SelectionBatchProcessor
 * - 在 worker 线程执行重计算
 * - 结果回到主线程（通过 MinecraftClient.execute）
 * 
 * @author Director Team
 * @version 1.0
 */
public final class SelectionBatchProcessor {
    private static final SelectionBatchProcessor INSTANCE = new SelectionBatchProcessor();
    
    public static SelectionBatchProcessor get(){ 
        return INSTANCE; 
    }

    private ExecutorService pool;

    private SelectionBatchProcessor(){}

    /**
     * 按需创建守护线程池，确保在 {@code SERVER_STOPPING -> shutdown()} 之后再次进入世界仍可安全重建（Phase 2.7.4.2-B）。
     */
    synchronized ExecutorService getOrCreatePool() {
        if (pool == null || pool.isShutdown() || pool.isTerminated()) {
            pool = Executors.newFixedThreadPool(
                    Math.max(2, Runtime.getRuntime().availableProcessors() / 2),
                    runnable -> {
                        Thread thread = new Thread(runnable, "SelectionBatchProcessor-Worker");
                        thread.setDaemon(true);
                        return thread;
                    });
        }
        return pool;
    }

    public synchronized void shutdown() {
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
    }

    public synchronized boolean isActive() {
        return pool != null && !pool.isShutdown() && !pool.isTerminated();
    }

    /** 提交异步批处理任务；若线程池已因 SERVER_STOPPING 关闭则自动重建（Phase 2.7.4.2-B-R1）。 */
    public <T> Future<T> submit(Callable<T> task) {
        return getOrCreatePool().submit(task);
    }
}
