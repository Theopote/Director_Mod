package com.director.mixin.sodium;

import com.director.compat.SodiumLevelSliceAccess;
import com.director.compat.SodiumLightDataEncoder;
import com.director.compat.SodiumRenderCompatState;
import com.director.core.animation.AnimationLightSampler;
import com.director.core.container.visibility.BlockVisualStateManager;
import net.minecraft.block.BlockState;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.registry.RegistryKey;
import net.minecraft.util.math.BlockBox;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.BlockRenderView;
import net.minecraft.world.LightType;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * COMPAT-01 lighting companion (Phase 2.6.5.3-B.3-A): Prevents Sodium's {@code LightDataAccess} from
 * treating a world-rendering-suppressed cell as an opaque light-0 solid cube.
 *
 * <p>Preserves the cell's own real sky/block light first (when the real block is already air during
 * preview) so lit cavities are never overwritten with 0, and only falls back to
 * {@link AnimationLightSampler} when the real cell still holds a light-0 solid block.</p>
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.model.light.data.LightDataAccess", remap = false)
public abstract class SodiumLightDataAccessMixin {

    @Shadow
    protected BlockRenderView level;

    @Inject(method = "compute", at = @At("HEAD"), cancellable = true, require = 0)
    private void director$onSodiumComputeLight(int x, int y, int z, CallbackInfoReturnable<Integer> cir) {
        SodiumRenderCompatState.confirmLightDataAccessExecuted();
        if (!BlockVisualStateManager.hasAnyWorldSuppressedFast()) {
            return;
        }
        BlockRenderView view = this.level;
        if (!(view instanceof SodiumLevelSliceAccess sliceAccess)) {
            return;
        }
        ClientWorld taskWorld = sliceAccess.director$getClientWorld();
        if (taskWorld == null) {
            return;
        }
        RegistryKey<World> levelKey = taskWorld.getRegistryKey();
        if (!BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(taskWorld, levelKey, x, y, z)) {
            return;
        }

        BlockBox volume = sliceAccess.director$getVolume();
        BlockPos.Mutable probe = new BlockPos.Mutable(x, y, z);
        // 1. If the real block at (x, y, z) is already non-opaque (e.g. removed to AIR in preview),
        //    trust its real Minecraft light directly. If it is still a solid opaque block (EXPORT),
        //    run AnimationLightSampler so a weak leaked skyLight (1..3) never short-circuits probing.
        boolean inVol = volume == null || volume.contains(x, y, z);
        if (inVol && !view.getBlockState(probe).isOpaqueFullCube()) {
            int ownBlock = view.getLightLevel(LightType.BLOCK, probe);
            int ownSky = view.getLightLevel(LightType.SKY, probe);
            cir.setReturnValue(SodiumLightDataEncoder.packTransparentAirLight(ownBlock, ownSky, 0));
            return;
        }

        // 2. Real block is still solid (light=0) or unlit: use unified bounded light sampler.
        AnimationLightSampler.LightSample sample = AnimationLightSampler.sampleCompensatedLight(
                new AnimationLightSampler.LightGrid() {
                    @Override
                    public boolean inBounds(int px, int py, int pz) {
                        return volume == null || volume.contains(px, py, pz);
                    }

                    @Override
                    public boolean isSuppressed(int px, int py, int pz) {
                        return BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(taskWorld, levelKey, px, py, pz);
                    }

                    @Override
                    public boolean isOpaqueOccluder(int px, int py, int pz) {
                        probe.set(px, py, pz);
                        BlockState st = view.getBlockState(probe);
                        return st.isOpaqueFullCube();
                    }

                    @Override
                    public int getBlockLight(int px, int py, int pz) {
                        probe.set(px, py, pz);
                        return view.getLightLevel(LightType.BLOCK, probe);
                    }

                    @Override
                    public int getSkyLight(int px, int py, int pz) {
                        probe.set(px, py, pz);
                        return view.getLightLevel(LightType.SKY, probe);
                    }
                },
                x, y, z, 0, AnimationLightSampler.DEFAULT_MAX_UP_SCAN,
                taskWorld.getDimension().hasSkyLight());

        cir.setReturnValue(SodiumLightDataEncoder.packTransparentAirLight(sample.blockLight(), sample.skyLight(), 0));
    }
}
