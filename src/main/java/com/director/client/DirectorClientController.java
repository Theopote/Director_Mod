package com.director.client;

import com.director.client.input.DirectorInputSystem;
import net.minecraft.client.MinecraftClient;
import com.director.ui.DirectorScreen;
import com.director.DirectorMod;

/**
 * Director客户端控制器
 * 负责管理Director与Minecraft客户端的交互，包括：
 * - 十字星显示控制
 * - 方块交互控制
 * - 鼠标控制
 * - ImGui输入系统集成
 */
public class DirectorClientController {
    
    private static volatile DirectorClientController instance;
    private final MinecraftClient client;
    private final DirectorModeSession session = new DirectorModeSession();
    private final ClientInputRecovery inputRecovery = new ClientInputRecovery();
    private long lastDeactivateLogMs = 0L;
    
    private DirectorClientController() {
        this.client = MinecraftClient.getInstance();
        com.director.actor.runtime.ActorEditorOverrides.install(new com.director.ui.actor.UiActorEditorOverrideProvider());
    }
    
    public static DirectorClientController getInstance() {
        if (instance == null) {
            synchronized (DirectorClientController.class) {
                if (instance == null) {
                    instance = new DirectorClientController();
                }
            }
        }
        return instance;
    }

    DirectorModeSession session() {
        return session;
    }

    ClientInputRecovery inputRecovery() {
        return inputRecovery;
    }
    
    public void activateDirectorMode() {
        if (session.isActive() || client.player == null) {
            return;
        }
        
        try {
            if (session.needsPendingRetryBeforeActivate()) {
                runCleanupAttempt(session.beginPendingRetry());
                if (session.isCleanupPending()) {
                    DirectorModeCleanup.Pending p = session.pendingSteps();
                    DirectorMod.LOGGER.warn(
                            "[Director] Activating with unfinished cleanup still pending (selection={}, input={}, season={})",
                            p.selection(), p.input(), p.season());
                }
            }
            // New edit session owns input — do not run stale disconnect recovery over it.
            inputRecovery.clear();
            session.markActive();
            // DIR-044-01: lock season backend for this Director session before any season work.
            com.director.season.SeasonBackend.beginSession();
            DirectorMod.LOGGER.info("Director模式已激活 - 十字星已隐藏，游戏交互已禁用");
            
        } catch (Exception e) {
            DirectorMod.LOGGER.error("激活Director模式时出错", e);
        }
    }
    
    public void deactivateDirectorMode() {
        if (DirectorModeSession.shouldIgnoreSoftDeactivate(
                client != null && client.currentScreen instanceof DirectorScreen)) {
            return;
        }
        forceDeactivateDirectorMode();
    }

    public void forceDeactivateDirectorMode() {
        com.director.client.focus.WorldFocusService.getInstance().onWorldChangedOrDeactivated();
        com.director.client.camera.CameraDepthOfField.requestCloseOnRenderThread(client);
        com.director.ui.util.EffectClipboardManager.clear();
        com.director.ui.properties.adapters.TimelineClipEditSession.cancelAllPending();
        com.director.client.debug.DirectorPerformanceDiagnostics.get().setEnabled(false);
        DirectorModeSession.CleanupAttempt attempt = session.beginForceDeactivate();
        if (!attempt.shouldRun()) {
            return;
        }

        runCleanupAttempt(attempt);

        if (!session.isCleanupPending()) {
            long now = System.currentTimeMillis();
            if (now - lastDeactivateLogMs > 2000L) {
                lastDeactivateLogMs = now;
                DirectorMod.LOGGER.info("Director模式已停用 - 十字星已恢复，游戏交互已启用");
            }
        }
    }

    /**
     * Disconnect: abandon world-scoped cleanup; schedule client input recovery if restore fails.
     */
    public void onClientDisconnect() {
        com.director.client.focus.WorldFocusService.getInstance().onWorldChangedOrDeactivated();
        DirectorModeSession.DisconnectPlan plan = session.beginDisconnect();

        // World-scoped: selection tool + season (never cross-world retry).
        DirectorModeCleanup.Result worldLevel = DirectorModeCleanup.run(
                plan.worldScopedSteps(),
                this::cleanupSelectionTool,
                () -> {},
                this::clearSeasonEffectsBestEffort,
                DirectorMod.LOGGER);
        if (!worldLevel.selectionOk()) {
            DirectorMod.LOGGER.warn(
                    "[Director] Selection cleanup failed on disconnect; abandoning world-scoped selection");
        }
        if (!worldLevel.seasonOk()) {
            DirectorMod.LOGGER.warn(
                    "[Director] Season clear failed or skipped on disconnect; abandoning world-scoped season");
        }
        session.abandonWorldScopedPending();
        session.finishDisconnectSessionPending();

        if (plan.runClientInputRestore()) {
            try {
                restoreInputDefaults();
                inputRecovery.clear();
            } catch (Exception e) {
                DirectorMod.LOGGER.warn(
                        "[Director] Input restore failed on disconnect; scheduling limited client-level retries", e);
                inputRecovery.markFailed();
            }
        }
    }

