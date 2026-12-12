package com.director.command;

import com.director.DirectorMod;
import com.director.config.DirectorConfig;
import com.director.compatibility.VersionCompatibilityChecker;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.command.CommandRegistryAccess;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Director 命令注册器
 * <p>
 * 注册集成服务器命令，包括：
 * - 配置管理命令
 * - 调试命令
 * - 兼容性检查命令
 * 
 * @author Director Team
 * @version 1.0
 */
public class DirectorCommands {
    private static final Logger LOGGER = LoggerFactory.getLogger(DirectorCommands.class);
    
    /**
     * 初始化命令系统
     */
    public static void initialize() {
        LOGGER.info("[Director] 初始化命令系统...");
        
        // 注册命令
        CommandRegistrationCallback.EVENT.register(DirectorCommands::registerCommands);
        
        LOGGER.info("[Director] 命令系统初始化完成");
    }
    
    /**
     * 注册所有命令
     */
    private static void registerCommands(CommandDispatcher<ServerCommandSource> dispatcher, 
                                       CommandRegistryAccess registryAccess, 
                                       CommandManager.RegistrationEnvironment environment) {
        
        // 主命令：/director
        dispatcher.register(CommandManager.literal("director")
            .requires(source -> source.hasPermissionLevel(2)) // 需要 OP 权限
            .then(CommandManager.literal("config")
                .then(CommandManager.literal("reload")
                    .executes(DirectorCommands::reloadConfig))
                .then(CommandManager.literal("reset")
                    .executes(DirectorCommands::resetConfig))
                .then(CommandManager.literal("show")
                    .executes(DirectorCommands::showConfig)))
            .then(CommandManager.literal("debug")
                .then(CommandManager.literal("enable")
                    .executes(DirectorCommands::enableDebug))
                .then(CommandManager.literal("disable")
                    .executes(DirectorCommands::disableDebug))
                .then(CommandManager.literal("status")
                    .executes(DirectorCommands::debugStatus)))
            .then(CommandManager.literal("compatibility")
                .executes(DirectorCommands::checkCompatibility))
            .then(CommandManager.literal("version")
                .executes(DirectorCommands::showVersion))
            .then(CommandManager.literal("compatibility-report")
                .executes(DirectorCommands::showCompatibilityReport))
            .then(CommandManager.literal("help")
                .executes(DirectorCommands::showHelp))
            .executes(DirectorCommands::showHelp));
        
        LOGGER.debug("[Director] 命令已注册");
    }
    
    private static int reloadConfig(CommandContext<ServerCommandSource> context) {
        return change(context, DirectorConfig::reload, "已重新加载配置");
    }

    private static int resetConfig(CommandContext<ServerCommandSource> context) {
        return change(context, DirectorConfig::resetDefaults, "已保存默认配置");
    }

    private static int showConfig(CommandContext<ServerCommandSource> context) {
        var data = DirectorConfig.getConfig();
        context.getSource().sendFeedback(() -> Text.literal("Director 配置 " + data.configVersion
                + " | FPS " + data.ui.defaultFps + " | 自动保存 "
                + (data.ui.autoSaveEnabled ? data.ui.autoSaveIntervalSeconds + "s" : "关闭")
                + " | 选区上限 " + data.performance.maxSelectedBlocks
                + " | 容器上限 " + data.performance.maxBlocksPerContainer), false);
        return 1;
    }

    private static int enableDebug(CommandContext<ServerCommandSource> context) {
        return change(context, () -> DirectorConfig.setDebugMode(true), "已开启调试配置");
    }

    private static int disableDebug(CommandContext<ServerCommandSource> context) {
        return change(context, () -> DirectorConfig.setDebugMode(false), "已关闭调试配置");
    }

    private static int debugStatus(CommandContext<ServerCommandSource> context) {
        context.getSource().sendFeedback(() -> Text.literal("Director 调试配置 "
                + (DirectorConfig.isDebugMode() ? "开启" : "关闭")), false);
        return 1;
    }

    private static int change(CommandContext<ServerCommandSource> context,
                              java.util.function.BooleanSupplier operation, String success) {
        var source = context.getSource();
        var player = source.getPlayer();
        // Reject command blocks and functions impersonating the host via /execute as.
        if (player == null || source.withOutput(player.getCommandOutput()) != source
                || !source.getServer().isHost(player.getPlayerConfigEntry())) {
            source.sendError(Text.literal("仅本地世界创建者可以更改 Director 配置"));
            return 0;
        }
        if (!operation.getAsBoolean()) {
            source.sendError(Text.literal("Director 配置操作失败，已保留当前设置，请查看日志"));
            return 0;
        }
        source.sendFeedback(() -> Text.literal("Director " + success).formatted(Formatting.GREEN), false);
        return 1;
    }

