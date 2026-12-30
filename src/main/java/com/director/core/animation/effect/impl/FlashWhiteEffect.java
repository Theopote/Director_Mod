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
 * 方块出现瞬间的闪白高光效果。
 * 
 * <p>
 * 参数：
 * <ul>
 * <li>intensity (float, 默认 1.0) 决定粒子数量</li>
 * </ul>
 * 
 * @author Director Team
 * @version 1.0
 */
public class FlashWhiteEffect implements IBlockEffect {

    @Override
    public void render(ClientWorld world,
            BlockAnimationSnapshot snapshot,
            float t,
            EffectInstance inst,
            Random ignored) {

        BlockPos pos = snapshot.getPos();

        // t: [0,1]，只在前 0.3 内明显
        if (t > 0.3f) {
            return;
        }

        float intensity = EffectUIUtils.getFloat(inst.getParams(), "intensity", 1.0f, 0f, 5f);
        if (intensity <= 0f) {
            return;
        }

        // t 越接近 0，闪得越猛
        float fade = 1.0f - (t / 0.3f);
        if (fade <= 0)
            return;

        int baseCount = Math.clamp(Math.max(1, (int) (4 * intensity * fade)), 0, 40);
        if (baseCount <= 0) {
            return;
        }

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
        for (int i = 0; i < baseCount; i++) {
            double ox = center.x + (deterministicRandom.nextDouble() - 0.5) * 0.6;
            double oy = center.y + (deterministicRandom.nextDouble() - 0.5) * 0.6;
            double oz = center.z + (deterministicRandom.nextDouble() - 0.5) * 0.6;

            if (!com.director.core.animation.effect.BlockParticleBudget.acquire(world)) {
                break;
            }
            particleManager.addParticle(
                    ParticleTypes.CRIT,
                    ox, oy, oz,
                    0.0, 0.02, 0.0);
        }
    }

    @Override
    public Map<String, Object> getDefaultParams() {
        Map<String, Object> params = new HashMap<>();
        params.put("intensity", 1.0f);
        return params;
    }

    @Override
    public boolean renderUI(Map<String, Object> params) {
        if (!EffectUIHelper.isUIAvailable()) {
            return false; // UI 不可用
        }

        boolean modified = false;

        EffectUIHelper.label(EffectUiI18n.section(EffectType.FLASH_WHITE));

        float intensity = EffectUIUtils.getFloat(params, "intensity", 1.0f, 0f, 5f);
        float[] intensityArr = { intensity };
        if (EffectUIHelper.dragFloat(EffectUiI18n.intensity(), intensityArr, 0.1f, 0.0f, 5.0f, "%.1f")) {
            params.put("intensity", intensityArr[0]);
            modified = true;
        }
        if (EffectUIHelper.isItemHovered()) {
            EffectUIHelper.setTooltip(EffectUiI18n.flashIntensityTooltip());
        }

        return modified;
    }
}
