package com.director.timeline.playback.block;

import com.director.core.DirectorServices;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.container.AnimationMode;
import com.director.core.container.Container;
import com.director.core.container.ContainerType;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.ui.timeline.commands.DuplicateClipCommand;
import com.director.ui.timeline.commands.SplitClipCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-052: multi-clip composition rules on production entry points.
 * Product law: one container ↔ one CONTAINER timeline clip; no blender.
 */
class TimelineClipCompositionDeterminismTest {

    private TimelineModel model;

    @BeforeAll
    static void services() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
    }

    private TimelineTrack containerTrack(String name) {
        TimelineTrack track = new TimelineTrack(name, TrackType.CONTAINER);
        model.addTrack(track);
        return track;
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

    @Test
    void adjacentClipsOnSameTrackAreAllowedForDifferentContainers() {
        TimelineTrack track = containerTrack("blocks");
        UUID aId = UUID.randomUUID();
        UUID bId = UUID.randomUUID();
        TimelineClip a = new TimelineClip("a", 0f, 2f, 0);
        a.setBoundContainerId(aId);
        TimelineClip b = new TimelineClip("b", 2f, 4f, 0);
        b.setBoundContainerId(bId);
        assertTrue(track.addClip(a));
        assertTrue(track.addClip(b));
        // Joint: closed containsTime on both; track query is half-open → later clip.
        assertTrue(a.containsTime(2f));
        assertTrue(b.containsTime(2f));
        assertSame(b, track.findClipAtTime(2f));
    }

    @Test
    void overlappingSameContainerRejectedOnSameTrackAndAcrossTracks() {
        TimelineTrack trackA = containerTrack("a");
        TimelineTrack trackB = containerTrack("b");
        UUID id = UUID.randomUUID();
        TimelineClip first = new TimelineClip("first", 0f, 3f, 0);
        first.setBoundContainerId(id);
        TimelineClip overlap = new TimelineClip("overlap", 2f, 5f, 0);
        overlap.setBoundContainerId(id);
        TimelineClip otherTrack = new TimelineClip("cross", 0f, 1f, 0);
        otherTrack.setBoundContainerId(id);

        assertTrue(trackA.addClip(first));
        assertFalse(trackA.addClip(overlap));
        assertFalse(trackB.addClip(otherTrack));
        assertEquals(1, trackA.getClips().size());
        assertTrue(trackB.getClips().isEmpty());
    }

    @Test
    void setBoundContainerIdCannotCreateDuplicateAfterClipsAreOnTracks() {
        TimelineTrack trackA = containerTrack("a");
        TimelineTrack trackB = containerTrack("b");
        UUID occupied = UUID.randomUUID();
        UUID free = UUID.randomUUID();

        TimelineClip owner = new TimelineClip("owner", 0f, 1f, 0);
        owner.setBoundContainerId(occupied);
        assertTrue(trackA.addClip(owner));

        TimelineClip other = new TimelineClip("other", 2f, 3f, 0);
        other.setBoundContainerId(free);
        assertTrue(trackB.addClip(other));

        other.setBoundContainerId(occupied);
        assertEquals(free, other.getBoundContainerId(), "rebind to occupied container must be refused");

        other.setBoundContainerId(null);
        assertNull(other.getBoundContainerId());
        // Owner still holds occupied → rebind must still refuse.
        other.setBoundContainerId(occupied);
        assertNull(other.getBoundContainerId());
        // Clear owner first, then rebind succeeds.
        owner.setBoundContainerId(null);
        other.setBoundContainerId(occupied);
        assertEquals(occupied, other.getBoundContainerId());
    }

    @Test
    void identicalStartEndSameContainerRejectedWithStableCanAddClip() {
        TimelineTrack track = containerTrack("blocks");
        UUID id = UUID.randomUUID();
        TimelineClip a = new TimelineClip("a", 1f, 3f, 0);
        a.setBoundContainerId(id);
        TimelineClip b = new TimelineClip("b", 1f, 3f, 0);
        b.setBoundContainerId(id);
        assertTrue(track.addClip(a));
        assertFalse(track.canAddClip(b));
        assertFalse(track.addClip(b));
    }

    @Test
    void containerBoundClipRejectsDuplicateAndSplitCommands() {
        TimelineTrack track = containerTrack("blocks");
        TimelineClip clip = new TimelineClip("bound", 0f, 4f, 0);
        clip.setBoundContainerId(UUID.randomUUID());
        assertTrue(track.addClip(clip));

        assertFalse(SplitClipCommand.canSplit(clip, 2f));
        // Production command gate (no bridge bind required for executeResult).
        assertEquals(TimelineCommand.Result.REJECTED,
                new DuplicateClipCommand(model, track, clip).executeResult());
        assertEquals(1, track.getClips().size());
    }

    @Test
    void wholeContainerAndPerBlockAreExclusiveScopesOnOneConfig() {
        ClipAnimationConfig config = ClipAnimationConfig.defaultConfig();
        assertEquals(ClipAnimationConfig.AnimationScope.PER_BLOCK, config.getScope());
        assertFalse(config.isWholeContainer());
        config.setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        assertTrue(config.isWholeContainer());
        config.setScope(ClipAnimationConfig.AnimationScope.PER_BLOCK);
        assertFalse(config.isWholeContainer());
        // Product path: cannot attach two scopes via two clips to one container (uniqueness).
        TimelineTrack track = containerTrack("blocks");
        UUID id = UUID.randomUUID();
        TimelineClip whole = new TimelineClip("whole", 0f, 2f, 0);
        whole.setBoundContainerId(id);
        whole.getAnimationConfigForEditing().setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        TimelineClip perBlock = new TimelineClip("per", 3f, 5f, 0);
        perBlock.setBoundContainerId(id);
        perBlock.getAnimationConfigForEditing().setScope(ClipAnimationConfig.AnimationScope.PER_BLOCK);
        assertTrue(track.addClip(whole));
        assertFalse(track.addClip(perBlock));
    }

    @Test
    void enterCompletedKeepsWorldBlocksWhileExitDemolitionClears() throws Exception {
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        Container container = new Container("building");
        container.addBlocks(Set.of(new BlockPos(1, 2, 3), new BlockPos(4, 5, 6)));
        TimelineClip clip = new TimelineClip("building", 2f, 4f, 0);
        clip.getAnimationConfigForEditing().setMode(AnimationMode.FADE_IN);
        clip.getAnimationConfigForEditing().setDuration(0.4f);

        Set<?> after = visibility(controller, container, clip, 100f, true, "worldBlocks");
        assertEquals(container.getBlocksView(), after);
        assertSame(after, visibility(controller, container, clip, 101f, true, "worldBlocks"));

        // Seek back before start → empty for ENTER.
        assertTrue(visibility(controller, container, clip, 1f, true, "renderBlocks").isEmpty());

        container.setType(ContainerType.DEMOLITION);
        assertTrue(visibility(controller, container, clip, 100f, true, "worldBlocks").isEmpty());
    }

    @Test
    void mutedTrackHidesNormalContainerAndRepeatSampleIsStable() throws Exception {
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        Container container = new Container("building");
        container.addBlocks(Set.of(new BlockPos(0, 0, 0), new BlockPos(1, 0, 0)));
        TimelineClip clip = new TimelineClip("building", 0f, 2f, 0);
        clip.getAnimationConfigForEditing().setMode(AnimationMode.INSTANT);

        Set<?> enabled = visibility(controller, container, clip, 1f, true, "renderBlocks");
        assertFalse(enabled.isEmpty());
        Set<?> muted = visibility(controller, container, clip, 1f, false, "renderBlocks");
        assertTrue(muted.isEmpty());
        assertEquals(muted, visibility(controller, container, clip, 1f, false, "renderBlocks"));
    }

    @Test
    void seekIntoClipMatchesSequentialBoundarySamplesWithoutDuplicateMembership() throws Exception {
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        Container container = new Container("building");
        Set<BlockPos> blocks = Set.of(new BlockPos(1, 2, 3), new BlockPos(4, 5, 6), new BlockPos(7, 8, 9));
        container.addBlocks(blocks);
        TimelineClip clip = new TimelineClip("building", 2f, 4f, 0);
        var config = clip.getAnimationConfigForEditing();
        config.setMode(AnimationMode.FADE_IN);
        config.setDuration(0.4f);
        config.getSequenceParameters().setConcurrencyMode(
                com.director.core.animation.sequence.ConcurrencyMode.ONE_BY_ONE);

        Set<?> direct = visibility(controller, container, clip, 2.3f, true, "renderBlocks");
        Set<?> walked = null;
        for (float t = 2.0f; t <= 2.3f + 1e-4f; t += 0.05f) {
            walked = visibility(controller, container, clip, t, true, "renderBlocks");
        }
        assertEquals(direct, walked);
        assertEquals(direct.size(), new HashSet<>(direct).size());
        assertTrue(blocks.containsAll(direct));
    }

    @Test
    void animationConfigParamsNotMutatedByVisibilitySampling() throws Exception {
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        Container container = new Container("building");
        container.addBlocks(Set.of(new BlockPos(1, 1, 1)));
        TimelineClip clip = new TimelineClip("building", 0f, 2f, 0);
        var config = clip.getAnimationConfigForEditing();
        config.setMode(AnimationMode.ASSEMBLE);
        config.setDuration(1f);
        config.getParams().put("marker", "base");
        var before = java.util.Map.copyOf(config.getParams());
        for (float t : new float[]{0f, 0.5f, 1f, 1.5f, 2f, 0.5f}) {
            visibility(controller, container, clip, t, true, "renderBlocks");
        }
        assertEquals(before, config.getParams());
    }
}
