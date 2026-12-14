package com.director.core.animation;

import com.director.core.animation.sequence.*;
import com.director.core.animation.sequence.evaluator.FillType;
import com.director.core.animation.sequence.evaluator.FloodSeedMode;
import com.director.core.animation.sequence.evaluator.FlowType;
import com.director.core.animation.sequence.evaluator.OriginType;
import com.director.core.container.AnimationMode;
import com.director.core.container.Container;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.VisibilityKeyframe;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.ArrayList;
import static org.junit.jupiter.api.Assertions.*;

class PerBlockScheduleTest {
    private List<BlockSequenceEntry> ordered(int... groupSizes) {
        List<BlockSequenceEntry> entries = new ArrayList<>();
        for (int g = 0; g < groupSizes.length; g++)
            for (int i = 0; i < groupSizes[g]; i++)
                entries.add(new BlockSequenceEntry(new BlockPos(entries.size(), g, 0), 0, g, 0));
        return entries;
    }
    private ClipAnimationConfig config(SequenceParameters params) {
        var config = ClipAnimationConfig.defaultConfig();
        config.setMode(AnimationMode.FADE_IN); config.setDuration(2); config.setDelay(0);
        config.setSequenceParameters(params);
        return config;
    }
    private PerBlockAnimationTiming.Window window(ClipAnimationConfig config, BlockSequenceEntry entry, float end) {
        return PerBlockAnimationTiming.layout(config, 0, end, entry).window(entry.getNormalizedTime());
    }
    @Test void maximumBatchSizeStillProducesOneFiniteBatch() {
        var params = new SequenceParameters();
        params.setConcurrencyMode(ConcurrencyMode.IN_BATCHES);
        params.setBatchSize(Integer.MAX_VALUE);
        var schedule = PerBlockSchedule.create(ordered(3), params, 2);
        for (var entry : schedule.entries()) assertEquals(0f, entry.getNormalizedTime());
    }

    @Test void fadeShorterThanClockPrecisionDoesNotProduceNaN() {
        var clip = new TimelineClip("fade", 1000, 1001, 0);
        clip.addVisibilityKeyframe(new VisibilityKeyframe(0, .25f, VisibilityKeyframe.VisibilityMode.NORMAL));
        clip.addVisibilityKeyframe(new VisibilityKeyframe(1, 1, VisibilityKeyframe.VisibilityMode.NORMAL));
        clip.getAnimationConfigForEditing().setMode(AnimationMode.FADE_IN);
        clip.getAnimationConfigForEditing().setDuration(1);
        clip.setPostAnimationFadeEnabled(true);
        clip.setPostAnimationFadeStart(0);
        clip.setPostAnimationFadeEnd(.000001f);
        assertEquals(.25f, clip.computeAlphaAtGlobalTime(1000));
        assertEquals(1f, clip.computeAlphaAtGlobalTime(clip.getEffectiveAnimationEndTime()));
    }

