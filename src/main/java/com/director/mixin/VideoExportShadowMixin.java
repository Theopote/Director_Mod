package com.director.mixin;

import com.director.export.video.VideoRenderPipeline;
import net.minecraft.client.render.command.ShadowPiecesCommandRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Covers shadows submitted by actor preview renderers after native entity collection. */
@Mixin(ShadowPiecesCommandRenderer.class)
public abstract class VideoExportShadowMixin {
    @Inject(method="render",at=@At("HEAD"),cancellable=true)
    private void director$noGroundShadows(CallbackInfo ci) {
        if(VideoRenderPipeline.getInstance().transparentPass())ci.cancel();
    }
}
