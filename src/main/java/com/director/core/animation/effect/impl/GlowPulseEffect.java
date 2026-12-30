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
 * 脉冲发光：用少量“光点 + 轻雾”模拟方块出现时的短暂发光脉冲。
 *
 * <p>
 * 注意：当前 Effect API 不直接修改渲染材质/光照，因此使用粒子来表现“发光感”。
 * </p>
 *
 * <p>
 * 参数：
 * </p>
 * <ul>
 * <li>intensity (float, 默认 0.6) - 强度（粒子数量倍率）</li>
 * <li>radius (float, 默认 0.45) - 扩散半径</li>
 * <li>pulseCount (int, 默认 2) - 一个窗口内脉冲次数</li>
 * <li>cloud (boolean, 默认 false) - 是否附加少量 CLOUD 粒子增强“发光雾”</li>
 * </ul>
 */
public class GlowPulseEffect implements IBlockEffect {
    private static final boolean DEFAULT_CLOUD = false;
    private static final int DEFAULT_PULSECOUNT = 2;
    private static final float DEFAULT_RADIUS = 0.45f;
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
        int pulseCount = Math.clamp(EffectUIUtils.getInt(inst.getParams(), "pulseCount", DEFAULT_PULSECOUNT), 1, 10);
        boolean cloud = EffectUIUtils.getBoolean(inst.getParams(), "cloud", DEFAULT_CLOUD);

        // 脉冲：0..1 内做 pulseCount 次 sin 波
        double wave = Math.sin(t * Math.PI * 2.0 * pulseCount);
        double pulse = inst.getTriggerMode() == EffectInstance.TriggerMode.ONE_SHOT ? 1 : Math.max(0.0, wave);

        // 强度随脉冲衰减：避免持续刷
        int base = (int) Math.round((2.0 + 5.0 * pulse) * intensity);
        int count = Math.clamp(Math.max(1, Math.min(base, 12)), 0, 40);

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

        boolean exhausted = false;
        for (int i = 0; i < count; i++) {
            double ox = cx + (deterministicRandom.nextDouble() - 0.5) * radius * 2.0;
            double oy = cy + (deterministicRandom.nextDouble() - 0.5) * radius * 1.2;
            double oz = cz + (deterministicRandom.nextDouble() - 0.5) * radius * 2.0;

            double vx = (deterministicRandom.nextDouble() - 0.5) * 0.01;
            double vy = 0.01 + deterministicRandom.nextDouble() * 0.02;
            double vz = (deterministicRandom.nextDouble() - 0.5) * 0.01;

            // ✅ 修复：使用 TOTEM_OF_UNDYING 粒子来模拟脉冲发光效果（绿色发光粒子，更适合脉冲效果）
            if (!com.director.core.animation.effect.BlockParticleBudget.acquire(world)) {
                exhausted = true;
                break;
            }
            particleManager.addParticle(ParticleTypes.TOTEM_OF_UNDYING, ox, oy, oz, vx, vy, vz);
        }

        // 额外雾化：非常克制
        if (!exhausted && cloud && pulse > 0.55) {
            int cloudCount = Math.max(0, Math.min(1, Math.round(intensity)));
            for (int i = 0; i < cloudCount; i++) {
                double ox = cx + (deterministicRandom.nextDouble() - 0.5) * 0.3;
                double oy = cy + (deterministicRandom.nextDouble() - 0.5) * 0.3;
                double oz = cz + (deterministicRandom.nextDouble() - 0.5) * 0.3;
                if (!com.director.core.animation.effect.BlockParticleBudget.acquire(world)) {
                    break;
                }
                particleManager.addParticle(ParticleTypes.CLOUD, ox, oy, oz, 0.0, 0.0, 0.0);
            }
        }
    }

    @Override
    public Map<String, Object> getDefaultParams() {
        Map<String, Object> params = new HashMap<>();
        // 默认更“克制”：强度更低，且默认不附加 CLOUD
        params.put("intensity", DEFAULT_INTENSITY);
        params.put("radius", DEFAULT_RADIUS);
        params.put("pulseCount", DEFAULT_PULSECOUNT);
        params.put("cloud", DEFAULT_CLOUD);
        return params;
    }

    @Override
    public boolean renderUI(Map<String, Object> params) {
        if (!EffectUIHelper.isUIAvailable()) {
            return false;
        }
        boolean modified = false;

        EffectUIHelper.label(EffectUiI18n.section(EffectType.GLOW_PULSE));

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

        int pulseCount = Math.clamp(EffectUIUtils.getInt(params, "pulseCount", DEFAULT_PULSECOUNT), 1, 10);
        float[] pulseAsFloat = { (float) pulseCount };
        if (EffectUIHelper.dragFloat(EffectUiI18n.pulseCount(), pulseAsFloat, 1.0f, 1.0f, 10.0f, "%.0f")) {
            params.put("pulseCount", Math.max(1, Math.round(pulseAsFloat[0])));
            modified = true;
        }

        boolean cloud = EffectUIUtils.getBoolean(params, "cloud", DEFAULT_CLOUD);
        boolean[] cloudArr = { cloud };
        if (EffectUIHelper.checkbox(EffectUiI18n.cloud(), cloudArr)) {
            params.put("cloud", cloudArr[0]);
            modified = true;
        }

        return modified;
    }
}
