package com.director.timeline.playback.block;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.visibility.ClientSectionInvalidation;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class SettledBlockSectionsTest {
    @Test void retryDropsOnlyTheSelectedContainersLastWorldTarget() throws Exception {
        DirectorServices.initialize();
        var constructor = TimelineClipBlockController.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        var controller = constructor.newInstance();
        var field = TimelineClipBlockController.class.getDeclaredField("lastFrameWorldBlocks");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        var targets = (Map<UUID, Set<BlockPos>>) field.get(controller);
        var failed = UUID.randomUUID();
        var other = UUID.randomUUID();
        targets.put(failed, Set.of(BlockPos.ORIGIN));
        targets.put(other, Set.of(BlockPos.ORIGIN));
        controller.retryVisibility(failed);
        assertEquals(Set.of(other), targets.keySet());
    }

    @Test void clientSectionChangesWakeAStationaryControllerWithoutAModelOrTimeChange() throws Exception {
        com.director.core.DirectorServices.initialize();
        var constructor = TimelineClipBlockController.class.getDeclaredConstructor(); constructor.setAccessible(true);
        var controller = constructor.newInstance();
        var model = new com.director.timeline.model.TimelineModel(new com.director.timeline.model.TimelineViewportState());
        var tracker = ClientSectionInvalidation.getInstance(); var world = new Object(); tracker.reset(world);
        var budget = TimelinePlacementBudget.class.getDeclaredField("catchUpFramesRemaining"); budget.setAccessible(true);
        int previousCatchUp = budget.getInt(null); budget.setInt(null, 0);
        try {
            seedSettledPaused(controller, model, tracker.revision());
            assertFalse(controller.needsClipBlockUpdate(model));
            tracker.invalidateBlock(world, BlockPos.ORIGIN);
            assertTrue(controller.needsClipBlockUpdate(model));
        } finally {
            budget.setInt(null, previousCatchUp); tracker.reset(null);
        }
    }

    @Test void unrelatedSectionChangeDoesNotWakeABoundContainer() throws Exception {
        DirectorServices.initialize();
        var manager = DirectorServices.get().containers();
        var container = new Container("timeline-sections");
        container.addBlocks(List.of(BlockPos.ORIGIN));
        manager.addContainer(container);
        var constructor = TimelineClipBlockController.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        var controller = constructor.newInstance();
        var model = new com.director.timeline.model.TimelineModel(new com.director.timeline.model.TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        var track = new TimelineTrack("blocks", TrackType.CONTAINER);
        model.addTrack(track);
        var clip = new TimelineClip("clip", 0, 4, 0);
        clip.setBoundContainerId(container.getId());
        assertTrue(track.addClip(clip));
        var tracker = ClientSectionInvalidation.getInstance();
        var world = new Object();
        tracker.reset(world);
        var budget = TimelinePlacementBudget.class.getDeclaredField("catchUpFramesRemaining");
        budget.setAccessible(true);
        int previousCatchUp = budget.getInt(null);
        budget.setInt(null, 0);
        try {
            seedSettledPaused(controller, model, tracker.revision());
            var fingerprintField = TimelineClipBlockController.class.getDeclaredField("sectionFingerprintByContainer");
            fingerprintField.setAccessible(true);
            @SuppressWarnings("unchecked")
            var fingerprints = (Map<UUID, Long>) fingerprintField.get(controller);
            fingerprints.put(container.getId(), container.sectionFingerprint());
            assertFalse(controller.needsClipBlockUpdate(model));
            tracker.invalidateBlock(world, new BlockPos(1000, 0, 0));
            assertFalse(controller.needsClipBlockUpdate(model));
            tracker.invalidateBlock(world, BlockPos.ORIGIN);
            assertTrue(controller.needsClipBlockUpdate(model));
        } finally {
            budget.setInt(null, previousCatchUp);
            tracker.reset(null);
            if (manager.isRegistered(container)) manager.removeContainer(container);
        }
    }

    /** Mirror a completed pause pass, including mute/visible/locked gate hash (DIR-028-R02). */
    private static void seedSettledPaused(
            TimelineClipBlockController controller,
            com.director.timeline.model.TimelineModel model,
            long sectionRevision) throws Exception {
        var gate = TimelineClipBlockController.class.getDeclaredMethod("blockTrackGateHash",
                com.director.timeline.model.TimelineModel.class);
        gate.setAccessible(true);
        for (var value : Map.<String, Object>of(
                "lastHandledRevision", 1L,
                "lastHandledSectionRevision", sectionRevision,
                "lastHandledPreviewTime", model.getCurrentTime(),
                "timelineDrivingPaused", true,
                "lastBlockTrackGateHash", gate.invoke(null, model),
                "lastObservedPlaying", false).entrySet()) {
            var field = TimelineClipBlockController.class.getDeclaredField(value.getKey());
            field.setAccessible(true);
            field.set(controller, value.getValue());
        }
    }

    @Test void hundredThousandReadyPositionsSleepAndOnlyEditedSectionIsRechecked() {
        var changes = new ClientSectionInvalidation();
        var sections = new SettledBlockSections(changes);
        var world = new Object();
        var positions = new HashSet<BlockPos>();
        for (int x = 0; x < 100; x++) for (int y = 0; y < 20; y++) for (int z = 0; z < 50; z++)
            positions.add(new BlockPos(x, y, z));
        var immutable = BlockPositionSets.immutableCopy(positions);
        assertEquals(100_000, sections.visit(world, immutable, 0, pos -> true).checked());
        assertEquals(new SettledBlockSections.Visits(0, 100_000),
                sections.visit(world, immutable, 0, pos -> { fail("Stable sections must not read positions"); return true; }));
        var edited = new BlockPos(1, 1, 1);
        changes.invalidateBlock(world, edited);
        var visits = sections.visit(world, immutable, 0, pos -> {
            assertEquals(ClientSectionInvalidation.section(edited), ClientSectionInvalidation.section(pos));
            return true;
        });
        assertEquals(4096, visits.checked());
        assertEquals(95_904, visits.skipped());
        changes.invalidateBlock(world, new BlockPos(1000, 0, 0));
        assertEquals(0, sections.visit(world, immutable, 0, pos -> true).checked());
    }

    @Test void unfinishedAndOverlaySectionsKeepRunningAndCanConvergeWithoutNewTargets() {
        var changes = new ClientSectionInvalidation();
        var sections = new SettledBlockSections(changes);
        var world = new Object();
        var pending = new BlockPos(32, 0, 0);
        var blocks = Set.of(BlockPos.ORIGIN, pending);
        assertEquals(2, sections.visit(world, blocks, 0, pos -> !pos.equals(pending)).checked());
        for (int i = 0; i < 3; i++) {
            var visits = sections.visit(world, blocks, 0, pos -> {
                assertEquals(pending, pos); return false;
            });
            assertEquals(new SettledBlockSections.Visits(1, 1), visits);
        }
        assertEquals(1, sections.visit(world, blocks, 0, pos -> true).checked());
        assertEquals(new SettledBlockSections.Visits(0, 2), sections.visit(world, blocks, 0, pos -> true));
    }

    @Test void snapshotPositionWorldAndReloadChangesInvalidateProofs() {
        var changes = new ClientSectionInvalidation();
        var sections = new SettledBlockSections(changes);
        var world = new Object();
        var blocks = Set.of(BlockPos.ORIGIN);
        sections.visit(world, blocks, 0, pos -> true);
        assertEquals(1, sections.visit(world, blocks, 1, pos -> true).checked());
        var editedBlocks = Set.of(new BlockPos(1, 0, 0));
        var seen = new ArrayList<BlockPos>();
        assertEquals(1, sections.visit(world, editedBlocks, 1, pos -> { seen.add(pos); return true; }).checked());
        assertEquals(List.copyOf(editedBlocks), seen);
        var nextWorld = new Object();
        assertEquals(1, sections.visit(nextWorld, editedBlocks, 1, pos -> true).checked());
        changes.reset(nextWorld);
        assertEquals(1, sections.visit(nextWorld, editedBlocks, 1, pos -> true).checked());
        changes.reset(null);
        assertEquals(1, sections.visit(nextWorld, editedBlocks, 1, pos -> true).checked());
    }

    @Test void invalidationDuringVerificationCannotPublishAStaleReadyProof() {
        var changes = new ClientSectionInvalidation();
        var sections = new SettledBlockSections(changes);
        var world = new Object();
        var blocks = Set.of(BlockPos.ORIGIN, new BlockPos(1, 0, 0));
        var calls = new AtomicInteger();
        sections.visit(world, blocks, 0, pos -> {
            if (calls.incrementAndGet() == 1) changes.invalidateBlock(world, pos);
            return true;
        });
        assertEquals(2, sections.visit(world, blocks, 0, pos -> true).checked());
        assertEquals(0, sections.visit(world, blocks, 0, pos -> true).checked());
    }

    @Test void missingWorldCannotPutASectionToSleep() {
        var sections = new SettledBlockSections(new ClientSectionInvalidation());
        var blocks = Set.of(BlockPos.ORIGIN);
        sections.visit(null, blocks, 0, pos -> true);
        assertEquals(1, sections.visit(null, blocks, 0, pos -> true).checked());
    }
}
