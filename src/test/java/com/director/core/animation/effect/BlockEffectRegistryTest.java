package com.director.core.animation.effect;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class BlockEffectRegistryTest {
    @Test void nullLookupsAreSafeAndAllTypesHaveImplementations() {
        // EnumMap.get(null) already returns null; no invented NPE fix is needed.
        assertNull(BlockEffectRegistry.get(null));
        assertNotNull(BlockEffectRegistry.getOrEmpty(null));
        for(var type:EffectType.values()) assertNotNull(BlockEffectRegistry.get(type));
        assertThrows(NullPointerException.class,()->BlockEffectRegistry.register(EffectType.DUST_BURST,null));
    }
}
