package com.director.mixin;

import com.director.client.camera.CameraRenderOverride;
import com.director.core.DirectorServices;
import com.director.core.selection.SelectionInputHandler;
import com.director.export.video.VideoExportManager;
import com.director.ui.DirectorScreen;
import com.director.ui.imgui.ImGuiRenderer;
import com.director.ui.input.DirectorMouseRouting;
import com.director.ui.lighting.PointLightController;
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
 * Director mouse entry: feed ImGui, assign press ownership, dispatch scene tools.
 * <p>
 * When Director is closed, this mixin does not cancel — use-key open remains in
 * {@link com.director.client.DirectorClient}. When open, one physical press has one owner
 * until release (UI / selection / lights / non-selection tools / gizmo).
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
    private final DirectorMouseRouting director$routing = new DirectorMouseRouting();

    @Unique
    private double lastX, lastY;

    @Unique
    private boolean isHoveringDirectorUI(DirectorScreen screen) {
        if (client == null || client.getWindow() == null) return false;
        double[] x = new double[1];
        double[] y = new double[1];
        GLFW.glfwGetCursorPos(client.getWindow().getHandle(), x, y);
        return screen.isMouseOverDirectorGui(x[0], y[0]);
    }

    @Inject(method = "onCursorPos", at = @At("TAIL"))
    private void onCursorPos(long window, double x, double y, CallbackInfo ci) {
        if (!(client.currentScreen instanceof DirectorScreen screen)) return;

        if (VideoExportManager.getInstance().isExporting()) {
            lastX = x;
            lastY = y;
            return;
        }

        if (!client.isWindowFocused()) {
            lastX = x;
            lastY = y;
            if (director$isDragging) {
                director$isDragging = false;
            }
            return;
        }

        boolean hover = isHoveringDirectorUI(screen);
        double dx = x - lastX;
        double dy = y - lastY;
        lastX = x;
        lastY = y;

        if (!hover && client.player != null) {
            CameraRenderOverride cameraState = CameraRenderOverride.get();
            boolean hasMouseMovement = Math.abs(dx) > 0.001 || Math.abs(dy) > 0.001;
            // 仅在玩家主动中键拖动旋转视角时才释放静态预览；单纯把鼠标光标移入世界视口不触发释放，
            // 避免暂停画面因无意切回玩家视角而出现 FOV/Roll/朝向跳动。
            if (director$isDragging && hasMouseMovement && cameraState.isTimelineOwner()) {
                if (!cameraState.isTimelineActive()) {
                    CameraRenderOverride.releaseToPlayerOnUserInput();
                    LOGGER.debug("[MouseMixin] 检测到玩家中键拖动视角，自动切换回玩家控制");
                }
            }
            if (director$isDragging && cameraState.isPlayerOwner()) {
                double baseSensitivity = client.options.getMouseSensitivity().getValue();
                double scale = baseSensitivity * 2.0;
                client.player.changeLookDirection(dx * scale, dy * scale);
            }
        }
    }

    @Inject(method = "onMouseButton", at = @At("HEAD"), cancellable = true)
    private void onMouseButton(long window, MouseInput input, int action, CallbackInfo ci) {
        int button = input.button();
        int mods = input.modifiers();
        if (selectionInputHandler == null) {
            selectionInputHandler = new SelectionInputHandler();
        }

        boolean directorOpen = client.currentScreen instanceof DirectorScreen;
        if (directorOpen) {
            feedImGuiMouseButton(window, button, action, mods);
        }

        if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
            director$isDragging = (action == GLFW.GLFW_PRESS);
            if (!directorOpen) {
                return;
            }
            // Middle-drag camera while Director is open: do not cancel vanilla cursor tracking.
            return;
        }

        if (!directorOpen) {
            // Director closed: do not intercept. Tool-item open uses UseKey edge tracker.
            director$routing.clearAll();
            return;
        }

        DirectorScreen screen = (DirectorScreen) client.currentScreen;
        // DIR-036-02: init-failure / blank screen must keep vanilla widget clicks (返回游戏).
        if (screen.isInitializationFailed()) {
            director$routing.clearAll();
            return;
        }
        boolean overUi = isHoveringDirectorUI(screen);
        boolean exporting = VideoExportManager.getInstance().isExporting();

        if (action == GLFW.GLFW_PRESS) {
            DirectorMouseRouting.Owner owner = DirectorMouseRouting.resolvePressOwner(
                    exporting,
                    overUi,
                    button == GLFW.GLFW_MOUSE_BUTTON_LEFT,
                    com.director.client.gizmo.VoxelGizmo.capturingMouse()
                            || com.director.client.gizmo.ParticleEmitterGizmo.capturingMouse(),
                    PointLightController.get().isActive(),
                    ToolRegistry.get().hasNonSelectionActiveTool());
            director$routing.begin(button, owner);
            dispatchPress(button, mods, owner);
            if (owner != DirectorMouseRouting.Owner.NONE) {
                ci.cancel();
            }
            return;
        }

        if (action == GLFW.GLFW_RELEASE) {
            DirectorMouseRouting.Owner owner = director$routing.end(button);
            dispatchRelease(button, mods, owner);
            // Keep press/release ownership: cancel vanilla whenever Director owned the press.
            if (owner != DirectorMouseRouting.Owner.NONE) {
                ci.cancel();
            }
        }
    }

    @Unique
    private void dispatchPress(int button, int mods, DirectorMouseRouting.Owner owner) {
        switch (owner) {
            case POINT_LIGHT -> {
                if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                    PointLightController.get().onSceneRightPress();
                }
            }
            case SELECTION -> {
                if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                    synchronized (selectionInputHandler) {
                        LOGGER.debug("[Director] 左键按下（shift={}）",
                                (mods & GLFW.GLFW_MOD_SHIFT) != 0);
                        selectionInputHandler.handleMouseDragStart(true);
                    }
                } else if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                    synchronized (selectionInputHandler) {
                        LOGGER.debug("[Director] 右键按下");
                        selectionInputHandler.handleMouseRightClick();
                    }
                }
            }
            // UI: already fed to ImGui. EXPORT_BLOCK / GIZMO / NON_SELECTION_TOOL:
            // cancel vanilla and leave scene delivery to the owning tool's poll/controller.
            default -> {
            }
        }
    }

    @Unique
    private void dispatchRelease(int button, int mods, DirectorMouseRouting.Owner owner) {
        if (owner != DirectorMouseRouting.Owner.SELECTION) {
            return;
        }
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return;
        }
        synchronized (selectionInputHandler) {
            try {
                if (com.director.client.gizmo.GizmoManager.get().isDraggingHandle()) {
                    LOGGER.debug("[Director] 左键释放：Gizmo 拖拽中，跳过 click/dragEnd");
                    return;
                }
            } catch (RuntimeException ignored) {
            }
            try {
                var sm = DirectorServices.get().selection();
                if (sm != null && sm.getCurrentTool() instanceof com.director.core.selection.tools.boxselecttool.BoxSelectTool boxTool) {
                    if (boxTool.isDraggingFaceHandle()) {
                        LOGGER.debug("[Director] 左键释放：面手柄拖拽中，跳过 click/dragEnd");
                        return;
                    }
                }
            } catch (RuntimeException ignored) {
            }

            LOGGER.debug("[Director] 左键释放，拖拽状态={}", selectionInputHandler.isDragging());
            boolean shift = (mods & GLFW.GLFW_MOD_SHIFT) != 0;
            if (selectionInputHandler.isDragging()) {
                selectionInputHandler.handleMouseDragEnd(true);
            } else {
                selectionInputHandler.handleMouseClick(true, shift);
                if (selectionInputHandler.getDragStart() != null) {
                    selectionInputHandler.handleMouseDragEnd(true);
                }
            }
        }
    }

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

    @Inject(method = "lockCursor", at = @At("HEAD"), cancellable = true)
    private void onLockCursor(CallbackInfo ci) {
        if (client.currentScreen instanceof DirectorScreen screen) {
            if (isHoveringDirectorUI(screen)) {
                ci.cancel();
            }
        }
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void onTick(CallbackInfo ci) {
        if (client == null || !(client.currentScreen instanceof DirectorScreen)) {
            director$routing.clearAll();
            return;
        }
        if (selectionInputHandler == null) {
            selectionInputHandler = new SelectionInputHandler();
        }
        // Only selection drag updates belong here; other tools own their own ticks.
        if (PointLightController.get().isActive()) {
            return;
        }
        if (ToolRegistry.get().hasNonSelectionActiveTool()) {
            return;
        }

        synchronized (selectionInputHandler) {
            selectionInputHandler.tick();
            if (selectionInputHandler.getDragStart() != null) {
                selectionInputHandler.handleMouseDragUpdate();
            }
        }
    }
}
