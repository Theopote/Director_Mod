package com.director.ui.timeline.audio;

import com.director.core.DirectorServices;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.container.AnimationMode;
import com.director.core.container.Container;
import com.director.core.container.ContainerStatusFeedback;
import com.director.core.container.ContainerType;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTrack;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression tests for audio event preservation and regeneration when editing container/audio parameters.
 */
class TimelineAudioParameterRefreshTest {

    private TimelineModel previousModel;
    private boolean previousSuppress;
    private final List<Container> createdContainers = new ArrayList<>();

    @BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setup() {
        previousModel = DirectorServices.get().containerTimeline().getTimelineModel();
        previousSuppress = TimelineAudioService.getInstance().isSuppressAutoCreate();
        TimelineAudioService.getInstance().setSuppressAutoCreate(true);
        ContainerStatusFeedback.reset();
    }

    @AfterEach
    void teardown() {
        TimelineAudioService.getInstance().setSuppressAutoCreate(previousSuppress);
        TimelineAudioService.getInstance().setTimelineModel(previousModel);
        DirectorServices.get().containerTimeline().setTimelineModel(previousModel);
        ContainerStatusFeedback.reset();
        for (Container c : createdContainers) {
            DirectorServices.get().containers().removeContainer(c);
        }
        createdContainers.clear();
    }

    private Container createContainerWithBlocks(String name, int blockCount) {
        Container c = DirectorServices.get().containers().createContainer(name, ContainerType.GENERAL);
        List<BlockPos> positions = new ArrayList<>(blockCount);
        for (int i = 0; i < blockCount; i++) {
            positions.add(new BlockPos(i, 64, 0));
        }
        c.addBlocks(positions);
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
    void editingContainerAnimationParametersPreservesAndRefreshesAudioEvents() {
        TimelineModel model = newModel();
        TimelineTrack containerTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(containerTrack);

        Container container = createContainerWithBlocks("Wall", 6);
        TimelineClip clip = new TimelineClip("Wall", 1.0f, 5.0f, TrackType.CONTAINER.getClipColor());
        clip.bindToContainer(container.getId(), container.getName());
        containerTrack.addClip(clip);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.isSuppressAutoCreate(), "Default suppressAutoCreate must be true");
        assertTrue(audio.generateAudioForClip(clip));

        List<AudioTrack> tracks = audioTracksOf(model);
        assertEquals(1, tracks.size());
        AudioTrack audioTrack = tracks.getFirst();
        assertEquals(6, audioTrack.getEvents().size(), "Initial generation should produce 6 block events");
        float initialFirstTime = audioTrack.getEvents().getFirst().getTime();

        AtomicInteger modelChangeCount = new AtomicInteger();
        model.addModelChangeListener(reason -> {
            if ("audio_refreshed".equals(reason)) {
                modelChangeCount.incrementAndGet();
            }
        });

        // Modify container animation delay and duration, then refresh
        ClipAnimationConfig cfg = clip.getAnimationConfigForEditing();
        cfg.setDelay(0.5f);
        cfg.setDuration(0.8f);
        audio.refreshAutoSoundEventsIfNeeded(clip);

        assertEquals(1, audioTracksOf(model).size(), "Refresh must not create extra audio tracks");
        assertEquals(6, audioTrack.getEvents().size(), "Audio events must NOT disappear after editing container params");
        assertTrue(audioTrack.getEvents().getFirst().getTime() > initialFirstTime,
                "Refreshed event times should reflect the added animation delay");
        assertEquals(1, modelChangeCount.get(), "Refresh should notify timeline model");

        // Switching to whole-container mode and back to per-block mode must keep audio alive
        cfg.setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        audio.refreshAutoSoundEventsIfNeeded(clip);
        assertEquals(1, audioTrack.getEvents().size(), "Whole-container mode should produce 1 assembly sound event");

        cfg.setScope(ClipAnimationConfig.AnimationScope.PER_BLOCK);
        audio.refreshAutoSoundEventsIfNeeded(clip);
        assertEquals(6, audioTrack.getEvents().size(), "Switching back to per-block must restore all 6 events");
    }

    @Test
    void editingAudioSyncParamsRefreshesEventsAndKeepsUnlinkedManualEvents() {
        TimelineModel model = newModel();
        TimelineTrack containerTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(containerTrack);

        Container container = createContainerWithBlocks("Tower", 4);
        TimelineClip clip = new TimelineClip("Tower", 2.0f, 6.0f, TrackType.CONTAINER.getClipColor());
        clip.bindToContainer(container.getId(), container.getName());
        containerTrack.addClip(clip);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.generateAudioForClip(clip));

        AudioTrack audioTrack = audioTracksOf(model).getFirst();
        assertEquals(4, audioTrack.getEvents().size());
        List<Float> beforeTimes = audioTrack.getEvents().stream().map(AudioEvent::getTime).toList();

        // Add an unlinked manual event to ensure refresh never deletes it
        AudioEvent manual = new AudioEvent("Manual Cue", "minecraft:block.note_block.pling", 0.5f);
        audioTrack.addEvent(manual);

