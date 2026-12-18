package com.director.client.renderer;

import net.minecraft.util.math.Box;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class InteractionHintRendererTest {

    @Test
    void positiveFacesAreBrighterThanNegativeFacesOnEachAxis() {
        float[] posX = InteractionHintRenderer.axisBaseColor(0);
        float[] negX = InteractionHintRenderer.axisBaseColor(1);
        assertTrue(posX[0] > posX[1] && posX[0] > posX[2], "+X should be red");
        assertTrue(negX[0] > negX[1] && negX[0] > negX[2], "-X should be red");
        assertTrue(posX[0] > negX[0], "+X should be brighter than -X");

        float[] posY = InteractionHintRenderer.axisBaseColor(2);
        float[] negY = InteractionHintRenderer.axisBaseColor(3);
        assertTrue(posY[1] > posY[0] && posY[1] > posY[2], "+Y should be green");
        assertTrue(negY[1] > negY[0] && negY[1] > negY[2], "-Y should be green");
        assertTrue(posY[1] > negY[1], "+Y should be brighter than -Y");

        float[] posZ = InteractionHintRenderer.axisBaseColor(4);
        float[] negZ = InteractionHintRenderer.axisBaseColor(5);
        assertTrue(posZ[2] > posZ[0] && posZ[2] > posZ[1], "+Z should be blue");
        assertTrue(negZ[2] > negZ[0] && negZ[2] > negZ[1], "-Z should be blue");
        assertTrue(posZ[2] > negZ[2], "+Z should be brighter than -Z");
    }

    @Test
    void signedFaceDeltaReflectsOutwardExpansionAndInwardShrinkage() {
        Box base = new Box(0, 0, 0, 10, 10, 10);

        assertEquals(3L, InteractionHintRenderer.computeSignedFaceDelta(base, new Box(0, 0, 0, 13, 10, 10), 0));
        assertEquals(-2L, InteractionHintRenderer.computeSignedFaceDelta(base, new Box(0, 0, 0, 8, 10, 10), 0));

        assertEquals(4L, InteractionHintRenderer.computeSignedFaceDelta(base, new Box(-4, 0, 0, 10, 10, 10), 1));
        assertEquals(-1L, InteractionHintRenderer.computeSignedFaceDelta(base, new Box(1, 0, 0, 10, 10, 10), 1));

        assertEquals(2L, InteractionHintRenderer.computeSignedFaceDelta(base, new Box(0, 0, 0, 10, 12, 10), 2));
        assertEquals(5L, InteractionHintRenderer.computeSignedFaceDelta(base, new Box(0, -5, 0, 10, 10, 10), 3));

        assertEquals(6L, InteractionHintRenderer.computeSignedFaceDelta(base, new Box(0, 0, 0, 10, 10, 16), 4));
        assertEquals(-3L, InteractionHintRenderer.computeSignedFaceDelta(base, new Box(0, 0, 3, 10, 10, 10), 5));
    }

    @Test
    void formatSignedDeltaMatchesBlenderStyle() {
        assertEquals("+3", InteractionHintRenderer.formatSignedDelta(3));
        assertEquals("-2", InteractionHintRenderer.formatSignedDelta(-2));
        assertEquals("0", InteractionHintRenderer.formatSignedDelta(0));
    }
}
