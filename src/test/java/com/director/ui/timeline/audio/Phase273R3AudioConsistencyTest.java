package com.director.ui.timeline.audio;

import com.director.core.DirectorServices;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.container.Container;
import com.director.core.container.ContainerStatusFeedback;
import com.director.core.container.ContainerType;
import com.director.timeline.audio.AudioClipVolumeSampler;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioClipKeyframe;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTimelineClip;
import com.director.timeline.model.audio.AudioTrack;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.commands.MoveClipCommand;
import com.director.ui.timeline.commands.ResizeClipCommand;
import com.google.gson.Gson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.3-R3 Regression Suite (R3-T01 through R3-T15):
 * - Audio clip identity & 1-to-1 ownership (DIR-073-R3-01)
 * - A2 auto-split on move/resize/delay/undo-redo with lossless mix preservation (DIR-073-R3-02)
 * - Multi-track audio persistence & recovery semantics (DIR-073-R3-03)
 */
class Phase273R3AudioConsistencyTest {

    private TimelineModel previousModel;
    private final List<Container> createdContainers = new ArrayList<>();

    @BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setup() {
        previousModel = DirectorServices.get().containerTimeline().getTimelineModel();
        ContainerStatusFeedback.reset();
    }

    @AfterEach
    void teardown() {
        TimelineAudioService.getInstance().setTimelineModel(previousModel);
        DirectorServices.get().containerTimeline().setTimelineModel(previousModel);
        ContainerStatusFeedback.reset();
        for (Container c : createdContainers) {
            DirectorServices.get().containers().removeContainer(c);
        }
        createdContainers.clear();
    }

    private Container createContainer(String name) {
        Container c = DirectorServices.get().containers().createContainer(name, ContainerType.GENERAL);
        createdContainers.add(c);
        return c;
    }

