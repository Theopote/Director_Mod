package com.director.mixin;

import com.director.export.video.VideoExportManager;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.SpawnHelper;
import net.minecraft.world.chunk.WorldChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * Suppresses vanilla natural mob spawning while a non-destructive video export is running.
 *
 * <p>During export, the real server world stays frozen at the pre-export playhead while
 * containers animate visually on the client. Without blocking natural spawns, hostile mobs
 * (zombies, skeletons, etc.) can spawn on frozen/invisible pre-export solid blocks and appear
 * floating in the exported video.</p>
 */
@Mixin(SpawnHelper.class)
public class VideoExportSpawnHelperMixin {

    @Inject(method = "spawn", at = @At("HEAD"), cancellable = true)
    private static void director$blockNaturalSpawnDuringExport(
            ServerWorld world,
            WorldChunk chunk,
            SpawnHelper.Info info,
            List<SpawnGroup> spawnableGroups,
            CallbackInfo ci
    ) {
        if (VideoExportManager.getInstance().isExporting()) {
            ci.cancel();
        }
    }
}
