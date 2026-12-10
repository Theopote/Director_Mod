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
    @Test void openingPresetsKeepTheirDepartureBurstInBothPhases() {
        for(var preset:java.util.List.of(new EarthRisePreset(),new MagicSummonPreset(),new SciFiAssemblePreset()))
            for(var phase:ClipAnimationConfig.AnimationPhase.values()) {
                var config=ClipAnimationConfig.defaultConfig();config.setPhase(phase);preset.applyTo(config);
                assertTrue(config.getEffectsView().stream().anyMatch(effect->effect.getStartOffset()==0));
                assertTrue(config.getEffectsView().stream().allMatch(effect->
                        effect.getPhase()==(phase==ClipAnimationConfig.AnimationPhase.EXIT
                                ? com.director.core.animation.effect.EffectInstance.EffectPhase.EXIT
                                : com.director.core.animation.effect.EffectInstance.EffectPhase.ENTER)));
            }
    }
}