    private TimelineModel newModel() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        DirectorServices.get().containerTimeline().setTimelineModel(model);
        TimelineAudioService.getInstance().setTimelineModel(model);
        return model;
    }

    private static List<AudioTrack> audioTracks(TimelineModel model) {
        return model.getAllTracks().stream()
                .filter(AudioTrack.class::isInstance)
                .map(AudioTrack.class::cast)
                .toList();
    }

    private static TimelineClip addContainerClip(TimelineTrack track, Container c, String label, float start, float end, boolean force) {
        TimelineClip clip = new TimelineClip(label, start, end, TrackType.CONTAINER.getClipColor());
        if (force) {
            // Legacy/multi-clip test setup: add first then force-bind to bypass single-container UI guard
            track.addClip(clip);
            clip.forceBoundContainerId(c.getId());
            clip.setBoundContainerName(c.getName());
        } else {
            clip.bindToContainer(c.getId(), c.getName());
            track.addClip(clip);
        }
        return clip;
    }

    private static TimelineModel roundTrip(TimelineModel source) {
        Gson gson = new Gson();
        var dto = TimelineModelPersistence.toDTO(source, source.getViewportState());
        TimelineModel copy = new TimelineModel(new TimelineViewportState(), false);
        copy.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(
                gson.fromJson(gson.toJson(dto), TimelineModelPersistence.TimelineDTO.class),
                copy, copy.getViewportState());
        return copy;
    }

    @Test
    void r3T01_differentContainersNonOverlappingShareAudioTrackWithDistinctSourceIds() {
        TimelineModel model = newModel();
        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(cTrack);
        Container towerA = createContainer("TowerA");
        Container towerB = createContainer("TowerB");

        TimelineClip clipA = addContainerClip(cTrack, towerA, "BuildA", 0f, 4f, false);
        TimelineClip clipB = addContainerClip(cTrack, towerB, "BuildB", 8f, 12f, false);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.generateAudioForClip(clipA));
        assertTrue(audio.generateAudioForClip(clipB));

        List<AudioTrack> tracks = audioTracks(model);
        assertEquals(1, tracks.size(), "Non-overlapping audio clips should share Audio 1");
        assertEquals(2, tracks.getFirst().getClips().size());

        AudioTimelineClip a1 = (AudioTimelineClip) tracks.getFirst().getClips().get(0);
        AudioTimelineClip a2 = (AudioTimelineClip) tracks.getFirst().getClips().get(1);
        assertEquals(clipA.getClipId(), a1.getSourceClipId());
        assertEquals(clipB.getClipId(), a2.getSourceClipId());
        assertNotSame(a1, a2);
    }

    @Test
    void r3T02_differentContainersOverlappingAcrossContainerTracksSplitAudioTracks() {
        TimelineModel model = newModel();
        TimelineTrack cTrack1 = new TimelineTrack("Containers 1", TrackType.CONTAINER);
        TimelineTrack cTrack2 = new TimelineTrack("Containers 2", TrackType.CONTAINER);
        model.addTrack(cTrack1);
        model.addTrack(cTrack2);
        Container towerA = createContainer("TowerA");
        Container towerB = createContainer("TowerB");

        TimelineClip clipA = addContainerClip(cTrack1, towerA, "BuildA", 0f, 5f, false);
        TimelineClip clipB = addContainerClip(cTrack2, towerB, "BuildB", 2f, 7f, false);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.generateAudioForClip(clipA));
        assertTrue(audio.generateAudioForClip(clipB));

        List<AudioTrack> tracks = audioTracks(model);
        assertEquals(2, tracks.size(), "Overlapping clips for different containers must split onto 2 AudioTracks");
        assertEquals(1, tracks.get(0).getClips().size());
        assertEquals(1, tracks.get(1).getClips().size());
        assertEquals(clipA.getClipId(), ((AudioTimelineClip) tracks.get(0).getClips().getFirst()).getSourceClipId());
        assertEquals(clipB.getClipId(), ((AudioTimelineClip) tracks.get(1).getClips().getFirst()).getSourceClipId());
    }

    @Test
    void r3T03_regeneratingAudioDoesNotDuplicateEventsOrClips() {
        TimelineModel model = newModel();
        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(cTrack);
        Container c = createContainer("House");
        TimelineClip clip = addContainerClip(cTrack, c, "House", 0f, 4f, false);
        clip.getAnimationConfigForEditing().setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.generateAudioForClip(clip));
        int clipsAfterFirst = audioTracks(model).getFirst().getClips().size();
        int eventsAfterFirst = audioTracks(model).getFirst().getEvents().size();

        assertTrue(audio.generateAudioForClip(clip));
        assertEquals(1, audioTracks(model).size());
        assertEquals(clipsAfterFirst, audioTracks(model).getFirst().getClips().size());
        assertEquals(eventsAfterFirst, audioTracks(model).getFirst().getEvents().size());
    }

    @Test
    void r3T04_deletingOneContainerClipDoesNotAffectOtherContainerAudio() {
        TimelineModel model = newModel();
        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(cTrack);
        Container towerA = createContainer("TowerA");
        Container towerB = createContainer("TowerB");

        TimelineClip clipA = addContainerClip(cTrack, towerA, "BuildA", 0f, 4f, false);
        TimelineClip clipB = addContainerClip(cTrack, towerB, "BuildB", 8f, 12f, false);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.generateAudioForClip(clipA));
        assertTrue(audio.generateAudioForClip(clipB));

        cTrack.removeClip(clipA);
        audio.onClipRemoved(clipA);

        AudioTrack t1 = audioTracks(model).getFirst();
        assertEquals(1, t1.getClips().size(), "Deleting clipA must leave clipB's audio intact");
        assertEquals(clipB.getClipId(), ((AudioTimelineClip) t1.getClips().getFirst()).getSourceClipId());
    }

    @Test
    void r3T05_r3T08_r3T15_movingContainerIntoOverlapMigratesAudioWithKeyframesEventsAndMixParity() {
        TimelineModel model = newModel();
        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(cTrack);

        Container c1 = createContainer("House1");
        Container c2 = createContainer("House2");
        TimelineClip clip1 = addContainerClip(cTrack, c1, "House1", 0f, 5f, false);
        TimelineClip clip2 = addContainerClip(cTrack, c2, "House2", 8f, 12f, false);
        clip1.getAnimationConfigForEditing().setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        clip2.getAnimationConfigForEditing().setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.generateAudioForClip(clip1));
        assertTrue(audio.generateAudioForClip(clip2));
        AudioTrack audio1 = audioTracks(model).getFirst();
        audio1.setTrackVolume(0.65f);
        assertEquals(2, audio1.getClips().size());

        // Add volume keyframe and an explicit event to clip2's audio
        TimelineClip audioClip2 = audio1.getClips().get(1);
        audioClip2.addKeyframe(new AudioClipKeyframe(9.0f, TimelineInterpolation.LINEAR, 0.35f));
        AudioEvent ev2 = new AudioEvent("Manual", "minecraft:block.stone.place", 9.0f);
        audio1.addEvent(ev2);
        // Link event via onClipTimeRangeChanged parity check: add through service via insertClipEvents
        audio.insertClipEvents(clip2, audio1, List.of(new AudioEvent("Linked", "minecraft:block.stone.place", 9.0f)), 0f);
        float volBefore = AudioClipVolumeSampler.sampleClipVolume(audioClip2, 9.0f);

        // Move clip2 from [8, 12] to [2, 6] -> overlaps clip1 [0, 5]
        clip2.setTimeRange(2f, 6f);
        audio.onClipTimeRangeChanged(clip2, 8f, 12f, 2f, 6f);

        List<AudioTrack> tracks = audioTracks(model);
        assertEquals(2, tracks.size(), "Moving container into overlap must auto-split onto Audio 2");
        AudioTrack audio2 = tracks.get(1);
        assertSame(audioClip2, audio2.getClips().getFirst(), "AudioTimelineClip instance/identity must be preserved");
        assertEquals(0.65f, audio2.getTrackVolume(), 1e-4f, "Migrated track must preserve source mix volume");
        assertEquals(1, audioClip2.getClipKeyframes().size(), "Volume keyframes must survive migration");
        assertEquals(volBefore, AudioClipVolumeSampler.sampleClipVolume(audioClip2, 3.0f), 1e-4f,
                "Volume automation sampling must match after migration");
        assertTrue(audio2.getEvents().stream().anyMatch(e -> "Linked".equals(e.getLabel())),
                "Linked audio events must migrate to the new AudioTrack");
    }

    @Test
    void r3T06_resizingContainerIntoOverlapMigratesAudioClip() {
        TimelineModel model = newModel();
        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(cTrack);

        Container c1 = createContainer("A");
        Container c2 = createContainer("B");
        TimelineClip clip1 = addContainerClip(cTrack, c1, "A", 0f, 3f, false);
        TimelineClip clip2 = addContainerClip(cTrack, c2, "B", 6f, 10f, false);
        clip1.getAnimationConfigForEditing().setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        clip2.getAnimationConfigForEditing().setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.generateAudioForClip(clip1));
        assertTrue(audio.generateAudioForClip(clip2));
        assertEquals(1, audioTracks(model).size());

        // Resize clip1 [0, 3] -> [0, 8] overlaps clip2 [6, 10]
        ResizeClipCommand resize = new ResizeClipCommand(model, clip1, 0f, 3f, 0f, 8f);
        resize.execute();

        assertEquals(2, audioTracks(model).size(), "Resizing container into overlap must auto-split audio");
    }

    @Test
    void r3T07_modifyingAnimationDelayCausingActualAudioRangeOverlapTriggersAutoSplit() {
        TimelineModel model = newModel();
        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(cTrack);

        Container c1 = createContainer("A");
        Container c2 = createContainer("B");
        TimelineClip clip1 = addContainerClip(cTrack, c1, "A", 0f, 3f, false);
        TimelineClip clip2 = addContainerClip(cTrack, c2, "B", 6f, 9f, false);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.generateAudioForClip(clip1));
        assertTrue(audio.generateAudioForClip(clip2));
        assertEquals(1, audioTracks(model).size());

        // Increase clip1 delay so completionLimit extends past t=6 into clip2 [6, 9]
        clip1.getAnimationConfigForEditing().setDelay(4.0f);
        clip1.getAnimationConfigForEditing().setDuration(1.0f);
        audio.refreshAutoSoundEventsIfNeeded(clip1);

        assertEquals(2, audioTracks(model).size(),
                "Delay extending actual completionLimit into another audio clip must auto-split");
    }

    @Test
    void r3T09_dragPreviewDoesNotCreateAudioTracks() {
        TimelineModel model = newModel();
        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(cTrack);

        Container c1 = createContainer("A");
        Container c2 = createContainer("B");
        TimelineClip clip1 = addContainerClip(cTrack, c1, "A", 0f, 4f, false);
        TimelineClip clip2 = addContainerClip(cTrack, c2, "B", 6f, 10f, false);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.generateAudioForClip(clip1));
        assertTrue(audio.generateAudioForClip(clip2));
        assertEquals(1, audioTracks(model).size());

        audio.beginClipTimeRangePreview(clip2, 6f, 10f);
        audio.updateClipTimeRangePreview(clip2, 1f, 5f);
        audio.updateClipTimeRangePreview(clip2, 2f, 6f);
        assertEquals(1, audioTracks(model).size(), "Drag preview must never create new AudioTracks");
        audio.endClipTimeRangePreview(clip2);
        assertEquals(1, audioTracks(model).size());
    }

    @Test
    void r3T10_moveUndoRedoAfterAutoSplitPreservesClipAndEvents() {
        TimelineModel model = newModel();
        TimelineTrack cTrack = new TimelineTrack("Containers 1", TrackType.CONTAINER);
        TimelineTrack cTrack2 = new TimelineTrack("Containers 2", TrackType.CONTAINER);
        model.addTrack(cTrack);
        model.addTrack(cTrack2);

        Container c1 = createContainer("A");
        Container c2 = createContainer("B");
        TimelineClip clip1 = addContainerClip(cTrack, c1, "A", 0f, 4f, false);
        TimelineClip clip2 = addContainerClip(cTrack, c2, "B", 8f, 12f, false);
        clip1.getAnimationConfigForEditing().setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        clip2.getAnimationConfigForEditing().setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.generateAudioForClip(clip1));
        assertTrue(audio.generateAudioForClip(clip2));
        AudioTrack audio1 = audioTracks(model).getFirst();
        audio.insertClipEvents(clip2, audio1, List.of(new AudioEvent("Ev", "minecraft:block.stone.place", 9.0f)), 0f);

        // Move clip2 to cTrack2 [2, 6]: valid on container tracks (different tracks), overlaps clip1's audio -> A2 splits audio
        MoveClipCommand move = new MoveClipCommand(model, clip2, cTrack, cTrack2, 8f, 12f, 2f, 6f);
        move.execute();
        assertSame(cTrack2, clip2.getParentTrack());
        assertEquals(2, audioTracks(model).size());
        AudioTrack audio2 = audioTracks(model).get(1);
        assertEquals(1, audio2.getClips().size());
        assertEquals(2f, audio2.getClips().getFirst().getStartTime(), 1e-3f);

        // Undo restores clip2 to cTrack [8, 12] without losing audio clip or events
        move.undo();
        assertSame(cTrack, clip2.getParentTrack());
        assertEquals(8f, audio2.getClips().getFirst().getStartTime(), 1e-3f);
        assertFalse(audio2.getEvents().isEmpty());

        // Redo moves back cleanly to cTrack2 [2, 6] without creating Audio 3
        move.execute();
        assertSame(cTrack2, clip2.getParentTrack());
        assertEquals(2, audioTracks(model).size());
        assertEquals(2f, audio2.getClips().getFirst().getStartTime(), 1e-3f);
    }

    @Test
    void r3T11_r3T14_multiTrackSaveReloadAndRepeatedReloadStayIdempotent() {
        TimelineModel model = newModel();
        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(cTrack);

        Container c1 = createContainer("A");
        Container c2 = createContainer("B");
        TimelineClip clip1 = addContainerClip(cTrack, c1, "A", 0f, 5f, false);
        TimelineClip clip2 = addContainerClip(cTrack, c2, "B", 2f, 7f, false);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.generateAudioForClip(clip1));
        assertTrue(audio.generateAudioForClip(clip2));
        AudioTrack t1 = audioTracks(model).get(0);
        AudioTrack t2 = audioTracks(model).get(1);
        t1.addEvent(new AudioEvent("e1", "minecraft:block.stone.place", 1.0f));
        t2.addEvent(new AudioEvent("e2", "minecraft:block.wood.place", 3.0f));

        TimelineModel reloaded = roundTrip(model);
        DirectorServices.get().containerTimeline().setTimelineModel(reloaded);
        audio.setTimelineModel(reloaded);
        // Repeated reload must not grow tracks, clips, or events
        audio.setTimelineModel(reloaded);
        audio.setTimelineModel(reloaded);

        List<AudioTrack> reloadedAudio = audioTracks(reloaded);
        assertEquals(2, reloadedAudio.size());
        assertEquals(1, reloadedAudio.get(0).getClips().size());
        assertEquals(1, reloadedAudio.get(1).getClips().size());
        assertEquals(1, reloadedAudio.get(0).getEvents().size());
        assertEquals(1, reloadedAudio.get(1).getEvents().size());
    }

    @Test
    void r3T12_userClearedAudioEventsDoNotRegenerateOnReload() {
        TimelineModel model = newModel();
        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(cTrack);

        Container c1 = createContainer("A");
        TimelineClip clip1 = addContainerClip(cTrack, c1, "A", 0f, 5f, false);
        clip1.getAnimationConfigForEditing().setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.generateAudioForClip(clip1));
        AudioTrack t1 = audioTracks(model).getFirst();
        t1.addEvent(new AudioEvent("e1", "minecraft:block.stone.place", 1.0f));

        // User explicitly clears all audio events
        t1.clearEvents();
        assertFalse(t1.hasEvents());

        TimelineModel reloaded = roundTrip(model);
        DirectorServices.get().containerTimeline().setTimelineModel(reloaded);
        audio.setTimelineModel(reloaded);

        assertFalse(audioTracks(reloaded).getFirst().hasEvents(),
                "User-cleared audio events must NOT be auto-regenerated on reload");
    }

    @Test
    void r3T13_partialAudioTracksWithAndWithoutEventsRecoverIndependently() {
        TimelineModel model = newModel();
        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(cTrack);

        Container c1 = createContainer("A");
        Container c2 = createContainer("B");
        TimelineClip clip1 = addContainerClip(cTrack, c1, "A", 0f, 5f, false);
        TimelineClip clip2 = addContainerClip(cTrack, c2, "B", 2f, 7f, false);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.generateAudioForClip(clip1));
        assertTrue(audio.generateAudioForClip(clip2));

        AudioTrack t1 = audioTracks(model).get(0);
        AudioTrack t2 = audioTracks(model).get(1);
        t1.addEvent(new AudioEvent("e1", "minecraft:block.stone.place", 1.5f));
        t2.clearEvents(); // Track 2 intentionally has 0 events

        TimelineModel reloaded = roundTrip(model);
        DirectorServices.get().containerTimeline().setTimelineModel(reloaded);
        audio.setTimelineModel(reloaded);

        List<AudioTrack> rt = audioTracks(reloaded);
        assertEquals(1, rt.get(0).getEvents().size(), "Track 1 events preserved");
        assertEquals(0, rt.get(1).getEvents().size(), "Track 2 stays empty without regeneration");
        // Both container clips must still have their audio clips properly linked
        assertTrue(audio.getContainerClipForAudioClip(rt.get(0).getClips().getFirst()).isPresent());
        assertTrue(audio.getContainerClipForAudioClip(rt.get(1).getClips().getFirst()).isPresent());
    }
}
