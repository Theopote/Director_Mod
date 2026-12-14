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

    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(DustBurstEffect.class);

    @Override
    public void render(ClientWorld world,
            BlockAnimationSnapshot snapshot,
            float t,
            EffectInstance inst,
            Random ignored) {

        BlockPos pos = snapshot.getPos();
        BlockState state = snapshot.getBlockState();

        // 🚀 确定性随机种子
        long seed = pos.asLong() ^ (long) (t * 1000000L);
        Random deterministicRandom = new Random(seed);

        // ✅ 修复：对于 ONE_SHOT 模式，t 总是 0.0f，应该允许触发
        // 只在前 40% 的时间里触发爆炸感，避免持续不断地放粒子
        // 但对于 ONE_SHOT 模式，即使 t=0.0f 也应该触发一次
        if (inst.getTriggerMode() == EffectInstance.TriggerMode.ONE_SHOT) {
            // ONE_SHOT 模式：总是触发（t 已经被设置为 0.0f）
            // 不做任何检查，直接继续
        } else {
            // CONTINUOUS 模式：只在前 40% 的时间里触发
            if (t > 0.4f) {
                return;
            }
        }

        float intensity = EffectUIUtils.getFloat(inst.getParams(), "intensity", 1.0f, 0f, 5f);
        float radius = EffectUIUtils.getFloat(inst.getParams(), "radius", 0.6f, .1f, 3f);

        // t 越小爆得越猛
        // ✅ 修复：对于 ONE_SHOT 模式，t=0.0f，burstPhase=1.0f，应该产生最大粒子数
        float burstPhase = 1.0f - (t / 0.4f);
        if (burstPhase < 0)
            burstPhase = 0;

        int count = Math.clamp(Math.max(2, (int) (12 * intensity * burstPhase)), 0, 40);

        // ✅ 调试：记录粒子数量和参数
        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[DustBurstEffect] 渲染: t={} burstPhase={} intensity={} radius={} count={} triggerMode={}", t,
                    burstPhase, intensity, radius, count, inst.getTriggerMode());
        }
        if (count <= 0) {
            LOGGER.warn("[DustBurstEffect] 粒子数量为 0: t={} burstPhase={} intensity={}", t, burstPhase, intensity);
            return; // 如果没有粒子，直接返回
        }

        // 使用方块本身材质的粒子效果，如果取不到就退回 POOF
        ParticleEffect effect;
        try {
            effect = new BlockStateParticleEffect(
                    ParticleTypes.BLOCK,
                    state);
        } catch (Exception e) {
            effect = ParticleTypes.POOF;
        }

        // ✅ 修复：使用 if (com.director.core.animation.effect.BlockParticleBudget.acquire(world)) particleManager.addParticle() 而不是 addParticleClient()
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.particleManager == null) {
            LOGGER.warn("[DustBurstEffect] 无法获取 particleManager");
            return;
        }
        ParticleManager particleManager = client.particleManager;

        double baseX = pos.getX() + 0.5;
        double baseY = pos.getY() + 0.01; // 靠近地面
        double baseZ = pos.getZ() + 0.5;

        for (int i = 0; i < count; i++) {
            double angle = deterministicRandom.nextDouble() * Math.PI * 2;
            double r = radius * deterministicRandom.nextDouble();

            double ox = baseX + Math.cos(angle) * r;
            double oz = baseZ + Math.sin(angle) * r;
            double oy = baseY + deterministicRandom.nextDouble() * 0.2;

            double vx = (ox - baseX) * 0.15;
            double vy = 0.1 + deterministicRandom.nextDouble() * 0.1;
            double vz = (oz - baseZ) * 0.15;

            // ✅ 修复：使用 if (com.director.core.animation.effect.BlockParticleBudget.acquire(world)) particleManager.addParticle() 添加粒子
            if (com.director.core.animation.effect.BlockParticleBudget.acquire(world)) particleManager.addParticle(effect, ox, oy, oz, vx, vy, vz);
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
