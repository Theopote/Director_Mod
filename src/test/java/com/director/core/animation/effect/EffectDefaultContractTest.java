package com.director.core.animation.effect;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class EffectDefaultContractTest {
    @Test void authoredDefaultsMatchSharedRuntimeAndUiFallbackConstantsAndAreIndependent() throws Exception {
        for(var effect:java.util.List.of(new com.director.core.animation.effect.impl.GlowPulseEffect(),new com.director.core.animation.effect.impl.MagicFlareEffect())) {
            var defaults=effect.getDefaultParams();
            for(var entry:defaults.entrySet()) {
                var constant=effect.getClass().getDeclaredField("DEFAULT_"+entry.getKey().toUpperCase(java.util.Locale.ROOT));constant.setAccessible(true);
                assertEquals(constant.get(null),entry.getValue());
            }
            assertEquals(.6f,((Number)defaults.get("intensity")).floatValue());
            defaults.put("intensity",99f);
            assertEquals(.6f,((Number)effect.getDefaultParams().get("intensity")).floatValue());
        }
    }
}
