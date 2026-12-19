package com.director.config;

import com.director.core.selection.SelectionLimits;
import com.director.persistence.AtomicFileWriter;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Director 配置管理器
 * <p>
 * 提供模组级别的配置管理，包括：
 * - 性能设置
 * - UI 设置
 * - 调试设置
 * - 兼容性设置
 * 
 * @author Director Team
 * @version 1.0
 */
public class DirectorConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger(DirectorConfig.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    
    // 配置文件路径
    private static final Path CONFIG_DIR = Paths.get("config");
    private static final Path CONFIG_FILE = CONFIG_DIR.resolve("director.json");
    
    public static final float DEFAULT_FRAME_RATE = 60.0f;
    public static final float MIN_FRAME_RATE = 1.0f;
    public static final float MAX_FRAME_RATE = 240.0f;
    public static final boolean DEFAULT_AUTO_SAVE_ENABLED = true;
    public static final int DEFAULT_AUTO_SAVE_INTERVAL_SECONDS = 60;
    public static final int MIN_AUTO_SAVE_INTERVAL_SECONDS = 1;
    public static final int MAX_AUTO_SAVE_INTERVAL_SECONDS = 3600;
    public static final float DEFAULT_UI_SCALE = 1.0f;
    public static final float MIN_UI_SCALE = 0.75f;
    public static final float MAX_UI_SCALE = 2.0f;
    public static final float[] UI_SCALE_PRESETS = {0.90f, 1.00f, 1.25f, 1.50f};
    
    // 当前配置实例
    private static volatile ConfigData currentConfig = new ConfigData();
    
    /**
     * 配置数据结构
     */
    public static class ConfigData {
        // 性能设置
        public PerformanceSettings performance = new PerformanceSettings();
        
        // UI 设置
        public UISettings ui = new UISettings();
        
        // 调试设置
        public DebugSettings debug = new DebugSettings();
        
        // 兼容性设置
        public CompatibilitySettings compatibility = new CompatibilitySettings();
        
        // 配置版本
        public String configVersion = "1.0";
        
        public static class PerformanceSettings {
            public boolean enableOptimizations = true;
            public int warnBlocksPerContainer = 50000;
            public int maxBlocksPerContainer = 200000;
            /** 选择工具生成的单个选区硬上限，超出后会安全截断。 */
            public int maxSelectedBlocks = SelectionLimits.DEFAULT_MAX_BLOCKS;
            public int containerWorldBlocksPerTick = 3000;
            /** 推荐客户端 JVM 最大堆（MB）。低于此值仅提示，不阻止使用；大容器操作可能更卡。 */
            public int recommendedClientHeapMb = 8192;
            /** 时间线正常播放：每 UI 帧最多落地多少方块（节流） */
            public int timelineWorldPlacementsPerFrame = 128;
            public int timelineWorldPlacementsPerContainerPerFrame = 64;
            /** 拖动播放头 scrubbing：每 UI 帧落地预算（显著提高以快速预览） */
            public int timelineWorldPlacementsPerFrameScrubbing = 4096;
            public int timelineWorldPlacementsPerContainerPerFrameScrubbing = 2048;
            /** 松手后追帧：额外高速落地帧数与预算 */
            public int timelineScrubCatchUpFrames = 24;
            public int timelineWorldPlacementsPerFrameCatchUp = 6144;
            public int timelineWorldPlacementsPerContainerPerFrameCatchUp = 3072;
            /** 时间线目标方块异步落地时，服务端 tick 预算倍数 */
            public int timelineVisibilityServerTickMultiplierPlayback = 1;
            public int timelineVisibilityServerTickMultiplierScrubbing = 6;
            public int timelineVisibilityServerTickMultiplierCatchUp = 8;
        }
        
        public static class UISettings {
            public String defaultTheme = "dark";
            public float defaultFps = DEFAULT_FRAME_RATE;
            public boolean autoSaveEnabled = DEFAULT_AUTO_SAVE_ENABLED;
            public int autoSaveIntervalSeconds = DEFAULT_AUTO_SAVE_INTERVAL_SECONDS;
            public float uiScale = DEFAULT_UI_SCALE;
        }
        
        public static class DebugSettings {
            public boolean enableDebugMode = false;
            /**
             * Debug-only season presentation backend (DIR-038 / DIR-044).
             * VIRTUAL = non-destructive overlays (default for new installs and missing fields).
             * LEGACY = client world snow/ice writes — retained for debug / compatibility fallback only;
             * not exposed as a normal user setting. Effective runtime mode is session-locked.
             */
            public String seasonBackend = "VIRTUAL";
        }
        
        public static class CompatibilitySettings {
            public boolean checkModCompatibility = true;
            public String[] requiredMods = {"fabric", "fabricloader"};
            public String[] optionalMods = {"jei", "wthit", "modmenu"};
        }
    }
    
    /**
     * 初始化配置系统
     */
    public static void initialize() {
        LOGGER.info("[Director] 初始化配置系统...");
        
        try {
            // 确保配置目录存在
            if (!Files.exists(CONFIG_DIR)) {
                Files.createDirectories(CONFIG_DIR);
                LOGGER.debug("[Director] 创建配置目录: {}", CONFIG_DIR);
            }
            
            // 加载或创建配置文件
            loadConfig();
            
            LOGGER.info("[Director] 配置系统初始化完成");
            
        } catch (Exception e) {
            LOGGER.error("[Director] 配置系统初始化失败: {}", e.getMessage(), e);
            // 使用默认配置
            currentConfig = new ConfigData();
        }
    }
    
    /**
     * 加载配置文件
     */
    private static void loadConfig() throws IOException {
        if (Files.exists(CONFIG_FILE)) {
            currentConfig = readConfig(CONFIG_FILE);
            LOGGER.info("[Director] 成功加载配置文件: {}", CONFIG_FILE);
        } else {
            // 创建默认配置文件
            LOGGER.info("[Director] 配置文件不存在，创建默认配置: {}", CONFIG_FILE);
            currentConfig = new ConfigData();
            saveConfig();
        }
    }
    
    static ConfigData readConfig(Path file) throws IOException {
        // 加载现有配置
        String configContent = com.director.persistence.WorldJsonFile.read(file);
        JsonObject configJson = JsonParser.parseString(configContent).getAsJsonObject();

        // 检查配置版本
        String version = configJson.has("configVersion") ?
            configJson.get("configVersion").getAsString() : "unknown";

        if (!"1.0".equals(version)) {
            LOGGER.warn("[Director] 配置版本 {} 与当前版本不同，尝试读取兼容字段", version);
        }
        ConfigData loaded = GSON.fromJson(configJson, ConfigData.class);
        ConfigData defaults = new ConfigData();
        if (loaded.performance == null) loaded.performance = defaults.performance;
        if (loaded.ui == null) loaded.ui = defaults.ui;
        if (loaded.debug == null) loaded.debug = defaults.debug;
        if (loaded.compatibility == null) loaded.compatibility = defaults.compatibility;
        if (loaded.compatibility.requiredMods == null) loaded.compatibility.requiredMods = defaults.compatibility.requiredMods;
        if (loaded.compatibility.optionalMods == null) loaded.compatibility.optionalMods = defaults.compatibility.optionalMods;
        migrateSeasonBackend(loaded, configJson);
        if (!isValidDefaultFrameRate(loaded.ui.defaultFps)) loaded.ui.defaultFps = DEFAULT_FRAME_RATE;
        loaded.ui.autoSaveIntervalSeconds = Math.clamp(loaded.ui.autoSaveIntervalSeconds,
                MIN_AUTO_SAVE_INTERVAL_SECONDS, MAX_AUTO_SAVE_INTERVAL_SECONDS);
        var perf = loaded.performance;
        perf.maxSelectedBlocks = Math.clamp(perf.maxSelectedBlocks, 1, SelectionLimits.ABSOLUTE_MAX_BLOCKS);
        if (perf.maxBlocksPerContainer < 0) perf.maxBlocksPerContainer = defaults.performance.maxBlocksPerContainer;
        perf.warnBlocksPerContainer = Math.max(0, perf.warnBlocksPerContainer);
        perf.containerWorldBlocksPerTick = Math.max(1, perf.containerWorldBlocksPerTick);
        perf.timelineWorldPlacementsPerFrame = Math.max(1, perf.timelineWorldPlacementsPerFrame);
        perf.timelineWorldPlacementsPerContainerPerFrame = Math.max(1, perf.timelineWorldPlacementsPerContainerPerFrame);
        perf.timelineWorldPlacementsPerFrameScrubbing = Math.max(1, perf.timelineWorldPlacementsPerFrameScrubbing);
        perf.timelineWorldPlacementsPerContainerPerFrameScrubbing = Math.max(1, perf.timelineWorldPlacementsPerContainerPerFrameScrubbing);
        perf.timelineScrubCatchUpFrames = Math.max(0, perf.timelineScrubCatchUpFrames);
        perf.timelineWorldPlacementsPerFrameCatchUp = Math.max(1, perf.timelineWorldPlacementsPerFrameCatchUp);
        perf.timelineWorldPlacementsPerContainerPerFrameCatchUp = Math.max(1, perf.timelineWorldPlacementsPerContainerPerFrameCatchUp);
        perf.timelineVisibilityServerTickMultiplierPlayback = Math.max(1, perf.timelineVisibilityServerTickMultiplierPlayback);
        perf.timelineVisibilityServerTickMultiplierScrubbing = Math.max(1, perf.timelineVisibilityServerTickMultiplierScrubbing);
        perf.timelineVisibilityServerTickMultiplierCatchUp = Math.max(1, perf.timelineVisibilityServerTickMultiplierCatchUp);
        return loaded;
    }

    /**
     * R4.6 / DIR-044-01 seasonBackend migration (idempotent).
     *
     * <ul>
     *   <li>Missing / null / blank → VIRTUAL (new installs and pre-field configs).</li>
     *   <li>Illegal values → VIRTUAL + warn.</li>
     *   <li>Explicit LEGACY preserved (cannot distinguish old auto-default vs user debug intent).</li>
     *   <li>VIRTUAL / legacy casing normalized to canonical uppercase.</li>
     * </ul>
     */
    static void migrateSeasonBackend(ConfigData loaded, JsonObject configJson) {
        if (loaded.debug == null) {
            loaded.debug = new ConfigData.DebugSettings();
        }
        String raw = loaded.debug.seasonBackend;
        boolean fieldPresent = configJson != null
                && configJson.has("debug")
                && configJson.get("debug").isJsonObject()
                && configJson.getAsJsonObject("debug").has("seasonBackend");
        var mode = com.director.season.SeasonBackend.parseConfiguredMode(raw, fieldPresent);
        String canonical = com.director.season.SeasonBackend.canonicalConfigValue(mode);
        if (!canonical.equals(raw)) {
            if (!fieldPresent || raw == null || raw.isBlank()) {
                LOGGER.info("[DirectorConfig] seasonBackend missing/blank — defaulting to VIRTUAL");
            } else if (!raw.equalsIgnoreCase("LEGACY") && !raw.equalsIgnoreCase("VIRTUAL")) {
                LOGGER.warn("[DirectorConfig] seasonBackend '{}' illegal — migrated to VIRTUAL", raw);
            } else {
                LOGGER.debug("[DirectorConfig] seasonBackend normalized {} -> {}", raw, canonical);
            }
            loaded.debug.seasonBackend = canonical;
        }
    }

    public static synchronized boolean reload() {
        try {
            currentConfig = readConfig(CONFIG_FILE);
            return true;
        } catch (IOException | RuntimeException e) {
            LOGGER.error("[Director] 重新加载配置失败", e);
            return false;
        }
    }

    public static synchronized boolean resetDefaults() {
        return saveAndPublish(new ConfigData());
    }

    public static synchronized boolean setDebugMode(boolean enabled) {
        var next = GSON.fromJson(GSON.toJson(currentConfig), ConfigData.class);
        next.debug.enableDebugMode = enabled;
        return saveAndPublish(next);
    }

    public static synchronized boolean saveConfig() {
        return saveAndPublish(currentConfig);
    }

    private static boolean saveAndPublish(ConfigData next) {
        try {
            AtomicFileWriter.writeString(CONFIG_FILE, GSON.toJson(next));
            currentConfig = next;
            return true;
        } catch (IOException | RuntimeException e) {
            LOGGER.error("[Director] 保存配置文件失败", e);
            return false;
        }
    }

    /**
     * 获取当前配置
     */
    public static ConfigData getConfig() {
        return currentConfig;
    }

    public static float getDefaultFrameRate() {
        float fps = currentConfig.ui.defaultFps;
        return isValidDefaultFrameRate(fps) ? fps : DEFAULT_FRAME_RATE;
    }

    public static boolean isAutoSaveEnabled() {
        return currentConfig.ui.autoSaveEnabled;
    }

    public static int getAutoSaveIntervalSeconds() {
        return Math.clamp(currentConfig.ui.autoSaveIntervalSeconds,
                MIN_AUTO_SAVE_INTERVAL_SECONDS, MAX_AUTO_SAVE_INTERVAL_SECONDS);
    }

    public static boolean isValidDefaultFrameRate(float fps) {
        return Float.isFinite(fps) && fps >= MIN_FRAME_RATE && fps <= MAX_FRAME_RATE;
    }

    public static boolean isValidAutoSaveIntervalSeconds(int seconds) {
        return seconds >= MIN_AUTO_SAVE_INTERVAL_SECONDS && seconds <= MAX_AUTO_SAVE_INTERVAL_SECONDS;
    }

    public static boolean isValidUiScale(float scale) {
        return Float.isFinite(scale) && scale >= MIN_UI_SCALE && scale <= MAX_UI_SCALE;
    }

    public static float getUiScale() {
        float scale = currentConfig.ui.uiScale;
        return isValidUiScale(scale) ? scale : DEFAULT_UI_SCALE;
    }

    /**
     * 更新并持久化通用设置（保留当前界面缩放倍率）。
     */
    public static synchronized boolean updateUISettings(float defaultFps, boolean autoSaveEnabled, int autoSaveIntervalSeconds) {
        return updateUISettings(defaultFps, autoSaveEnabled, autoSaveIntervalSeconds, getUiScale());
    }

    /**
     * 更新并持久化通用设置（含界面缩放倍率）。保存失败时恢复调用前的内存值。
     */
    public static synchronized boolean updateUISettings(float defaultFps, boolean autoSaveEnabled, int autoSaveIntervalSeconds, float uiScale) {
        if (!isValidDefaultFrameRate(defaultFps) || !isValidAutoSaveIntervalSeconds(autoSaveIntervalSeconds) || !isValidUiScale(uiScale)) {
            return false;
        }

        ConfigData.UISettings ui = currentConfig.ui;
        float previousFps = ui.defaultFps;
        boolean previousAutoSaveEnabled = ui.autoSaveEnabled;
        int previousInterval = ui.autoSaveIntervalSeconds;
        float previousUiScale = ui.uiScale;
        ui.defaultFps = defaultFps;
        ui.autoSaveEnabled = autoSaveEnabled;
        ui.autoSaveIntervalSeconds = autoSaveIntervalSeconds;
        ui.uiScale = uiScale;
        if (saveConfig()) {
            return true;
        }

        ui.defaultFps = previousFps;
        ui.autoSaveEnabled = previousAutoSaveEnabled;
        ui.autoSaveIntervalSeconds = previousInterval;
        ui.uiScale = previousUiScale;
        return false;
    }

    /**
     * 检查是否启用调试模式
     */
    public static boolean isDebugMode() {
        return currentConfig.debug.enableDebugMode;
    }

    /**
     * 检查是否启用模组兼容性检查
     */
    public static boolean isModCompatibilityEnabled() {
        return currentConfig.compatibility.checkModCompatibility;
    }
    
    /**
     * 获取必需模组列表
     */
    public static String[] getRequiredMods() {
        return currentConfig.compatibility.requiredMods;
    }
    
    /**
     * 获取可选模组列表
     */
    public static String[] getOptionalMods() {
        return currentConfig.compatibility.optionalMods;
    }
}
