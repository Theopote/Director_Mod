package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationMarker;
import com.director.actor.path.ActorCollisionDimensions;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.entity.EntityAnimationClip;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.13-B.2: Ensemble, Crowd, Rehearsal &amp; Transaction Integrity regression tests.
 */
class Phase213B2EnsembleCrowdIntegrityTest {

    @Test
    void performanceEventEditsRetimePreservesMidpointAcrossDifferentPresets() {
        AnimationAsset greeting2 = ActorPerformance.GREETING.bake(
                "local:g2", "Greet2", ArticulatedPlayerRig.DEFINITION, 1f, 2);
        greeting2.addMarker(new AnimationMarker(greeting2.duration() / 2f, "ManualMid"));

        AnimationAsset farewell1 = ActorPerformance.FAREWELL.bake(
                "local:f1", "Farewell1", ArticulatedPlayerRig.DEFINITION, 1f, 1);
        PerformanceEventEdits.preserve(greeting2, farewell1);

        assertEquals(1, farewell1.markers().size());
        assertEquals("ManualMid", farewell1.markers().getFirst().name());
        assertEquals(farewell1.duration() / 2f, farewell1.markers().getFirst().time(), 1e-4f,
                "Switching standalone presets across repeat counts must preserve proportional midpoint");
    }

    @Test
    void crowdTrafficZeroDurationKeysNeverProduceNaNOrSkipCollisions() {
        ActorCollisionDimensions dims = new ActorCollisionDimensions(0.6, 1.8);
        // Zero-duration segment [1.0, 1.0] at identical world position must still detect overlap (never 0/0 NaN)
        var resA = new CrowdTraffic.Reservation(List.of(
                new CrowdTraffic.Key(1.0f, new Vec3d(10, 64, 10), 0f),
                new CrowdTraffic.Key(1.0f, new Vec3d(10, 64, 10), 0f)
        ), dims);
        var resB = new CrowdTraffic.Reservation(List.of(
                new CrowdTraffic.Key(1.0f, new Vec3d(10.1, 64, 10), 0f),
                new CrowdTraffic.Key(1.0f, new Vec3d(10.1, 64, 10), 0f)
        ), dims);

        CrowdTraffic.Contact contact = CrowdTraffic.contact(resA, resB);
        assertNotNull(contact, "Zero-duration coincident keys must detect collision instead of skipping via NaN");
        assertTrue(Float.isFinite(contact.time()));
        assertTrue(Double.isFinite(contact.position().x) && Double.isFinite(contact.position().z));

        // Disjoint positions at zero-duration timestamp must report no collision
        var farB = new CrowdTraffic.Reservation(List.of(
                new CrowdTraffic.Key(1.0f, new Vec3d(30, 64, 30), 0f),
                new CrowdTraffic.Key(1.0f, new Vec3d(30, 64, 30), 0f)
        ), dims);
        assertNull(CrowdTraffic.contact(resA, farB));
    }

    @Test
    void actorAnimationAssetCommandRollsBackAllAttemptedStepsIncludingPartialFailure() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        List<String> log = new ArrayList<>();

        var cmd = new ActorAnimationAssetCommand(model, "AtomicBatch", () -> {}, List.of(
                new ActorAnimationAssetCommand.Change(() -> log.add("undo-0"), () -> log.add("do-0")),
                new ActorAnimationAssetCommand.Change(() -> log.add("undo-1"), () -> {
                    log.add("do-1-partial-then-throws");
                    throw new IllegalStateException("simulated partial failure");
                }),
                new ActorAnimationAssetCommand.Change(() -> log.add("undo-2"), () -> log.add("do-2"))
        ));

        assertThrows(IllegalStateException.class, cmd::doExecute);
        assertEquals(List.of("do-0", "do-1-partial-then-throws", "undo-1", "undo-0"), log,
                "Rollback must reverse all attempted steps including a partially mutated failing step, without touching unattempted steps");
    }

    @Test
    void batchEventReviewRejectsIncompleteCastAndStaleAssetRevision() {
        AnimationAsset src = ActorPerformance.GREETING.bake(
                "local:src", "Src", ArticulatedPlayerRig.DEFINITION, 1f, 1);
        AnimationAsset target = ActorPerformance.FAREWELL.bake(
                "local:dst", "Dst", ArticulatedPlayerRig.DEFINITION, 1f, 1);

        PerformanceEventEdits.Review review = PerformanceEventEdits.review(src, target.recipe());
        EntityAnimationClip clipA = new EntityAnimationClip("A", 0f, 3f);
        EntityAnimationClip clipB = new EntityAnimationClip("B", 0f, 3f);

        PerformanceEventEdits.Batch partialBatch = new PerformanceEventEdits.Batch(
                Map.of(clipA, new PerformanceEventEdits.Selection(review, Set.of())));
        assertThrows(IllegalArgumentException.class,
                () -> partialBatch.requireCast(List.of(clipA, clipB)),
                "Incomplete cast batch must be rejected");

        // Mutating source asset bumps revision -> stale review must be rejected
        src.addMarker(new AnimationMarker(0.5f, "LateEdit"));
        assertThrows(IllegalArgumentException.class,
                () -> review.apply(src, target, Set.of()),
                "Stale asset revision review must be rejected");
    }

    @Test
    void proactiveLifecycleResetClearsCrowdAndPackPanelsSafely() {
        assertDoesNotThrow(ActorAnimationEditingLifecycle::resetProjectScopedPanels);
    }
}
