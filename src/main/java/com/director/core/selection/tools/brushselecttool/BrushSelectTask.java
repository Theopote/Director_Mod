package com.director.core.selection.tools.brushselecttool;

import com.director.core.selection.block_filters.BlockFilterPipeline;
import com.director.core.selection.tools.geometry.GeometryShape;
import com.director.core.selection.tools.geometry.GeometryShapeGenerator;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Iterator;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 🧵 BrushSelectTask
 * <p>
 * 基于几何形状的异步分帧刷选任务。
 * 支持球体、圆柱体、金字塔、立方体等多种形状。
 * 按批次遍历形状内的方块并支持取消、错误回调。
 */
public final class BrushSelectTask implements Runnable {

    private static final Logger LOGGER = LoggerFactory.getLogger(BrushSelectTask.class);

    private static final int DEFAULT_STEP_SIZE = 2048;

    private final World world;
    private final BlockFilterPipeline pipeline;
    private final int stepSize;
    private final Iterator<BlockPos> centers;
    private final GeometryShape shape;
    private final double radius;
    private final double height;
    private final boolean hollow;
    private Iterator<BlockPos> candidates = Collections.emptyIterator();
    private final Set<BlockPos> result = new LinkedHashSet<>();
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final Callback callback;


    public interface Callback {
        default void onCompleted(BrushSelectTask task, Set<BlockPos> result) {}

        default void onCancelled(BrushSelectTask task) {}

        default void onError(BrushSelectTask task, Throwable error) {}
    }

    private BrushSelectTask(World world,
                            Set<BlockPos> centers,
                            GeometryShape shape,
                            double radius,
                            double height,
                            boolean hollow,
                            BlockFilterPipeline pipeline,
                            int stepSize,
                            Callback callback) {
        this.world = world;
        this.pipeline = pipeline != null ? pipeline.clone() : null;
        this.stepSize = stepSize > 0 ? stepSize : DEFAULT_STEP_SIZE;
        this.callback = callback != null ? callback : new Callback() {};
        this.centers = List.copyOf(centers).iterator();
        this.shape = shape;
        this.radius = radius;
        this.height = height;
        this.hollow = hollow;
    }

    public static BrushSelectTask start(World world,
                                        Set<BlockPos> centers,
                                        GeometryShape shape,
                                        double radius,
                                        double height,
                                        boolean hollow,
                                        BlockFilterPipeline pipeline,
                                        Callback callback) {
        if (world == null || centers.isEmpty() || radius <= 0.0) {
            return null;
        }
        BrushSelectTask task = new BrushSelectTask(world, centers, shape, radius, height, hollow, pipeline, DEFAULT_STEP_SIZE, callback);
        task.scheduleBatch();
        return task;
    }

    /**
     * 生成几何形状候选方块（供外部调用，用于预览等）
     */
    public static Set<BlockPos> generateGeometryCandidates(BlockPos center, GeometryShape shape, double radius, double height, boolean hollow) {
        com.director.core.selection.tools.geometry.GeometryConfig config = 
            new com.director.core.selection.tools.geometry.GeometryConfig();
        config.setRadius(radius);
        config.setHeight(height);
        config.setHollow(hollow);
        return GeometryShapeGenerator.generate(center, shape, config);
    }

    public void cancel() {
        if (cancelled.compareAndSet(false, true)) {
            LOGGER.debug("[BrushSelectTask] 任务已取消");
        }
    }

    @Override
    public void run() {
        if (cancelled.get()) {
            notifyCancelled();
            return;
        }

        try {
            int processedThisRun = 0;
            boolean exhausted = false;
            while (processedThisRun < stepSize && !cancelled.get()) {
                if (!candidates.hasNext()) {
                    exhausted = !centers.hasNext();
                    break;
                }
                BlockPos pos = candidates.next();
                processedThisRun++;

                BlockState state = world.getBlockState(pos);
                
                // 默认过滤空气方块：所有选择工具都只能选中非空气方块
                if (state.isAir()) {
                    continue;
                }

                if (pipeline == null) {
                    // 如果没有 pipeline，只检查非空气方块即可
                    result.add(pos);
                    if (result.size() >= com.director.core.selection.SelectionLimits.maxBlocks()) {
                        notifyCompleted(Collections.unmodifiableSet(result));
                        return;
                    }
                    continue;
                }

                // 如果有 pipeline，使用过滤器进一步筛选
                if (pipeline.test(world, pos, state)) {
                    result.add(pos);
                    if (result.size() >= com.director.core.selection.SelectionLimits.maxBlocks()) {
                        notifyCompleted(Collections.unmodifiableSet(result));
                        return;
                    }
                }
            }

            if (cancelled.get()) {
                notifyCancelled();
                return;
            }

            if (exhausted) {
                notifyCompleted(Collections.unmodifiableSet(result));
            } else {
                scheduleBatch();
            }
        } catch (RuntimeException t) {
            LOGGER.error("[BrushSelectTask] 任务执行出错", t);
            notifyError(t);
        }
    }

    private void scheduleBatch() {
        ForkJoinPool.commonPool().execute(() -> {
            if (cancelled.get()) return;
            try {
                if (!candidates.hasNext() && centers.hasNext()) {
                    candidates = generateGeometryCandidates(centers.next(), shape, radius, height, hollow).iterator();
                    if (!candidates.hasNext()) {
                        scheduleBatch();
                        return;
                    }
                }
                runOnClientThread(() -> {
                    MinecraftClient client = MinecraftClient.getInstance();
                    if (client != null && client.world == world) run();
                    else notifyCancelled();
                });
            } catch (RuntimeException error) {
                notifyError(error);
            }
        });
    }

    private void notifyCompleted(Set<BlockPos> finalResult) {
        runOnClientThread(() -> {
            try {
                LOGGER.info("[BrushSelectTask] 完成：共选择 {} 个方块", finalResult.size());
                MinecraftClient client = MinecraftClient.getInstance();
                if (!cancelled.get() && client != null && client.world == world) {
                    callback.onCompleted(this, finalResult);
                } else {
                    callback.onCancelled(this);
                }
            } catch (RuntimeException t) {
                LOGGER.error("[BrushSelectTask] onCompleted 回调出错", t);
            }
        });
    }

    private void notifyCancelled() {
        runOnClientThread(() -> {
            try {
                callback.onCancelled(this);
            } catch (RuntimeException t) {
                LOGGER.error("[BrushSelectTask] onCancelled 回调出错", t);
            }
        });
    }

    private void notifyError(Throwable error) {
        runOnClientThread(() -> {
            try {
                callback.onError(this, error);
            } catch (RuntimeException t) {
                LOGGER.error("[BrushSelectTask] onError 回调出错", t);
            }
        });
    }

    private void runOnClientThread(Runnable runnable) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client != null) {
            client.execute(runnable);
        } else {
            runnable.run();
        }
    }
}


