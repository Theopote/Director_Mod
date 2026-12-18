package com.director.ui.timeline.ui;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.playback.camera.CameraCurveChannels;
import com.director.ui.timeline.commands.ApplyCameraKeyframeEasingCommand;
import com.director.ui.timeline.commands.BatchSetCameraKeyframeChannelCommand;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;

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

    @Test
    void zoomRangePreservesAnchorValueAndScalesSpan() {
        CameraGraphEditor.Range r = new CameraGraphEditor.Range(0f, 100f);
        CameraGraphEditor.Range zoomedIn = CameraGraphEditor.zoomRange(r, 25f, 0.5f);
        assertEquals(50f, zoomedIn.max() - zoomedIn.min(), 1e-4f);
        // 锚点 25 仍在 25% 位置：min = 12.5, max = 62.5
        assertEquals(12.5f, zoomedIn.min(), 1e-4f);
        assertEquals(62.5f, zoomedIn.max(), 1e-4f);
    }

    @Test
    void batchChannelCommandAppliesAndUndoesAtomically() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        CameraKeyframe k1 = new CameraKeyframe("K1", 1f);
        CameraKeyframe k2 = new CameraKeyframe("K2", 2f);
        k1.setPosition(new Vector3f(10f, 20f, 30f));
        k2.setPosition(new Vector3f(15f, 25f, 35f));

        BatchSetCameraKeyframeChannelCommand cmd = new BatchSetCameraKeyframeChannelCommand(
                model, CameraCurveChannels.Y, List.of(k1, k2), 5f);
        cmd.execute();
        assertEquals(25f, k1.getPosition().y, 1e-5f);
        assertEquals(30f, k2.getPosition().y, 1e-5f);

        cmd.undo();
        assertEquals(20f, k1.getPosition().y, 1e-5f);
        assertEquals(25f, k2.getPosition().y, 1e-5f);
    }

    @Test
    void curveChannelsWriteSameKeyframeInstancesAsTimelinePath() {
        // Camera Graph and Timeline share CameraKeyframe object identity (not a DTO copy).
        CameraKeyframe key = new CameraKeyframe("shared", 1f);
        key.setPosition(new Vector3f(1f, 2f, 3f));
        float before = CameraCurveChannels.X.read(key);
        CameraCurveChannels.X.write(key, before + 4f);
        assertEquals(5f, key.getPosition().x, 1e-5f);
        assertEquals(5f, CameraCurveChannels.X.read(key), 1e-5f);
    }

    @Test
    void easingPresetCommandAppliesAllPresetsAndRestoresOnUndo() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        CameraKeyframe k0 = new CameraKeyframe("K0", 0f);
        CameraKeyframe k1 = new CameraKeyframe("K1", 2f);
        CameraKeyframe k2 = new CameraKeyframe("K2", 4f);
        k0.setPosition(new Vector3f(0f, 0f, 0f));
        k1.setPosition(new Vector3f(3f, 6f, 0f));
        k2.setPosition(new Vector3f(9f, 12f, 0f));
        List<CameraKeyframe> ordered = List.of(k0, k1, k2);

        ApplyCameraKeyframeEasingCommand easeIn = new ApplyCameraKeyframeEasingCommand(
                model, ordered, List.of(k1), ApplyCameraKeyframeEasingCommand.EasingPreset.EASE_IN);
        easeIn.execute();
        assertEquals(CameraKeyframe.KeyType.MANUAL_BEZIER, k1.getKeyType());
        assertEquals(CameraKeyframe.SegmentPathType.BEZIER, k1.getSegmentPathType());
        assertEquals(CameraKeyframe.HandleMode.FREE, k1.getHandleMode());
        assertEquals(0f, k1.getBezierInHandle().length(), 1e-5f);
        assertEquals(2f, k1.getBezierOutHandle().x, 1e-5f);
        assertEquals(2f, k1.getBezierOutHandle().y, 1e-5f);

        easeIn.undo();
        assertEquals(CameraKeyframe.KeyType.STANDARD, k1.getKeyType());
        assertEquals(CameraKeyframe.SegmentPathType.DEFAULT, k1.getSegmentPathType());
        assertEquals(CameraKeyframe.HandleMode.AUTO, k1.getHandleMode());

        ApplyCameraKeyframeEasingCommand hold = new ApplyCameraKeyframeEasingCommand(
                model, ordered, List.of(k1), ApplyCameraKeyframeEasingCommand.EasingPreset.HOLD);
        hold.execute();
        assertEquals(CameraKeyframe.KeyType.HOLD, k1.getKeyType());
        assertEquals(CameraKeyframe.SegmentPathType.HOLD, k1.getSegmentPathType());
    }
}
