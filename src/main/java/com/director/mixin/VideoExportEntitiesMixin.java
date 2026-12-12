package com.director.mixin;
import com.director.export.video.VideoRenderPipeline;
import com.director.actor.preview.ActorPreviewManager;
import net.minecraft.client.render.entity.EntityRenderManager;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EntityRenderManager.class)
public abstract class VideoExportEntitiesMixin {
    @Inject(method="shouldRender",at=@At("HEAD"),cancellable=true)
    private void director$onlyActors(Entity entity, net.minecraft.client.render.Frustum frustum,
            double x,double y,double z,CallbackInfoReturnable<Boolean> cir) {
        if(VideoRenderPipeline.getInstance().transparentPass() && ActorPreviewManager.getInstance().getActorId(entity)==null)
            cir.setReturnValue(false);
    }
}
