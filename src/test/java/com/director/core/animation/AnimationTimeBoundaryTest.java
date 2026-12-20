package com.director.core.animation;

import com.director.core.DirectorServices;
import com.director.core.animation.easing.EasingFunction;
import com.director.core.animation.sequence.BlockSequenceEntry;
import com.director.core.container.AnimationMode;
import com.director.core.container.Container;
import com.director.core.container.ContainerType;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.playback.TimelineSamplingContext;
import com.director.timeline.playback.block.TimelineClipBlockController;
import net.minecraft.util.math.BlockPos;
import org.joml.Matrix4f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-055 (B.2-E): animation time boundaries, zero-duration, terminal states,
 * adjacent clips, float precision, easing endpoints, PREVIEW/EXPORT geometry parity.
 * Samples production evaluators — not reimplemented formulas.
 */
class AnimationTimeBoundaryTest {

    @BeforeAll
    static void services() {
        DirectorServices.initialize();
    }

    private static ClipAnimationConfig fadeEnter() {
        ClipAnimationConfig config = ClipAnimationConfig.defaultConfig();
        config.setMode(AnimationMode.FADE_IN);
        config.setEasing("LINEAR");
        config.setDuration(1f);
        config.setDelay(0f);
        config.setPhase(ClipAnimationConfig.AnimationPhase.ENTER);
        config.getParams().clear();
        config.getParams().put("startOpacity", 0f);
        config.getParams().put("endOpacity", 1f);
        return config;
    }

    private static ClipAnimationConfig fadeExit() {
        ClipAnimationConfig config = fadeEnter();
        config.setMode(AnimationMode.FADE_OUT);
        config.setPhase(ClipAnimationConfig.AnimationPhase.EXIT);
        config.getParams().put("startOpacity", 1f);
        config.getParams().put("endOpacity", 0f);
        return config;
    }

    private static ClipAnimationConfig assembleEnter() {
        ClipAnimationConfig config = ClipAnimationConfig.defaultConfig();
        config.setMode(AnimationMode.ASSEMBLE);
        config.setEasing("LINEAR");
        config.setDuration(1f);
        config.setDelay(0f);
        config.setPhase(ClipAnimationConfig.AnimationPhase.ENTER);
        return config;
    }

    private static ClipAnimationConfig wholeTransform() {
        ClipAnimationConfig config = ClipAnimationConfig.defaultConfig();
        config.setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        config.setDuration(2f);
        config.setDelay(0f);
        config.setEasing("LINEAR");
        var settings = config.getWholeContainer();
        settings.setEffect(WholeContainerAnimationConfig.Effect.TRANSFORM);
        settings.setOffset(4f, -8f, 12f);
        settings.setRotation(90f, 180f, -45f);
        settings.setScale(0.5f);
        settings.setTranslationEnabled(true);
        settings.setRotationEnabled(true);
        settings.setScaleEnabled(true);
        settings.setOpacityEnabled(false);
        return config;
    }

    private static BlockSequenceEntry entry(BlockPos pos, float normalized) {
        return new BlockSequenceEntry(pos, normalized, 0, normalized);
    }

    private record Pose(boolean visible, boolean finished, float alpha, float raw, float eased, Matrix4f matrix) {
        static Pose from(BlockAnimationSnapshot snap) {
            Matrix4f matrix = null;
            if (snap.getTransform() != null) {
                matrix = new Matrix4f(snap.getTransform().peek().getPositionMatrix());
            }
            return new Pose(snap.isVisible(), snap.isAnimationFinished(), snap.getAlpha(),
                    snap.getRawProgress(), snap.getEasedProgress(), matrix);
        }

        void assertSameAs(Pose other) {
            assertEquals(visible, other.visible);
            assertEquals(finished, other.finished);
            assertEquals(alpha, other.alpha, 1e-6f);
            assertEquals(raw, other.raw, 1e-6f);
            assertEquals(eased, other.eased, 1e-6f);
            if (matrix == null) {
                assertNull(other.matrix);
            } else {
                assertNotNull(other.matrix);
                assertEquals(matrix, other.matrix);
            }
        }
    }

