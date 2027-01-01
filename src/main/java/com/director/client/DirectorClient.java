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
    /** LC-F07: 记录最近观测到的客户端维度，仅在真实切换维度时主动失效定位请求与高亮。 */
    private static volatile net.minecraft.registry.RegistryKey<net.minecraft.world.World> lastObservedDimension = null;
    /** LC-F06 / B-R1-05: 仅在成功同步后记录世界存档目录，避免初始化失败后不再重试或持续卡顿。 */
    private static volatile java.nio.file.Path lastSyncedWorldSavePath = null;
    /** B-R1-05: 不可恢复的损坏/事务锁定世界路径（进入明确锁定态，不再每 tick 重试）。 */
    private static volatile java.nio.file.Path lockedSyncWorldSavePath = null;
    /** B-R1-05: 可重试异常的退避时间戳，避免持续 tick 卡顿。 */
    private static volatile long syncRetryAfterMs = 0L;
    private static final long SYNC_RETRY_BACKOFF_MS = 2_000L;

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
        net.fabricmc.fabric.api.resource.ResourceManagerHelper.get(net.minecraft.resource.ResourceType.CLIENT_RESOURCES)
                .registerReloadListener(new net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener() {
                    @Override
                    public net.minecraft.util.Identifier getFabricId() {
                        return net.minecraft.util.Identifier.of("director", "sound_search_index");
                    }

                    @Override
                    public void reload(net.minecraft.resource.ResourceManager manager) {
                        com.director.actor.prop.SoundResourceSearchIndex.getInstance().invalidate();
                        com.director.client.renderer.VoxelRenderer.invalidateResources();
                    }
                });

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
            cleanupSessionOnDisconnect();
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
                try {
                    com.director.client.camera.CameraDepthOfField.close();
                } catch (Exception e) {
                    LOGGER.warn("[Director] CameraDepthOfField close on disconnect failed", e);
                }
            });
        });

        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents.CHUNK_LOAD.register(DirectorClient::invalidateContainerChunk);
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents.CHUNK_UNLOAD.register(DirectorClient::invalidateContainerChunk);

        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            useKeyEdge.reset();
            cleanupSessionOnDisconnect();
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
                if (client != null && client.world != null) {
                    observeClientDimension(client.world.getRegistryKey());
                }
                syncWorldContextIfReady();
                try {
                    DirectorClientController.getInstance().onClientJoin();
                } catch (Exception e) {
                    LOGGER.warn("[Director] Client join input recovery failed", e);
                }
            });

            ClientTickEvents.END_CLIENT_TICK.register(client -> {
                if (client != null && client.world != null) {
                    observeClientDimension(client.world.getRegistryKey());
                    if (lastSyncedWorldSavePath == null) {
                        syncWorldContextIfReady();
                    }
                }
                com.director.lighting.PointLightRuntime.update(com.director.timeline.playback.TimelinePlaybackSampler.resolveModel());
            });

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

    /**
     * 断连或客户端停止时的统一会话与世界运行时清理（LC-F05 / LC-F06 / LC-F07，幂等）。
     * <ul>
     *   <li>推进 {@link WorldPlaySession} 并清理 {@link WorldIdentifier} 缓存，统一轮换 {@code ProjectWorldBinding.sessionToken}；</li>
     *   <li>停止并解绑 {@link com.director.ui.timeline.playback.TimelineAudioController}，释放旧采样器与监听器；</li>
     *   <li>失效 {@link com.director.client.focus.WorldFocusService} 定位请求并清理旧世界高亮；</li>
     *   <li>解除全局旧世界 {@code TimelineModel} 绑定与点光源缓存，防止未打开 Director 界面时旧世界时间线残留在新世界执行。</li>
     * </ul>
     */
    public static void cleanupSessionOnDisconnect() {
        WorldPlaySession.bump();
        com.director.persistence.ProjectWorldHandoffCoordinator.resetOnWorldDisconnect();
        WorldIdentifier.clearCache();
        lastObservedDimension = null;
        lastSyncedWorldSavePath = null;
        lockedSyncWorldSavePath = null;
        syncRetryAfterMs = 0L;
        com.director.ui.commands.impl.ProjectCommandsImpl.clearActiveProjectArchive();
        com.director.ui.util.EffectClipboardManager.clear();
        com.director.ui.properties.adapters.TimelineClipEditSession.cancelAllPending();
        com.director.client.debug.DirectorPerformanceDiagnostics.get().setEnabled(false);
        try {
            com.director.ui.timeline.playback.PlaybackOrchestrator.get().bindModel(null);
        } catch (Exception e) {
            LOGGER.warn("[Director] Playback orchestrator unbind on disconnect failed", e);
        }
        try {
            com.director.ui.timeline.playback.TimelineAudioController.getInstance().onWorldDisconnected();
        } catch (Exception e) {
            LOGGER.warn("[Director] Audio controller disconnect cleanup failed", e);
        }
        try {
            com.director.client.focus.WorldFocusService.getInstance().onWorldChangedOrDeactivated();
        } catch (Exception e) {
            LOGGER.warn("[Director] World focus disconnect cleanup failed", e);
        }
        try {
            if (DirectorServices.isInitialized()) {
                var timelineService = DirectorServices.get().containerTimeline();
                var oldModel = timelineService.getTimelineModel();
                if (oldModel != null) {
                    oldModel.setPlaying(false);
                    oldModel.setScrubbing(false);
                    timelineService.setTimelineModel(null);
                }
                com.director.ui.actor.path.ActorRouteMotionParams.invalidateLengthCache();
            }
        } catch (Exception e) {
            LOGGER.warn("[Director] Timeline model detach on disconnect failed", e);
        }
        try {
            com.director.timeline.playback.block.TimelineClipBlockController.getInstance().setTimelineModel(null);
        } catch (Exception e) {
            LOGGER.warn("[Director] Block controller detach on disconnect failed", e);
        }
        try {
            com.director.lighting.PointLightRuntime.clear();
        } catch (Exception e) {
            LOGGER.warn("[Director] Point light runtime clear on disconnect failed", e);
        }
        com.director.ui.DirectorScreen.clearPendingRestore();
        com.director.actor.query.ActorProjectDiagnostics.clearLogDedup();
        try {
            if (DirectorServices.isInitialized()) {
                DirectorServices.get().uiSelection().clearSelection();
            }
            com.director.ui.properties.PropertyContextService.get().clear();
            com.director.ui.actor.selection.ActorSelectionHub.clearSelection();
            com.director.ui.actor.placement.ActorPlacementController.getInstance().cancelPlacement();
            com.director.ui.actor.placement.ActorWorldDragPlacer.getInstance().cancel();
            com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().cancel();
            com.director.ui.camera.path.CameraPathEditController.getInstance().deactivate();
            com.director.ui.actor.path.ActorPathController.getInstance().deactivate();
            com.director.ui.actor.pose.ActorBoneGizmoController.getInstance().deactivate();
            com.director.ui.lighting.PointLightController.get().stop();
            com.director.ui.actor.pose.ActorAnimationAssetPanel.clearPendingModals();
            com.director.ui.actor.pose.ActorAnimationEditingLifecycle.resetProjectScopedPanels();
            com.director.ui.tools.ToolRegistry.get().clearNonSelectionActiveTool();
        } catch (Exception e) {
            LOGGER.warn("[Director] UI selection / world tools clear on disconnect failed", e);
        }
    }

    /**
     * 监听客户端维度变化（LC-F07）：
     * 仅在同一世界内真实切换维度时主动失效定位请求并清理旧维度高亮，绝不触发工程重载或清空时间线/容器。
     *
     * @return 若检测到维度切换并触发定位失效则返回 {@code true}
     */
    public static boolean observeClientDimension(net.minecraft.registry.RegistryKey<net.minecraft.world.World> currentDimension) {
        if (currentDimension == null) {
            return false;
        }
        net.minecraft.registry.RegistryKey<net.minecraft.world.World> previous = lastObservedDimension;
        if (previous == null) {
            lastObservedDimension = currentDimension;
            return false;
        }
        if (previous.equals(currentDimension)) {
            return false;
        }
        lastObservedDimension = currentDimension;
        com.director.ui.DirectorScreen.clearPendingRestore();
        com.director.actor.query.ActorProjectDiagnostics.clearLogDedup();
        try {
            com.director.client.focus.WorldFocusService.getInstance().onWorldChangedOrDeactivated();
            com.director.ui.actor.placement.ActorPlacementController.getInstance().cancelPlacement();
            com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().cancel();
            com.director.ui.actor.pose.ActorAnimationEditingLifecycle.resetProjectScopedPanels();
        } catch (Exception e) {
            LOGGER.warn("[Director] Failed to invalidate world focus on dimension switch", e);
        }
        // C3-06: .director 工程包按维度绑定，切换维度时主动解绑旧维度归档，防止跨维度误覆盖或返回后静默恢复旧绑定
        com.director.ui.commands.impl.ProjectCommandsImpl.onDimensionChanged();
        LOGGER.debug("[Director] 检测到维度切换: {} -> {}，已失效定位请求并清理旧维度高亮",
                previous.getValue(), currentDimension.getValue());
        return true;
    }

    /**
     * 在加入世界或存档路径首次就绪时同步世界上下文（LC-F06 / B-R1-05）：
     * <ul>
     *   <li>路径未就绪时直接返回 {@code false}，绝不覆盖任何存档数据；</li>
     *   <li>同世界维度切换或重复打开 Director 界面时存档路径不变，不会触发重复重载；</li>
     *   <li>容器加载失败或处于恢复锁定时，绝不标记 {@code lastSyncedWorldSavePath} 为已同步，
     *       不可恢复故障进入明确锁定态，可重试异常采用有界退避重试避免持续 tick 卡顿。</li>
     * </ul>
     */
    public static boolean syncWorldContextIfReady() {
        java.nio.file.Path savePath = WorldIdentifier.getWorldSavePath();
        if (savePath == null) {
            return false;
        }
        java.nio.file.Path normalized = savePath.toAbsolutePath().normalize();
        if (normalized.equals(lastSyncedWorldSavePath) || normalized.equals(lockedSyncWorldSavePath)) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now < syncRetryAfterMs) {
            return false;
        }
        if (DirectorServices.isInitialized()) {
            try {
                com.director.core.container.persistence.ContainerPersistence.loadForCurrentWorldIfChanged(
                        DirectorServices.get().containers());
            } catch (Exception e) {
                syncRetryAfterMs = now + SYNC_RETRY_BACKOFF_MS;
                LOGGER.warn("[Director] 同步新世界容器存档发生可重试异常（{}ms 后重试）: {}",
                        SYNC_RETRY_BACKOFF_MS, e.getMessage());
                return false;
            }
            if (com.director.core.container.persistence.ContainerPersistence.hasFailedLoadForCurrentWorld()) {
                lockedSyncWorldSavePath = normalized;
                LOGGER.error("[Director] 世界 {} 容器初始化失败并进入恢复保护锁定状态，未标记为同步完成", normalized);
                return false;
            }
            try {
                var timelineService = DirectorServices.get().containerTimeline();
                var boundModel = timelineService.getTimelineModel();
                if (boundModel != null) {
                    boundModel.reloadForCurrentWorld();
                    timelineService.remapContainerReferences();
                    // Phase 2.8-B / B04: reloadForCurrentWorld() replaces ActorRegistry via
                    // createNewRegistry(); rebind immediately so update()/clockStyle cannot
                    // observe a stale registry window before TimelinePanel.reloadForCurrentWorld.
                    com.director.actor.runtime.ActorRuntimeController.getInstance().bind(
                            boundModel, com.director.actor.ActorRegistryManager.getInstance());
                }
            } catch (Exception e) {
                // Phase 2.8-B-R1 / B-R03: reload may have already replaced the global registry
                // and reset the model; never leave the controller on a previous-world registry.
                // Do not mark sync complete (lastSyncedWorldSavePath stays unset below).
                try {
                    isolateActorRuntimeAfterSyncFailure();
                } catch (Exception isolateFailure) {
                    LOGGER.warn("[Director] 世界同步失败后隔离演员运行时失败: {}", isolateFailure.getMessage());
                }
                syncRetryAfterMs = now + SYNC_RETRY_BACKOFF_MS;
                LOGGER.warn("[Director] 同步新世界时间线模型发生可重试异常（{}ms 后重试）: {}",
                        SYNC_RETRY_BACKOFF_MS, e.getMessage());
                return false;
            }
        }
        lastSyncedWorldSavePath = normalized;
        lockedSyncWorldSavePath = null;
        syncRetryAfterMs = 0L;
        return true;
    }

    /**
     * Phase 2.8-B-R1 / B-R03: after a failed world timeline sync, stop sampling with a
     * previous-world registry. Prefer rebinding to the current singleton + model when both
     * exist; otherwise fully unbind. Never deletes world-shared actor asset files.
     */
    private static void isolateActorRuntimeAfterSyncFailure() {
        var runtime = com.director.actor.runtime.ActorRuntimeController.getInstance();
        if (!DirectorServices.isInitialized()) {
            runtime.bind(null, null);
            return;
        }
        var boundModel = DirectorServices.get().containerTimeline().getTimelineModel();
        if (boundModel != null && com.director.actor.ActorRegistryManager.hasActiveRegistry()) {
            runtime.bind(boundModel, com.director.actor.ActorRegistryManager.getInstance());
        } else {
            runtime.bind(null, null);
        }
    }

    /** 检查指定世界路径是否已成功完成同步（用于状态诊断与 B-R1-05 回归测试）。 */
    public static boolean isWorldContextSyncedFor(java.nio.file.Path worldSavePath) {
        return worldSavePath != null && worldSavePath.toAbsolutePath().normalize().equals(lastSyncedWorldSavePath);
    }

    /** 检查指定世界路径是否因加载失败进入恢复保护锁定态（B-R1-05）。 */
    public static boolean isWorldContextLockedFor(java.nio.file.Path worldSavePath) {
        return worldSavePath != null && worldSavePath.toAbsolutePath().normalize().equals(lockedSyncWorldSavePath);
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

