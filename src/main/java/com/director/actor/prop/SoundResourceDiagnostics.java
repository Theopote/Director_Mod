package com.director.actor.prop;

import net.minecraft.client.MinecraftClient;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

import java.util.Objects;
import java.util.function.Predicate;

/**
 * Non-destructive diagnostics for actor sound event IDs.
 *
 * <p>Distinguishes empty input, invalid {@link Identifier} syntax, valid syntax whose sound
 * resource is missing from the current Minecraft environment (e.g. unloaded resource pack),
 * and valid registered sound resources. Missing resources produce a warning without deleting
 * or rewriting authored user data.</p>
 */
public final class SoundResourceDiagnostics {

    public enum Status {
        EMPTY,
        INVALID_FORMAT,
        MISSING_RESOURCE,
        VALID
    }

    public record Result(Status status, String normalizedId, Identifier parsedId) {
        public boolean isSyntaxValid() {
            return status == Status.VALID || status == Status.MISSING_RESOURCE;
        }
    }

    private SoundResourceDiagnostics() {}

    /** Diagnoses {@code rawSoundId} against the live Minecraft sound registry / SoundManager. */
    public static Result diagnose(String rawSoundId) {
        return diagnose(rawSoundId, SoundResourceDiagnostics::existsInLiveEnvironment);
    }

    /** Diagnoses {@code rawSoundId} with a custom existence predicate (for deterministic tests). */
    public static Result diagnose(String rawSoundId, Predicate<Identifier> resourceExists) {
        Objects.requireNonNull(resourceExists, "resourceExists");
        if (rawSoundId == null || rawSoundId.isBlank()) {
            return new Result(Status.EMPTY, "", null);
        }
        String trimmed = rawSoundId.trim();
        Identifier parsed = Identifier.tryParse(trimmed);
        if (parsed == null || parsed.getPath().isBlank()) {
            return new Result(Status.INVALID_FORMAT, trimmed, null);
        }
        boolean found;
        try {
            found = resourceExists.test(parsed);
        } catch (Throwable ignored) {
            found = false;
        }
        return new Result(found ? Status.VALID : Status.MISSING_RESOURCE, trimmed, parsed);
    }

    private static boolean existsInLiveEnvironment(Identifier id) {
        if (id == null) return false;
        try {
            if (Registries.SOUND_EVENT != null && Registries.SOUND_EVENT.containsId(id)) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.getSoundManager() != null
                    && client.getSoundManager().get(id) != null) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
