package com.director.actor;

import com.director.actor.preview.ActorPreviewManager;
import com.director.actor.runtime.ActorRuntimeController;
import com.director.actor.runtime.ActorGazeSettings;
import com.director.actor.rig.skeleton.RigPose;
import com.director.timeline.actor.ActorTimelineSource;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.TimelineSamplingContext;
import com.director.timeline.playback.entity.ActorEventSources.PlaybackWindow;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

public final class ActorPreviewClientTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        try (var world = context.worldBuilder().create()) {
            world.getClientWorld().waitForChunksRender();
            context.runOnClient(client -> {
                checkMutualGaze();
                var previews = ActorPreviewManager.getInstance();
                var actor = new Actor("Lifecycle", ActorType.COW);
                var id = actor.getActorId();
                try {
                    var entity = previews.ensurePreview(actor);
                    if (entity == null) throw new AssertionError("Missing preview");
                    entity.discard();
                    if (previews.getPreview(id) != null || previews.getActorId(entity) != null
                            || previews.getActorIdByEntityId(entity.getId()) != null)
                        throw new AssertionError("Discarded entity still selectable");
                    if (!previews.previewActorIds().contains(id)) throw new AssertionError("Query mutated preview map");
                    previews.pruneDiscarded();
                    if (previews.previewActorIds().contains(id)) throw new AssertionError("Stale mapping");
                    var replacement = previews.ensurePreview(actor);
                    if (replacement == null || replacement == entity || !id.equals(previews.getActorId(replacement)))
                        throw new AssertionError("Preview not recreated");
                } finally {
                    previews.removePreview(id);
                }
            });
        }
    }

    private static TimelineTrack gazingTrack(Actor actor, Actor target, float x) {
        var track = new TimelineTrack("Gaze", TrackType.ACTOR);
        var payload = track.getOrCreateActorTrackPayload();
        payload.setActorRef(new ActorRef(actor.getActorId()));
        var spawn = new EntitySpawnClip("Spawn", 0, 5);
        spawn.setPosition(x, 90, 0);
        payload.addClip(spawn);
        var look = new EntityLookAtClip("Gaze", 0, 5);
        look.setMode(EntityLookAtClip.TargetMode.ENTITY_UUID);
        look.setTargetEntityUuid(target.getActorId());
        look.setStrength(.7f);
        look.setGazeSettings(new ActorGazeSettings(true, 70, 45, .5f));
        payload.addClip(look);
        return track;
    }

    private static void checkMutualGaze() {
        var a = new Actor("A", ActorType.PLAYER);
        var b = new Actor("B", ActorType.PLAYER);
        var registry = new ActorRegistry();
        registry.registerActor(a);
        registry.registerActor(b);
        var tracks = List.of(gazingTrack(a, b, 1), gazingTrack(b, a, 4));
        class Source implements ActorTimelineSource {
            float time = 1;
            boolean reversed;
            public float getCurrentTime() { return time; }
            public List<TimelineTrack> getTracks() { return reversed ? tracks.reversed() : tracks; }
            public void addTrackStructureListener(TrackStructureListener listener) {}
            public void removeTrackStructureListener(TrackStructureListener listener) {}
        }
        var source = new Source();
        var runtime = ActorRuntimeController.getInstance();
        try {
            runtime.bind(source, registry);
            runtime.setEnabled(true);
            runtime.update(List.of(new PlaybackWindow(.95f, 1, false)));
            var baseline = runtime.visiblePose(source, a.getActorId());
            var feedback = runtime.poseFeedback(source, a.getActorId());
            if (baseline == null || feedback == null || !feedback.gazeApplied())
                throw new AssertionError("Missing mutual gaze: " + feedback);
            baseline = baseline.copy();
            for (int i = 0; i < 5; i++) runtime.update();
            assertSamePose(baseline, runtime.visiblePose(source, a.getActorId()), "paused");
            source.time = 2;
            runtime.update();
            source.time = 1;
            runtime.update();
            assertSamePose(baseline, runtime.visiblePose(source, a.getActorId()), "seek");
            if (!runtime.refreshPosePreview(a.getActorId())) throw new AssertionError("Pose refresh rejected");
            assertSamePose(baseline, runtime.visiblePose(source, a.getActorId()), "edit");
            runtime.bind(null, null);
            source.reversed = true;
            runtime.bind(source, registry);
            try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
                runtime.update();
                assertSamePose(baseline, runtime.visiblePose(source, a.getActorId()), "reverse tracks/export");
            }
        } finally {
            runtime.setEnabled(false);
            runtime.bind(null, null);
        }
    }

    private static void assertSamePose(RigPose expected, RigPose actual, String stage) {
        if (actual == null || expected.rig() != actual.rig()) throw new AssertionError(stage + ": missing rig");
        for (int i = 0; i < expected.rig().boneCount(); i++)
            if (!expected.localTransform(i).toMatrix().equals(actual.localTransform(i).toMatrix(), 1e-5f))
                throw new AssertionError(stage + ": bone " + i);
    }
}
