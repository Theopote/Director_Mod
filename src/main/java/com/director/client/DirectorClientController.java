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
    
    private boolean directorModeActive = false;
    /** True while at least one cleanup step from a previous deactivate still needs retry. */
    private boolean cleanupPending = false;
    private DirectorModeCleanup.Pending pendingSteps = DirectorModeCleanup.Pending.none();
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
    
    /**
     * 激活Director模式.
     * Does not discard unfinished cleanup: retries pending steps once, then allows activate
     * while keeping any still-failed steps marked pending.
     */
    public void activateDirectorMode() {
        if (directorModeActive || client.player == null) {
            return;
        }
        
        try {
            if (cleanupPending) {
                retryPendingCleanup();
                if (cleanupPending) {
                    DirectorMod.LOGGER.warn(
                            "[Director] Activating with unfinished cleanup still pending (selection={}, input={}, season={})",
                            pendingSteps.selection(), pendingSteps.input(), pendingSteps.season());
                }
            }
            directorModeActive = true;
            DirectorMod.LOGGER.info("Director模式已激活 - 十字星已隐藏，游戏交互已禁用");
            
        } catch (Exception e) {
            DirectorMod.LOGGER.error("激活Director模式时出错", e);
        }
    }
    
    public void deactivateDirectorMode() {
        // UI 打开期间：不要允许外部系统（相机 owner 切换 / 鼠标输入）反复停用模式。
        if (client != null && client.currentScreen instanceof DirectorScreen) {
            return; // soft-deactivate ignored while UI is open
        }
        forceDeactivateDirectorMode();
    }

    /**
     * 强制停用 Director 模式：用于真正退出导演模式/关闭 UI。
     * Cleanup steps are independent; failed steps stay in {@link #pendingSteps} for limited retries.
     */
    public void forceDeactivateDirectorMode() {
        if (!directorModeActive && !cleanupPending) {
            return;
        }

        directorModeActive = false;
        DirectorModeCleanup.Pending attempt = cleanupPending ? pendingSteps : DirectorModeCleanup.Pending.all();
        applyCleanupResult(DirectorModeCleanup.run(
                attempt,
                this::cleanupSelectionTool,
                this::restoreInputDefaults,
                this::clearSeasonEffects,
                DirectorMod.LOGGER),
                attempt);

        if (!cleanupPending) {
            long now = System.currentTimeMillis();
            if (now - lastDeactivateLogMs > 2000L) {
                lastDeactivateLogMs = now;
                DirectorMod.LOGGER.info("Director模式已停用 - 十字星已恢复，游戏交互已启用");
            }
        }
    }

    /**
     * World leave / disconnect: one limited retry, then abandon world-scoped season pending
     * so old-world cleanup cannot run against a new world.
     */
    public void onClientDisconnect() {
        directorModeActive = false;
        if (cleanupPending) {
            retryPendingCleanup();
        }
        // Always attempt input/selection once more; abandon season for the old world.
        DirectorModeCleanup.Pending abandonSeason = cleanupPending
                ? pendingSteps.withoutSeason()
                : new DirectorModeCleanup.Pending(true, true, false);
        if (abandonSeason.any()) {
            applyCleanupResult(DirectorModeCleanup.run(
                    abandonSeason,
                    this::cleanupSelectionTool,
                    this::restoreInputDefaults,
                    () -> {},
                    DirectorMod.LOGGER),
                    abandonSeason);
        }
        // Season for the previous world must not carry over.
        pendingSteps = pendingSteps.withoutSeason();
        if (!pendingSteps.any()) {
            cleanupPending = false;
            pendingSteps = DirectorModeCleanup.Pending.none();
        } else {
            cleanupPending = true;
        }
        // Final: drop any remaining pending — disconnect ends this world's lifecycle.
        cleanupPending = false;
        pendingSteps = DirectorModeCleanup.Pending.none();
    }

    private void retryPendingCleanup() {
        if (!cleanupPending || !pendingSteps.any()) {
            cleanupPending = false;
            pendingSteps = DirectorModeCleanup.Pending.none();
            return;
        }
        applyCleanupResult(DirectorModeCleanup.run(
                pendingSteps,
                this::cleanupSelectionTool,
                this::restoreInputDefaults,
                this::clearSeasonEffects,
                DirectorMod.LOGGER),
                pendingSteps);
    }

    private void applyCleanupResult(DirectorModeCleanup.Result result, DirectorModeCleanup.Pending attempted) {
        pendingSteps = result.nextPending(attempted);
        cleanupPending = pendingSteps.any();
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
        return cleanupPending;
    }

    DirectorModeCleanup.Pending pendingStepsForTest() {
        return pendingSteps;
    }
    
    public boolean shouldHideCrosshair() {
        if (client != null && client.currentScreen instanceof DirectorScreen) {
            return true;
        }
        return directorModeActive;
    }
    
    public boolean shouldDisableBlockInteraction() {
        if (client != null && client.currentScreen instanceof DirectorScreen) {
            return true;
        }
        return directorModeActive;
    }
    
    public boolean isDirectorModeActive() {
        return directorModeActive;
    }

    public void setHideCrosshair(boolean hide) {
        if (client != null && client.currentScreen instanceof DirectorScreen) {
            return;
        }
        if (hide) {
            activateDirectorMode();
        } else {
            deactivateDirectorMode();
        }
    }

}
