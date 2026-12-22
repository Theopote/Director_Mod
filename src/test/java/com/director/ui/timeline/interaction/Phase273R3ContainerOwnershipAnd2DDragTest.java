package com.director.ui.timeline.interaction;

import com.director.core.DirectorServices;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.timeline.container.ContainerTimelineService;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTimelineClip;
import com.director.timeline.model.audio.AudioTrack;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.audio.TimelineAudioService;
import com.director.ui.timeline.commands.DuplicateClipCommand;
import com.director.ui.timeline.commands.MoveClipCommand;
import com.director.ui.timeline.commands.SplitClipCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.timeline.render.TimelineRenderer;
import com.director.ui.timeline.state.ClipboardManager;
import com.google.gson.Gson;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.3-R3 Revision & Supplemental Directives test suite:
 * - Container Unique Ownership (project-wide, build/demolish, copy/paste/duplicate/split rejection)
 * - Container Panel derived On-Timeline & Locate Clip
 * - Legacy duplicate container diagnostics & non-destructive loading
 * - Identity-preserving cross-track movement & Free 2D container clip dragging
 */
class Phase273R3ContainerOwnershipAnd2DDragTest {

    private final List<Container> createdContainers = new ArrayList<>();

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
        ContainerTimelineService.initialize();
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        ClipboardManager.getInstance().clear();
        ClipboardManager.getInstance().clearContainerClipProperties();
        TimelineAudioService.getInstance().setTimelineModel(null);
        DirectorServices.get().containerTimeline().setTimelineModel(null);
        ContainerManager mgr = DirectorServices.get().containers();
        for (Container c : createdContainers) {
            try {
                c.setLocked(false);
                mgr.removeContainer(c);
            } catch (Exception ignored) {
            }
        }
        createdContainers.clear();
    }

    private Container createContainer(String name, ContainerType type) {
        Container c = new Container(name, type);
        c.addBlocks(List.of(new BlockPos(0, 64, 0), new BlockPos(1, 64, 0)));
        DirectorServices.get().containers().addContainer(c);
        createdContainers.add(c);
        return c;
    }

    private TimelineModel newModel() {
        TimelineViewportState vp = new TimelineViewportState();
        vp.setPixelsPerSecond(100f);
        vp.setScrollX(0f);
        vp.setScrollY(0f);
        TimelineModel model = new TimelineModel(vp, false);
        model.setSuppressPersistenceWrites(true);
        model.getSnapSettings().setEnabled(false);
        DirectorServices.get().containerTimeline().setTimelineModel(model);
        TimelineAudioService.getInstance().setTimelineModel(model);
        model.setAudioLoadHook(TimelineAudioService.getInstance());
        return model;
    }

    private TimelineClip bindAndAdd(TimelineTrack track, Container c, String label, float start, float end) {
        TimelineClip clip = new TimelineClip(label, start, end, 0xFF4488CC);
        clip.bindToContainer(c.getId(), c.getName());
        assertTrue(track.addClip(clip));
        return clip;
    }

    private List<AudioTrack> audioTracks(TimelineModel model) {
        List<AudioTrack> out = new ArrayList<>();
        for (TimelineTrack t : model.getTracks()) {
            if (t instanceof AudioTrack at) {
                out.add(at);
            }
        }
        return out;
    }

    // =========================================================================
    // 1. Container Unique Ownership & Forbidding Copy/Split/Duplicate
    // =========================================================================

    @Test
    void uniqueOwnershipRejectsSameTrackCrossTrackNonOverlappingAndBuildDemolishDuplicates() {
        TimelineModel model = newModel();
        TimelineTrack t1 = new TimelineTrack("Container 1", TrackType.CONTAINER);
        TimelineTrack t2 = new TimelineTrack("Container 2", TrackType.CONTAINER);
        model.addTrack(t1);
        model.addTrack(t2);

        Container castle = createContainer("Castle", ContainerType.GENERAL);
        TimelineClip existing = bindAndAdd(t1, castle, "Castle Build", 0f, 5f);

        // Same track, non-overlapping time -> rejected
        TimelineClip dupSameTrack = new TimelineClip("Castle 2", 10f, 15f, 0);
        dupSameTrack.bindToContainer(castle.getId(), castle.getName());
        assertFalse(t1.addClip(dupSameTrack), "Same-container duplicate on same track must be rejected");

        // Cross track, non-overlapping time -> rejected
        TimelineClip dupCrossTrack = new TimelineClip("Castle 3", 20f, 25f, 0);
        dupCrossTrack.bindToContainer(castle.getId(), castle.getName());
        assertFalse(t2.addClip(dupCrossTrack), "Same-container duplicate on another track must be rejected");

        // Build + Demolish conflict for same container -> rejected
        TimelineClip demolishDup = new TimelineClip("Castle Demolish", 30f, 35f, 0);
        demolishDup.bindToContainer(castle.getId(), castle.getName());
        demolishDup.getAnimationConfigForEditing().setPhase(ClipAnimationConfig.AnimationPhase.EXIT);
        assertFalse(t2.addClip(demolishDup), "Same container cannot simultaneously have build and demolish clips");

        // Switching build <-> demolish on existing clip is allowed
        existing.getAnimationConfigForEditing().setPhase(ClipAnimationConfig.AnimationPhase.EXIT);
        assertEquals(ClipAnimationConfig.AnimationPhase.EXIT, existing.getAnimationConfig().getPhase());

        // Deleting existing clip allows re-adding the container
        t1.removeClip(existing);
        TimelineClip readded = new TimelineClip("Castle Readded", 2f, 6f, 0);
        readded.bindToContainer(castle.getId(), castle.getName());
        assertTrue(t2.addClip(readded), "After deleting existing clip, container must be reusable");
    }

    @Test
    void copyPasteDuplicateAndSplitCannotBypassContainerUniquenessWhileNonContainerCopyWorks() {
        TimelineModel model = newModel();
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.setModel(model);
        TimelineCommandBridge.bind(history);

        TimelineTrack cTrack = new TimelineTrack("Container 1", TrackType.CONTAINER);
        AudioTrack aTrack = new AudioTrack("Audio 1");
        model.addTrack(cTrack);
        model.addTrack(aTrack);

        Container house = createContainer("House", ContainerType.GENERAL);
        TimelineClip cClip = bindAndAdd(cTrack, house, "House", 0f, 6f);

        // Duplicate rejected
        DuplicateClipCommand dupContainer = new DuplicateClipCommand(model, cTrack, cClip);
        assertEquals(TimelineCommand.Result.REJECTED, dupContainer.executeResult());
        assertEquals(1, cTrack.getClips().size());

        // Split rejected
        assertFalse(SplitClipCommand.canSplit(cClip, 3f));
        SplitClipCommand splitCmd = new SplitClipCommand(model, cTrack, cClip, 3f);
        assertEquals(TimelineCommand.Result.NO_CHANGE, splitCmd.executeResult());
        assertEquals(1, cTrack.getClips().size());

        // Ctrl+C / Ctrl+V copies properties, never duplicates container clip
        ClipboardManager clipboard = ClipboardManager.getInstance();
        clipboard.copy(cClip, model);
        assertFalse(clipboard.hasClip());
        assertTrue(clipboard.hasContainerClipProperties());
        clipboard.pasteToTrack(cTrack, model);
        assertEquals(1, cTrack.getClips().size());

        // Non-container clip (ordinary AudioTimelineClip) still duplicates normally
        AudioTimelineClip userAudio = new AudioTimelineClip("BGM", 0f, 4f, 0xFF33AA66);
        assertTrue(aTrack.addClip(userAudio));
        DuplicateClipCommand dupAudio = new DuplicateClipCommand(model, aTrack, userAudio);
        assertEquals(TimelineCommand.Result.APPLIED, dupAudio.executeResult());
        assertEquals(2, aTrack.getClips().size(), "Non-container clips must still support duplication");
    }

    // =========================================================================
    // 2. Container Panel Derived On-Timeline & Locate Clip
    // =========================================================================

    @Test
    void containerTimelineDerivedOnTimelineStatusAndLocateClipSelectsAndScrolls() {
        TimelineModel model = newModel();
        TimelineTrack cTrack = new TimelineTrack("Container 1", TrackType.CONTAINER);
        model.addTrack(cTrack);
        Container c = createContainer("Bridge", ContainerType.GENERAL);
        ContainerTimelineService service = DirectorServices.get().containerTimeline();

        assertFalse(service.isContainerOnTimeline(c.getId()));
        assertNull(service.locateClipForContainer(c.getId()));

        TimelineClip clip = bindAndAdd(cTrack, c, "Bridge", 12f, 16f);
        assertTrue(service.isContainerOnTimeline(c.getId()));

        TimelineClip located = service.locateClipForContainer(c.getId());
        assertSame(clip, located);
        assertSame(clip, model.getSelectedClip());
        assertTrue(model.getViewportState().getScrollX() > 0f,
                "Locate Clip should scroll timeline viewport toward the clip");

        cTrack.removeClip(clip);
        assertFalse(service.isContainerOnTimeline(c.getId()),
                "On-Timeline state must be derived from real TimelineModel without stale boolean");
    }

    // =========================================================================
    // 3. Legacy Duplicate Container Project Diagnostics
    // =========================================================================

    @Test
    void legacyDuplicateContainerClipsLoadWithoutSilentDeletionAndReportConflicts() {
        TimelineModel source = newModel();
        TimelineTrack t1 = new TimelineTrack("Container 1", TrackType.CONTAINER);
        TimelineTrack t2 = new TimelineTrack("Container 2", TrackType.CONTAINER);
        source.addTrack(t1);
        source.addTrack(t2);

        Container legacy = createContainer("LegacyHouse", ContainerType.GENERAL);
        TimelineClip clip1 = new TimelineClip("Legacy 1", 0f, 4f, 0xFF112233);
        clip1.forceBoundContainerId(legacy.getId());
        clip1.setBoundContainerName(legacy.getName());
        TimelineClip clip2 = new TimelineClip("Legacy 2", 6f, 10f, 0xFF445566);
        clip2.forceBoundContainerId(legacy.getId());
        clip2.setBoundContainerName(legacy.getName());
        assertTrue(t1.addLegacyRestoredClip(clip1));
        assertTrue(t2.addLegacyRestoredClip(clip2));

        // 1) In-memory / recovery duplicate bindings are explicitly diagnosed (no silent deletion)
        var conflicts = source.findDuplicateContainerClipConflicts();
        assertTrue(source.hasDuplicateContainerClipConflicts());
        assertTrue(conflicts.containsKey(legacy.getId()));
        assertEquals(2, conflicts.get(legacy.getId()).size(),
                "Duplicate container clips must be diagnosed explicitly");

        // 2) Strict atomic persistence load rejects duplicate container bindings without modifying liveModel
        Gson gson = new Gson();
        var dto = TimelineModelPersistence.toDTO(source, source.getViewportState());
        TimelineModel liveModel = new TimelineModel(new TimelineViewportState(), false);
        liveModel.setSuppressPersistenceWrites(true);
        assertThrows(IllegalArgumentException.class, () -> TimelineModelPersistence.fromDTO(
                gson.fromJson(gson.toJson(dto), TimelineModelPersistence.TimelineDTO.class),
                liveModel, liveModel.getViewportState()));
        assertEquals(0, liveModel.getTrackCount(), "Atomic load rejection must leave liveModel untouched");

        // 3) Deleting one conflicting clip resolves the conflict immediately
        t2.removeClip(clip2);
        assertFalse(source.hasDuplicateContainerClipConflicts());
    }

    // =========================================================================
    // 4. Cross-Track Movement & Free 2D Container Clip Dragging
    // =========================================================================

    @Test
    void pureCrossTrackMovePreservesClipIdentityAndAudioWithoutRegeneratingAudio() {
        TimelineModel model = newModel();
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.setModel(model);
        TimelineCommandBridge.bind(history);

        TimelineTrack t1 = new TimelineTrack("Container 1", TrackType.CONTAINER);
        TimelineTrack t2 = new TimelineTrack("Container 2", TrackType.CONTAINER);
        model.addTrack(t1);
        model.addTrack(t2);

        Container c = createContainer("Tower", ContainerType.GENERAL);
        TimelineClip clip = bindAndAdd(t1, c, "Tower", 2f, 6f);
        clip.getAnimationConfigForEditing().setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        UUID originalClipId = clip.getClipId();

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.generateAudioForClip(clip));
        AudioTrack audio1 = audioTracks(model).getFirst();
        TimelineClip originalAudioClip = audio1.getClips().getFirst();
        UUID originalAudioClipId = originalAudioClip.getClipId();

        AtomicInteger collectorCalls = new AtomicInteger();
        TimelineTrack.setClipSoundCollector(ignored -> collectorCalls.incrementAndGet());
        try {
            MoveClipCommand move = new MoveClipCommand(model, clip, t1, t2, 2f, 6f, 2f, 6f);
            history.executeCommand(move);

            assertSame(t2, clip.getParentTrack());
            assertSame(clip, t2.getClips().getFirst());
            assertEquals(originalClipId, clip.getClipId());
            assertEquals(c.getId(), clip.getBoundContainerId());
            assertEquals(2f, clip.getStartTime(), 1e-4f);
            assertEquals(6f, clip.getEndTime(), 1e-4f);
            assertEquals(0, collectorCalls.get(), "Pure cross-track move must NOT regenerate audio");
            assertSame(originalAudioClip, audio1.getClips().getFirst());
            assertEquals(originalAudioClipId, audio1.getClips().getFirst().getClipId());

            // Atomic Undo & Redo
            assertTrue(history.undo());
            assertSame(t1, clip.getParentTrack());
            assertEquals(0, collectorCalls.get());
            assertTrue(history.redo());
            assertSame(t2, clip.getParentTrack());
            assertEquals(0, collectorCalls.get());
        } finally {
            TimelineTrack.setClipSoundCollector(TimelineAudioService.getInstance());
        }
    }

    @Test
    void free2DDragSupportsSimultaneousTrackAndTimeMoveAvoidsBlockerRejectsOverlapAndHonorsEsc() {
        TimelineModel model = newModel();
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.setModel(model);
        TimelineCommandBridge.bind(history);

        TimelineTrack t1 = new TimelineTrack("Container 1", TrackType.CONTAINER);
        TimelineTrack t2 = new TimelineTrack("Container 2", TrackType.CONTAINER);
        AudioTrack aTrack = new AudioTrack("Audio 1");
        model.addTrack(t1);
        model.addTrack(t2);
        model.addTrack(aTrack);

        Container c1 = createContainer("Alpha", ContainerType.GENERAL);
        Container c2 = createContainer("Beta", ContainerType.GENERAL);
        TimelineClip moving = bindAndAdd(t1, c1, "Alpha", 1f, 5f); // length = 4s
        TimelineClip blocker = bindAndAdd(t2, c2, "Beta", 1f, 5f); // occupies [1, 5] on t2

        TimelineRenderer renderer = new TimelineRenderer(model, model.getViewportState());
        float contentX = 100f;
        float trackAreaTop = 50f;

        TimelineInteractionManager interactionManager = new TimelineInteractionManager();
        TimelineSnapGuideState snapGuideState = new TimelineSnapGuideState();
        AtomicInteger dataChangedCount = new AtomicInteger();
        TimelineClipDragHandler handler = new TimelineClipDragHandler(
                model, interactionManager, history, renderer, snapGuideState,
                new TimelineClipDragHandler.Callbacks() {
                    @Override public void onDataChanged() { dataChangedCount.incrementAndGet(); }
                    @Override public void onClipInteractionFinished(TimelineClip c, float s, float e) {}
                    @Override public void onKeyframeDoubleClick(TimelineClip c, float mx, float cx) {}
                },
                ignored -> {});

        float row0Y = trackAreaTop + renderer.getMath().trackContentY(model.getTrackIndex(t1)) + 5f;
        float row1Y = trackAreaTop + renderer.getMath().trackContentY(model.getTrackIndex(t2)) + 5f;
        float row2Y = trackAreaTop + renderer.getMath().trackContentY(2) + 5f;

        // Grab moving clip at t=2.0s (offset = 1.0s from start=1.0s)
        float grabMouseX = renderer.timeToX(2.0f, contentX);
        handler.beginContainerClipDrag(t1, moving, grabMouseX, contentX, row0Y);

        // 1) Drag vertically onto t2 at same time [1, 5] -> overlaps blocker -> invalid (red conflict)
        handler.dragClip(grabMouseX, contentX, row1Y, trackAreaTop);
        var conflictPreview = handler.getContainerDragPreview();
        assertNotNull(conflictPreview);
        assertSame(t2, conflictPreview.candidateTrack());
        assertFalse(conflictPreview.valid(), "Overlap on target track must be marked invalid");
        // Formal model untouched during preview!
        assertSame(t1, moving.getParentTrack());
        assertEquals(1f, moving.getStartTime(), 1e-4f);
        assertEquals(0, dataChangedCount.get(), "No onDataChanged during drag preview");

        // 2) Drag onto AUDIO track -> incompatible -> invalid
        handler.dragClip(renderer.timeToX(8.0f, contentX), contentX, row2Y, trackAreaTop);
        assertFalse(handler.getContainerDragPreview().valid());

        // Release on invalid position -> NO commit, NO undo record
        assertTrue(handler.finishInteraction(TimelineInteractionManager.InteractionMode.DRAG_CLIP,
                interactionManager.getActiveObject()));
        interactionManager.endInteraction();
        assertSame(t1, moving.getParentTrack());
        assertEquals(1f, moving.getStartTime(), 1e-4f);
        assertEquals(0, history.getUndoSize(), "Invalid drop must produce zero undo entries");

        // 3) Free 2D drag: move to t2 AND shift right to touch blocker cleanly at [5, 9] (adjacent allowed!)
        handler.beginContainerClipDrag(t1, moving, grabMouseX, contentX, row0Y);
        float targetMouseX = renderer.timeToX(6.0f, contentX); // 6.0 - 1.0 grabOffset = 5.0s!
        handler.dragClip(targetMouseX, contentX, row1Y, trackAreaTop);
        var validPreview = handler.getContainerDragPreview();
        assertNotNull(validPreview);
        assertTrue(validPreview.valid(), "Adjacent clip [5, 9] after blocker [1, 5] must be valid");
        assertSame(t2, validPreview.candidateTrack());
        assertEquals(5f, validPreview.candidateStart(), 1e-3f);
        assertEquals(9f, validPreview.candidateEnd(), 1e-3f);
        // Still zero mutations before release!
        assertSame(t1, moving.getParentTrack());
        assertEquals(1f, moving.getStartTime(), 1e-4f);

        // Release on valid position -> ONE atomic MoveClipCommand!
        assertTrue(handler.finishInteraction(TimelineInteractionManager.InteractionMode.DRAG_CLIP,
                interactionManager.getActiveObject()));
        interactionManager.endInteraction();
        assertSame(t2, moving.getParentTrack());
        assertEquals(5f, moving.getStartTime(), 1e-3f);
        assertEquals(9f, moving.getEndTime(), 1e-3f);
        assertEquals(1, history.getUndoSize());

        // 4) Start another drag, move around, then Esc / cancelSilently -> zero mutation & no extra undo
        float grab2X = renderer.timeToX(6.0f, contentX);
        handler.beginContainerClipDrag(t2, moving, grab2X, contentX, row1Y);
        handler.dragClip(renderer.timeToX(12.0f, contentX), contentX, row0Y, trackAreaTop);
        handler.cancelSilently((TimelineDragHandles.ClipHandle) interactionManager.getActiveObject());
        interactionManager.cancelAllInteractionsSilently();
        assertNull(handler.getContainerDragPreview());
        assertSame(t2, moving.getParentTrack());
        assertEquals(5f, moving.getStartTime(), 1e-3f);
        assertEquals(1, history.getUndoSize(), "Cancelled drag must not create an undo entry");

        // 5) Undo restores original track & time atomically; Redo re-applies
        assertTrue(history.undo());
        assertSame(t1, moving.getParentTrack());
        assertEquals(1f, moving.getStartTime(), 1e-3f);
        assertEquals(5f, moving.getEndTime(), 1e-3f);
        assertTrue(history.redo());
        assertSame(t2, moving.getParentTrack());
        assertEquals(5f, moving.getStartTime(), 1e-3f);
    }

    @Test
    void free2DDragRespectsZoomScrollAndSyncsAudioWithA2AutoSplit() {
        TimelineModel model = newModel();
        model.getViewportState().setPixelsPerSecond(50f); // zoomed out
        model.getViewportState().setScrollX(100f);        // scrolled right by 2s

        TimelineCommandHistory history = new TimelineCommandHistory();
        history.setModel(model);
        TimelineCommandBridge.bind(history);

        TimelineTrack t1 = new TimelineTrack("Container 1", TrackType.CONTAINER);
        TimelineTrack t2 = new TimelineTrack("Container 2", TrackType.CONTAINER);
        model.addTrack(t1);
        model.addTrack(t2);

        Container c1 = createContainer("One", ContainerType.GENERAL);
        Container c2 = createContainer("Two", ContainerType.GENERAL);
        TimelineClip clip1 = bindAndAdd(t1, c1, "One", 0f, 5f);
        TimelineClip clip2 = bindAndAdd(t1, c2, "Two", 8f, 12f);
        clip1.getAnimationConfigForEditing().setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        clip2.getAnimationConfigForEditing().setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.generateAudioForClip(clip1));
        assertTrue(audio.generateAudioForClip(clip2));
        AudioTrack audio1 = audioTracks(model).getFirst();
        audio.insertClipEvents(clip2, audio1, List.of(new AudioEvent("Hit", "minecraft:block.stone.place", 9.0f)), 0f);
        assertEquals(1, audioTracks(model).size());

        TimelineRenderer renderer = new TimelineRenderer(model, model.getViewportState());
        float contentX = 120f;
        float trackAreaTop = 40f;

        TimelineInteractionManager im = new TimelineInteractionManager();
        TimelineClipDragHandler handler = new TimelineClipDragHandler(
                model, im, history, renderer, new TimelineSnapGuideState(),
                new TimelineClipDragHandler.Callbacks() {
                    @Override public void onDataChanged() {}
                    @Override public void onClipInteractionFinished(TimelineClip c, float s, float e) {}
                    @Override public void onKeyframeDoubleClick(TimelineClip c, float mx, float cx) {}
                },
                ignored -> {});

        float row0Y = trackAreaTop + renderer.getMath().trackContentY(model.getTrackIndex(t1)) + 5f;
        float row1Y = trackAreaTop + renderer.getMath().trackContentY(model.getTrackIndex(t2)) + 5f;

        // Grab clip2 at t=10s (grab offset = 2s from start=8s)
        float grabX = renderer.timeToX(10f, contentX);
        handler.beginContainerClipDrag(t1, clip2, grabX, contentX, row0Y);

        // Rapid drag across frames must NOT create any audio track during preview
        for (float t = 9f; t >= 4f; t -= 1f) {
            handler.dragClip(renderer.timeToX(t, contentX), contentX, row1Y, trackAreaTop);
            assertEquals(1, audioTracks(model).size(), "No audio track creation during drag preview");
        }
        // Final preview at mouse t=4s -> start = 4 - 2 = 2s, end = 6s on t2 (valid cross-track overlap with clip1)
        assertTrue(handler.getContainerDragPreview().valid());
        assertEquals(2f, handler.getContainerDragPreview().candidateStart(), 1e-3f);

        // Commit on release -> clip2 moves to t2 [2, 6], audio syncs & A2 splits clip2's audio onto Audio 2
        handler.finishInteraction(TimelineInteractionManager.InteractionMode.DRAG_CLIP, im.getActiveObject());
        im.endInteraction();

        assertSame(t2, clip2.getParentTrack());
        assertEquals(2f, clip2.getStartTime(), 1e-3f);
        assertEquals(6f, clip2.getEndTime(), 1e-3f);
        assertEquals(2, audioTracks(model).size(), "Committing 2D drag into audio overlap must trigger A2 auto-split");
        assertEquals(2f, audioTracks(model).get(1).getClips().getFirst().getStartTime(), 1e-3f);
        assertFalse(audioTracks(model).get(1).getEvents().isEmpty());

        // Persistence round-trip preserves track, time range, and binding
        Gson gson = new Gson();
        var dto = TimelineModelPersistence.toDTO(model, model.getViewportState());
        TimelineModel reloaded = new TimelineModel(new TimelineViewportState(), false);
        reloaded.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(
                gson.fromJson(gson.toJson(dto), TimelineModelPersistence.TimelineDTO.class),
                reloaded, reloaded.getViewportState());
        List<TimelineTrack> reloadedContainerTracks = reloaded.getTracks().stream()
                .filter(t -> t.getType() == TrackType.CONTAINER)
                .toList();
        assertEquals(2, reloadedContainerTracks.size());
        assertEquals(1, reloadedContainerTracks.get(0).getClips().size());
        assertEquals(1, reloadedContainerTracks.get(1).getClips().size());
        assertEquals(2f, reloadedContainerTracks.get(1).getClips().getFirst().getStartTime(), 1e-3f);
        assertEquals(c2.getId(), reloadedContainerTracks.get(1).getClips().getFirst().getBoundContainerId());
    }
}