    @Test void startsUseClipLengthDividedByCountAndActionsOverlap() {
        var params = new SequenceParameters(); var config = config(params);
        var schedule = PerBlockSchedule.create(ordered(10), params, 2);
        assertEquals(1.8f, schedule.lastStartOffset(), 0.00001);
        for (int i = 0; i < 10; i++) {
            var w = window(config, schedule.entries().get(i), 2);
            assertEquals(i * 0.2f, w.start(), 0.00001);
            assertEquals(2, w.end()-w.start(), 0.00001);
        }
        for (int i = 0; i < 3; i++) {
            var e = schedule.entries().get(i);
            assertTrue(BlockAnimationEngine.sample(e.getPos(), null, config, e, 0, 2, 0.5f, 1).isVisible());
            assertFalse(BlockAnimationEngine.sample(e.getPos(), null, config, e, 0, 2, 0.5f, 1).isAnimationFinished());
        }
    }
    @Test void changingActionDurationDoesNotMoveAnyStartsOrResizeTheClip() {
        var container = new Container("blocks"); container.addBlocks(List.of(BlockPos.ORIGIN, new BlockPos(1,0,0)));
        var clip = new TimelineClip("blocks", 0, 2, 0); var config = clip.getAnimationConfigForEditing();
        config.setMode(AnimationMode.FADE_IN); config.setDuration(1);
        var first = BlockSequenceGenerator.generate(null, container, config.getSequenceParameters(), 2, 1, 0);
        config.setDuration(5);
        var second = BlockSequenceGenerator.generate(null, container, config.getSequenceParameters(), 2, 5, 0);
        assertEquals(2, clip.getLength());
        for (int i=0; i<2; i++) {
            assertEquals(first.get(i).getNormalizedTime(), second.get(i).getNormalizedTime());
            assertEquals(5, window(config, second.get(i), 2).end()-window(config, second.get(i), 2).start());
        }
    }
    @Test void batchAndLayerStartsDoNotWaitForPreviousActions() {
        var params = new SequenceParameters(); params.setConcurrencyMode(ConcurrencyMode.IN_BATCHES);
        params.setBatchSize(2); params.setBatchInterval(0.25f);
        var schedule = PerBlockSchedule.create(ordered(5), params, 2);
        var config = config(params);
        assertEquals(0.25f, window(config, schedule.entries().get(2), 2).start());
        assertEquals(2, window(config, schedule.entries().getFirst(), 2).end());
        params.setConcurrencyMode(ConcurrencyMode.PARALLEL_LAYERS);
        params.setTimeMappingStrategy(TimeMappingStrategy.BATCH_MAPPING);
        schedule = PerBlockSchedule.create(ordered(1,3), params, 3);
        assertEquals(2, schedule.entries().stream().filter(e -> e.getNormalizedTime()==0).count());
        assertEquals(2, schedule.lastStartOffset());
    }
    @Test void soundsRemainAtCompletionAfterTheClipEnd() {
        var container = new Container("blocks"); container.addBlocks(List.of(BlockPos.ORIGIN, new BlockPos(1,0,0), new BlockPos(2,0,0)));
        for (var phase : ClipAnimationConfig.AnimationPhase.values()) {
            var clip = new TimelineClip("blocks", 10, 10.3f, 0); var config = clip.getAnimationConfigForEditing();
            config.setMode(AnimationMode.FADE_IN); config.setDuration(2); config.setPhase(phase);
            config.getParams().put(phase == ClipAnimationConfig.AnimationPhase.EXIT ? "exitSoundTiming" : "enterSoundTiming", "END");
            var entries = BlockSequenceGenerator.generate(null, container, config.getSequenceParameters(), clip.getLength(), 2, 0);
            var sounds = AnimationSoundCollector.getInstance().collectFromClip(clip, container, entries);
            assertEquals(12, sounds.getFirst().getStartTime(), 0.00001);
            assertEquals(12.2f, sounds.getLast().getStartTime(), 0.00001);
            config.setMode(AnimationMode.INSTANT);
            sounds = AnimationSoundCollector.getInstance().collectFromClip(clip, container, entries);
            assertEquals(10.2f, sounds.getLast().getStartTime(), 0.00001);
        }
    }
    @Test void allMappingsKeepIndependentDurationsAndStartsInsideTheTriggerSpan() {
        for (var concurrency : ConcurrencyMode.values()) for (var mapping : TimeMappingStrategy.values()) {
            var params = new SequenceParameters(); params.setConcurrencyMode(concurrency); params.setTimeMappingStrategy(mapping);
            params.setBatchSize(2); params.setBatchInterval(0.2f);
            var schedule = PerBlockSchedule.create(ordered(2,1,4), params, 1);
            var config = config(params); float previous=-1;
            for (var entry : schedule.entries()) {
                var w = window(config, entry, 1);
                assertTrue(w.start()>=previous); assertTrue(w.start()<1);
                assertEquals(2, w.end()-w.start(), 0.00001); previous=w.start();
            }
        }
    }
    @Test void timelineDurationIncludesIndependentTailWithoutChangingClipLength() {
        var model = new com.director.timeline.model.TimelineModel(new com.director.timeline.model.TimelineViewportState());
        var track = new com.director.timeline.model.TimelineTrack("blocks", com.director.timeline.model.TrackType.CONTAINER);
        model.addTrack(track); var clip = new TimelineClip("blocks", 10, 12, 0);
        clip.getAnimationConfigForEditing().setMode(AnimationMode.FADE_IN);
        clip.getAnimationConfigForEditing().setDuration(2); track.addClip(clip);
        clip.bindToContainer(java.util.UUID.randomUUID(), "blocks"); model.setDuration(0.1f);
        assertTrue(model.getDuration()>=14); assertEquals(2, clip.getLength());
    }
    @Test void reverseReversesLayerOrderAndLowWeightAllowsInterleaving() {
        var container = new Container("layers");
        var lowerFar = new BlockPos(10, 0, 0); var upperNear = new BlockPos(0, 1, 0);
        container.addBlocks(List.of(lowerFar, upperNear));
        var params = new SequenceParameters(); params.setPriorityWeight(0);
        assertEquals(upperNear, BlockSequenceGenerator.generate(null, container, params).getFirst().getPos());
        params.setPriorityWeight(20);
        assertEquals(lowerFar, BlockSequenceGenerator.generate(null, container, params).getFirst().getPos());
        params.setReverse(true);
        assertEquals(upperNear, BlockSequenceGenerator.generate(null, container, params).getFirst().getPos());
        params.setTimeMappingStrategy(TimeMappingStrategy.GROUP_FIRST);
        var schedule = PerBlockSchedule.create(BlockSequenceGenerator.generate(null, container, params), params, 1);
        assertEquals(upperNear, schedule.entries().getFirst().getPos());
    }

