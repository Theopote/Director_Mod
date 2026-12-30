package com.director.core.animation.effect.impl;

import com.director.core.animation.BlockAnimationSnapshot;
import com.director.core.animation.effect.EffectInstance;
import com.director.core.animation.effect.IBlockEffect;
import com.director.core.animation.effect.EffectType;
import com.director.core.animation.effect.ui.EffectUIHelper;
import com.director.core.animation.effect.ui.EffectUIUtils;
import com.director.i18n.EffectUiI18n;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.particle.ParticleManager;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.particle.BlockStateParticleEffect;
import net.minecraft.particle.ParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/**
 * 落地烟尘爆裂特效。
 * 
 * <p>
 * 参数：
 * <ul>
 * <li>intensity (float, 默认 1.0) 决定烟尘数量</li>
 * <li>radius (float, 默认 0.6) 决定散射半径</li>
 * </ul>
 * 
 * <p>
 * 典型场景：方块"掉落/升起"结束时，在底部蹦起一点灰尘。
 * 这里假定你多数情况把效果挂在动画开始附近；
 * 如果你要"落地时爆尘"，可以让 UI 把 startOffset 设置为 config.getDuration() 附近。
 * 
 * @author Director Team
 * @version 1.0
 */
public class DustBurstEffect implements IBlockEffect {

    @Override
    public void render(ClientWorld world,
            BlockAnimationSnapshot snapshot,
            float t,
            EffectInstance inst,
            Random ignored) {

        BlockPos pos = snapshot.getPos();
        BlockState state = snapshot.getBlockState();

        // CONTINUOUS 模式只在前 40% 的时间里触发；ONE_SHOT 模式 t=0 始终触发
        if (inst.getTriggerMode() != EffectInstance.TriggerMode.ONE_SHOT && t > 0.4f) {
            return;
        }

        float intensity = EffectUIUtils.getFloat(inst.getParams(), "intensity", 1.0f, 0f, 5f);
        if (intensity <= 0f) {
            return;
        }
        float radius = EffectUIUtils.getFloat(inst.getParams(), "radius", 0.6f, .1f, 3f);

        // t 越小爆得越猛；ONE_SHOT 时 t=0.0f，burstPhase=1.0f
        float burstPhase = 1.0f - (t / 0.4f);
        if (burstPhase <= 0f) {
            return;
        }

        int count = Math.clamp(Math.max(2, (int) (12 * intensity * burstPhase)), 0, 40);
        if (count <= 0) {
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

        // 使用方块本身材质的粒子效果，如果取不到就退回 POOF
        ParticleEffect effect;
        try {
            effect = new BlockStateParticleEffect(
                    ParticleTypes.BLOCK,
                    state);
        } catch (Exception e) {
            effect = ParticleTypes.POOF;
        }

        Random deterministicRandom = EffectPositionResolver.reusableDeterministicRandom(pos, t, inst);
        var base = EffectPositionResolver.resolveBlockBase(snapshot, 0.01);
        double baseX = base.x;
        double baseY = base.y;
        double baseZ = base.z;

        for (int i = 0; i < count; i++) {
            double angle = deterministicRandom.nextDouble() * Math.PI * 2;
            double r = radius * deterministicRandom.nextDouble();

            double ox = baseX + Math.cos(angle) * r;
            double oz = baseZ + Math.sin(angle) * r;
            double oy = baseY + deterministicRandom.nextDouble() * 0.2;

            double vx = (ox - baseX) * 0.15;
            double vy = 0.1 + deterministicRandom.nextDouble() * 0.1;
            double vz = (oz - baseZ) * 0.15;

            if (!com.director.core.animation.effect.BlockParticleBudget.acquire(world)) {
                break;
            }
            particleManager.addParticle(effect, ox, oy, oz, vx, vy, vz);
        }
    }

    @Override
    public Map<String, Object> getDefaultParams() {
        Map<String, Object> params = new HashMap<>();
        params.put("intensity", 1.0f);
        params.put("radius", 0.6f);
        return params;
    }

    @Override
    public boolean renderUI(Map<String, Object> params) {
        if (!EffectUIHelper.isUIAvailable()) {
            return false; // UI 不可用
        }

        boolean modified = false;

        EffectUIHelper.label(EffectUiI18n.section(EffectType.DUST_BURST));

        // 强度参数
        float intensity = EffectUIUtils.getFloat(params, "intensity", 1.0f, 0f, 5f);
        float[] intensityArr = { intensity };
        if (EffectUIHelper.dragFloat(EffectUiI18n.intensity(), intensityArr, 0.1f, 0.0f, 5.0f, "%.1f")) {
            params.put("intensity", intensityArr[0]);
            modified = true;
        }
        if (EffectUIHelper.isItemHovered()) {
            EffectUIHelper.setTooltip(EffectUiI18n.dustIntensityTooltip());
        }

        // 半径参数
        float radius = EffectUIUtils.getFloat(params, "radius", 0.6f, .1f, 3f);
        float[] radiusArr = { radius };
        if (EffectUIHelper.dragFloat(EffectUiI18n.scatterRadius(), radiusArr, 0.05f, 0.1f, 3.0f, "%.2f")) {
            params.put("radius", radiusArr[0]);
            modified = true;
        }
        if (EffectUIHelper.isItemHovered()) {
            EffectUIHelper.setTooltip(EffectUiI18n.dustRadiusTooltip());
        }

        return modified;
    }
}
