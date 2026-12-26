package com.director.ui.actor.sound;

import com.director.actor.prop.SoundResourceDiagnostics;
import com.director.actor.runtime.ActorRuntimeController;
import com.director.timeline.playback.TimelineSamplingContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.client.sound.SoundInstance;
import net.minecraft.registry.Registries;
import net.minecraft.sound.SoundEvent;
import net.minecraft.util.Identifier;

import java.util.Objects;

/**
 * Transient, non-destructive sound preview player for the actor sound event inspector
 * (Phase 2.8-F.2 / F2-03).
 *
 * <p>Design guarantees:</p>
 * <ul>
 *   <li>Never creates timeline clips, never moves playhead, never dirties model or undo history.</li>
 *   <li>Stops any previous preview sound before playing a new one so rapid clicks never stack.</li>
 *   <li>Only stops its own active preview instance — never interferes with other game/timeline sounds.</li>
 *   <li>Refuses playback during video export or non-preview sampling contexts and clears on exit/switch.</li>
 * </ul>
 */
public final class ActorSoundPreviewPlayer {

    public interface Backend {
        Object play(Identifier soundId, float volume, float pitch);
        void stop(Object handle);
    }

    private static final Backend MINECRAFT_BACKEND = new Backend() {
        @Override
        public Object play(Identifier soundId, float volume, float pitch) {
            try {
                MinecraftClient client = MinecraftClient.getInstance();
                if (client == null || client.getSoundManager() == null) return null;
                SoundEvent event = Registries.SOUND_EVENT.get(soundId);
                if (event == null) {
                    event = SoundEvent.of(soundId);
                }
                SoundInstance instance = PositionedSoundInstance.master(event, pitch, volume);
                client.getSoundManager().play(instance);
                return instance;
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public void stop(Object handle) {
            if (!(handle instanceof SoundInstance instance)) return;
            try {
                MinecraftClient client = MinecraftClient.getInstance();
                if (client != null && client.getSoundManager() != null) {
                    client.getSoundManager().stop(instance);
                }
            } catch (Throwable ignored) {
            }
        }
    };

    private static final ActorSoundPreviewPlayer INSTANCE = new ActorSoundPreviewPlayer(MINECRAFT_BACKEND);

    public static ActorSoundPreviewPlayer getInstance() {
        return INSTANCE;
    }

    /** Creates an isolated preview player backed by a mock backend (for unit tests). */
    public static ActorSoundPreviewPlayer withBackend(Backend backend) {
        return new ActorSoundPreviewPlayer(Objects.requireNonNull(backend, "backend"));
    }

    private final Backend backend;
    private Object activeHandle;
    private String activeSoundId;

    private ActorSoundPreviewPlayer(Backend backend) {
        this.backend = backend;
    }

    /**
     * Plays a single non-stacking preview of {@code rawSoundId} using {@code volume} and {@code pitch}.
     *
     * @return true if playback was dispatched; false if blocked (export/invalid ID/headless)
     */
    public synchronized boolean preview(String rawSoundId, float volume, float pitch) {
        if (!TimelineSamplingContext.current().isPreview()
                || ActorRuntimeController.getInstance().isExportSessionActive()) {
            stop();
            return false;
        }
        var diag = SoundResourceDiagnostics.diagnose(rawSoundId, id -> true);
        if (!diag.isSyntaxValid() || diag.parsedId() == null) {
            return false;
        }
        // Stop previous preview instance first so rapid clicking never stacks audio.
        stop();
        float clampedVol = Float.isFinite(volume) ? Math.clamp(volume, 0f, 4f) : 0.8f;
        float clampedPitch = Float.isFinite(pitch) ? Math.clamp(pitch, 0.1f, 4f) : 1.0f;
        Object handle = backend.play(diag.parsedId(), clampedVol, clampedPitch);
        if (handle == null) {
            return false;
        }
        activeHandle = handle;
        activeSoundId = diag.normalizedId();
        return true;
    }

    /** Stops only the currently playing preview sound (never touches other active sounds). */
    public synchronized void stop() {
        if (activeHandle != null) {
            Object toStop = activeHandle;
            activeHandle = null;
            activeSoundId = null;
            backend.stop(toStop);
        } else {
            activeSoundId = null;
        }
    }

    public synchronized boolean isPlayingPreview() {
        return activeHandle != null;
    }

    public synchronized String activeSoundId() {
        return activeSoundId;
    }
}
