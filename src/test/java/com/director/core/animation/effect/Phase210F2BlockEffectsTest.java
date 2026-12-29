package com.director.core.animation.effect;

import com.director.core.animation.BlockAnimationSnapshot;
import com.director.core.animation.effect.impl.EffectPositionResolver;
import com.director.core.animation.effect.ui.EffectUIHelper;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.RotationAxis;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-F.2 regression tests covering:
 * - F0-P1-01: EffectUIHelper availability & all 6 block effect registrations
 * - F0-P1-03: Transform-aware particle anchor resolution for moving/rotated/whole-container blocks
 * - F0-P2-03: Unified deterministic RNG seeding across all 6 block effects
 */
class Phase210F2BlockEffectsTest {

    @Test
    void effectUiHelperIsAvailableAndAllSixEffectsAreRegistered() {
        assertTrue(EffectUIHelper.isUIAvailable(),
                "EffectUIHelper must resolve UITheme$DarkTheme cleanly so effect parameter UIs are never blank");
        for (EffectType type : EffectType.values()) {
            IBlockEffect impl = BlockEffectRegistry.get(type);
            assertNotNull(impl, "Missing IBlockEffect implementation for " + type);
            assertNotNull(impl.getDefaultParams(), "Default params missing for " + type);
            assertFalse(impl.getDefaultParams().isEmpty(), "Default params empty for " + type);
        }
    }

    @Test
    void resolveBlockCenterTracksLocalTransformAndFallsBackWhenNullOrNonFinite() {
        BlockPos pos = new BlockPos(10, 64, -5);
        BlockAnimationSnapshot snapshot = new BlockAnimationSnapshot(pos, null);

        // Null transform -> grid center
        Vec3d rest = EffectPositionResolver.resolveBlockCenter(snapshot);
        assertEquals(10.5, rest.x, 1e-5);
        assertEquals(64.5, rest.y, 1e-5);
        assertEquals(-4.5, rest.z, 1e-5);

        // Translated falling/flying block -> follows virtual block center
        MatrixStack stack = new MatrixStack();
        stack.translate(1.25f, 5.5f, -2.0f);
        snapshot.setTransform(stack);
        Vec3d moved = EffectPositionResolver.resolveBlockCenter(snapshot);
        assertEquals(11.75, moved.x, 1e-4);
        assertEquals(70.0, moved.y, 1e-4);
        assertEquals(-6.5, moved.z, 1e-4);

        // Non-finite matrix -> safely falls back to grid center
        MatrixStack badStack = new MatrixStack();
        badStack.peek().getPositionMatrix().m30(Float.NaN);
        snapshot.setTransform(badStack);
        Vec3d fallback = EffectPositionResolver.resolveBlockCenter(snapshot);
        assertEquals(10.5, fallback.x, 1e-5);
        assertEquals(64.5, fallback.y, 1e-5);
        assertEquals(-4.5, fallback.z, 1e-5);
    }

    @Test
    void resolveBlockBaseTracksTranslationAndStaysLevelUnderCenterRotation() {
        BlockPos pos = new BlockPos(4, 70, 8);
        BlockAnimationSnapshot snapshot = new BlockAnimationSnapshot(pos, null);

        // Pure translation +3 on Y with 0.05 height offset -> Y = 73.05
        MatrixStack translateStack = new MatrixStack();
        translateStack.translate(0f, 3.0f, 0f);
        snapshot.setTransform(translateStack);
        Vec3d translatedBase = EffectPositionResolver.resolveBlockBase(snapshot, 0.05);
        assertEquals(4.5, translatedBase.x, 1e-4);
        assertEquals(73.05, translatedBase.y, 1e-4);
        assertEquals(8.5, translatedBase.z, 1e-4);

        // Spin around block center (0.5, 0.5, 0.5) -> base stays directly beneath block
        MatrixStack spinStack = new MatrixStack();
        spinStack.translate(0.5f, 0.5f, 0.5f);
        spinStack.multiply(RotationAxis.POSITIVE_X.rotationDegrees(180f));
        spinStack.translate(-0.5f, -0.5f, -0.5f);
        snapshot.setTransform(spinStack);
        Vec3d spunBase = EffectPositionResolver.resolveBlockBase(snapshot, 0.01);
        assertEquals(4.5, spunBase.x, 1e-4);
        assertEquals(70.01, spunBase.y, 1e-4);
        assertEquals(8.5, spunBase.z, 1e-4);

        // Non-finite offset safely defaults to 0
        Vec3d safeOffset = EffectPositionResolver.resolveBlockBase(snapshot, Double.NaN);
        assertEquals(70.0, safeOffset.y, 1e-4);
    }

    @Test
    void resolveBlockCenterSupportsSharedWorldTransform() {
        BlockPos pos = new BlockPos(2, 60, 4);
        BlockAnimationSnapshot snapshot = new BlockAnimationSnapshot(pos, null);
        snapshot.setSharedWorldTransform(new Matrix4f().translation(0f, 4.0f, -1.5f));

        Vec3d center = EffectPositionResolver.resolveBlockCenter(snapshot);
        assertEquals(2.5, center.x, 1e-4);
        assertEquals(64.5, center.y, 1e-4);
        assertEquals(3.0, center.z, 1e-4);
    }

    @Test
    void deterministicRandomIsReproducibleAndHandlesEdgeInputs() {
        BlockPos a = new BlockPos(1, 65, 2);
        BlockPos b = new BlockPos(1, 65, 3);

        assertEquals(
                EffectPositionResolver.deterministicSeed(a, 0.25f),
                EffectPositionResolver.deterministicSeed(a, 0.25f));
        assertNotEquals(
                EffectPositionResolver.deterministicSeed(a, 0.25f),
                EffectPositionResolver.deterministicSeed(b, 0.25f));
        assertNotEquals(
                EffectPositionResolver.deterministicSeed(a, 0.25f),
                EffectPositionResolver.deterministicSeed(a, 0.50f));

        Random r1 = EffectPositionResolver.deterministicRandom(a, 0.25f);
        Random r2 = EffectPositionResolver.deterministicRandom(a, 0.25f);
        for (int i = 0; i < 8; i++) {
            assertEquals(r1.nextDouble(), r2.nextDouble(), 0.0);
        }

        // Edge inputs: null pos / NaN t must not throw
        assertDoesNotThrow(() -> EffectPositionResolver.deterministicRandom(null, Float.NaN).nextDouble());
    }
}
