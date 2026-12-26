package com.director.ui.imgui;

import com.director.ui.theme.UITheme;
import imgui.ImFont;
import imgui.ImFontAtlas;
import imgui.ImFontConfig;
import imgui.ImGuiIO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;

/**
 * Director ImGui 字体管理器
 * <p>
 * 负责加载和管理 ImGui 使用的所有字体，包括：
 * - 拉丁/数字基础字体（优先加载可选的 Inter-Regular.ttf，缺省回退至 NotoSansSC-Regular.ttf；
 *   使用 15px 视觉等高字号 + 水平 2x 过采样，提升英文与数字锐度）
 * - 中文字体（合并模式）- Noto Sans SC（16px + 像素对齐 + 轻微笔划增强，兼顾清晰度与 150% 缩放下的图集显存上限）
 * - 图标字体（合并模式）- director.ttf 自定义图标（码位 U+F000–U+F0A1）
 *
 * @version 2.2 (支持界面缩放热重载、拉丁/中文视觉等高与过采样优化)
 * @since 2025-10-18
 */
public class ImGuiFontManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("Director-FontManager");
    private static final String LOG_PREFIX = "[Director][Font]";

    public static final float MIN_UI_SCALE = 0.75f;
    public static final float MAX_UI_SCALE = 2.0f;

    // 字体资源路径
    private static final String FONT_PATH_PREFIX = "/assets/director/fonts/";
    /** 可选西文字体：若资源目录存在 Inter-Regular.ttf 则优先用于拉丁/数字，否则自动回退至 NotoSansSC-Regular.ttf。 */
    private static final String OPTIONAL_LATIN_FONT = "Inter-Regular.ttf";
    private static final String CHINESE_FONT = "NotoSansSC-Regular.ttf";
    private static final String ICON_FONT = "director.ttf";

    private static volatile float currentScale = 1.0f;

    /**
     * 按 100% 缩放初始化所有字体。
     */
    public static void initializeFonts(ImGuiIO io) {
        initializeFonts(io, 1.0f);
    }

    /**
     * 按指定界面缩放倍率初始化（或热重建）所有字体。
     *
     * @param io      ImGuiIO 实例
     * @param uiScale 界面缩放倍率（自动钳制在 0.75 ~ 2.0）
     */
    public static void initializeFonts(ImGuiIO io, float uiScale) {
        float scale = clampScale(uiScale);
        float latinSize = scaledFontSize(UITheme.FontSize.LATIN_OPTICAL, scale);
        float cjkSize = scaledFontSize(UITheme.FontSize.DEFAULT, scale);
        float iconSize = scaledFontSize(UITheme.FontSize.ICON, scale);

        try {
            final ImFontAtlas fontAtlas = io.getFonts();

            // 关键：清理默认字体/残留字体，避免出现“默认字体仍在使用，合并字体不生效”的情况。
            // 在 Minecraft + ImGui 的生命周期里，字体图集可能因为重初始化/缩放热重载而残留。
            try {
                fontAtlas.clear();
            } catch (Throwable t) {
                try { fontAtlas.clearFonts(); } catch (Throwable ignored) {}
                try { fontAtlas.clearTexData(); } catch (Throwable ignored) {}
            }

            // 第一步：加载基础拉丁/数字字体（15px × scale，水平 2x 过采样）
            ImFont baseFont = loadLatinBaseFont(fontAtlas, latinSize);

            if (baseFont == null) {
                LOGGER.warn("[Director] 基础字体加载失败，回退至 ImGui 默认字体");
                baseFont = fontAtlas.addFontDefault();
            } else {
                // 第二步：合并中文与全角标点（16px × scale，像素对齐 + 轻微笔划对比度增强）
                boolean cjkMerged = loadChineseMergedFont(fontAtlas, cjkSize);
                if (!cjkMerged) {
                    LOGGER.warn("[Director] 中文字形合并失败，中文可能显示为方框");
                }
            }

            try {
                io.setFontDefault(baseFont);
            } catch (Throwable t) {
                LOGGER.warn("{} setFontDefault failed: {}", LOG_PREFIX, t.getMessage());
            }

            // 第三步：以合并模式加载自定义图标字体
            boolean iconFontLoaded = loadIconFont(fontAtlas, iconSize);
            if (!iconFontLoaded) {
                LOGGER.error("[Director] ❌ 图标字体加载失败！请确认 {} 存在", FONT_PATH_PREFIX + ICON_FONT);
            }

            // 第四步：构建字体图集
            if (!io.getFonts().isBuilt()) {
                io.getFonts().build();
            }

            currentScale = scale;
            UITheme.setUiScale(scale);
            LOGGER.info("[Director] 字体图集构建完成 (scale={}%, latin={}px, cjk={}px, icon={}px)",
                    Math.round(scale * 100f), (int) latinSize, (int) cjkSize, (int) iconSize);
        } catch (Exception e) {
            LOGGER.error("[Director] 字体初始化过程中发生错误", e);
            io.getFonts().addFontDefault();
            io.getFonts().build();
        }
    }

    public static float getCurrentScale() {
        return currentScale;
    }

    public static float clampScale(float uiScale) {
        if (!Float.isFinite(uiScale)) {
            return 1.0f;
        }
        return Math.clamp(uiScale, MIN_UI_SCALE, MAX_UI_SCALE);
    }

    public static float scaledFontSize(float basePx, float uiScale) {
        return Math.max(8.0f, Math.round(basePx * clampScale(uiScale)));
    }

    /**
     * 加载拉丁与基本数字作为基础字体：优先使用可选的 Inter-Regular.ttf，不存在时回退至 NotoSansSC-Regular.ttf。
     * 仅加载 0x0020–0x00FF 范围，可安全开启 OversampleH=2 提升英文数字清晰度而几乎不占图集显存。
     */
    private static ImFont loadLatinBaseFont(ImFontAtlas fontAtlas, float fontSize) {
        final ImFontConfig latinConfig = new ImFontConfig();
        latinConfig.setOversampleH(2);
        latinConfig.setOversampleV(1);
        latinConfig.setPixelSnapH(true);

        final short[] latinRanges = new short[]{
            (short) 0x0020, (short) 0x00FF,  // 基本拉丁字符 (ASCII + Latin-1)
            0,
        };

        String latinResource = hasResource(FONT_PATH_PREFIX + OPTIONAL_LATIN_FONT)
                ? FONT_PATH_PREFIX + OPTIONAL_LATIN_FONT
                : FONT_PATH_PREFIX + CHINESE_FONT;

        return loadFontFromResources(
            fontAtlas,
            latinResource,
            fontSize,
            latinConfig,
            latinRanges,
            latinResource.endsWith(OPTIONAL_LATIN_FONT) ? "西文字体 (Inter)" : "拉丁基础字体 (NotoSansSC)"
        );
    }

    /**
     * 以合并模式加载中文与标点字形。
     * CJK 常用字超过 2 万个，保持 OversampleH=1/V=1 避免 150% 缩放时撑爆 GPU 最大纹理尺寸，
     * 同时开启 PixelSnapH 与轻微 RasterizerMultiply 防止小字号中文发虚。
     */
    private static boolean loadChineseMergedFont(ImFontAtlas fontAtlas, float fontSize) {
        final ImFontConfig cjkConfig = new ImFontConfig();
        cjkConfig.setMergeMode(true);
        cjkConfig.setOversampleH(1);
        cjkConfig.setOversampleV(1);
        cjkConfig.setPixelSnapH(true);
        cjkConfig.setRasterizerMultiply(1.06f);

        final short[] chineseGlyphRanges = new short[]{
            (short) 0x0370, (short) 0x03FF,  // 希腊字母与符号（Δ 等）
            (short) 0x2000, (short) 0x206F,  // 常规标点符号
            (short) 0x2190, (short) 0x21FF,  // 箭头符号（← ↑ → ↓ ↔）
            (short) 0x2200, (short) 0x22FF,  // 数学运算符（− ≤ ≥ ≈ ≠）
            (short) 0x2460, (short) 0x24FF,  // 带圈数字（①②③）
            (short) 0x25A0, (short) 0x27BF,  // 几何图形、杂项符号与装饰符（● ○ ◆ ▶ ◀ ★ ⚠ ✓）
            (short) 0x3000, (short) 0x303F,  // CJK 符号和标点
            (short) 0x4E00, (short) 0x9FFF,  // CJK 统一汉字（常用汉字）
            (short) 0xFF00, (short) 0xFFEF,  // 全角 ASCII、全角标点
            0,
        };

        ImFont merged = loadFontFromResources(
            fontAtlas,
            FONT_PATH_PREFIX + CHINESE_FONT,
            fontSize,
            cjkConfig,
            chineseGlyphRanges,
            "中文字体 (NotoSansSC)"
        );
        return merged != null;
    }

    /**
     * 加载自定义图标字体（合并模式，码位 U+F000–U+F0A1）。
     */
    private static boolean loadIconFont(ImFontAtlas fontAtlas, float fontSize) {
        final ImFontConfig iconConfig = new ImFontConfig();
        iconConfig.setMergeMode(true);
        iconConfig.setOversampleH(1);
        iconConfig.setOversampleV(1);
        iconConfig.setPixelSnapH(true);

        final short[] iconGlyphRanges = new short[]{
            (short) 0xF000,
            (short) 0xF0A1,
            0,
        };

        ImFont merged = loadFontFromResources(
            fontAtlas,
            FONT_PATH_PREFIX + ICON_FONT,
            fontSize,
            iconConfig,
            iconGlyphRanges,
            "Director 图标字体"
        );
        return merged != null;
    }

    private static boolean hasResource(String resourcePath) {
        return ImGuiFontManager.class.getResource(resourcePath) != null;
    }

    private static ImFont loadFontFromResources(
            ImFontAtlas fontAtlas,
            String resourcePath,
            float fontSize,
            ImFontConfig fontConfig,
            short[] glyphRanges,
            String fontName) {

        try (InputStream fontStream = ImGuiFontManager.class.getResourceAsStream(resourcePath)) {
            if (fontStream == null) {
                LOGGER.error("[Director] 找不到字体资源: {} ({})", resourcePath, fontName);
                return null;
            }

            byte[] fontBytes = fontStream.readAllBytes();
            if (fontBytes.length == 0) {
                LOGGER.error("[Director] 字体文件为空: {} ({})", resourcePath, fontName);
                return null;
            }

            ImFont font = fontAtlas.addFontFromMemoryTTF(fontBytes, fontSize, fontConfig, glyphRanges);
            LOGGER.info("[Director] 成功加载字体: {} ({}, {}px) - {} 字节",
                    fontName, resourcePath, (int) fontSize, fontBytes.length);
            return font;
        } catch (Exception e) {
            LOGGER.error("[Director] 加载字体失败: {} ({})", resourcePath, fontName, e);
            return null;
        }
    }
}
