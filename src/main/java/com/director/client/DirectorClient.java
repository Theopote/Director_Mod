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
import com.director.util.WorldIdentifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.lwjgl.glfw.GLFW;

import java.util.UUID;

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

    /**
     * Covers only {@link #registerEventHandlers()} (JOIN + END_CLIENT_TICK handlers).
     * DISCONNECT / CHUNK / CLIENT_STOPPING are registered directly in {@link #onInitializeClient()}.
     */
    private enum EventRegistrationState {
        NONE,
        COMPLETE,
        FAILED
    }

    private static volatile EventRegistrationState eventRegistrationState = EventRegistrationState.NONE;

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
            com.director.season.SeasonRenderCompat.logOnce();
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
            WorldPlaySession.bump();
            // DIR-066-06: Cancel any in-flight video export immediately on world unload so
            // ExportCaptureWait / FFmpeg do not stall until timeout after leaving the world.
            try {
                com.director.export.video.VideoExportManager.getInstance().requestCancel();
                com.director.export.video.ExportCameraChunkStreamer.getInstance().release();
            } catch (Exception e) {
                LOGGER.warn("[Director] Video export cancel on disconnect failed", e);
            }
            try {
                DirectorClientController.getInstance().onClientDisconnect();
            } catch (Exception e) {
                LOGGER.warn("[Director] Director mode disconnect cleanup failed", e);
            }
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
                com.director.core.animation.WholeContainerRenderSections.getInstance().reset(null);
                com.director.timeline.playback.block.TimelineClipBlockController.getInstance().clearAllCachesForSessionReset();
            } catch (Exception e) {
                LOGGER.warn("[Director] Animation cache reset on disconnect failed", e);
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
            WorldPlaySession.bump();
            // DIR-066-06: Cancel in-flight export and release offscreen GPU framebuffers on shutdown.
            try {
                com.director.export.video.VideoExportManager.getInstance().requestCancel();
                com.director.export.video.ExportCameraChunkStreamer.getInstance().release();
            } catch (Exception e) {
                LOGGER.warn("[Director] Video export cancel on stop failed", e);
            }
            try {
                com.director.export.video.VideoRenderPipeline.getInstance().releaseRenderTargets();
            } catch (Exception e) {
                LOGGER.warn("[Director] VideoRenderPipeline release on stop failed", e);
            }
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
     * Registers JOIN + END_CLIENT_TICK handlers once after CLIENT_STARTED.
     * Idempotent: COMPLETE/FAILED never re-register (avoids duplicate Fabric listeners).
     * Partial failure → FAILED permanently for this process (restart required).
     */
    private void registerEventHandlers() {
        if (eventRegistrationState != EventRegistrationState.NONE) {
            return;
        }

        try {
            ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
                DirectorMemoryRequirements.onPlayerJoin(client);
                com.director.actor.model.texture.CustomModelResourceWarmup.scheduleForCurrentWorld();
                try {
                    DirectorClientController.getInstance().onClientJoin();
                } catch (Exception e) {
                    LOGGER.warn("[Director] Client join input recovery failed", e);
                }
            });

            ClientTickEvents.END_CLIENT_TICK.register(client ->
                    com.director.lighting.PointLightRuntime.update(com.director.timeline.playback.TimelinePlaybackSampler.resolveModel()));

            registerKeyBindingHandler();
            registerSeasonSnowManager();
            registerDirectorToolUseHandler();

            eventRegistrationState = EventRegistrationState.COMPLETE;
            LOGGER.info("[Director] Event handlers registered successfully");
        } catch (Exception e) {
            eventRegistrationState = EventRegistrationState.FAILED;
            LOGGER.error("[Director] Event handler registration failed; will not retry (partial listeners may exist)", e);
        }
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
     * Single tool-open path: track use-key history every tick; arm only when eligible.
     */
    private void registerDirectorToolUseHandler() {
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null) {
                useKeyEdge.reset();
                return;
            }
            UseKeyPhysicalState.Sample sample = UseKeyPhysicalState.sample(client);
            if (client.currentScreen != null) {
                useKeyEdge.noteHeldWhileBlocked(sample.state(), sample.bindingToken());
                return;
            }
            boolean arm = !com.director.client.camera.PlayerCameraRecorder.active()
                    && isHoldingDirectorTool(client.player);
            if (useKeyEdge.observe(sample.state(), arm, sample.bindingToken())) {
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
     * Captured at request time so delayed main-thread opens cannot cross
     * worlds / players / play sessions / dimensions / live object identity.
     * {@code worldRef}/{@code playerRef} are short-lived instance checks only —
     * they do not change persisted {@link WorldIdentifier} semantics.
     */
    record EditorOpenRequest(
            String worldId,
            UUID playerId,
            long sessionGeneration,
            String dimensionId,
            Object worldRef,
            Object playerRef) {
        static EditorOpenRequest capture(MinecraftClient client) {
            String worldId = WorldIdentifier.getCurrentWorldId();
            UUID playerId = client.player != null ? client.player.getUuid() : null;
            String dimensionId = client.world != null
                    ? client.world.getRegistryKey().getValue().toString()
                    : null;
            return new EditorOpenRequest(
                    worldId,
                    playerId,
                    WorldPlaySession.currentGeneration(),
                    dimensionId,
                    client.world,
                    client.player);
        }

        boolean matches(MinecraftClient client) {
            UUID currentPlayer = client.player != null ? client.player.getUuid() : null;
            String currentDimension = client.world != null
                    ? client.world.getRegistryKey().getValue().toString()
                    : null;
            return EditorOpenIdentity.matchesFull(
                    worldId,
                    playerId,
                    sessionGeneration,
                    dimensionId,
                    worldRef,
                    playerRef,
                    WorldIdentifier.getCurrentWorldId(),
                    currentPlayer,
                    WorldPlaySession.currentGeneration(),
                    currentDimension,
                    client.world,
                    client.player);
        }
    }

    /**
     * 打开 Director 屏幕。核心门禁：ImGui 服务已创建且 OpenGL 后端已初始化。
     */
    public static void openDirectorScreen() {
        LOGGER.debug("[Director] Attempting to open Director screen");
        DirectorDebugger.recordScreenOpen();

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) {
            LOGGER.warn("[Director] Cannot open screen: MinecraftClient is null");
            return;
        }

        EditorOpenRequest request = EditorOpenRequest.capture(client);
        if (!canFinalizeOpen(client, request)) {
            if (readiness.tryLogOpenBlockedOnce()) {
                LOGGER.warn("[Director] Editor open blocked (imguiServiceCreated={}, imguiBackendReady={}, shortcutsReady={})",
                        readiness.isImguiServiceCreated(),
                        readiness.isImguiBackendReady(),
                        readiness.isShortcutsReady());
            }
            return;
        }

        DirectorMemoryRequirements.adviseIfLowHeap(client);
        if (!LocalWorldBoundary.hasIntegratedServer(client)) {
            LOGGER.debug("[Director] Opening editor without integrated server (remote/UI-only path); writes remain gated elsewhere");
        }

        try {
            if (client.isOnThread()) {
                setScreenSafely(client, request);
            } else {
                LOGGER.debug("[Director] Scheduling screen opening to main thread");
                client.execute(() -> setScreenSafely(client, request));
            }
        } catch (Exception e) {
            LOGGER.error("[Director] Failed to open Director screen", e);
        }
    }

    /**
     * Final gate before setScreen — also re-checked on the main-thread delayed path.
     */
    static boolean canFinalizeOpen(MinecraftClient client, EditorOpenRequest request) {
        if (!readiness.canOpenEditor()) {
            return false;
        }
        ImGuiRenderer imgui = DirectorServices.isInitialized()
                ? DirectorServices.get().imguiOrNull()
                : null;
        if (imgui == null || !imgui.isInitialized()) {
            readiness.markImguiBackendReady(false);
            return false;
        }
        if (!LocalWorldBoundary.canOpenEditorUi(client)) {
            return false;
        }
        if (request != null && !request.matches(client)) {
            return false;
        }
        if (com.director.client.camera.PlayerCameraRecorder.active()) {
            return false;
        }
        if (client.currentScreen != null) {
            return false;
        }
        return true;
    }

    public static void markDirectorScreenClosed() {
        useKeyEdge.markScreenClosed();
    }

    private static void setScreenSafely(MinecraftClient client, EditorOpenRequest request) {
        try {
            if (!client.isOnThread()) {
                LOGGER.error("[Director] setScreenSafely called from non-main thread!");
                return;
            }

            if (!canFinalizeOpen(client, request)) {
                LOGGER.debug("[Director] Final open gate failed (world/player/gate); not setting screen");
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

