package com.director.ui.timeline.ui;

import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiStyleVar;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImInt;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TimelineControlBarLayoutTest {
    @ParameterizedTest
    @ValueSource(floats = {1f, 18f / 13f})
    void controlsMatchButtonHeightAndAlignment(float fontScale) {
        ImGui.createContext();
        try {
            ImGui.getIO().setIniFilename(null);
            ImGui.getIO().setDisplaySize(1600, 600);
            ImGui.getIO().setDeltaTime(1f / 60f);
            ImGui.getIO().setFontGlobalScale(fontScale);
            ImGui.getIO().getFonts().getTexDataAsRGBA32(new ImInt(), new ImInt());
            ImGui.newFrame();
            try {
                ImGui.setNextWindowPos(0, 0);
                ImGui.setNextWindowSize(1500, 400);
                ImGui.begin("toolbar layout test", ImGuiWindowFlags.NoSavedSettings);
                try {
                    float originalPadding = ImGui.getStyle().getFramePaddingY();
                    TimelineControlBar.pushControlBarStyle();
                    try {
                        ImGui.button("Button", 0, UITheme.Spacing.BUTTON_HEIGHT);
                        float top = ImGui.getItemRectMinY();
                        assertControl(top);
                        ImGui.sameLine();
                        ImGui.pushStyleVar(ImGuiStyleVar.FramePadding,
                                UITheme.Spacing.ICON_BUTTON_PADDING_X, UITheme.Spacing.ICON_BUTTON_PADDING_Y);
                        ImGui.button("Play", 0, UITheme.Spacing.BUTTON_HEIGHT);
                        ImGui.popStyleVar();
                        assertControl(top);
                        ImGui.sameLine();
                        ImGui.checkbox("Snap", false);
                        assertControl(top);
                        ImGui.sameLine();
                        new TimelineTimecodeField().drag("##duration", new float[] {10}, 0.5f, 1, 86400);
                        assertControl(top);
                        ImGui.sameLine();
                        ImGui.sliderFloat("##zoom", new float[] {10}, 1, 100);
                        assertControl(top);
                        ImGui.sameLine();
                        new TimelineTimecodeField().slider("##time", new float[] {10}, 0, 100);
                        assertControl(top);
                        ImGui.sameLine();
                        ImGui.combo("##speed", new ImInt(), new String[] {"1x", "2x"});
                        assertControl(top);
                    } finally {
                        ImGui.popStyleVar(2);
                    }
                    assertEquals(originalPadding, ImGui.getStyle().getFramePaddingY(), 0.001f);
                } finally {
                    ImGui.end();
                }
            } finally {
                ImGui.endFrame();
            }
        } finally {
            ImGui.destroyContext();
        }
    }

    private static void assertControl(float expectedTop) {
        assertEquals(UITheme.Spacing.BUTTON_HEIGHT, ImGui.getItemRectSizeY(), 0.01f);
        assertEquals(expectedTop, ImGui.getItemRectMinY(), 0.01f);
    }
}
