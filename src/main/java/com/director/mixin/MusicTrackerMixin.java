package com.director.mixin;

import com.director.client.DirectorClientController;
import net.minecraft.client.sound.MusicInstance;
import net.minecraft.client.sound.MusicTracker;
import net.minecraft.client.sound.SoundInstance;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Suppresses Minecraft's vanilla background music while Director is open (or exporting),
 * and lets vanilla {@link MusicTracker} resume automatically once Director is closed.
 * Does not alter the player's music volume setting or Director's own timeline audio tracks.
 */
@Mixin(MusicTracker.class)
public abstract class MusicTrackerMixin {
    @Shadow
    @Nullable
    private SoundInstance current;

    @Shadow
    public abstract void stop();

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void director$suppressVanillaMusicTick(CallbackInfo ci) {
        if (DirectorClientController.getInstance().shouldSuppressVanillaMusic()) {
            if (this.current != null) {
                this.stop();
            }
            ci.cancel();
        }
    }

    @Inject(method = "play", at = @At("HEAD"), cancellable = true)
    private void director$suppressVanillaMusicPlay(MusicInstance music, CallbackInfo ci) {
        if (DirectorClientController.getInstance().shouldSuppressVanillaMusic()) {
            ci.cancel();
        }
    }
}
