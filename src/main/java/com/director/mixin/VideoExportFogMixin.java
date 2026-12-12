package com.director.mixin;
import com.director.export.video.VideoRenderPipeline;
import net.minecraft.client.render.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(FogRenderer.class)
public abstract class VideoExportFogMixin {
    @ModifyVariable(method="getFogBuffer",at=@At("HEAD"),argsOnly=true)
    private FogRenderer.FogType director$noOverlayFog(FogRenderer.FogType type) {
        return VideoRenderPipeline.getInstance().transparentPass()?FogRenderer.FogType.NONE:type;
    }
}
