package com.director.mixin;

import com.director.client.camera.CameraRenderOverride;
import com.director.core.DirectorServices;
import com.director.core.selection.SelectionInputHandler;
import com.director.export.video.VideoExportManager;
import com.director.ui.DirectorScreen;
import com.director.ui.imgui.ImGuiRenderer;
import com.director.ui.tools.ToolRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.Mouse;
import net.minecraft.client.input.MouseInput;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 🖱️ MouseMixin v2.0 (Director 专用输入系统)
 * ======================================================
 * ✅ 改进点：
 * - 精确 ImGui 区域 Hover 判断（GLFW 像素坐标）
 * - 线程安全的 SelectionInputHandler 拖拽逻辑
 * - 视角拖拽灵敏度自动匹配鼠标灵敏度
 * - 在 UI 外自动恢复光标锁定
 * - 减少多余日志，优化逻辑层次
 */
@Mixin(Mouse.class)
public abstract class MouseMixin {

    @Unique
    private static final Logger LOGGER = LoggerFactory.getLogger("Director-MouseMixin");

    @Shadow @Final private MinecraftClient client;
    @Shadow private double cursorDeltaX;
    @Shadow private double cursorDeltaY;

    @Unique
    private boolean director$isDragging = false;

    @Unique
    private SelectionInputHandler selectionInputHandler;

    @Unique
    private double lastX, lastY;

    /**
     * 🔍 判断鼠标是否在 Director ImGui 区域内
     */
    @Unique
    private boolean isHoveringDirectorUI(DirectorScreen screen) {
        if (client == null || client.getWindow() == null) return false;
        double[] x = new double[1];
        double[] y = new double[1];
        GLFW.glfwGetCursorPos(client.getWindow().getHandle(), x, y);
        return screen.isMouseOverDirectorGui(x[0], y[0]);
    }

    /**
     * 🎯 光标移动事件：控制中键拖动视角
     * 在 @At("TAIL") 阶段调用，确保 cursorDelta 已更新。
     */
    @Inject(method = "onCursorPos", at = @At("TAIL"))
    private void onCursorPos(long window, double x, double y, CallbackInfo ci) {
        if (!(client.currentScreen instanceof DirectorScreen screen)) return;

        // 🎥 导出期间：锁定镜头控制（不允许鼠标移动把 owner 切回玩家，也不允许中键拖拽改视角）
        if (VideoExportManager.getInstance().isExporting()) {
            lastX = x;
            lastY = y;
            return;
        }

        boolean hover = isHoveringDirectorUI(screen);

        // 更新位移记录
        double dx = x - lastX;
        double dy = y - lastY;
        lastX = x;
        lastY = y;

        // ⭐ 检测玩家鼠标输入：如果不在播放/scrubbing，立即切回玩家控制
        if (!hover && client.player != null) {
            CameraRenderOverride cameraState = CameraRenderOverride.get();

            boolean hasMouseMovement = Math.abs(dx) > 0.001 || Math.abs(dy) > 0.001;

            if (hasMouseMovement && cameraState.isTimelineOwner()) {
                if (!cameraState.isTimelineActive()) {
                    CameraRenderOverride.releaseToPlayerOnUserInput();
                    LOGGER.debug("[MouseMixin] 检测到玩家鼠标输入，自动切换回玩家控制");
                }
            }
            
            // 中键拖拽时移动视角（仅在玩家控制时）
            if (director$isDragging && cameraState.isPlayerOwner()) {
                double baseSensitivity = client.options.getMouseSensitivity().getValue();
                double scale = baseSensitivity * 2.0; // ✅ 动态灵敏度系数
                client.player.changeLookDirection(dx * scale, dy * scale);
            }
        }
    }

    /**
     * 🖱️ 鼠标按键事件
     * - 中键控制视角拖拽模式
     * - 左键触发选择逻辑
     */
    @Inject(method = "onMouseButton", at = @At("HEAD"), cancellable = true)
    private void onMouseButton(long window, MouseInput input, int action, CallbackInfo ci) {
        int button = input.button();
        int mods = input.modifiers();
        if (selectionInputHandler == null) {
            selectionInputHandler = new SelectionInputHandler();
        }

        if (client.currentScreen instanceof DirectorScreen) {
            feedImGuiMouseButton(window, button, action, mods);
        }

        // 🎥 中键：切换视角拖拽模式
        if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
            director$isDragging = (action == GLFW.GLFW_PRESS);
            return;
        }

        // 仅在 Director 打开时拦截
        if (client.currentScreen instanceof DirectorScreen screen) {
            boolean hover = isHoveringDirectorUI(screen);

            // 🎥 导出期间：允许 UI 点击（hover==true），禁止 UI 外对场景/选择的点击
            if (VideoExportManager.getInstance().isExporting() && !hover) {
                ci.cancel();
                return;
            }

            if (hover) {
                // 🧱 在 ImGui 面板上点击：拦截事件
                ci.cancel();
                return;
            }
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && com.director.client.gizmo.VoxelGizmo.capturingMouse()) {
                ci.cancel();
                return;
            }
            if (com.director.ui.lighting.PointLightController.get().isActive()) {
                ci.cancel();
                return;
            }
            if (ToolRegistry.get().hasNonSelectionActiveTool()) {
                return;
            }


