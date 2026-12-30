package com.director.core.animation.effect.impl;

import com.director.core.animation.BlockAnimationSnapshot;
import com.director.core.animation.effect.EffectInstance;
import com.director.core.animation.effect.IBlockEffect;
import com.director.core.animation.effect.EffectType;
import com.director.core.animation.effect.ui.EffectUIHelper;
import com.director.core.animation.effect.ui.EffectUIUtils;
import com.director.i18n.EffectUiI18n;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.particle.ParticleManager;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/**
 * 魔法光焰特效：围绕方块中心缓慢旋转的光点（低频、可持续）。
 *
 * <p>
 * 为了兼容不同 MC 版本，这里使用 END_ROD 粒子模拟“魔法光焰”。
 * </p>
 *
 * <p>
 * 参数：
 * </p>
 * <ul>
 * <li>intensity (float, 默认 0.6) - 粒子数量倍率</li>
 * <li>radius (float, 默认 0.5) - 环绕半径</li>
 * <li>height (float, 默认 0.45) - 竖直抖动范围</li>
 * <li>spinSpeed (float, 默认 1.2) - 旋转速度（圈/秒，近似）</li>
 * </ul>
 */
public class MagicFlareEffect implements IBlockEffect {
    private static final float DEFAULT_SPINSPEED = 1.2f;
    private static final float DEFAULT_HEIGHT = 0.45f;
    private static final float DEFAULT_RADIUS = 0.5f;
    private static final float DEFAULT_INTENSITY = 0.6f;

    @Override
    public void render(ClientWorld world, BlockAnimationSnapshot snapshot, float t, EffectInstance inst,
            Random ignored) {
        if (world == null || snapshot == null || inst == null) {
            return;
        }

        BlockPos pos = snapshot.getPos();

        float intensity = EffectUIUtils.getFloat(inst.getParams(), "intensity", DEFAULT_INTENSITY, 0f, 5f);
        if (intensity <= 0f) {
            return;
        }
        float radius = EffectUIUtils.getFloat(inst.getParams(), "radius", DEFAULT_RADIUS, .05f, 2f);
        float height = EffectUIUtils.getFloat(inst.getParams(), "height", DEFAULT_HEIGHT, 0f, 2f);
        float spinSpeed = EffectUIUtils.getFloat(inst.getParams(), "spinSpeed", DEFAULT_SPINSPEED, 0f, 10f);

        // 轻量：每帧只刷少量粒子（连续触发也不会炸）
        int count = Math.clamp(Math.max(1, Math.min(3, (int) Math.ceil(1.5f * intensity))), 0, 40);

        if (!com.director.core.animation.effect.BlockParticleBudget.canAcquire(world)) {
            com.director.client.debug.DirectorPerformanceDiagnostics.get().recordEffectBudgetFastSkip();
            return;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.particleManager == null) {
            return;
        }
        ParticleManager particleManager = client.particleManager;

        Random deterministicRandom = EffectPositionResolver.reusableDeterministicRandom(pos, t, inst);
        var center = EffectPositionResolver.resolveBlockCenter(snapshot);
        double cx = center.x;
        double cy = center.y;
        double cz = center.z;

        // 使用 t 做相位，让同一个方块在一个动画窗口内呈现“旋转感”
        double baseAngle = (t * (Math.PI * 2.0) * spinSpeed);

        for (int i = 0; i < count; i++) {
            double jitter = (deterministicRandom.nextDouble() - 0.5) * 0.35;
            double a = baseAngle + jitter + i * (Math.PI * 2.0 / count);

            double r = radius * (0.85 + deterministicRandom.nextDouble() * 0.3);
            double ox = cx + Math.cos(a) * r;
            double oz = cz + Math.sin(a) * r;
            double oy = cy + (deterministicRandom.nextDouble() - 0.5) * height;

            // 轻微上飘 + 环绕切向速度
            double vx = -Math.sin(a) * 0.01;
            double vz = Math.cos(a) * 0.01;
            double vy = 0.01 + deterministicRandom.nextDouble() * 0.01;

            // ✅ 修复：使用 ENCHANT 粒子来模拟魔法光焰效果（紫色魔法粒子）
            if (!com.director.core.animation.effect.BlockParticleBudget.acquire(world)) {
                break;
            }
            particleManager.addParticle(ParticleTypes.ENCHANT, ox, oy, oz, vx, vy, vz);
        }
    }

    @Override
    public Map<String, Object> getDefaultParams() {
        Map<String, Object> params = new HashMap<>();
        // 默认更“克制”：强度更低、半径更小、抖动更少
        params.put("intensity", DEFAULT_INTENSITY);
        params.put("radius", DEFAULT_RADIUS);
        params.put("height", DEFAULT_HEIGHT);
        params.put("spinSpeed", DEFAULT_SPINSPEED);
        return params;
    }

    @Override
    public boolean renderUI(Map<String, Object> params) {
        if (!EffectUIHelper.isUIAvailable()) {
            return false;
        }
        boolean modified = false;

        EffectUIHelper.label(EffectUiI18n.section(EffectType.MAGIC_FLARE));

        float intensity = EffectUIUtils.getFloat(params, "intensity", DEFAULT_INTENSITY, 0f, 5f);
        float[] intensityArr = { intensity };
        if (EffectUIHelper.dragFloat(EffectUiI18n.intensity(), intensityArr, 0.1f, 0.0f, 5.0f, "%.1f")) {
            params.put("intensity", intensityArr[0]);
            modified = true;
        }

        float radius = EffectUIUtils.getFloat(params, "radius", DEFAULT_RADIUS, .05f, 2f);
        float[] radiusArr = { radius };
        if (EffectUIHelper.dragFloat(EffectUiI18n.radius(), radiusArr, 0.02f, 0.05f, 2.0f, "%.2f")) {
            params.put("radius", radiusArr[0]);
            modified = true;
        }

        float height = EffectUIUtils.getFloat(params, "height", DEFAULT_HEIGHT, 0f, 2f);
        float[] heightArr = { height };
        if (EffectUIHelper.dragFloat(EffectUiI18n.heightJitter(), heightArr, 0.02f, 0.0f, 2.0f, "%.2f")) {
            params.put("height", heightArr[0]);
            modified = true;
        }

        float spinSpeed = EffectUIUtils.getFloat(params, "spinSpeed", DEFAULT_SPINSPEED, 0f, 10f);
        float[] speedArr = { spinSpeed };
        if (EffectUIHelper.dragFloat(EffectUiI18n.spinSpeed(), speedArr, 0.1f, 0.0f, 10.0f, "%.1f")) {
            params.put("spinSpeed", speedArr[0]);
            modified = true;
        }

        return modified;
    }
}
