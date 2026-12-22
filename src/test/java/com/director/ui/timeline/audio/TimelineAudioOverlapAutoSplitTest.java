package com.director.ui.timeline.audio;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerStatusFeedback;
import com.director.core.container.ContainerType;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioTimelineClip;
import com.director.timeline.model.audio.AudioTrack;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Option A2: Auto-split overlapping container audio onto a new AudioTrack with status feedback,
 * while reusing the first non-overlapping AudioTrack whenever available.
 */
class TimelineAudioOverlapAutoSplitTest {

    private TimelineModel previousModel;
    private final java.util.List<Container> createdContainers = new java.util.ArrayList<>();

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

    private static List<AudioTrack> audioTracksOf(TimelineModel model) {
        return model.getAllTracks().stream()
                .filter(AudioTrack.class::isInstance)
                .map(AudioTrack.class::cast)
                .toList();
    }

    @Test
    void nonOverlappingClipReusesExistingAudioTrackAndOverlappingClipCreatesNewTrackWithFeedback() {
        TimelineModel model = newModel();
        TimelineTrack containerTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(containerTrack);

        // Pre-existing AudioTrack with clip [0, 5]
        AudioTrack audio1 = new AudioTrack("Audio");
        audio1.addClip(new AudioTimelineClip("Existing", 0f, 5f, TrackType.AUDIO.getClipColor()));
        model.addTrack(audio1);

        // 1. Non-overlapping container clip [6, 10] -> reuses Audio 1, no toast
        Container c1 = createContainer("HouseA");
        TimelineClip clip1 = new TimelineClip("HouseA", 6f, 10f, TrackType.CONTAINER.getClipColor());
        clip1.bindToContainer(c1.getId(), c1.getName());
        containerTrack.addClip(clip1);

        assertTrue(TimelineAudioService.getInstance().generateAudioForClip(clip1));
        assertEquals(1, audioTracksOf(model).size(), "Non-overlapping clip must reuse existing AudioTrack");
        assertEquals(2, audio1.getClips().size());
        assertFalse(ContainerStatusFeedback.hasMessage(), "No overlap advisory should be shown when reusing a free track");

        // 2. Overlapping container clip [2, 7] -> overlaps [0, 5] & [6, 10] on Audio 1 -> auto-creates Audio 2 + toast
        Container c2 = createContainer("HouseB");
        TimelineClip clip2 = new TimelineClip("HouseB", 2f, 7f, TrackType.CONTAINER.getClipColor());
        clip2.bindToContainer(c2.getId(), c2.getName());
        containerTrack.addClip(clip2);

        assertTrue(TimelineAudioService.getInstance().generateAudioForClip(clip2));
        List<AudioTrack> tracks = audioTracksOf(model);
        assertEquals(2, tracks.size(), "Overlapping clip must auto-create a second AudioTrack");
        AudioTrack audio2 = tracks.get(1);
        assertEquals("Audio 2", audio2.getName());
        assertEquals(1, audio2.getClips().size(), "New audio clip must be placed on Audio 2");
        assertEquals(c2.getId(), audio2.getClips().getFirst().getBoundContainerId());
        assertTrue(ContainerStatusFeedback.hasMessage(), "Overlap auto-split must show status bar notification");
        assertTrue(ContainerStatusFeedback.getMessage().contains("Audio 2"));

        // 3. Re-generating for already-linked clip2 must reuse Audio 2 (no Audio 3)
        ContainerStatusFeedback.reset();
        assertTrue(TimelineAudioService.getInstance().generateAudioForClip(clip2));
        assertEquals(2, audioTracksOf(model).size(), "Re-generating linked clip must stay on its own AudioTrack");

        // 4. Non-overlapping clip [12, 15] -> reuses Audio 1 (first free track)
        Container c3 = createContainer("HouseC");
        TimelineClip clip3 = new TimelineClip("HouseC", 12f, 15f, TrackType.CONTAINER.getClipColor());
        clip3.bindToContainer(c3.getId(), c3.getName());
        containerTrack.addClip(clip3);
        assertTrue(TimelineAudioService.getInstance().generateAudioForClip(clip3));
        assertEquals(2, audioTracksOf(model).size(), "Clip at [12, 15] must reuse first free AudioTrack");
        assertEquals(3, audio1.getClips().size());

        // 5. Clip [3, 4] overlapping BOTH Audio 1 [0, 5] and Audio 2 [2, 7] -> auto-creates Audio 3
        Container c4 = createContainer("HouseD");
        TimelineClip clip4 = new TimelineClip("HouseD", 3f, 4f, TrackType.CONTAINER.getClipColor());
        clip4.bindToContainer(c4.getId(), c4.getName());
        containerTrack.addClip(clip4);
        assertTrue(TimelineAudioService.getInstance().generateAudioForClip(clip4));
        assertEquals(3, audioTracksOf(model).size(), "Clip overlapping all existing audio tracks must create Audio 3");
        assertEquals("Audio 3", audioTracksOf(model).get(2).getName());

        // 6. Renaming container on Audio 2 updates its linked audio clip label on Audio 2
        TimelineAudioService.getInstance().updateLinkedAudioClipLabel(c2.getId(), "RenamedB");
        assertTrue(audio2.getClips().getFirst().getLabel().contains("RenamedB"),
                "updateLinkedAudioClipLabel must update clips across all AudioTracks");
    }
}
