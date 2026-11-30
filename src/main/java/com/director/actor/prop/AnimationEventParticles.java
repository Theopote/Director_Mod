package com.director.actor.prop;

import net.minecraft.particle.ParticleEffect;
import net.minecraft.particle.ParticleTypes;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/** Ordered particle definitions with lazy registry access. */
public final class AnimationEventParticles {
    private static final Map<String, Supplier<ParticleEffect>> DEFINITIONS = definitions();
    private static final List<String> IDS = List.copyOf(DEFINITIONS.keySet());

    private AnimationEventParticles() {}

    static List<String> ids() {
        return IDS;
    }

    public static Set<String> mappedIds() {
        return DEFINITIONS.keySet();
    }

    public static Optional<ParticleEffect> get(String id) {
        var effect = DEFINITIONS.get(id);
        return effect == null ? Optional.empty() : Optional.of(effect.get());
    }

    private static Map<String, Supplier<ParticleEffect>> definitions() {
        var effects = new LinkedHashMap<String, Supplier<ParticleEffect>>();
        effects.put("CRIT", () -> ParticleTypes.CRIT);
        effects.put("POOF", () -> ParticleTypes.POOF);
        effects.put("ENCHANT", () -> ParticleTypes.ENCHANT);
        effects.put("CLOUD", () -> ParticleTypes.CLOUD);
        effects.put("ELECTRIC_SPARK", () -> ParticleTypes.ELECTRIC_SPARK);
        effects.put("END_ROD", () -> ParticleTypes.END_ROD);
        return Collections.unmodifiableMap(effects);
    }
}