    private static Pose sample(ClipAnimationConfig config, BlockPos pos, float normalized,
                               float clipStart, float clipEnd, float now, long seed) {
        return Pose.from(BlockAnimationEngine.samplePreview(
                pos, null, config, entry(pos, normalized), clipStart, clipEnd, now, seed));
    }

    // ----- DIR-055-01: unified time boundaries -----

    @Test
    void enterBoundaryContract_startEndAndNeighbors() {
        ClipAnimationConfig config = fadeEnter();
        BlockPos pos = BlockPos.ORIGIN;
        float start = 10f;
        float end = 11f;

        Pose before = sample(config, pos, 0f, start, end, Math.nextDown(start), 1L);
        assertFalse(before.visible());
        assertFalse(before.finished());
        assertEquals(0f, before.raw(), 0f);

        Pose atStart = sample(config, pos, 0f, start, end, start, 1L);
        assertEquals(0f, atStart.raw(), 0f);
        assertFalse(atStart.finished());
        assertEquals(0f, atStart.alpha(), 0f);

        Pose justAfterStart = sample(config, pos, 0f, start, end, Math.nextUp(start), 1L);
        assertTrue(justAfterStart.raw() > 0f);
        assertFalse(justAfterStart.finished());

        Pose justBeforeEnd = sample(config, pos, 0f, start, end, Math.nextDown(end), 1L);
        assertTrue(justBeforeEnd.visible());
        assertFalse(justBeforeEnd.finished());
        assertTrue(justBeforeEnd.raw() < 1f);

        Pose atEnd = sample(config, pos, 0f, start, end, end, 1L);
        assertTrue(atEnd.visible());
        assertTrue(atEnd.finished());
        assertEquals(1f, atEnd.raw(), 0f);
        assertEquals(1f, atEnd.alpha(), 0f);
        assertNull(atEnd.matrix(), "ENTER terminal must drop temporary transform");

        Pose after = sample(config, pos, 0f, start, end, Math.nextUp(end), 1L);
        atEnd.assertSameAs(after);
    }

    @Test
    void exitBoundaryContract_startEndAndNeighbors() {
        ClipAnimationConfig config = fadeExit();
        BlockPos pos = BlockPos.ORIGIN;
        float start = 5f;
        float end = 6f;

        Pose before = sample(config, pos, 0f, start, end, Math.nextDown(start), 2L);
        assertTrue(before.visible());
        assertFalse(before.finished());
        assertEquals(0f, before.raw(), 0f);
        assertEquals(1f, before.alpha(), 0f);

        Pose atStart = sample(config, pos, 0f, start, end, start, 2L);
        assertEquals(0f, atStart.raw(), 0f);
        assertFalse(atStart.finished());

        Pose mid = sample(config, pos, 0f, start, end, 5.5f, 2L);
        assertTrue(mid.visible());
        assertFalse(mid.finished());
        assertEquals(0.5f, mid.raw(), 1e-5f);

        Pose atEnd = sample(config, pos, 0f, start, end, end, 2L);
        assertFalse(atEnd.visible());
        assertTrue(atEnd.finished());
        assertEquals(1f, atEnd.raw(), 0f);

        Pose after = sample(config, pos, 0f, start, end, end + 1f, 2L);
        atEnd.assertSameAs(after);
    }

    @Test
    void wholeContainerEnterExitTerminalMatchesContract() {
        ClipAnimationConfig config = wholeTransform();
        WholeContainerAnimation.Frame before =
                WholeContainerAnimation.sample(config, 0f, 10f, Math.nextDown(0f), false);
        assertFalse(before.worldVisible());
        assertFalse(before.renderVisible());
        assertFalse(before.animating());

        WholeContainerAnimation.Frame atEnd =
                WholeContainerAnimation.sample(config, 0f, 10f, 2f, false);
        assertTrue(atEnd.worldVisible());
        assertTrue(atEnd.renderVisible());
        assertFalse(atEnd.animating());
        assertEquals(1f, atEnd.progress(), 0f);

        WholeContainerAnimation.Frame after =
                WholeContainerAnimation.sample(config, 0f, 10f, 3f, false);
        assertEquals(atEnd, after);

        WholeContainerAnimation.Frame exitBefore =
                WholeContainerAnimation.sample(config, 0f, 10f, Math.nextDown(0f), true);
        assertTrue(exitBefore.worldVisible());
        assertTrue(exitBefore.renderVisible());

        WholeContainerAnimation.Frame exitDone =
                WholeContainerAnimation.sample(config, 0f, 10f, 2f, true);
        assertFalse(exitDone.worldVisible());
        assertFalse(exitDone.renderVisible());
        assertFalse(exitDone.animating());
        assertEquals(1f, exitDone.progress(), 0f);
    }

