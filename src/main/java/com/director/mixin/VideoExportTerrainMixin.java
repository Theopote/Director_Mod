package com.director.mixin;
import com.director.export.video.VideoRenderPipeline;
import net.minecraft.client.render.SectionRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SectionRenderState.class)
public abstract class VideoExportTerrainMixin {
    @Inject(method="renderSection",at=@At("HEAD"),cancellable=true)
    private void director$omitTerrain(CallbackInfo ci) {
        if(VideoRenderPipeline.getInstance().transparentPass())ci.cancel();
    }
}
