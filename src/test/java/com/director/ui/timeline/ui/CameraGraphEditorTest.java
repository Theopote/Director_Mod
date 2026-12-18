package com.director.ui.timeline.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CameraGraphEditorTest {

    @Test
    void sampleCountAdaptsToPlotWidthWithSafeBounds() {
        assertEquals(48, CameraGraphEditor.sampleCount(60f));
        assertEquals(200, CameraGraphEditor.sampleCount(600f));
        assertEquals(512, CameraGraphEditor.sampleCount(3000f));
        assertEquals(48, CameraGraphEditor.sampleCount(Float.NaN));
    }

    @Test
    void chooseNiceStepProducesClean125Intervals() {
        assertEquals(2.0f, CameraGraphEditor.chooseNiceStep(10f, 4), 1e-5f);
        assertEquals(5.0f, CameraGraphEditor.chooseNiceStep(22f, 4), 1e-5f);
        assertEquals(0.5f, CameraGraphEditor.chooseNiceStep(2.0f, 4), 1e-5f);
        assertEquals(10.0f, CameraGraphEditor.chooseNiceStep(40f, 4), 1e-5f);
    }

    @Test
    void formatAxisAndTimeTicksStayCompact() {
        assertEquals("0", CameraGraphEditor.formatAxisValue(0f, 1f));
        assertEquals("12", CameraGraphEditor.formatAxisValue(12f, 2f));
        assertEquals("1.5", CameraGraphEditor.formatAxisValue(1.5f, 0.5f));
        assertEquals("0.25", CameraGraphEditor.formatAxisValue(0.25f, 0.05f));

        assertEquals("0s", CameraGraphEditor.formatTimeTick(0f, 1f));
        assertEquals("3s", CameraGraphEditor.formatTimeTick(3f, 1f));
        assertEquals("1.5s", CameraGraphEditor.formatTimeTick(1.5f, 0.5f));
    }
}