    /**
     * Safe lifecycle node (e.g. JOIN): limited client input recovery without full cleanup.
     */
    public void onClientJoin() {
        inputRecovery.tryRecover(
                session.isActive(),
                client != null && client.currentScreen instanceof DirectorScreen,
                this::restoreInputDefaults,
                DirectorMod.LOGGER);
    }

    private void runCleanupAttempt(DirectorModeSession.CleanupAttempt attempt) {
        if (!attempt.shouldRun()) {
            return;
        }
        DirectorModeCleanup.Result result = DirectorModeCleanup.run(
                attempt.steps(),
                this::cleanupSelectionTool,
                this::restoreInputDefaults,
                this::clearSeasonEffects,
                DirectorMod.LOGGER);
        session.applyCleanupResult(result, attempt.steps());
        if (attempt.steps().input() && !result.inputOk()) {
            inputRecovery.markFailed();
        }
    }

    private void cleanupSelectionTool() {
        if (com.director.core.DirectorServices.isInitialized()) {
            com.director.core.DirectorServices.get().selection().deactivateCurrentTool(
                    client != null ? client.world : null);
        }
    }

    private void restoreInputDefaults() {
        DirectorInputSystem.restoreDefaults();
    }

    private void clearSeasonEffectsBestEffort() {
        // World gone: abandon ownership without retry (DIR-045-02 WORLD_UNAVAILABLE).
        if (client == null || client.world == null) {
            var outcome = com.director.season.SeasonWorldEffects.clearReturningOutcome();
            if (outcome != com.director.season.SeasonWorldEffects.ClearOutcome.SUCCESS
                    && outcome != com.director.season.SeasonWorldEffects.ClearOutcome.WORLD_UNAVAILABLE) {
                throw new IllegalStateException("季节清理在世界不可用时仍返回部分失败: " + outcome);
            }
            return;
        }
        clearSeasonEffects();
    }

    private void clearSeasonEffects() {
        // Throws on PARTIAL_FAILURE so DirectorModeCleanup marks season pending for retry.
        com.director.season.SeasonWorldEffects.clear();
        long now = System.currentTimeMillis();
        if (now - lastDeactivateLogMs > 2000L) {
            lastDeactivateLogMs = now;
            DirectorMod.LOGGER.info("[Director] 导演模式关闭，已清除所有季节效果（积雪 + 冰冻水面）");
        }
    }

    public boolean isCleanupPending() {
        return session.isCleanupPending() || inputRecovery.isPending();
    }
    
    public boolean shouldHideCrosshair() {
        if (client != null && client.currentScreen instanceof DirectorScreen) {
            return true;
        }
        return session.isActive();
    }

    /**
     * F1-like: hide vanilla hotbar, status bars, and first-person hands while Director is
     * active or a video export is capturing / restoring. Capture is before HUD, but hands
     * are drawn inside {@code renderWorld}; timeline cameras often keep first-person
     * perspective so hands would otherwise sit in the corner of cinematic shots.
     */
    public boolean shouldHideVanillaHud() {
        if (shouldHideCrosshair()) {
            return true;
        }
        if (com.director.export.video.VideoExportManager.getInstance().shouldSuppressVanillaHud()) {
            return true;
        }
        return com.director.export.video.VideoRenderPipeline.getInstance().isExportWorldPass();
    }
    
    public boolean shouldDisableBlockInteraction() {
        if (client != null && client.currentScreen instanceof DirectorScreen) {
            return true;
        }
        return session.isActive();
    }

    /**
     * Suppresses Minecraft's vanilla background music while Director is open or exporting;
     * vanilla MusicTracker resumes automatically once Director closes.
     */
    public boolean shouldSuppressVanillaMusic() {
        if (client != null && client.currentScreen instanceof DirectorScreen) {
            return true;
        }
        return session.isActive()
                || com.director.export.video.VideoExportManager.getInstance().isExporting();
    }
    
    public boolean isDirectorModeActive() {
        return session.isActive();
    }

    public void setHideCrosshair(boolean hide) {
        if (DirectorModeSession.shouldIgnoreSoftDeactivate(
                client != null && client.currentScreen instanceof DirectorScreen)) {
            return;
        }
        if (hide) {
            activateDirectorMode();
        } else {
            deactivateDirectorMode();
        }
    }

}
