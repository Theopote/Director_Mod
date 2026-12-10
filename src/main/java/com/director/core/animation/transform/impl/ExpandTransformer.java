package com.director.core.animation.transform.impl;

import com.director.core.animation.transform.ui.UIHelper;
import com.director.core.container.AnimationMode;
import com.director.i18n.TransformerUiI18n;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/**
 * 扩散动画变换器
 * 
 * <p>方块从中心向外扩散出现，模拟爆炸或生长效果。
 * 支持基于距离的排序和扩散速度控制。
 * 
 * @author Director Team
 * @version 1.0
 */
public class ExpandTransformer extends AbstractModeTransformer {

    public ExpandTransformer() {
        super(AnimationMode.EXPAND);
    }
    
    @Override
    public TransformResult transform(float progress, Map<String, Object> params, Random random) {
        TransformResult result = new TransformResult();
        float effectiveT = effectiveTime(progress, params);
        float radius = radius(params);
        if (getBooleanParam(params)) {
            float angle = random.nextFloat() * 360f;
            result.translateX = (float)(Math.cos(Math.toRadians(angle)) * radius * (1f - effectiveT));
            result.translateZ = (float)(Math.sin(Math.toRadians(angle)) * radius * (1f - effectiveT));
        }
        result.scaleX = result.scaleY = result.scaleZ = effectiveT;
        result.opacity = effectiveT;
        return result;
    }
    
    @Override
    public Map<String, Object> getDefaultParams() {
        Map<String, Object> params = new HashMap<>();
        params.put("expandSpeed", 1.0f);
        params.put("useDistance", true);
        return params;
    }
    
    @Override
    public String getRecommendedEasing() {
        return "EASE_OUT_CUBIC"; // 平滑扩散
    }
    
    // ========== 工具方法 ==========
    
    private float getFloatParam(Map<String, Object> params, String key, float defaultValue) {
        if (params == null) return defaultValue;
        Object val = params.get(key);
        switch (val) {
            case null -> {
                return defaultValue;
            }
            case Number number -> {
                return number.floatValue();
            }
            case String s -> {
                try {
                    return Float.parseFloat(s);
                } catch (NumberFormatException e) {
                    return defaultValue;
                }
            }
            default -> {
            }
        }
        return defaultValue;
    }
    
    private boolean getBooleanParam(Map<String, Object> params) {
        if (params == null) return true;
        Object val = params.get("useDistance");
        return switch (val) {
            case Boolean b -> b;
            case String s -> Boolean.parseBoolean(s);
            case null, default -> true;
        };
    }
    
    @Override
    public boolean renderUI(Map<String, Object> params) {
        if (!UIHelper.isUIAvailable()) {
            return false;
        }
        
        boolean modified = false;
        
        // 扩散参数
        UIHelper.label(TransformerUiI18n.section(AnimationMode.EXPAND));
        
        // 扩散速度
        float expandSpeed = getFloatParam(params, "expandSpeed", 1.0f);
        float[] speedArray = {expandSpeed};
        if (UIHelper.dragFloat(TransformerUiI18n.expandSpeed(), speedArray, 0.1f, 0.1f, 5.0f, "%.1f")) {
            params.put("expandSpeed", speedArray[0]);
            modified = true;
        }
        
        // 基于距离
        boolean useDistance = getBooleanParam(params);
        boolean[] useDistanceArray = {useDistance};
        if (UIHelper.checkbox(TransformerUiI18n.useDistance(), useDistanceArray)) {
            params.put("useDistance", useDistanceArray[0]);
            modified = true;
        }
        UIHelper.setTooltip(TransformerUiI18n.useDistanceTooltip());
        
        return modified;
    }
    
    /**
     * 应用变换到参数 Map（新 API）
     * 
     * <p>从中心扩散并放大：随机方向扩散 + 缩放
     */
    @Override
    public void apply(float easedT, Map<String, Object> params, Random random) {
        float effectiveT = effectiveTime(easedT, params);
        float dx = 0f, dz = 0f;
        if (getBooleanParam(params)) {
            float angle = random.nextFloat() * 360f;
            float radius = radius(params);
            dx = (float)(Math.cos(Math.toRadians(angle)) * radius * (1f - effectiveT));
            dz = (float)(Math.sin(Math.toRadians(angle)) * radius * (1f - effectiveT));
        }
        params.put("dx", dx);
        params.put("dy", 0f);
        params.put("dz", dz);
        params.put("yaw", 0f);
        params.put("pitch", 0f);
        params.put("roll", 0f);
        params.put("scale", effectiveT);
        params.put("alpha", effectiveT);
    }
    private float effectiveTime(float progress, Map<String,Object> params) {
        float speed = getFloatParam(params, "expandSpeed", 1f);
        if (!Float.isFinite(speed)) speed = 1f;
        float t = Float.isFinite(progress) ? Math.clamp(progress, 0f, 1f) : 0f;
        return Math.min(1f, t * Math.clamp(speed, .1f, 5f));
    }

    private float radius(Map<String,Object> params) {
        float radius = getFloatParam(params, "radius", .5f);
        return Float.isFinite(radius) ? radius : .5f;
    }
}