        // Edit enterSoundOffsetSeconds (simulating AudioTimelineClipPropertyAdapter)
        clip.getAnimationConfigForEditing().getParams().put("enterSoundOffsetSeconds", 0.25f);
        audio.refreshAutoSoundEventsIfNeeded(clip);

        assertEquals(5, audioTrack.getEvents().size(), "4 regenerated events + 1 manual event must remain");
        assertNotNull(audioTrack.getEventById(manual.getId()), "Unlinked manual event must be preserved");

        List<Float> afterTimes = audioTrack.getEvents().stream()
                .filter(e -> !e.getId().equals(manual.getId()))
                .map(AudioEvent::getTime)
                .toList();
        assertEquals(4, afterTimes.size());
        for (int i = 0; i < 4; i++) {
            assertEquals(beforeTimes.get(i) + 0.25f, afterTimes.get(i), 1e-4f,
                    "Offset change should shift regenerated event times by +0.25s");
        }

        // Undo offset back to 0.0f
        clip.getAnimationConfigForEditing().getParams().remove("enterSoundOffsetSeconds");
        audio.refreshAutoSoundEventsIfNeeded(clip);
        List<Float> undoneTimes = audioTrack.getEvents().stream()
                .filter(e -> !e.getId().equals(manual.getId()))
                .map(AudioEvent::getTime)
                .toList();
        assertEquals(4, undoneTimes.size());
        for (int i = 0; i < 4; i++) {
            assertEquals(beforeTimes.get(i), undoneTimes.get(i), 1e-4f);
        }
    }

    @Test
    void editingContainerWithoutLinkedAudioDoesNotAutoCreateAudioTrack() {
        TimelineModel model = newModel();
        TimelineTrack containerTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(containerTrack);

        Container container = createContainerWithBlocks("UnlinkedHouse", 5);
        TimelineClip clip = new TimelineClip("UnlinkedHouse", 0.0f, 4.0f, TrackType.CONTAINER.getClipColor());
        clip.bindToContainer(container.getId(), container.getName());
        containerTrack.addClip(clip);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        clip.getAnimationConfigForEditing().setDuration(1.2f);
        audio.refreshAutoSoundEventsIfNeeded(clip);

        assertTrue(audioTracksOf(model).isEmpty(),
                "Editing a container clip without linked audio must respect suppressAutoCreate and not create tracks");
    }

    @Test
    void manualRegenerateAudioReplacesStaleEventsWhenContainerBlocksChange() {
        TimelineModel model = newModel();
        TimelineTrack containerTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(containerTrack);

        Container container = createContainerWithBlocks("DynamicRoom", 3);
        TimelineClip clip = new TimelineClip("DynamicRoom", 0.0f, 3.0f, TrackType.CONTAINER.getClipColor());
        clip.bindToContainer(container.getId(), container.getName());
        containerTrack.addClip(clip);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.generateAudioForClip(clip));
        AudioTrack audioTrack = audioTracksOf(model).getFirst();
        assertEquals(3, audioTrack.getEvents().size());

        // Add 2 more blocks to the container and manually regenerate
        container.addBlocks(List.of(new BlockPos(10, 64, 0), new BlockPos(11, 64, 0)));
        assertTrue(audio.generateAudioForClip(clip));

        assertEquals(1, audioTracksOf(model).size(), "Manual regenerate must reuse existing audio track");
        assertEquals(5, audioTrack.getEvents().size(), "Manual regenerate must replace stale events with updated block count");
    }

    @Test
    void clipResizeWithGlobalDelayAndInstantModeMatchesRegeneratedTiming() {
        TimelineModel model = newModel();
        TimelineTrack containerTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(containerTrack);

        Container container = createContainerWithBlocks("InstantWall", 5);
        TimelineClip clip = new TimelineClip("InstantWall", 1.0f, 5.0f, TrackType.CONTAINER.getClipColor());
        clip.bindToContainer(container.getId(), container.getName());
        ClipAnimationConfig cfg = clip.getAnimationConfigForEditing();
        cfg.setMode(AnimationMode.INSTANT);
        cfg.getSequenceParameters().setGlobalDelay(0.5f);
        containerTrack.addClip(clip);

        TimelineAudioService audio = TimelineAudioService.getInstance();
        assertTrue(audio.generateAudioForClip(clip));
        AudioTrack audioTrack = audioTracksOf(model).getFirst();
        assertEquals(5, audioTrack.getEvents().size());

        // Resize clip from [1, 5] to [2, 8]
        clip.setTimeRange(2.0f, 8.0f);
        audio.onClipTimeRangeChanged(clip, 1.0f, 5.0f, 2.0f, 8.0f);
        List<Float> resizedTimes = audioTrack.getEvents().stream().map(AudioEvent::getTime).toList();

        // Compare against a fresh regeneration at [2, 8]
        assertTrue(audio.generateAudioForClip(clip));
        List<Float> regeneratedTimes = audioTrack.getEvents().stream().map(AudioEvent::getTime).toList();

        assertEquals(regeneratedTimes.size(), resizedTimes.size());
        for (int i = 0; i < regeneratedTimes.size(); i++) {
            assertEquals(regeneratedTimes.get(i), resizedTimes.get(i), 1e-4f,
                    "Resized event timing with globalDelay + INSTANT must match regenerated timing");
        }
    }
}