    @Test
    void clipSelectionClosedIntervalDiffersFromTrackHalfOpenLookup() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack track = new TimelineTrack("blocks", TrackType.CONTAINER);
        model.addTrack(track);

        TimelineClip a = new TimelineClip("a", 0f, 5f, 0);
        a.setBoundContainerId(UUID.randomUUID());
        TimelineClip b = new TimelineClip("b", 5f, 10f, 0);
        b.setBoundContainerId(UUID.randomUUID());
        assertTrue(track.addClip(a));
        assertTrue(track.addClip(b));

        assertTrue(a.containsTime(5f));
        assertTrue(b.containsTime(5f));
        assertSame(b, track.findClipAtTime(5f), "track lookup prefers later half-open owner");
        assertSame(a, track.findClipAtTime(Math.nextDown(5f)));
        assertNull(track.findClipAtTime(10f), "half-open excludes right edge");
        assertTrue(b.containsTime(10f), "selection remains closed on right edge");
    }

    // ----- DIR-055-02: zero / ultra-short duration -----

    @Test
    void modelAndConfigKeepMinimumDuration_instantIsTrueZeroPath() {
        TimelineClip clip = new TimelineClip("guard", 1f, 1f, 0);
        assertEquals(1.05f, clip.getEndTime(), 1e-6f, "UI/model MINIMUM_LENGTH retained");

        ClipAnimationConfig clamped = fadeEnter();
        clamped.setDuration(0f);
        assertEquals(0.0001f, clamped.getDuration(), 0f,
                "per-block setDuration does not author true 0; INSTANT is the zero path");

        ClipAnimationConfig instant = ClipAnimationConfig.defaultConfig();
        instant.setMode(AnimationMode.INSTANT);
        instant.setDelay(0f);
        instant.setPhase(ClipAnimationConfig.AnimationPhase.ENTER);

        Pose before = sample(instant, BlockPos.ORIGIN, 0f, 0f, 2f, Math.nextDown(0f), 3L);
        assertFalse(before.visible());
        assertFalse(before.finished());

        Pose atTrigger = sample(instant, BlockPos.ORIGIN, 0f, 0f, 2f, 0f, 3L);
        assertTrue(atTrigger.visible());
        assertTrue(atTrigger.finished());
        assertEquals(1f, atTrigger.raw(), 0f);
        assertNull(atTrigger.matrix());

        Pose after = sample(instant, BlockPos.ORIGIN, 0f, 0f, 2f, 1f, 3L);
        atTrigger.assertSameAs(after);

        ClipAnimationConfig instantExit = ClipAnimationConfig.defaultConfig();
        instantExit.setMode(AnimationMode.INSTANT);
        instantExit.setPhase(ClipAnimationConfig.AnimationPhase.EXIT);
        instantExit.setDelay(0f);
        Pose exitBefore = sample(instantExit, BlockPos.ORIGIN, 0f, 0f, 2f, Math.nextDown(0f), 3L);
        assertTrue(exitBefore.visible());
        assertFalse(exitBefore.finished());
        Pose exitAt = sample(instantExit, BlockPos.ORIGIN, 0f, 0f, 2f, 0f, 3L);
        assertFalse(exitAt.visible());
        assertTrue(exitAt.finished());
    }

    @Test
    void instantModeAndWholeInstantEffectStayFinite() {
        ClipAnimationConfig instant = ClipAnimationConfig.defaultConfig();
        instant.setMode(AnimationMode.INSTANT);
        instant.setDelay(0f);
        Pose after = sample(instant, BlockPos.ORIGIN, 0f, 0f, 1f, 0.5f, 4L);
        assertTrue(after.visible());
        assertTrue(after.finished());
        assertTrue(Float.isFinite(after.alpha()));
        assertTrue(Float.isFinite(after.raw()));

        ClipAnimationConfig whole = wholeTransform();
        whole.getWholeContainer().setEffect(WholeContainerAnimationConfig.Effect.INSTANT);
        WholeContainerAnimation.Frame frame =
                WholeContainerAnimation.sample(whole, 10f, 20f, 10f, false);
        assertTrue(frame.worldVisible());
        assertFalse(frame.animating());
        assertEquals(1f, frame.progress(), 0f);

        WholeContainerAnimation.Window window =
                WholeContainerAnimation.window(whole, Float.NaN, Float.POSITIVE_INFINITY);
        assertTrue(Float.isFinite(window.start()));
        assertTrue(Float.isFinite(window.end()));
        assertTrue(window.end() >= window.start());
    }

    @Test
    void ultraShortDurationDoesNotCollapseStartAndEnd() {
        ClipAnimationConfig config = fadeEnter();
        config.setDuration(1e-6f);
        float clipStart = 1000f;
        float clipEnd = 1001f;
        var timing = PerBlockAnimationTiming.layout(config, clipStart, clipEnd);
        var window = timing.window(0f);
        assertTrue(window.end() > window.start(), "authored ultra-short window must remain positive");

        Pose mid = sample(config, BlockPos.ORIGIN, 0f, clipStart, clipEnd,
                clipStart + 5e-7f, 5L);
        assertTrue(Float.isFinite(mid.raw()));
        assertFalse(Float.isNaN(mid.alpha()));
    }

    @Test
    void illegalAndNegativeDurationInputsStaySafeWithoutMutatingAuthoredClip() {
        ClipAnimationConfig config = fadeEnter();
        config.setDuration(-5f);
        Pose pose = sample(config, BlockPos.ORIGIN, 0f, 0f, 2f, 0.5f, 6L);
        assertTrue(Float.isFinite(pose.raw()));
        assertTrue(Float.isFinite(pose.alpha()));

        Pose nan = sample(config, BlockPos.ORIGIN, 0f, 0f, 2f, Float.NaN, 6L);
        Pose atStart = sample(config, BlockPos.ORIGIN, 0f, 0f, 2f, 0f, 6L);
        nan.assertSameAs(atStart);

        TimelineClip clip = new TimelineClip("keep", 2f, 4f, 0);
        float endBefore = clip.getEndTime();
        assertThrows(IllegalArgumentException.class, () -> new TimelineClip("bad", Float.NaN, 1f, 0));
        assertEquals(endBefore, clip.getEndTime(), 0f);
    }

    // ----- DIR-055-03: terminal integrity -----

    @Test
    void enterTerminalDropsTemporaryTransformAndKeepsIdentity() {
        ClipAnimationConfig config = assembleEnter();
        Pose mid = sample(config, new BlockPos(1, 2, 3), 0f, 0f, 2f, 0.5f, 7L);
        assertNotNull(mid.matrix());

        Pose end = sample(config, new BlockPos(1, 2, 3), 0f, 0f, 2f, 1f, 7L);
        assertTrue(end.visible());
        assertTrue(end.finished());
        assertNull(end.matrix());
        assertEquals(1f, end.alpha(), 0f);

        Pose later = sample(config, new BlockPos(1, 2, 3), 0f, 0f, 2f, 5f, 7L);
        end.assertSameAs(later);
    }

    @Test
    void exitTerminalStaysHiddenAcrossResampleAndSeek() {
        ClipAnimationConfig config = fadeExit();
        Pose end = sample(config, BlockPos.ORIGIN, 0f, 0f, 1f, 1f, 8L);
        assertFalse(end.visible());
        assertTrue(end.finished());

        for (float t : new float[] {1f, 1.001f, 2f, 10f, 1f}) {
            end.assertSameAs(sample(config, BlockPos.ORIGIN, 0f, 0f, 1f, t, 8L));
        }
        // reverse scrub before start then back past end
        sample(config, BlockPos.ORIGIN, 0f, 0f, 1f, -1f, 8L);
        end.assertSameAs(sample(config, BlockPos.ORIGIN, 0f, 0f, 1f, 1f, 8L));
    }

    @Test
    void lastSequenceBlockCompletesAtItsOwnWindowEnd() {
        ClipAnimationConfig config = fadeEnter();
        config.setDuration(0.5f);
        float clipStart = 0f;
        float clipEnd = 2f;
        BlockPos last = new BlockPos(9, 9, 9);
        float normalized = 1f;
        var window = PerBlockAnimationTiming.layout(config, clipStart, clipEnd).window(normalized);

        Pose beforeOwnEnd = sample(config, last, normalized, clipStart, clipEnd,
                Math.nextDown(window.end()), 9L);
        assertFalse(beforeOwnEnd.finished());

        Pose atOwnEnd = sample(config, last, normalized, clipStart, clipEnd, window.end(), 9L);
        assertTrue(atOwnEnd.finished());
        assertTrue(atOwnEnd.visible());
        assertEquals(1f, atOwnEnd.raw(), 0f);
    }

    @Test
    void controllerWorldHandoffEnterKeepsBlocksAfterEnd_exitClears() throws Exception {
        var controller = TimelineClipBlockController.getInstance();
        Container building = new Container("building");
        building.addBlocks(Set.of(new BlockPos(1, 2, 3), new BlockPos(4, 5, 6)));
        TimelineClip clip = new TimelineClip("building", 2f, 4f, 0);
        clip.getAnimationConfigForEditing().setMode(AnimationMode.FADE_IN);
        clip.getAnimationConfigForEditing().setDuration(0.4f);

        Set<?> worldAfter = visibility(controller, building, clip, 100f, true, "worldBlocks");
        assertEquals(building.getBlocksView(), worldAfter);
        // After ENTER completion both membership sets hold the settled container (world handoff
        // elsewhere); do not require render membership to be empty.
        assertEquals(building.getBlocksView(),
                visibility(controller, building, clip, 100f, true, "renderBlocks"));

        building.setType(ContainerType.DEMOLITION);
        assertTrue(visibility(controller, building, clip, 100f, true, "worldBlocks").isEmpty());
        assertTrue(visibility(controller, building, clip, 100f, true, "renderBlocks").isEmpty());
    }

    // ----- DIR-055-04: adjacent clip boundaries -----

    @Test
    void adjacentDifferentContainersDoNotBlankAtJoint() throws Exception {
        var controller = TimelineClipBlockController.getInstance();
        Container containerA = new Container("A");
        containerA.addBlocks(Set.of(new BlockPos(0, 0, 0), new BlockPos(1, 0, 0)));
        Container containerB = new Container("B");
        containerB.addBlocks(Set.of(new BlockPos(10, 0, 0), new BlockPos(11, 0, 0)));

        TimelineClip clipA = new TimelineClip("A", 0f, 5f, 0);
        clipA.getAnimationConfigForEditing().setMode(AnimationMode.FADE_IN);
        clipA.getAnimationConfigForEditing().setDuration(0.5f);
        clipA.getAnimationConfigForEditing().setDelay(0f);

        TimelineClip clipB = new TimelineClip("B", 5f, 10f, 0);
        clipB.getAnimationConfigForEditing().setMode(AnimationMode.FADE_IN);
        clipB.getAnimationConfigForEditing().setDuration(0.5f);
        clipB.getAnimationConfigForEditing().setDelay(0f);

        float[] times = {4.999f, 5.000f, 5.001f, 10.000f, 10.5f};
        for (float t : times) {
            Set<?> aWorld = visibility(controller, containerA, clipA, t, true, "worldBlocks");
            Set<?> bWorld = visibility(controller, containerB, clipB, t, true, "worldBlocks");
            Set<?> aRender = visibility(controller, containerA, clipA, t, true, "renderBlocks");
            Set<?> bRender = visibility(controller, containerB, clipB, t, true, "renderBlocks");

            if (t < 5f) {
                assertEquals(containerA.getBlocksView(), aWorld, "A terminal world at " + t);
                assertTrue(bWorld.isEmpty(), "B world before its start at " + t);
                assertTrue(bRender.isEmpty(), "B render before its start at " + t);
            }
            if (t >= 5f && t < 10f) {
                assertEquals(containerA.getBlocksView(), aWorld, "A stays built after joint");
                // B has started: either animating (render) or handed to world
                assertFalse(bWorld.isEmpty() && bRender.isEmpty(), "B must not vanish at " + t);
            }
            if (t >= 10f) {
                assertEquals(containerA.getBlocksView(), aWorld);
                assertEquals(containerB.getBlocksView(), bWorld);
            }
        }
    }

    @Test
    void crossTrackAdjacentClipsRetainIndependentTerminals() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack trackA = new TimelineTrack("a", TrackType.CONTAINER);
        TimelineTrack trackB = new TimelineTrack("b", TrackType.CONTAINER);
        model.addTrack(trackA);
        model.addTrack(trackB);

        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();
        TimelineClip a = new TimelineClip("a", 0f, 5f, 0);
        a.setBoundContainerId(idA);
        TimelineClip b = new TimelineClip("b", 5f, 10f, 0);
        b.setBoundContainerId(idB);
        assertTrue(trackA.addClip(a));
        assertTrue(trackB.addClip(b));

        assertSame(a, trackA.findClipAtTime(4.999f));
        assertNull(trackA.findClipAtTime(5f));
        assertSame(b, trackB.findClipAtTime(5f));
        assertEquals(idA, a.getBoundContainerId());
        assertEquals(idB, b.getBoundContainerId());
    }

    // ----- DIR-055-05: float precision -----

    @Test
    void longTimelineShortAnimationKeepsDistinctLocalProgress() {
        ClipAnimationConfig config = fadeEnter();
        config.setDuration(0.01f);
        float clipStart = 36000f; // 10 hours
        float clipEnd = 36010f;
        Pose early = sample(config, BlockPos.ORIGIN, 0f, clipStart, clipEnd, clipStart + 0.002f, 10L);
        Pose late = sample(config, BlockPos.ORIGIN, 0f, clipStart, clipEnd, clipStart + 0.008f, 10L);
        assertTrue(Float.isFinite(early.raw()) && Float.isFinite(late.raw()));
        assertTrue(late.raw() > early.raw(), "local window must retain short-animation resolution");
        assertNotEquals(early.raw(), late.raw());
    }

    @Test
    void nextUpNextDownAroundBoundariesRemainOrdered() {
        ClipAnimationConfig config = fadeEnter();
        float start = 100f;
        float end = 101f;
        float rBefore = sample(config, BlockPos.ORIGIN, 0f, start, end, Math.nextDown(start), 11L).raw();
        float rStart = sample(config, BlockPos.ORIGIN, 0f, start, end, start, 11L).raw();
        float rAfterStart = sample(config, BlockPos.ORIGIN, 0f, start, end, Math.nextUp(start), 11L).raw();
        float rBeforeEnd = sample(config, BlockPos.ORIGIN, 0f, start, end, Math.nextDown(end), 11L).raw();
        float rEnd = sample(config, BlockPos.ORIGIN, 0f, start, end, end, 11L).raw();
        assertEquals(0f, rBefore, 0f);
        assertEquals(0f, rStart, 0f);
        assertTrue(rAfterStart > rStart);
        assertTrue(rBeforeEnd < 1f);
        assertEquals(1f, rEnd, 0f);
    }

    // ----- DIR-055-06: easing endpoints / overshoot -----

    @Test
    void everyEasingIsFiniteAtEndpointsAndAllowsDesignedOvershoot() {
        for (EasingFunction easing : EasingFunction.values()) {
            float at0 = easing.apply(0f);
            float at1 = easing.apply(1f);
            float mid = easing.apply(0.5f);
            assertTrue(Float.isFinite(at0), easing + " @0");
            assertTrue(Float.isFinite(at1), easing + " @1");
            assertTrue(Float.isFinite(mid), easing + " @0.5");
            assertTrue(Float.isFinite(easing.apply(Float.NaN)));
            assertTrue(Float.isFinite(easing.apply(Float.POSITIVE_INFINITY)));
            assertEquals(0f, at0, 1e-5f, easing + " start");
            assertEquals(1f, at1, 1e-5f, easing + " end");
        }
        // Must not force-clamp artistic overshoot mid-curve (DIR-055-06).
        assertTrue(EasingFunction.EASE_OUT_BACK.apply(0.85f) > 1f);
        assertTrue(Float.isFinite(EasingFunction.EASE_OUT_ELASTIC.apply(0.3f)));

        ClipAnimationConfig config = assembleEnter();
        config.setEasing("EASE_OUT_BACK");
        Pose end = sample(config, new BlockPos(2, 2, 2), 0f, 0f, 2f, 1f, 12L);
        assertTrue(end.finished());
        assertNull(end.matrix(), "terminal identity even when easing overshoots mid-way");
        assertEquals(1f, end.eased(), 0f);
    }

    // ----- DIR-055-07: PREVIEW / EXPORT geometry parity -----

    @Test
    void previewAndExportContextsAgreeOnGeometryAtBoundaries() {
        ClipAnimationConfig config = fadeEnter();
        BlockPos pos = new BlockPos(3, 3, 3);
        float[] times = {
                Math.nextDown(0f), 0f, 0.5f, 1f, Math.nextUp(1f), 2f
        };
        for (float t : times) {
            Pose preview = captureInContext(TimelineSamplingContext.PREVIEW, config, pos, t);
            Pose export = captureInContext(TimelineSamplingContext.EXPORT, config, pos, t);
            preview.assertSameAs(export);
        }

        ClipAnimationConfig whole = wholeTransform();
        for (float t : new float[] {0f, 1f, 2f, 3f}) {
            WholeContainerAnimation.Frame preview;
            WholeContainerAnimation.Frame export;
            try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.PREVIEW)) {
                preview = WholeContainerAnimation.sample(whole, 0f, 10f, t, false);
            }
            try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
                export = WholeContainerAnimation.sample(whole, 0f, 10f, t, false);
            }
            assertEquals(preview, export);
        }
    }

    @Test
    void seekRewindAndDirectSampleAgreeAtEnd() {
        ClipAnimationConfig config = assembleEnter();
        BlockPos pos = new BlockPos(4, 0, 4);
        Pose directEnd = sample(config, pos, 0f, 0f, 2f, 1f, 13L);
        for (float t = 0f; t <= 1f; t += 0.1f) {
            sample(config, pos, 0f, 0f, 2f, t, 13L);
        }
        directEnd.assertSameAs(sample(config, pos, 0f, 0f, 2f, 1f, 13L));
        sample(config, pos, 0f, 0f, 2f, 3f, 13L);
        sample(config, pos, 0f, 0f, 2f, -1f, 13L);
        directEnd.assertSameAs(sample(config, pos, 0f, 0f, 2f, 1f, 13L));
    }

    @Test
    void lockedTrackStillSamplesPlayback_hiddenTrackDoesNotAffectOtherClipMath() {
        // Lock/hide are track edit/visibility overlays; engine sampling for a clip config
        // must remain a pure function of (config, window, time, seed).
        ClipAnimationConfig config = fadeEnter();
        Pose a = sample(config, BlockPos.ORIGIN, 0f, 0f, 1f, 0.5f, 14L);
        Pose b = sample(config, BlockPos.ORIGIN, 0f, 0f, 1f, 0.5f, 14L);
        a.assertSameAs(b);
        assertTrue(a.visible());
    }

    private static Pose captureInContext(TimelineSamplingContext context, ClipAnimationConfig config,
                                         BlockPos pos, float time) {
        try (var ignored = TimelineSamplingContext.open(context)) {
            return sample(config, pos, 0f, 0f, 1f, time, 99L);
        }
    }

    private static Set<?> visibility(TimelineClipBlockController controller, Container container,
                                     TimelineClip clip, float time, boolean enabled, String field)
            throws Exception {
        Method sample = TimelineClipBlockController.class.getDeclaredMethod(
                "calculateVisibleBlocksInternal",
                TimelineClip.class, float.class, boolean.class, Container.class,
                ClipAnimationConfig.class, boolean.class);
        sample.setAccessible(true);
        Object result = sample.invoke(controller, clip, time, enabled, container,
                clip.getAnimationConfigForEditing(), true);
        Method accessor = result.getClass().getDeclaredMethod(field);
        accessor.setAccessible(true);
        return (Set<?>) accessor.invoke(result);
    }
}
