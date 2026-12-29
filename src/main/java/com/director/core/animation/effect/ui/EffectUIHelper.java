package com.director.core.animation.effect.ui;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * 特效 UI 渲染辅助类
 *
 * <p>提供反射方式访问 UI 框架的方法，避免 core 包直接依赖 UI 包。
 * 如果 UI 类不可用，方法会安全地返回默认值。
 *
 * <p>Phase 2.10-F.2 (F0-P1-01): 修复 {@code UITheme$DarkTheme} 嵌套类反射查询，
 * 并缓存反射方法句柄，避免每帧重复查找。
 */
public final class EffectUIHelper {

    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(EffectUIHelper.class);

    private static Class<?> uiThemeClass;
    private static Class<?> imGuiClass;
    private static Integer textSelectedColor;
    private static Method labelMethod;
    private static Method dragFloatMethod;
    private static Method checkboxMethod;
    private static Method setTooltipMethod;
    private static Method isItemHoveredMethod;
    private static Constructor<?> imBooleanCtor;
    private static Method imBooleanGetMethod;
    private static boolean attempted = false;
    private static boolean initialized = false;

    private EffectUIHelper() {}

    private static void initialize() {
        if (attempted) return;
        attempted = true;

        try {
            uiThemeClass = Class.forName("com.director.ui.theme.UITheme");
            imGuiClass = Class.forName("imgui.ImGui");
            Class<?> darkThemeClass = Class.forName("com.director.ui.theme.UITheme$DarkTheme");
            textSelectedColor = darkThemeClass.getField("TEXT_SELECTED").getInt(null);

            labelMethod = uiThemeClass.getMethod("label", String.class, int.class);
            dragFloatMethod = imGuiClass.getMethod(
                    "dragFloat", String.class, float[].class, float.class, float.class, float.class, String.class);
            Class<?> imBooleanClass = Class.forName("imgui.type.ImBoolean");
            imBooleanCtor = imBooleanClass.getConstructor(boolean.class);
            imBooleanGetMethod = imBooleanClass.getMethod("get");
            checkboxMethod = imGuiClass.getMethod("checkbox", String.class, imBooleanClass);
            setTooltipMethod = imGuiClass.getMethod("setTooltip", String.class);
            isItemHoveredMethod = imGuiClass.getMethod("isItemHovered");
            initialized = true;
        } catch (Exception e) {
            // Bounded one-time diagnostic (never spams per frame, never silently hides failures)
            LOGGER.warn("[EffectUIHelper] UI reflection unavailable: {}", e.toString());
            initialized = false;
        }
    }

    /** 渲染标签 */
    public static void label(String text, int color) {
        initialize();
        if (!initialized || labelMethod == null) return;
        try {
            labelMethod.invoke(null, text, color);
        } catch (Exception ignored) {
        }
    }

    /** 渲染标签（使用默认选中颜色） */
    public static void label(String text) {
        initialize();
        if (!initialized || textSelectedColor == null) return;
        label(text, textSelectedColor);
    }

    /** 渲染浮点数拖拽控件 */
    public static boolean dragFloat(String label, float[] value, float speed, float min, float max, String format) {
        initialize();
        if (!initialized || dragFloatMethod == null) return false;
        try {
            return (Boolean) dragFloatMethod.invoke(null, label, value, speed, min, max, format);
        } catch (Exception e) {
            return false;
        }
    }

    /** 渲染复选框 */
    public static boolean checkbox(String label, boolean[] value) {
        initialize();
        if (!initialized || checkboxMethod == null || imBooleanCtor == null || imBooleanGetMethod == null) return false;
        try {
            Object imBoolean = imBooleanCtor.newInstance(value[0]);
            boolean result = (Boolean) checkboxMethod.invoke(null, label, imBoolean);
            value[0] = (Boolean) imBooleanGetMethod.invoke(imBoolean);
            return result;
        } catch (Exception e) {
            return false;
        }
    }

    /** 显示工具提示 */
    public static void setTooltip(String text) {
        initialize();
        if (!initialized || setTooltipMethod == null) return;
        try {
            setTooltipMethod.invoke(null, text);
        } catch (Exception ignored) {
        }
    }

    /** 检查是否悬停 */
    public static boolean isItemHovered() {
        initialize();
        if (!initialized || isItemHoveredMethod == null) return false;
        try {
            return (Boolean) isItemHoveredMethod.invoke(null);
        } catch (Exception e) {
            return false;
        }
    }

    /** 检查 UI 类是否可用 */
    public static boolean isUIAvailable() {
        initialize();
        return initialized;
    }
}
