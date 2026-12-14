package com.director.core.animation.effect.ui;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

/**
 * 特效 UI 工具类
 * 
 * <p>提供通用的参数读取和 UI 渲染辅助方法，减少每个特效写 UI 的重复代码。
 * 
 * @author Director Team
 * @version 1.0
 */
public final class EffectUIUtils {
    
    private static final Logger LOGGER = LoggerFactory.getLogger(EffectUIUtils.class);
    
    private EffectUIUtils() {}
    private static float finite(float value, float fallback) {
        return Float.isFinite(value) ? value : fallback;
    }
    public static float getFloat(Map<String, Object> params, String key, float def, float min, float max) {
        return Math.clamp(getFloat(params, key, def), min, max);
    }
    
    /**
     * 安全获取浮点参数
     * 
     * @param params 参数 Map
     * @param key 参数键
     * @param def 默认值
     * @return 参数值或默认值
     */
    public static float getFloat(Map<String, Object> params, String key, float def) {
        if (params == null) return def;
        Object v = params.get(key);
        switch (v) {
            case null -> {
                return def;
            }
            case Number n -> {
                return finite(n.floatValue(), def);
            }
            case String s -> {
                try {
                    return finite(Float.parseFloat(s), def);
                } catch (NumberFormatException e) {
                    LOGGER.debug("Effect param {} parse float failed: {}", key, s);
                    return def;
                }
            }
            default -> {
            }
        }

        LOGGER.debug("Effect param {} type mismatch, expected Number or String, got: {}",
                   key, v.getClass().getSimpleName());
        return def;
    }
    
    /**
     * 安全获取布尔参数
     * 
     * @param params 参数 Map
     * @param key 参数键
     * @param def 默认值
     * @return 参数值或默认值
     */
    public static boolean getBoolean(Map<String, Object> params, String key, boolean def) {
        if (params == null) return def;
        Object v = params.get(key);
        switch (v) {
            case null -> {
                return def;
            }
            case Boolean b -> {
                return b;
            }
            case String s -> {
                return "true".equalsIgnoreCase(s) || (!"false".equalsIgnoreCase(s) && def);
            }
            default -> {
            }
        }

        LOGGER.debug("Effect param {} type mismatch, expected Boolean or String, got: {}",
                   key, v.getClass().getSimpleName());
        return def;
    }
    
    /**
     * 安全获取整数参数
     * 
     * @param params 参数 Map
     * @param key 参数键
     * @param def 默认值
     * @return 参数值或默认值
     */
    public static int getInt(Map<String, Object> params, String key, int def) {
        if (params == null) return def;
        Object v = params.get(key);
        switch (v) {
            case null -> {
                return def;
            }
            case Number n -> {
                double value = n.doubleValue();
                return Double.isFinite(value) ? (int) value : def;
            }
            case String s -> {
                try {
                    return Integer.parseInt(s);
                } catch (NumberFormatException e) {
                    LOGGER.debug("Effect param {} parse int failed: {}", key, s);
                    return def;
                }
            }
            default -> {
            }
        }

        LOGGER.debug("Effect param {} type mismatch, expected Number or String, got: {}",
                   key, v.getClass().getSimpleName());
        return def;
    }
    
    /**
     * 安全获取字符串参数
     * 
     * @param params 参数 Map
     * @param key 参数键
     * @param def 默认值
     * @return 参数值或默认值
     */
    public static String getString(Map<String, Object> params, String key, String def) {
        if (params == null) return def;
        Object v = params.get(key);
        return v == null ? def : v.toString();
    }
}

