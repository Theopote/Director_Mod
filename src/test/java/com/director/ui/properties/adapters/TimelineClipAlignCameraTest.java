package com.director.ui.properties.adapters;

import com.director.core.animation.sequence.SequenceEvaluator;
import com.director.core.animation.sequence.SequenceParameters;
import com.director.core.animation.sequence.evaluator.FlowType;
import com.director.core.container.Container;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TimelineClipAlignCameraTest {

    @Test
    void buildAlignsFarToNearAndClearsReverseAcrossObliqueCameraAngles() {
        SequenceParameters params = new SequenceParameters();
        params.setFlowType(FlowType.PLANAR);
        params.setReverse(true); // 即使之前勾选了反向，对齐后也应恢复确定语义

        // 斜向下视角：yaw=35°, pitch=25°
        Vec3d viewDir = Vec3d.fromPolar(25f, 35f).normalize();
        assertTrue(TimelineClipPropertyUi.alignPlaneAnglesToViewDirection(params, viewDir, false));
        assertFalse(params.isReverse(), "aligning to camera view must reset reverse flag");
        assertTrue(Float.isFinite(params.getPlaneYaw()));
        assertTrue(Float.isFinite(params.getPlanePitch()));

        SequenceEvaluator evaluator = new SequenceEvaluator();
        Container.BoundingBox bounds = new Container.BoundingBox(new BlockPos(-20, 40, -20), new BlockPos(20, 80, 20));

        // 沿摄像机视线取一个近点和远点
        BlockPos near = BlockPos.ofFloored(viewDir.multiply(5.0).add(0, 64, 0));
        BlockPos far = BlockPos.ofFloored(viewDir.multiply(20.0).add(0, 64, 0));

        double nearScore = evaluator.evaluate(near, bounds, params).finalScore();
        double farScore = evaluator.evaluate(far, bounds, params).finalScore();
        assertTrue(farScore < nearScore,
                "build mode (far -> near) must score far block earlier than near block: far=" + farScore + ", near=" + nearScore);
    }

    @Test
    void demolitionAlignsNearToFarAndVerticalViewDoesNotProduceNaN() {
        SequenceParameters params = new SequenceParameters();
        params.setFlowType(FlowType.PLANAR);
        params.setReverse(true);

        // 俯视 90°（极端垂直视角，验证 asin 夹紧不产生 NaN）
        Vec3d downDir = new Vec3d(0.0, -1.0000001, 0.0);
        assertTrue(TimelineClipPropertyUi.alignPlaneAnglesToViewDirection(params, downDir, true));
        assertFalse(params.isReverse());
        assertTrue(Float.isFinite(params.getPlaneYaw()));
        assertTrue(Float.isFinite(params.getPlanePitch()));

        SequenceEvaluator evaluator = new SequenceEvaluator();
        Container.BoundingBox bounds = new Container.BoundingBox(new BlockPos(0, 50, 0), new BlockPos(10, 80, 10));
        BlockPos nearTop = new BlockPos(5, 78, 5);
        BlockPos farBottom = new BlockPos(5, 52, 5);

        double nearScore = evaluator.evaluate(nearTop, bounds, params).finalScore();
        double farScore = evaluator.evaluate(farBottom, bounds, params).finalScore();
        assertTrue(nearScore < farScore,
                "demolition mode (near -> far) must score near block earlier than far block: near=" + nearScore + ", far=" + farScore);
    }
}
