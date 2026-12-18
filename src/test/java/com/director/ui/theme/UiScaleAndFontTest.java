package com.director.ui.theme;

import com.director.config.DirectorConfig;
import com.director.ui.imgui.ImGuiFontManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UiScaleAndFontTest {

    @AfterEach
    void resetScale() {
        UITheme.setUiScale(1.0f);
    }

    @Test
    void buttonHeightAndNormalFontAlignWithDefaultFontSize() {
        assertEquals(16.0f, UITheme.FontSize.DEFAULT, 1e-5f);
        assertEquals(UITheme.FontSize.DEFAULT, UITheme.FontSize.NORMAL, 1e-5f);
        assertEquals(15.0f, UITheme.FontSize.LATIN_OPTICAL, 1e-5f);
        assertEquals(
                UITheme.FontSize.DEFAULT + UITheme.Spacing.BUTTON_PADDING_Y * 2.0f,
                UITheme.Spacing.BASE_BUTTON_HEIGHT,
                1e-5f
        );
        assertEquals(UITheme.Spacing.BASE_BUTTON_HEIGHT, UITheme.Spacing.BUTTON_HEIGHT, 1e-5f);
    }

    @Test
    void fontManagerClampsScaleAndComputesOpticalSizes() {
        assertEquals(1.0f, ImGuiFontManager.clampScale(Float.NaN), 1e-5f);
        assertEquals(0.75f, ImGuiFontManager.clampScale(0.2f), 1e-5f);
        assertEquals(2.0f, ImGuiFontManager.clampScale(4.0f), 1e-5f);

        assertEquals(15.0f, ImGuiFontManager.scaledFontSize(UITheme.FontSize.LATIN_OPTICAL, 1.0f), 1e-5f);
        assertEquals(16.0f, ImGuiFontManager.scaledFontSize(UITheme.FontSize.DEFAULT, 1.0f), 1e-5f);
        assertEquals(19.0f, ImGuiFontManager.scaledFontSize(UITheme.FontSize.LATIN_OPTICAL, 1.25f), 1e-5f);
        assertEquals(20.0f, ImGuiFontManager.scaledFontSize(UITheme.FontSize.DEFAULT, 1.25f), 1e-5f);
        assertEquals(24.0f, ImGuiFontManager.scaledFontSize(UITheme.FontSize.DEFAULT, 1.5f), 1e-5f);
    }

    @Test
    void configValidatesUiScalePresetsAndThemeScalesButtonHeightDynamically() {
        for (float preset : DirectorConfig.UI_SCALE_PRESETS) {
            assertTrue(DirectorConfig.isValidUiScale(preset));
        }
        assertFalse(DirectorConfig.isValidUiScale(0.5f));
        assertFalse(DirectorConfig.isValidUiScale(3.0f));
        assertFalse(DirectorConfig.isValidUiScale(Float.NaN));

        UITheme.setUiScale(1.25f);
        assertEquals(1.25f, UITheme.getUiScale(), 1e-5f);
        assertEquals(Math.round(UITheme.Spacing.BASE_BUTTON_HEIGHT * 1.25f), UITheme.scaledButtonHeight(), 1e-5f);
        assertEquals(UITheme.scaledButtonHeight(), UITheme.Spacing.BUTTON_HEIGHT, 1e-5f);

        UITheme.setUiScale(1.5f);
        assertEquals(Math.round(UITheme.Spacing.BASE_BUTTON_HEIGHT * 1.5f), UITheme.Spacing.BUTTON_HEIGHT, 1e-5f);
    }
}
