package com.director.mixin;

import com.director.export.video.VideoRenderPipeline;
import net.minecraft.client.render.WorldRenderer;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Overlay export retains Director actors/animated containers, with no native scenery. */
@Mixin(WorldRenderer.class)
public abstract class VideoExportWorldLayersMixin {
    @org.spongepowered.asm.mixin.Unique private final java.util.Set<net.minecraft.client.render.entity.state.EntityRenderState>
            director$overlayActors=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    @Inject(method="fillEntityRenderStates",at=@At("HEAD"))
    private void director$beginActors(CallbackInfo ci) { director$overlayActors.clear(); }
    @Inject(method="getAndUpdateRenderState",at=@At("RETURN"))
    private void director$rememberActors(net.minecraft.entity.Entity entity,float delta,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.client.render.entity.state.EntityRenderState> cir) {
        if(VideoRenderPipeline.getInstance().transparentPass()
                && com.director.actor.preview.ActorPreviewManager.getInstance().getActorId(entity)!=null)
            director$overlayActors.add(cir.getReturnValue());
    }
    @Inject(method="fillEntityRenderStates",at=@At("TAIL"))
    private void director$removeCameraFallback(net.minecraft.client.render.Camera camera,net.minecraft.client.render.Frustum frustum,
            net.minecraft.client.render.RenderTickCounter ticks,net.minecraft.client.render.state.WorldRenderState state,CallbackInfo ci) {
        if(VideoRenderPipeline.getInstance().transparentPass()) {
            state.entityRenderStates.removeIf(entity->!director$overlayActors.contains(entity));
            for(var actor:state.entityRenderStates) {
                actor.shadowPieces.clear(); actor.shadowRadius=0;
                actor.displayName=null;actor.nameLabelPos=null;
            }
        }
        director$overlayActors.clear();
    }
    @Inject(method={"renderSky","renderClouds","renderWeather","renderParticles","renderLateDebug",
            "renderBlockEntities","renderBlockDamage","renderTargetBlockOutline","fillEntityOutlineRenderStates"},at=@At("HEAD"),cancellable=true)
    private void director$omitScenery(CallbackInfo ci) {
        if(VideoRenderPipeline.getInstance().transparentPass())ci.cancel();
    }
    @ModifyVariable(method="method_62218",at=@At("HEAD"),argsOnly=true)
    private Vector4f director$transparentClear(Vector4f color) {
        return VideoRenderPipeline.getInstance().transparentPass()?new Vector4f(0,0,0,0):color;
    }
}
