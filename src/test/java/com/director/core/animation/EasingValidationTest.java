package com.director.core.animation;
import com.director.core.animation.easing.EasingFunction;
import com.director.core.container.ContainerAnimationPreset;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class EasingValidationTest {
    @Test void typoIsRejectedWithoutChangingExistingPreset() {
        var preset=new ContainerAnimationPreset();preset.setEasing("ease_out_cubic");
        assertEquals("EASE_OUT_CUBIC",preset.getEasing());
        assertThrows(IllegalArgumentException.class,()->preset.setEasing("ease_out_cubci"));
        assertEquals("EASE_OUT_CUBIC",preset.getEasing());
        assertEquals(EasingFunction.LINEAR,EasingFunction.fromString("typo"));
    }
    @Test void enumNamesAreLocaleIndependent() {
        var old=java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"));
            assertEquals(EasingFunction.EASE_IN_CUBIC,EasingFunction.require("ease_in_cubic"));
        } finally {java.util.Locale.setDefault(old);}
    }
    @Test void completeDisplayNamesIgnoreCaseButRejectPartialOrDecoratedNames() {
        for (var curve:EasingFunction.values()) {
            var display=curve.getDisplayName();
            assertEquals(curve,EasingFunction.require(display.toUpperCase(java.util.Locale.ROOT)));
            assertEquals(curve,EasingFunction.require(display.toLowerCase(java.util.Locale.ROOT)));
            assertThrows(IllegalArgumentException.class,()->EasingFunction.require(display+" invalid"));
        }
    }
}