    @Test void strictLayerWeightKeepsLargeLayerFillRangesFromInterleaving() {
        var lowerLayer = new BlockPos(120, 0, 120);
        var upperLayer = new BlockPos(0, 1, 0);
        var container = new Container("large-layers");
        container.addBlocks(List.of(lowerLayer, upperLayer));
        var params = new SequenceParameters();
        params.setFlowType(com.director.core.animation.sequence.evaluator.FlowType.PLANAR);
        params.setFillType(com.director.core.animation.sequence.evaluator.FillType.LINEAR_SCAN);
        params.setOriginType(com.director.core.animation.sequence.evaluator.OriginType.BOTTOM_CENTER);
        params.setPlaneYaw(0);
        params.setPlanePitch(90);
        params.setPriorityWeight(100);

        var ordered = BlockSequenceGenerator.generate(null, container, params);
        assertEquals(List.of(lowerLayer, upperLayer), ordered.stream().map(BlockSequenceEntry::getPos).toList());

        params.setReverse(true);
        ordered = BlockSequenceGenerator.generate(null, container, params);
        assertEquals(List.of(upperLayer, lowerLayer), ordered.stream().map(BlockSequenceEntry::getPos).toList());
    }

    @Test void floodAlternatingReversesOddLayersOnce() {
        var floor = new BlockPos(0, 0, 0);
        var west = new BlockPos(0, 1, 0);
        var center = new BlockPos(1, 1, 0);
        var east = new BlockPos(2, 1, 0);
        var container = new Container("flood");
        container.addBlocks(List.of(floor, west, center, east));
        var params = new SequenceParameters();
        params.setFlowType(FlowType.PLANAR);
        params.setFillType(FillType.FLOOD);
        params.setFloodSeedMode(FloodSeedMode.LAYER_CENTER);
        params.setOriginType(OriginType.BOTTOM_CENTER);
        params.setPlaneYaw(0);
        params.setPlanePitch(90);
        params.setPriorityWeight(20);

        var forward = positions(container, params);
        assertEquals(floor, forward.getFirst());
        assertTrue(forward.indexOf(center) < forward.indexOf(west));
        assertTrue(forward.indexOf(center) < forward.indexOf(east));

        params.setAlternating(true);
        var alternating = positions(container, params);
        assertEquals(floor, alternating.getFirst());
        assertTrue(alternating.indexOf(center) > alternating.indexOf(west));
        assertTrue(alternating.indexOf(center) > alternating.indexOf(east));

        params.setReverse(true);
        var reversed = positions(container, params);
        assertEquals(alternating.reversed(), reversed);
        assertTrue(reversed.indexOf(center) < reversed.indexOf(west));
        assertTrue(reversed.indexOf(center) < reversed.indexOf(east));
        assertTrue(reversed.indexOf(floor) > reversed.indexOf(center));

        params.setPriorityWeight(100);
        params.setReverse(false);
        var strict = positions(container, params);
        assertEquals(floor, strict.getFirst());
        assertTrue(strict.indexOf(center) > strict.indexOf(west));

        params.setReverse(true);
        var strictReverse = positions(container, params);
        assertTrue(strictReverse.indexOf(center) < strictReverse.indexOf(west));
        assertTrue(strictReverse.indexOf(center) < strictReverse.indexOf(east));
        assertTrue(strictReverse.indexOf(floor) > strictReverse.indexOf(center));
    }

    private static List<BlockPos> positions(Container container, SequenceParameters params) {
        return BlockSequenceGenerator.generate(null, container, params).stream().map(BlockSequenceEntry::getPos).toList();
    }

