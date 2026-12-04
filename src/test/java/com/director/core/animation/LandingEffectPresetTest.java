package com.director.core.animation;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.PerBlockEffectTrigger;
import com.director.core.animation.effect.preset.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class LandingEffectPresetTest {
    @Test void landingDustDoesNotFireDuringDepartureAndDoesFireNearCompletion() {
        for (var preset:java.util.List.of(new HeavyImpactPreset(),new ConstructionDustPreset())) {
            var config=ClipAnimationConfig.defaultConfig();preset.applyTo(config);
            for(var effect:config.getEffectsView()) {
                assertFalse(PerBlockEffectTrigger.crossed(0,.5f,effect.getStartOffset()));
                assertTrue(PerBlockEffectTrigger.crossed(.9f,1,effect.getStartOffset()));
            }
        }
    }
}