    /**
     * 检查模组兼容性
     */
    private static int checkCompatibility(CommandContext<ServerCommandSource> context) {
        try {
            // 执行兼容性检查
            VersionCompatibilityChecker.checkAllCompatibility();
            
            context.getSource().sendFeedback(() -> 
                Text.literal("Director 兼容性检查已完成，请查看日志获取详细信息").formatted(Formatting.AQUA), false);
            LOGGER.info("[Director] 兼容性检查已通过命令执行");
            return 1;
        } catch (Exception e) {
            context.getSource().sendError(Text.literal("兼容性检查失败: " + e.getMessage()));
            LOGGER.error("[Director] 兼容性检查失败: {}", e.getMessage(), e);
            return 0;
        }
    }
    
    /**
     * 显示兼容性报告
     */
    private static int showCompatibilityReport(CommandContext<ServerCommandSource> context) {
        try {
            String report = VersionCompatibilityChecker.getCompatibilityReport();
            
            // 将报告按行分割并发送到聊天
            String[] lines = report.split("\n");
            for (String line : lines) {
                if (!line.trim().isEmpty()) {
                    context.getSource().sendFeedback(() -> 
                        Text.literal(line).formatted(Formatting.WHITE), false);
                }
            }
            
            LOGGER.info("[Director] 兼容性报告已通过命令显示");
            return 1;
        } catch (Exception e) {
            context.getSource().sendError(Text.literal("显示兼容性报告失败: " + e.getMessage()));
            LOGGER.error("[Director] 显示兼容性报告失败: {}", e.getMessage(), e);
            return 0;
        }
    }
    
    /**
     * 显示版本信息
     */
    private static int showVersion(CommandContext<ServerCommandSource> context) {
        try {
            // 使用 DirectorMod 的版本获取方法
            final String modVersion = DirectorMod.getModVersion();
            final String minecraftVersion = DirectorMod.getMinecraftVersion();
            final String fabricVersion = DirectorMod.getFabricVersion();
            
            context.getSource().sendFeedback(() -> 
                Text.literal("Director 版本: " + modVersion).formatted(Formatting.GOLD), false);
            context.getSource().sendFeedback(() -> 
                Text.literal("Minecraft 版本: " + minecraftVersion).formatted(Formatting.AQUA), false);
            context.getSource().sendFeedback(() -> 
                Text.literal("Fabric API 版本: " + fabricVersion).formatted(Formatting.AQUA), false);
            
            LOGGER.info("[Director] 版本信息已通过命令显示: Mod={}, MC={}, Fabric={}", 
                       modVersion, minecraftVersion, fabricVersion);
            return 1;
        } catch (Exception e) {
            context.getSource().sendError(Text.literal("显示版本信息失败: " + e.getMessage()));
            LOGGER.error("[Director] 显示版本信息失败: {}", e.getMessage(), e);
            return 0;
        }
    }
    
    /**
     * 显示帮助信息
     */
    private static int showHelp(CommandContext<ServerCommandSource> context) {
        try {
            context.getSource().sendFeedback(() -> 
                Text.literal("=== Director 命令帮助 ===").formatted(Formatting.GOLD), false);
            context.getSource().sendFeedback(() -> 
                Text.literal("/director config reload - 重新加载配置").formatted(Formatting.WHITE), false);
            context.getSource().sendFeedback(() -> 
                Text.literal("/director config reset - 重置配置").formatted(Formatting.WHITE), false);
            context.getSource().sendFeedback(() -> 
                Text.literal("/director config show - 显示配置").formatted(Formatting.WHITE), false);
            context.getSource().sendFeedback(() -> 
                Text.literal("/director debug enable - 启用调试模式").formatted(Formatting.WHITE), false);
            context.getSource().sendFeedback(() -> 
                Text.literal("/director debug disable - 禁用调试模式").formatted(Formatting.WHITE), false);
            context.getSource().sendFeedback(() -> 
                Text.literal("/director debug status - 显示调试状态").formatted(Formatting.WHITE), false);
            context.getSource().sendFeedback(() -> 
                Text.literal("/director compatibility - 检查模组兼容性").formatted(Formatting.WHITE), false);
            context.getSource().sendFeedback(() -> 
                Text.literal("/director compatibility-report - 显示详细兼容性报告").formatted(Formatting.WHITE), false);
            context.getSource().sendFeedback(() -> 
                Text.literal("/director version - 显示版本信息").formatted(Formatting.WHITE), false);
            context.getSource().sendFeedback(() ->
                Text.literal("/director help - 显示此帮助信息").formatted(Formatting.WHITE), false);

            LOGGER.info("[Director] 帮助信息已通过命令显示");
            return 1;
        } catch (Exception e) {
            context.getSource().sendError(Text.literal("显示帮助信息失败: " + e.getMessage()));
            LOGGER.error("[Director] 显示帮助信息失败: {}", e.getMessage(), e);
            return 0;
        }
    }
}