    @Test void spiralFillAdvancesOutwardAndAroundTheOrigin() {
        var east = new BlockPos(2, 0, 0);
        var south = new BlockPos(0, 0, 2);
        var west = new BlockPos(-2, 0, 0);
        var north = new BlockPos(0, 0, -2);
        var container = new Container("spiral");
        container.addBlocks(List.of(north, west, south, east));
        var params = new SequenceParameters();
        params.setFlowType(com.director.core.animation.sequence.evaluator.FlowType.NONE);
        params.setFillType(com.director.core.animation.sequence.evaluator.FillType.SPIRAL);
        params.setOriginType(com.director.core.animation.sequence.evaluator.OriginType.CENTER);
        var evaluator = new SequenceEvaluator();

        double eastScore = evaluator.evaluate(east, container.getBoundingBox(), params).fillScore();
        double southScore = evaluator.evaluate(south, container.getBoundingBox(), params).fillScore();
        double westScore = evaluator.evaluate(west, container.getBoundingBox(), params).fillScore();
        double northScore = evaluator.evaluate(north, container.getBoundingBox(), params).fillScore();
        assertTrue(eastScore < southScore);
        assertTrue(southScore < westScore);
        assertTrue(westScore < northScore);

        var inner = new BlockPos(1, 0, 0);
        assertTrue(evaluator.evaluate(inner, container.getBoundingBox(), params).fillScore() < eastScore);
    }

    @Test void tinyActionDurationSurvivesCopyAndGsonRoundTrip() {
        var config = config(new SequenceParameters()); config.setDuration(0.001f);
        assertEquals(0.001f, config.copy().getDuration());
        var gson = new com.google.gson.Gson();
        var restored = gson.fromJson(gson.toJson(config), ClipAnimationConfig.class);
        assertEquals(0.001f, restored.getDuration());
        assertEquals(0.001f, PerBlockAnimationTiming.layout(restored, 0, 1).duration(), 0.000001);
    }

    @Test void rasterKeepsDistinctColumnsAboveRowSeventeen() {
        var container = new Container("tall-raster");
        container.addBlocks(List.of(new BlockPos(0,0,0),new BlockPos(10,100,0)));
        var params = new SequenceParameters();
        params.setFillType(com.director.core.animation.sequence.evaluator.FillType.RASTER);
        params.setPlaneYaw(0); params.setPlanePitch(0);
        var evaluator = new SequenceEvaluator();
        var scores = new java.util.HashSet<Double>();
        for(int x=0;x<=10;x++) scores.add(evaluator.evaluate(new BlockPos(x,100,0),container.getBoundingBox(),params).fillScore());
        assertEquals(11,scores.size());
    }

    @Test void rasterFillCannotOverwhelmModerateFlowWeight() {
        var container=new Container("raster-weight");
        var lower=new BlockPos(0,0,100);var upper=new BlockPos(0,1,0);
        container.addBlocks(List.of(lower,upper));
        var params=new SequenceParameters();
        params.setFillType(com.director.core.animation.sequence.evaluator.FillType.RASTER);
        params.setFlowType(com.director.core.animation.sequence.evaluator.FlowType.PLANAR);
        params.setPlanePitch(90);params.setPlaneYaw(0);params.setPriorityWeight(20);
        assertEquals(lower,BlockSequenceGenerator.generate(null,container,params).getFirst().getPos());
    }

    @Test void rasterReverseIsTheInverseOrderWithOrWithoutAlternatingLayers() {
        var container=new Container("reverse-raster");
        container.addBlocks(List.of(new BlockPos(0,0,100),new BlockPos(0,1,0),new BlockPos(1,0,50),new BlockPos(2,1,20)));
        for(boolean alternating:new boolean[]{false,true}) {
            var params=new SequenceParameters();
            params.setFillType(com.director.core.animation.sequence.evaluator.FillType.RASTER);
            params.setFlowType(com.director.core.animation.sequence.evaluator.FlowType.PLANAR);
            params.setPlanePitch(90);params.setPlaneYaw(0);params.setPriorityWeight(20);params.setAlternating(alternating);
            var forward=BlockSequenceGenerator.generate(null,container,params).stream().map(e->e.getPos()).toList();
            params.setReverse(true);
            var backward=BlockSequenceGenerator.generate(null,container,params).stream().map(e->e.getPos()).toList();
            assertEquals(forward.reversed(),backward);
        }
    }
}