            // 🧭 不在 UI 上：交给方块选择逻辑处理
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                boolean shift = (mods & GLFW.GLFW_MOD_SHIFT) != 0;
                synchronized (selectionInputHandler) {
                    if (action == GLFW.GLFW_PRESS) {
                        LOGGER.debug("[Director] 左键按下（shift={}）", shift);
                        selectionInputHandler.handleMouseDragStart(true);
                    } else if (action == GLFW.GLFW_RELEASE) {
                        // ✅ Gizmo 拖拽优先：如果正在拖拽 Gizmo 手柄，则不触发 click/框选 dragEnd
                        try {
                            if (com.director.client.gizmo.GizmoManager.get().isDraggingHandle()) {
                                LOGGER.debug("[Director] 左键释放：Gizmo 拖拽中，跳过 click/dragEnd");
                                return;
                            }
                        } catch (Exception ignored) {
                        }

                        // ✅ 如果 BoxSelectTool 正在拖拽面中心小方块：不触发 click/框选拖拽结束
                        // 面手柄拖拽的结束由 BoxSelectTool.tick() 轮询鼠标释放并调用 faceHandleManager.endDrag() 完成。
                        try {
                            var sm = DirectorServices.get().selection();
                            if (sm != null && sm.getCurrentTool() instanceof com.director.core.selection.tools.boxselecttool.BoxSelectTool boxTool) {
                                if (boxTool.isDraggingFaceHandle()) {
                                    LOGGER.debug("[Director] 左键释放：面手柄拖拽中，跳过 click/dragEnd");
                                    return;
                                }
                            }
                        } catch (Exception ignored) {
                        }

                        LOGGER.debug("[Director] 左键释放，拖拽状态={}", selectionInputHandler.isDragging());
                        // 先检查是否在拖拽，如果在拖拽则先结束拖拽，否则处理点击
                        if (selectionInputHandler.isDragging()) {
                            selectionInputHandler.handleMouseDragEnd(true);
                        } else {
                            // 如果不在拖拽，先处理点击，然后清理拖拽状态（如果有）
                            selectionInputHandler.handleMouseClick(true, shift);
                            // 清理拖拽状态（如果 dragStart 被设置但没有真正拖拽）
                            if (selectionInputHandler.getDragStart() != null) {
                                selectionInputHandler.handleMouseDragEnd(true);
                            }
                        }
                    }
                }
            } else if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                // 右键点击处理（用于两点式建盒）
                synchronized (selectionInputHandler) {
                    if (action == GLFW.GLFW_PRESS) {
                        LOGGER.debug("[Director] 右键按下");
                        // 右键点击事件在按下时立即处理
                        selectionInputHandler.handleMouseRightClick();
                    }
                }
            }
        }
    }

    /**
     * 🌀 鼠标滚轮事件：在 UI 区域内拦截
     */
    @Inject(method = "onMouseScroll", at = @At("HEAD"), cancellable = true)
    private void onMouseScroll(long window, double horizontal, double vertical, CallbackInfo ci) {
        if (client.currentScreen instanceof DirectorScreen screen) {
            feedImGuiScroll(window, horizontal, vertical);
            if (isHoveringDirectorUI(screen)) {
                ci.cancel();
            }
        }
    }

    @Unique
    private void feedImGuiMouseButton(long window, int button, int action, int mods) {
        try {
            ImGuiRenderer imgui = DirectorServices.get().imgui();
            if (imgui != null && imgui.isInitialized()) {
                imgui.feedMouseButtonEvent(window, button, action, mods);
            }
        } catch (Exception e) {
            LOGGER.debug("[MouseMixin] 无法转发鼠标按键到 ImGui: {}", e.getMessage());
        }
    }

    @Unique
    private void feedImGuiScroll(long window, double horizontal, double vertical) {
        try {
            ImGuiRenderer imgui = DirectorServices.get().imgui();
            if (imgui != null && imgui.isInitialized()) {
                imgui.feedScrollEvent(window, horizontal, vertical);
            }
        } catch (Exception e) {
            LOGGER.debug("[MouseMixin] 无法转发滚轮到 ImGui: {}", e.getMessage());
        }
    }

    /**
     * 🔒 防止 UI 区域中光标被锁定
     * 在 UI 外自动恢复锁定状态
     */
    @Inject(method = "lockCursor", at = @At("HEAD"), cancellable = true)
    private void onLockCursor(CallbackInfo ci) {
        if (client.currentScreen instanceof DirectorScreen screen) {
            boolean hover = isHoveringDirectorUI(screen);
            if (hover) {
                ci.cancel();
            }
        }
    }

    /**
     * ⏱️ 每帧更新拖拽逻辑（线程安全）
     */
    @Inject(method = "tick", at = @At("HEAD"))
    private void onTick(CallbackInfo ci) {
        if (client == null || !(client.currentScreen instanceof DirectorScreen)) {
            return;
        }
        // ✅ 保证只要 DirectorScreen 打开，就会初始化 SelectionInputHandler（hover/面手柄箭头依赖 tick 实时更新）
        if (selectionInputHandler == null) {
            selectionInputHandler = new SelectionInputHandler();
        }

        if (selectionInputHandler == null) return;
        if (com.director.ui.lighting.PointLightController.get().isActive()) return;
        if (ToolRegistry.get().hasNonSelectionActiveTool()) {
            return;
        }


        synchronized (selectionInputHandler) {
            selectionInputHandler.tick();
            // 检查 dragStart 而不是 isDragging，因为 isDragging 是在 handleMouseDragUpdate 中设置的
            // 这样可以检测到拖拽开始（鼠标移动到不同方块时）
            if (selectionInputHandler.getDragStart() != null) {
                selectionInputHandler.handleMouseDragUpdate();
            }
        }
    }
}
