package com.director.mixin;

import com.director.actor.preview.ActorPreviewManager;
import com.director.client.DirectorClientController;
import com.director.client.LocalPlayerSuppressionPolicy;
import com.director.export.video.VideoRenderPipeline;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.Frustum;
import net.minecraft.client.render.command.OrderedRenderCommandQueue;
import net.minecraft.client.render.entity.EntityRenderManager;
import net.minecraft.client.render.entity.state.EntityRenderState;
import net.minecraft.client.render.state.CameraRenderState;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Controls entity and local-player shadow visibility during Director mode and video export:
 * <ul>
 *   <li>Transparent background export omits non-actor entities.</li>
 *   <li>Director mode and video export suppress the local {@code ClientPlayerEntity} and its
 *       shadows across both Vanilla ({@code shouldRender} / {@code shadowPieces}) and Iris/shader
 *       shadow passes ({@code getAndUpdateRenderState} + {@code render}), while keeping all
 *       Director player actors and their shadows untouched.</li>
 * </ul>
 */
@Mixin(EntityRenderManager.class)
public abstract class VideoExportEntitiesMixin {

    @Unique
    private final Set<EntityRenderState> director$suppressedLocalPlayerStates =
            Collections.newSetFromMap(new WeakHashMap<>());

    @Unique
    private static boolean director$shouldSuppressLocalPlayer() {
        boolean exportPass = VideoRenderPipeline.getInstance().isExportWorldPass();
        DirectorClientController controller = DirectorClientController.getInstance();
        boolean hideHud = controller != null && controller.shouldHideVanillaHud();
        return LocalPlayerSuppressionPolicy.shouldSuppressLocalPlayer(exportPass, hideHud);
    }

    @Unique
    private static boolean director$isLocalPlayer(Entity entity) {
        if (entity == null) {
            return false;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        return client != null && entity == client.player;
    }

    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private void director$onlyActors(
            Entity entity,
            Frustum frustum,
            double x,
            double y,
            double z,
            CallbackInfoReturnable<Boolean> cir
    ) {
        if (director$shouldSuppressLocalPlayer() && director$isLocalPlayer(entity)) {
            cir.setReturnValue(false);
            return;
        }
        if (VideoRenderPipeline.getInstance().transparentPass()
                && ActorPreviewManager.getInstance().getActorId(entity) == null) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "getAndUpdateRenderState", at = @At("RETURN"))
    private void director$tagSuppressedLocalPlayerState(
            Entity entity,
            float tickProgress,
            CallbackInfoReturnable<EntityRenderState> cir
    ) {
        EntityRenderState state = cir.getReturnValue();
        if (state == null) {
            return;
        }
        if (LocalPlayerSuppressionPolicy.updateSuppressedRenderState(
                director$suppressedLocalPlayerStates, state,
                director$shouldSuppressLocalPlayer(), director$isLocalPlayer(entity))) {
            state.shadowPieces.clear();
            state.shadowRadius = 0.0f;
        }
    }

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void director$cancelSuppressedLocalPlayerRender(
            EntityRenderState state,
            CameraRenderState cameraState,
            double x,
            double y,
            double z,
            MatrixStack matrices,
            OrderedRenderCommandQueue queue,
            CallbackInfo ci
    ) {
        if (LocalPlayerSuppressionPolicy.shouldCancelEntityRender(
                director$suppressedLocalPlayerStates, state, director$shouldSuppressLocalPlayer())) {
            ci.cancel();
        }
    }
}
