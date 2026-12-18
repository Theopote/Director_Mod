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

    /** Package-visible for lifecycle unit tests without Minecraft. */
    DirectorModeSession session() {
        return session;
    }
    
    /**
     * 激活Director模式.
     * Does not discard unfinished cleanup: retries pending steps once, then allows activate
     * while keeping any still-failed steps marked pending.
     */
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
            session.markActive();
            DirectorMod.LOGGER.info("Director模式已激活 - 十字星已隐藏，游戏交互已禁用");
            
        } catch (Exception e) {
            DirectorMod.LOGGER.error("激活Director模式时出错", e);
        }
    }
    
    public void deactivateDirectorMode() {
        // UI 打开期间：不要允许外部系统（相机 owner 切换 / 鼠标输入）反复停用模式。
        if (DirectorModeSession.shouldIgnoreSoftDeactivate(
                client != null && client.currentScreen instanceof DirectorScreen)) {
            return;
        }
        forceDeactivateDirectorMode();
    }

    /**
     * 强制停用 Director 模式：用于真正退出导演模式/关闭 UI。
     * Active→Inactive runs a full cleanup; Inactive+Pending retries only failed steps.
     */
    public void forceDeactivateDirectorMode() {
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
     * Disconnect cleanup:
     * <ul>
     *   <li>Client-level: input restore + selection deactivate (always attempted)</li>
     *   <li>World-level: season clear once if world still present, then abandoned</li>
     *   <li>Never carries pending world cleanup into the next world</li>
     * </ul>
     */
    public void onClientDisconnect() {
        DirectorModeSession.DisconnectPlan plan = session.beginDisconnect();

        DirectorModeCleanup.Result clientLevel = DirectorModeCleanup.run(
                plan.clientLevelSteps(),
                this::cleanupSelectionTool,
                this::restoreInputDefaults,
                () -> {},
                DirectorMod.LOGGER);

        if (!clientLevel.inputOk()) {
            DirectorMod.LOGGER.warn(
                    "[Director] Input restore failed on disconnect; abandoning client-level pending (no cross-world retry)");
            // Best-effort second attempt — still client-level, safe without a world.
            try {
                restoreInputDefaults();
            } catch (Exception e) {
                DirectorMod.LOGGER.warn("[Director] Second input restore attempt on disconnect failed", e);
            }
        }
        if (!clientLevel.selectionOk()) {
            DirectorMod.LOGGER.warn(
                    "[Director] Selection cleanup failed on disconnect; abandoning (world-scoped selection must not carry over)");
        }

        if (plan.attemptSeasonIfWorldPresent()) {
            if (client != null && client.world != null) {
                try {
                    clearSeasonEffects();
                } catch (Exception e) {
                    DirectorMod.LOGGER.warn(
                            "[Director] Season clear on disconnect failed; abandoning world-scoped season pending", e);
                }
            } else {
                DirectorMod.LOGGER.info(
                        "[Director] No world on disconnect; abandoning season cleanup (world-scoped)");
            }
        }

        session.clearAllPending();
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

    private void clearSeasonEffects() {
        if (client == null || client.world == null) {
            return;
        }
        com.director.season.SeasonWorldEffects.clear();
        long now = System.currentTimeMillis();
        if (now - lastDeactivateLogMs > 2000L) {
            lastDeactivateLogMs = now;
            DirectorMod.LOGGER.info("[Director] 导演模式关闭，已清除所有季节效果（积雪 + 冰冻水面）");
        }
    }

    public boolean isCleanupPending() {
        return session.isCleanupPending();
    }
    
    public boolean shouldHideCrosshair() {
        if (client != null && client.currentScreen instanceof DirectorScreen) {
            return true;
        }
        return session.isActive();
    }
    
    public boolean shouldDisableBlockInteraction() {
        if (client != null && client.currentScreen instanceof DirectorScreen) {
            return true;
        }
        return session.isActive();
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
