package com.director.mixin.sodium;

import com.director.core.container.visibility.BlockVisualStateManager;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.BlockRenderView;
import net.minecraft.world.LightType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * COMPAT-01 lighting companion (Phase 2.6.5.3-B.3): Prevents Sodium's {@code LightDataAccess} from
 * treating a world-rendering-suppressed cell as an opaque light-0 solid cube.
 *
 * <p>When a real solid block is suppressed by {@link SodiumBlockRendererMixin} (e.g. during
 * non-destructive {@code EXPORT} or before real block removal completes), Minecraft's light engine
 * still stores skyLight=0 / blockLight=0 inside that solid cell. Returning non-opaque air flags
 * ({@code OP=0, FO=0, FC=0, AO=1.0f}) with ambient light borrowed from nearby unsuppressed cells
 * eliminates pitch-black shadows on ground and neighboring terrain faces.</p>
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.model.light.data.LightDataAccess", remap = false)
public abstract class SodiumLightDataAccessMixin {

    private static final int[] NEIGHBOR_DX = {0, 1, -1, 0, 0, 0};
    private static final int[] NEIGHBOR_DY = {1, 0, 0, 0, 0, -1};
    private static final int[] NEIGHBOR_DZ = {0, 0, 0, 1, -1, 0};
    /** Sodium LightDataAccess.packAO(1.0f) == ((int)(1.0f * 4096.0f) & 0xFFFF) << 12. */
    private static final int PACKED_AO_FULL = 4096 << 12;

    @Shadow
    protected BlockRenderView level;

    @Inject(method = "compute", at = @At("HEAD"), cancellable = true, require = 0)
    private void director$onSodiumComputeLight(int x, int y, int z, CallbackInfoReturnable<Integer> cir) {
        if (!BlockVisualStateManager.hasAnyWorldSuppressedFast()) {
            return;
        }
        BlockRenderView view = this.level;
        if (view == null) {
            return;
        }
        var client = MinecraftClient.getInstance();
        var clientWorld = client != null ? client.world : null;
        if (clientWorld == null) {
            return;
        }
        var levelKey = clientWorld.getRegistryKey();
        if (!BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(levelKey, x, y, z)) {
            return;
        }

        int bestBlock = 0;
        int bestSky = 0;
        BlockPos.Mutable probe = new BlockPos.Mutable();
        for (int i = 0; i < 6; i++) {
            int nx = x + NEIGHBOR_DX[i];
            int ny = y + NEIGHBOR_DY[i];
            int nz = z + NEIGHBOR_DZ[i];
            if (BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(levelKey, nx, ny, nz)) {
                continue;
            }
            probe.set(nx, ny, nz);
            try {
                int bl = view.getLightLevel(LightType.BLOCK, probe);
                int sl = view.getLightLevel(LightType.SKY, probe);
                if (bl > bestBlock) bestBlock = bl;
                if (sl > bestSky) bestSky = sl;
            } catch (RuntimeException ignored) {
                // Out of LevelSlice bounds; skip safely.
            }
        }
        if (bestSky == 0 && bestBlock == 0) {
            for (int up = 2; up <= 15; up++) {
                probe.set(x, y + up, z);
                try {
                    int sl = view.getLightLevel(LightType.SKY, probe);
                    int bl = view.getLightLevel(LightType.BLOCK, probe);
                    if (sl > bestSky) bestSky = sl;
                    if (bl > bestBlock) bestBlock = bl;
                    if (bestSky >= 15) break;
                } catch (RuntimeException ignored) {
                    break;
                }
            }
            if (bestSky == 0 && bestBlock == 0 && clientWorld.getDimension().hasSkyLight()) {
                bestSky = 15;
            }
        }

        // Exact Sodium LightDataAccess bit layout: BL[0..3] | SL[4..7] | LU[8..11]=0 | AO[12..27]=1.0f | EM=OP=FO=FC=0.
        int packed = (bestBlock & 15) | ((bestSky & 15) << 4) | PACKED_AO_FULL;
        cir.setReturnValue(packed);
    }
}
