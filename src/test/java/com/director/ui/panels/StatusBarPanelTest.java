package com.director.ui.panels;

import com.director.core.container.visibility.ContainerVisibilityFeedback;
import net.minecraft.text.OrderedText;
import net.minecraft.text.StringVisitable;
import net.minecraft.util.Language;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatusBarPanelTest {
    private final Language previousLanguage = Language.getInstance();

    @AfterEach
    void tearDown() {
        Language.setInstance(previousLanguage);
        ContainerVisibilityFeedback.reset();
    }

    @Test
    void formatsStatusNumbersAfterMinecraftLoadsTranslations() throws Exception {
        loadLanguage("en_us");
        assertEquals("Time: 12.35s / 61.24s", StatusBarPanel.formatTime(12.346f, 61.236f));
        assertEquals("Time: 0.00s / 8.00s", StatusBarPanel.formatTime(0f, 8f));
        assertEquals("FPS: 60", StatusBarPanel.formatFps(59.6f));
        assertEquals("FPS: 29", StatusBarPanel.formatFps(29.4f));
        assertEquals("Range: 1.25s – 20.00s", StatusBarPanel.formatRange(1.25f, 20f));
        assertEquals("Speed: 1.50×", StatusBarPanel.formatSpeed(1.5f));

        loadLanguage("zh_cn");
        assertEquals("时间：12.35 秒 / 61.24 秒", StatusBarPanel.formatTime(12.346f, 61.236f));
        assertEquals("帧率：60", StatusBarPanel.formatFps(59.6f));
        assertEquals("范围：1.25 秒 至 20.00 秒", StatusBarPanel.formatRange(1.25f, 20f));
        assertEquals("倍速：1.50×", StatusBarPanel.formatSpeed(1.5f));
    }

    @Test
    void unrelatedVisibilityTasksDoNotOverwriteTrackedProgress() throws Exception {
        loadLanguage("en_us");
        UUID oldTask = UUID.randomUUID();
        UUID newTask = UUID.randomUUID();
        ContainerVisibilityFeedback.onTaskQueued(oldTask, "old", "hide", 1000);
        ContainerVisibilityFeedback.onTaskQueued(newTask, "new", "hide", 500);
        ContainerVisibilityFeedback.onTaskProgress(oldTask, 12);
        ContainerVisibilityFeedback.onTaskComplete(oldTask);
        ContainerVisibilityFeedback.resetFor(oldTask);
        assertTrue(ContainerVisibilityFeedback.hasMessage());
        assertEquals("new: waiting to hide… (500 blocks)",
                ContainerVisibilityFeedback.getStatusMessage());

        ContainerVisibilityFeedback.onTaskProgress(newTask, 123);
        assertEquals("new: hide… (123 of 500 blocks remaining)",
                ContainerVisibilityFeedback.getStatusMessage());
        ContainerVisibilityFeedback.onTaskComplete(newTask);
        assertEquals("new: hide complete", ContainerVisibilityFeedback.getStatusMessage());
    }

    private void loadLanguage(String name) throws Exception {
        Map<String, String> translations = new HashMap<>();
        try (InputStream stream = Objects.requireNonNull(
                getClass().getResourceAsStream("/assets/director/lang/" + name + ".json"))) {
            Language.load(stream, translations::put);
        }
        Language.setInstance(new Language() {
            @Override
            public String get(String key, String fallback) {
                return translations.getOrDefault(key, fallback);
            }

            @Override
            public boolean hasTranslation(String key) {
                return translations.containsKey(key);
            }

            @Override
            public boolean isRightToLeft() {
                return false;
            }

            @Override
            public OrderedText reorder(StringVisitable text) {
                return previousLanguage.reorder(text);
            }
        });
    }
}
