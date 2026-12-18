package com.director.client;

import com.director.core.DirectorServices;
import com.director.ui.imgui.ImGuiRenderer;

import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.MinecraftClient;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.item.Item;
import com.director.registry.ModItems;
import com.director.client.debug.DirectorDebugger;
import com.director.client.renderer.pipeline.DirectorRendererRegistry;
import com.director.client.input.DirectorKeyCategories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.lwjgl.glfw.GLFW;

/**
 * Director 客户端入口：初始化 ImGui、快捷键与打开编辑器的输入路径。
 */
public class DirectorClient implements ClientModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger(DirectorClient.class);

    private static KeyBinding directorKeyBinding;
    private static KeyBinding recordCameraKey;

    public static String recordingKeyLabel() {
        return recordCameraKey == null || recordCameraKey.isUnbound() ? "" : recordCameraKey.getBoundKeyLocalizedText().getString();
    }

    private static KeyBinding finishCameraKey;
    private static KeyBinding returnCameraKey;

    public static boolean recordingShortcut(net.minecraft.client.input.KeyInput input) {
        return recordCameraKey != null && finishCameraKey != null &&
                (recordCameraKey.matchesKey(input) || finishCameraKey.matchesKey(input) || returnCameraKey.matchesKey(input));
    }

    private static final ClientEditorReadiness readiness = new ClientEditorReadiness();
    private static final UseKeyEdgeTracker useKeyEdge = new UseKeyEdgeTracker();
    private static volatile boolean eventsRegistered = false;

    @Override
    public void onInitializeClient() {
        LOGGER.info("[Director] DirectorClient.onInitializeClient() called");

        registerKeyBindings();
        initializeRendererRegistry();
        initializeContainerIntakeSystem();

        try {
            DirectorServices.initializeClient();
            readiness.markImguiServiceCreated(DirectorServices.get().imguiOrNull() != null);
            if (!readiness.isImguiServiceCreated()) {
                LOGGER.error("[Director] ImGui service was not created during initializeClient()");
            }
        } catch (Exception e) {
            readiness.markImguiServiceCreated(false);
            LOGGER.error("[Director] 初始化客户端 ImGui 服务失败", e);
        }

        try {
            com.director.ui.input.ShortcutInitializer.initialize();
            readiness.markShortcutsReady(true);
        } catch (Exception e) {
            readiness.markShortcutsReady(false);
            LOGGER.error("[Director] 快捷键初始化失败（编辑器可在 ImGui 就绪后打开，但快捷键不可用）", e);
        }

        if (readiness.isImguiServiceCreated() && readiness.isShortcutsReady()) {
            LOGGER.info("[Director] 客户端服务与 ShortcutDispatcher 快捷键已初始化");
        } else if (readiness.isImguiServiceCreated()) {
            LOGGER.warn("[Director] 客户端 ImGui 服务已创建，但快捷键未就绪");
        }

        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            DirectorMemoryRequirements.onClientStarted(client);
            LOGGER.info("[Director] Minecraft client started, proceeding with ImGui initialization.");
            try {
                ImGuiRenderer imgui = DirectorServices.isInitialized()
                        ? DirectorServices.get().imguiOrNull()
                        : null;
                if (imgui == null) {
                    readiness.markImguiBackendReady(false);
                    LOGGER.error("[Director] ImGui service missing; cannot initialize OpenGL backend.");
                } else {
                    imgui.init();
                    boolean backendOk = imgui.isInitialized();
                    readiness.markImguiBackendReady(backendOk);
                    if (backendOk) {
                        readiness.resetOpenBlockedLog();
                        LOGGER.info("[Director] ImGui renderer initialized successfully.");
                    } else {
                        LOGGER.error("[Director] ImGui renderer failed to initialize after client start.");
                    }
                }
            } catch (Exception e) {
                readiness.markImguiBackendReady(false);
                LOGGER.error("[Director] A critical error occurred during ImGui initialization.", e);
            }

            registerEventHandlers();
        });

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            useKeyEdge.reset();
            try {
                com.director.client.camera.PlayerCameraRecorder.disconnect(client);
            } catch (Exception e) {
                LOGGER.warn("[Director] Camera recorder disconnect failed", e);
            }
            try {
                if (DirectorServices.isInitialized()) {
                    DirectorServices.get().selection().deactivateCurrentTool(client.world);
                }
            } catch (Exception e) {
                LOGGER.warn("[Director] Selection cleanup on disconnect failed", e);
            }
            try {
                com.director.core.container.visibility.ClientSectionInvalidation.getInstance().reset(null);
            } catch (Exception e) {
                LOGGER.warn("[Director] Section invalidation reset failed", e);
            }
            try {
                com.director.actor.runtime.ActorRuntimeController.getInstance().clearWorldPreviews();
            } catch (Exception e) {
                LOGGER.warn("[Director] Actor preview clear on disconnect failed", e);
            }
            client.execute(() -> {
                try {
                    com.director.season.SeasonWorldEffects.clear();
                } catch (Exception e) {
                    LOGGER.warn("[Director] Season clear on disconnect failed", e);
                }
            });
        });

        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents.CHUNK_LOAD.register(DirectorClient::invalidateContainerChunk);
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents.CHUNK_UNLOAD.register(DirectorClient::invalidateContainerChunk);

        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            useKeyEdge.reset();
            try {
                com.director.client.camera.CameraDepthOfField.close();
            } catch (Exception e) {
                LOGGER.warn("[Director] CameraDepthOfField close failed", e);
            }
            try {
                com.director.core.animation.StaticSectionMeshRenderer.release();
            } catch (Exception e) {
                LOGGER.warn("[Director] StaticSectionMeshRenderer release failed", e);
            }
            try {
                com.director.actor.runtime.ActorRuntimeController.getInstance().clearWorldPreviews();
            } catch (Exception e) {
                LOGGER.warn("[Director] Actor preview clear on stop failed", e);
            }
        });
    }

    /**
     * 注册打开 Director 的 Minecraft 按键（仅在未打开 Director 界面时生效）。
     * Director 内的编辑快捷键由 {@link com.director.ui.input.ShortcutDispatcher} 经 GLFW 事件分发，
     */
    private void registerKeyBindings() {
        returnCameraKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.director.return_camera", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F10, DirectorKeyCategories.GENERAL));
        finishCameraKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.director.finish_camera", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F9, DirectorKeyCategories.GENERAL));
        recordCameraKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.director.record_camera", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F8, DirectorKeyCategories.GENERAL));
        directorKeyBinding = KeyBindingHelper.registerKeyBinding(new KeyBinding(
            "key.director.open_ui",
            InputUtil.Type.KEYSYM,
            GLFW.GLFW_KEY_C,
            DirectorKeyCategories.GENERAL
        ));
        LOGGER.info("[Director] 已注册打开 Director 快捷键（默认 C）");
    }

    private static void invalidateContainerChunk(net.minecraft.client.world.ClientWorld world,
            net.minecraft.world.chunk.WorldChunk chunk) {
        if (chunk == null) return;
        com.director.core.container.visibility.ClientSectionInvalidation.getInstance().invalidateChunkAndNeighbors(
                world, chunk.getPos().x, chunk.getPos().z, world.getBottomY() >> 4,
                (world.getBottomY() + world.getHeight()) >> 4);
    }

    /**
     * 注册事件处理器（在客户端完全启动后调用，幂等）。
     */
    private void registerEventHandlers() {
        if (eventsRegistered) {
            return;
        }
        eventsRegistered = true;

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            DirectorMemoryRequirements.onPlayerJoin(client);
            com.director.actor.model.texture.CustomModelResourceWarmup.scheduleForCurrentWorld();
        });

        ClientTickEvents.END_CLIENT_TICK.register(client ->
                com.director.lighting.PointLightRuntime.update(com.director.timeline.playback.TimelinePlaybackSampler.resolveModel()));

        registerKeyBindingHandler();
        registerSeasonSnowManager();
        registerDirectorToolUseHandler();

        LOGGER.info("[Director] Event handlers registered successfully");
    }

    private void initializeRendererRegistry() {
        try {
            DirectorRendererRegistry registry = DirectorRendererRegistry.get();
            if (!registry.isInitialized()) {
                registry.initialize();
                LOGGER.info("[Director] Renderer registry initialized at client startup");
            } else {
                LOGGER.debug("[Director] Renderer registry already initialized, skipping client startup init.");
            }
        } catch (Exception e) {
            LOGGER.error("[Director] 初始化渲染注册表失败", e);
        }
    }

    private void initializeContainerIntakeSystem() {
        try {
            com.director.core.container.ContainerIntakeSubscriber.initialize();
            LOGGER.info("[Director] 容器实时接收系统已初始化");
        } catch (Exception e) {
            LOGGER.error("[Director] 初始化容器实时接收系统失败", e);
        }
    }

    private void registerKeyBindingHandler() {
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            com.director.ui.DirectorScreen.tickPendingRestore(client);
            com.director.client.camera.PlayerCameraRecorder.tick(client, recordCameraKey, finishCameraKey, returnCameraKey);
            com.director.actor.runtime.ActorRuntimeController.getInstance().tickWorld();
            com.director.core.animation.WholeContainerImpactRingPlayer.tick(client);

            if (client.player != null && client.currentScreen == null) {
                if (directorKeyBinding.wasPressed() && !com.director.client.camera.PlayerCameraRecorder.active()) {
                    openDirectorScreen();
                    LOGGER.debug("[Director] Director UI opened via key binding");
                }
            }
        });
    }

    private void registerSeasonSnowManager() {
        ClientTickEvents.END_CLIENT_TICK.register(client ->
                com.director.timeline.playback.season.TimelineSeasonController.getInstance().flushRerender(false));
    }

    /**
     * Single tool-open path: rising edge of use key while holding the Director tool.
     */
    private void registerDirectorToolUseHandler() {
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null) {
                useKeyEdge.reset();
                return;
            }
            if (client.currentScreen != null) {
                // Preserve suppress-until-release from markDirectorScreenClosed().
                useKeyEdge.noteHeldWhileBlocked(client.options.useKey.isPressed());
                return;
            }
            if (com.director.client.camera.PlayerCameraRecorder.active()) {
                useKeyEdge.reset();
                return;
            }
            if (!isHoldingDirectorTool(client.player)) {
                useKeyEdge.reset();
                return;
            }
            boolean pressed = client.options.useKey.isPressed();
            if (useKeyEdge.consumeRisingEdge(pressed)) {
                openDirectorScreen();
                LOGGER.info("[Director] Director工具右键点击，打开窗口");
            }
        });
    }

    private static boolean isHoldingDirectorTool(ClientPlayerEntity player) {
        Item tool = ModItems.DIRECTOR_TOOL;
        if (tool == null || player == null) {
            return false;
        }
        return player.getMainHandStack().getItem() == tool
                || player.getOffHandStack().getItem() == tool;
    }

    /**
     * 打开 Director 屏幕。核心门禁：ImGui 服务已创建且 OpenGL 后端已初始化。
     */
    public static void openDirectorScreen() {
        LOGGER.debug("[Director] Attempting to open Director screen");
        DirectorDebugger.recordScreenOpen();

        if (!readiness.canOpenEditor()) {
            if (readiness.tryLogOpenBlockedOnce()) {
                LOGGER.warn("[Director] Editor not ready (imguiServiceCreated={}, imguiBackendReady={}, shortcutsReady={})",
                        readiness.isImguiServiceCreated(),
                        readiness.isImguiBackendReady(),
                        readiness.isShortcutsReady());
            }
            return;
        }

        ImGuiRenderer imgui = DirectorServices.isInitialized()
                ? DirectorServices.get().imguiOrNull()
                : null;
        if (imgui == null || !imgui.isInitialized()) {
            readiness.markImguiBackendReady(false);
            if (readiness.tryLogOpenBlockedOnce()) {
                LOGGER.warn("[Director] ImGui not initialized, cannot open screen");
            }
            return;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) {
            LOGGER.warn("[Director] Cannot open screen: MinecraftClient is null");
            return;
        }
        DirectorMemoryRequirements.adviseIfLowHeap(client);

        try {
            if (isDirectorScreenAlreadyOpen(client)) {
                LOGGER.debug("[Director] Director screen is already open, skipping");
                return;
            }

            if (client.isOnThread()) {
                setScreenSafely(client);
            } else {
                LOGGER.debug("[Director] Scheduling screen opening to main thread");
                client.execute(() -> setScreenSafely(client));
            }

        } catch (Exception e) {
            LOGGER.error("[Director] Failed to open Director screen", e);
        }
    }

    /**
     * 关闭 Director 界面后调用：若右键仍按住，需松开再按才会再次打开。
     */
    public static void markDirectorScreenClosed() {
        useKeyEdge.markScreenClosed();
    }

    private static boolean isDirectorScreenAlreadyOpen(MinecraftClient client) {
        try {
            return client.currentScreen instanceof com.director.ui.DirectorScreen;
        } catch (Exception e) {
            LOGGER.debug("[Director] Error checking current screen: {}", e.getMessage());
            return false;
        }
    }

    private static void setScreenSafely(MinecraftClient client) {
        try {
            if (!client.isOnThread()) {
                LOGGER.error("[Director] setScreenSafely called from non-main thread!");
                return;
            }

            if (!readiness.canOpenEditor()) {
                return;
            }
            ImGuiRenderer imgui = DirectorServices.isInitialized()
                    ? DirectorServices.get().imguiOrNull()
                    : null;
            if (imgui == null || !imgui.isInitialized()) {
                return;
            }

            if (client.player == null) {
                LOGGER.debug("[Director] No player when opening screen, aborting");
                return;
            }

            if (isDirectorScreenAlreadyOpen(client)) {
                LOGGER.debug("[Director] Screen already open during execution, aborting");
                return;
            }

            client.setScreen(new com.director.ui.DirectorScreen());
            readiness.resetOpenBlockedLog();
            LOGGER.debug("[Director] Director screen opened successfully");

        } catch (Exception e) {
            LOGGER.error("[Director] Error setting Director screen", e);
        }
    }
}
