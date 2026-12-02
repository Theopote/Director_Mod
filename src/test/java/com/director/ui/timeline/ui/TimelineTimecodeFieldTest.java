package com.director.ui.timeline.ui;

import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.ImGuiIO;
import imgui.flag.ImGuiKey;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImInt;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TimelineTimecodeFieldTest {
    private static final int ENTER = 257;
    private static final int ESCAPE = 256;
    private ImGuiIO io;
    private TimelineTimecodeField field;
    private final float[] value = {10.1234f};
    private float x;
    private float y;

    @BeforeEach
    void setUp() {
        ImGui.createContext();
        io = ImGui.getIO();
        io.setIniFilename(null);
        io.setDisplaySize(800, 600);
        io.setDeltaTime(1f / 60f);
        io.setMousePos(-100, -100);
        io.setKeyMap(ImGuiKey.Enter, ENTER);
        io.setKeyMap(ImGuiKey.Escape, ESCAPE);
        io.getFonts().getTexDataAsRGBA32(new ImInt(), new ImInt());
        field = new TimelineTimecodeField();
        frame(false);
    }

    @AfterEach
    void tearDown() {
        ImGui.destroyContext();
    }

    private boolean frame(boolean slider) {
        ImGui.newFrame();
        ImGui.setNextWindowPos(0, 0);
        ImGui.setNextWindowSize(600, 400);
        ImGui.begin("timecode test", ImGuiWindowFlags.NoSavedSettings);
        TimelineControlBar.pushControlBarStyle();
        ImGui.setNextItemWidth(200);
        boolean changed = slider ? field.slider("##time", value, 0, 86400)
                : field.drag("##time", value, 0.5f, 0, 86400);
        assertEquals(UITheme.Spacing.BUTTON_HEIGHT, ImGui.getItemRectSizeY(), 0.01f);
        x = (ImGui.getItemRectMinX() + ImGui.getItemRectMaxX()) / 2;
        y = (ImGui.getItemRectMinY() + ImGui.getItemRectMaxY()) / 2;
        ImGui.popStyleVar(2);
        ImGui.end();
        ImGui.endFrame();
        return changed;
    }

    private void beginEditing(boolean slider) {
        io.setMousePos(x, y);
        io.setKeyCtrl(true);
        io.setMouseDown(0, true);
        frame(slider);
        io.setMouseDown(0, false);
        io.setKeyCtrl(false);
        frame(slider);
        frame(slider);
    }

    private void type(String text, boolean slider) {
        io.addInputCharactersUTF8(text);
        frame(slider);
    }

    private boolean press(int key, boolean slider) {
        io.setKeysDown(key, true);
        boolean changed = frame(slider);
        io.setKeysDown(key, false);
        return changed;
    }

    @Test
    void entersTimecodeAndAcceptsSeconds() {
        beginEditing(false);
        type("01:02:03.45", false);
        assertTrue(press(ENTER, false));
        assertEquals(3723.45f, value[0], 0.001f);
        frame(false);
        beginEditing(false);
        type("12.5", false);
        assertTrue(press(ENTER, false));
        assertEquals(12.5f, value[0]);
    }

    @Test
    void invalidValueAndEscapePreserveOriginalValue() {
        beginEditing(false);
        type("01:02:60", false);
        assertFalse(press(ENTER, false));
        assertEquals(10.1234f, value[0]);
        frame(false);
        frame(false);
        assertFalse(press(ESCAPE, false));
        assertEquals(10.1234f, value[0]);
    }

    @Test
    void outOfRangeInputCanBeCorrected() {
        beginEditing(false);
        type("25:00:00", false);
        assertFalse(press(ENTER, false));
        assertEquals(10.1234f, value[0]);
        frame(false);
        frame(false);
        type("24:00:00", false);
        assertTrue(press(ENTER, false));
        assertEquals(86400f, value[0]);
    }

    @Test
    void doubleClickSliderAndCommitOnFocusLoss() {
        io.setMousePos(x, y);
        io.setMouseDown(0, true);
        frame(true);
        io.setMouseDown(0, false);
        frame(true);
        io.setMouseDown(0, true);
        frame(true);
        io.setMouseDown(0, false);
        frame(true);
        frame(true);
        type("00:01:30.25", true);
        io.setMousePos(400, 300);
        io.setMouseDown(0, true);
        assertTrue(frame(true));
        assertEquals(90.25f, value[0]);
    }

    @Test
    void escapeDiscardsValidEditedValue() {
        beginEditing(false);
        type("120", false);
        assertFalse(press(ESCAPE, false));
        assertEquals(10.1234f, value[0]);
    }

    @Test
    void leavingUnchangedInputDoesNotRoundValue() {
        beginEditing(false);
        assertFalse(press(ENTER, false));
        assertEquals(10.1234f, value[0]);
    }

    @Test
    void nativeDragAndSliderStillChangeValues() {
        io.setMousePos(x, y);
        io.setMouseDown(0, true);
        frame(false);
        io.setMousePos(x + 40, y);
        assertTrue(frame(false));
        assertTrue(value[0] > 10.1234f);
        io.setMouseDown(0, false);
        frame(false);

        io.setMousePos(x + 60, y);
        io.setMouseDown(0, true);
        assertTrue(frame(true));
        assertTrue(value[0] > 10000);
    }
}
