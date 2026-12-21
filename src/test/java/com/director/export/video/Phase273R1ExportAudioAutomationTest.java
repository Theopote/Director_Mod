package com.director.export.video;

import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioClipKeyframe;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTimelineClip;
import com.director.timeline.model.audio.AudioTrack;
import com.director.ui.timeline.audio.TimelineAudioService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.3-R1 (DIR-073-F01): Export audio volume automation must resolve from
 * the frozen TimelineModel without relying on preview TimelineAudioService UUID maps.
 */
class Phase273R1ExportAudioAutomationTest {

    private record ExportedClip(float timeSec, float volume, float pitch, boolean enabled, float trackVolume, String soundId) {}

    private TimelineModel previousModel;

    @org.junit.jupiter.api.BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void captureModel() {
        previousModel = DirectorServices.get().containerTimeline().getTimelineModel();
    }

    @AfterEach
    void restoreModel() {
        DirectorServices.get().containerTimeline().setTimelineModel(previousModel);
    }

    private static TimelineModel newModel() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        return model;
    }

    private static List<ExportedClip> collectRaw(float start, float end) {
        try {
            Method m = TimelineAudioExporter.class.getDeclaredMethod("collectEventClips", float.class, float.class);
            m.setAccessible(true);
            List<?> raw = (List<?>) m.invoke(new TimelineAudioExporter(), start, end);
            List<ExportedClip> out = new ArrayList<>(raw.size());
            for (Object item : raw) {
                Class<?> cls = item.getClass();
                out.add(new ExportedClip(
                        field(cls, item, "timeSec", Float.class),
                        field(cls, item, "volume", Float.class),
                        field(cls, item, "pitch", Float.class),
                        field(cls, item, "enabled", Boolean.class),
                        field(cls, item, "trackVolume", Float.class),
                        field(cls, item, "soundId", String.class)
                ));
            }
            return out;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static <T> T field(Class<?> cls, Object obj, String name, Class<T> type) throws ReflectiveOperationException {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return type.cast(f.get(obj));
    }

    private static List<ExportedClip> collectOnFrozen(TimelineModel source, float start, float end) {
        TimelineModel frozen = ExportTimelineSnapshot.copy(source);
        DirectorServices.get().containerTimeline().setTimelineModel(frozen);
        return collectRaw(start, end);
    }

    @Test
    void frozenExportPreservesLinearSmoothStepAndZeroVolumeAutomation() {
        TimelineModel model = newModel();
        AudioTrack track = new AudioTrack("Audio 1");
        AudioTimelineClip clip = new AudioTimelineClip("Clip", 0f, 10f, 0xFF8844CC);
        clip.addKeyframe(new AudioClipKeyframe(0f, TimelineInterpolation.LINEAR, 0.0f));
        clip.addKeyframe(new AudioClipKeyframe(2f, TimelineInterpolation.SMOOTH, 0.4f));
        clip.addKeyframe(new AudioClipKeyframe(4f, TimelineInterpolation.STEP, 0.8f));
        clip.addKeyframe(new AudioClipKeyframe(6f, TimelineInterpolation.LINEAR, 0.2f));
        track.addClip(clip);

        // Events at t=0 (0.0), t=1 (linear 0.2), t=3 (smooth 0.6), t=5 (step 0.8), t=7 (post-last 0.2)
        track.addEvent(new AudioEvent("e0", "minecraft:block.stone.place", 0.0f));
        track.addEvent(new AudioEvent("e1", "minecraft:block.stone.place", 1.0f));
        track.addEvent(new AudioEvent("e3", "minecraft:block.stone.place", 3.0f));
        track.addEvent(new AudioEvent("e5", "minecraft:block.stone.place", 5.0f));
        track.addEvent(new AudioEvent("e7", "minecraft:block.stone.place", 7.0f));
        model.addTrack(track);

        List<ExportedClip> exported = collectOnFrozen(model, 0f, 10f);
        assertEquals(5, exported.size());
        assertEquals(0.0f, exported.get(0).volume(), 1e-4f, "t=0 volume must be 0.0");
        assertEquals(0.2f, exported.get(1).volume(), 1e-4f, "t=1 LINEAR midpoint must be 0.2");
        assertEquals(0.6f, exported.get(2).volume(), 1e-4f, "t=3 SMOOTH midpoint must be 0.6");
        assertEquals(0.8f, exported.get(3).volume(), 1e-4f, "t=5 STEP hold must be 0.8");
        assertEquals(0.2f, exported.get(4).volume(), 1e-4f, "t=7 post-last must hold 0.2");

        // Verify parity with preview's pure volume calculation
        for (int i = 0; i < exported.size(); i++) {
            float previewVol = TimelineAudioService.getInstance().getVolumeAtTimeForClip(clip, exported.get(i).timeSec());
            assertEquals(previewVol, exported.get(i).volume(), 1e-4f, "Preview and export volume must match at index " + i);
        }
    }

    @Test
    void noKeyframesDefaultsToUnchangedEventVolume() {
        TimelineModel model = newModel();
        AudioTrack track = new AudioTrack("Audio");
        AudioTimelineClip clip = new AudioTimelineClip("Plain", 0f, 5f, 0xFF8844CC);
        track.addClip(clip);
        AudioEvent ev = new AudioEvent("e", "minecraft:block.stone.place", 2.0f);
        ev.setVolume(0.75f);
        ev.setPitch(1.25f);
        track.addEvent(ev);
        model.addTrack(track);

        List<ExportedClip> exported = collectOnFrozen(model, 0f, 5f);
        assertEquals(1, exported.size());
        assertEquals(0.75f, exported.getFirst().volume(), 1e-4f);
        assertEquals(1.25f, exported.getFirst().pitch(), 1e-4f);
    }

    @Test
    void overlappingAudioClipsUseDeterministicLastCoveringClip() {
        TimelineModel model = newModel();
        AudioTrack track = new AudioTrack("Audio");
        AudioTimelineClip base = new AudioTimelineClip("Base", 0f, 10f, 0xFF8844CC);
        base.addKeyframe(new AudioClipKeyframe(0f, TimelineInterpolation.LINEAR, 0.2f));
        AudioTimelineClip overlay = new AudioTimelineClip("Overlay", 3f, 6f, 0xFF8844CC);
        overlay.addKeyframe(new AudioClipKeyframe(3f, TimelineInterpolation.LINEAR, 0.8f));
        track.addClip(base);
        track.addClip(overlay);

        track.addEvent(new AudioEvent("before", "minecraft:block.stone.place", 1.0f));
        track.addEvent(new AudioEvent("overlap", "minecraft:block.stone.place", 4.0f));
        track.addEvent(new AudioEvent("after", "minecraft:block.stone.place", 8.0f));
        model.addTrack(track);

        List<ExportedClip> exported = collectOnFrozen(model, 0f, 10f);
        assertEquals(3, exported.size());
        assertEquals(0.2f, exported.get(0).volume(), 1e-4f);
        assertEquals(0.8f, exported.get(1).volume(), 1e-4f);
        assertEquals(0.2f, exported.get(2).volume(), 1e-4f);
    }

    @Test
    void multiTrackMuteSoloEnabledAndTrackVolumeRespected() {
        TimelineModel model = newModel();
        AudioTrack t1 = new AudioTrack("T1");
        t1.setTrackVolume(0.5f);
        AudioTimelineClip c1 = new AudioTimelineClip("C1", 0f, 5f, 0xFF8844CC);
        c1.addKeyframe(new AudioClipKeyframe(0f, TimelineInterpolation.LINEAR, 0.4f));
        t1.addClip(c1);
        AudioEvent e1 = new AudioEvent("e1", "minecraft:block.stone.place", 1.0f);
        e1.setVolume(0.5f);
        t1.addEvent(e1);
        AudioEvent disabled = new AudioEvent("disabled", "minecraft:block.stone.place", 2.0f);
        disabled.setEnabled(false);
        t1.addEvent(disabled);

        AudioTrack t2 = new AudioTrack("T2");
        t2.setMuted(true);
        t2.addEvent(new AudioEvent("muted", "minecraft:block.stone.place", 1.5f));

        model.addTrack(t1);
        model.addTrack(t2);

        List<ExportedClip> exported = collectOnFrozen(model, 0f, 5f);
        assertEquals(2, exported.size());
        assertEquals(0.2f, exported.get(0).volume(), 1e-4f, "0.5 event volume * 0.4 automation = 0.2");
        assertEquals(0.5f, exported.get(0).trackVolume(), 1e-4f);
        assertTrue(exported.get(0).enabled());
        assertFalse(exported.get(1).enabled());

        // Solo on t3 excludes t1
        AudioTrack t3 = new AudioTrack("T3");
        t3.setSolo(true);
        AudioTimelineClip c3 = new AudioTimelineClip("C3", 0f, 5f, 0xFF8844CC);
        c3.addKeyframe(new AudioClipKeyframe(0f, TimelineInterpolation.LINEAR, 0.5f));
        t3.addClip(c3);
        t3.addEvent(new AudioEvent("solo", "minecraft:block.stone.place", 2.5f));
        model.addTrack(t3);

        List<ExportedClip> soloExport = collectOnFrozen(model, 0f, 5f);
        assertEquals(1, soloExport.size());
        assertEquals(0.5f, soloExport.getFirst().volume(), 1e-4f);
    }

    @Test
    void mutatingOriginalAfterFreezeDoesNotAffectExportAndConsecutiveExportsStayIsolated() {
        TimelineModel model = newModel();
        AudioTrack track = new AudioTrack("Audio");
        AudioTimelineClip clip = new AudioTimelineClip("Clip", 0f, 5f, 0xFF8844CC);
        AudioClipKeyframe kf = new AudioClipKeyframe(0f, TimelineInterpolation.LINEAR, 0.2f);
        clip.addKeyframe(kf);
        track.addClip(clip);
        track.addEvent(new AudioEvent("e", "minecraft:block.stone.place", 1.0f));
        model.addTrack(track);

        TimelineModel frozen1 = ExportTimelineSnapshot.copy(model);
        // Mutate original AFTER freezing
        kf.setVolume(0.9f);

        DirectorServices.get().containerTimeline().setTimelineModel(frozen1);
        List<ExportedClip> export1 = collectRaw(0f, 5f);
        assertEquals(1, export1.size());
        assertEquals(0.2f, export1.getFirst().volume(), 1e-4f, "Frozen snapshot must be immune to post-freeze edits");

        // Second export from updated model must see 0.9f cleanly without pollution
        List<ExportedClip> export2 = collectOnFrozen(model, 0f, 5f);
        assertEquals(1, export2.size());
        assertEquals(0.9f, export2.getFirst().volume(), 1e-4f);
    }

    @Test
    void compatibilityNonAudioTrackSubclassResolvesVolumeAutomation() {
        TimelineModel model = newModel();
        TimelineTrack compatTrack = new TimelineTrack("Compat Audio", TrackType.AUDIO);
        AudioTimelineClip clip = new AudioTimelineClip("CompatClip", 0f, 5f, 0xFF8844CC);
        clip.addKeyframe(new AudioClipKeyframe(0f, TimelineInterpolation.LINEAR, 0.5f));
        compatTrack.addClip(clip);
        compatTrack.addAutomationKeyframe(new AudioEvent("compatEv", "minecraft:block.stone.place", 2.0f));
        model.addTrack(compatTrack);

        DirectorServices.get().containerTimeline().setTimelineModel(model);
        List<ExportedClip> exported = collectRaw(0f, 5f);
        assertEquals(1, exported.size());
        assertEquals(0.5f, exported.getFirst().volume(), 1e-4f, "Compatibility AUDIO track must apply clip automation");
    }
}
