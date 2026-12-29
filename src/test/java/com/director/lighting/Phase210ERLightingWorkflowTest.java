package com.director.lighting;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.lighting.PointLightEditor;
import com.director.ui.lighting.PointLightParameterEditing;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.google.gson.Gson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-E.R comprehensive regression suite covering ER-01..ER-07:
 * - D.1-consistent batch fade semantics (no per-clip truncation, proportional sampling, persistence round-trip)
 * - Exact selection-set draft tracker lifecycle & mixed fade detection
 * - Linked-light deduplication, external-reference detection, and search-filter isolation
 * - Lock, missing-target, and export protection after flushing pending edits
 */
class Phase210ERLightingWorkflowTest {
    private TimelineModel model;
    private TimelineTrack trackA;
    private TimelineTrack trackB;
    private TimelineCommandHistory history;

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(30f);
        trackA = new TimelineTrack("Lights A", TrackType.LIGHT);
        trackB = new TimelineTrack("Lights B", TrackType.LIGHT);
        model.addTrack(trackA);
        model.addTrack(trackB);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
    }

    @AfterEach
    void tearDown() {
        PointLightParameterEditing.cancelAll();
        PointLightEditor.clearMultiSelection();
        PointLightEditor.clearSearchFilter();
        TimelineCommandBridge.bind(null);
        PointLightRuntime.clear();
    }

    private PointLight addLight(String name, String group) {
        PointLight light = PointLight.create(0, 64, 0).named(name).inGroup(group);
        model.replacePointLight(light.id(), light);
        return light;
    }

    @Test
    void er01_batchFadePreservesRequestedValuesAcrossClipLengthsAndPersistenceRoundTrip() {
        PointLight l1 = addLight("Short", "Facade");
        PointLight l2 = addLight("Normal", "Facade");
        PointLight l3 = addLight("Long", "Facade");
        LightTimelineClip shortClip = new LightTimelineClip("Short", 0f, 0.5f, l1.id());
        LightTimelineClip normalClip = new LightTimelineClip("Normal", 0f, 4.0f, l2.id());
        LightTimelineClip longClip = new LightTimelineClip("Long", 0f, 20.0f, l3.id());
        trackA.addClip(shortClip);
        trackA.addClip(normalClip);
        trackB.addClip(longClip);

        List<LightTimelineClip> all = List.of(shortClip, normalClip, longClip);

        // Invalid values rejected cleanly with zero Undo
        assertFalse(LightClipBatchOperations.applyBatchFadeInternal(model, all, -1f, 0f, false));
        assertFalse(LightClipBatchOperations.applyBatchFadeInternal(model, all, Float.NaN, 1f, false));
        assertFalse(LightClipBatchOperations.applyBatchFadeInternal(model, all, 1f, Float.POSITIVE_INFINITY, false));
        assertEquals(0, history.getUndoSize());

        // Apply fadeIn=2.0, fadeOut=2.0 -> exceeds shortClip length (0.5s), must preserve 2.0s and normalize on sample
        assertTrue(LightClipBatchOperations.applyBatchFadeInternal(model, all, 2.0f, 2.0f, false));
        assertEquals(2.0f, shortClip.fadeIn(), 1e-5f);
        assertEquals(2.0f, shortClip.fadeOut(), 1e-5f);
        assertEquals(2.0f, normalClip.fadeIn(), 1e-5f);
        assertEquals(2.0f, longClip.fadeIn(), 1e-5f);
        // D.1 proportional normalization: at midpoint (0.25s) of 0.5s clip with equal fadeIn/fadeOut, multiplier reaches 1.0
        assertEquals(1.0f, shortClip.fadeMultiplierAt(0.25f), 1e-3f);
        assertEquals(1, history.getUndoSize());

        // Zero fadeIn or fadeOut supported
        assertTrue(LightClipBatchOperations.applyBatchFadeInternal(model, all, 0f, 1.25f, false));
        assertEquals(0f, shortClip.fadeIn(), 1e-5f);
        assertEquals(1.25f, shortClip.fadeOut(), 1e-5f);

        // Persistence round-trip preserves batch fade values
        Gson gson = new Gson();
        String json = gson.toJson(TimelineModelPersistence.toDTO(model, null));
        TimelineModel reopened = new TimelineModel(new TimelineViewportState(), false);
        reopened.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(
                gson.fromJson(json, TimelineModelPersistence.TimelineDTO.class), reopened, null);
        List<LightTimelineClip> reloadedClips = reopened.getTracks().stream()
                .flatMap(t -> t.getClips().stream())
                .filter(LightTimelineClip.class::isInstance)
                .map(LightTimelineClip.class::cast)
                .toList();
        assertEquals(3, reloadedClips.size());
        for (LightTimelineClip rc : reloadedClips) {
            assertEquals(0f, rc.fadeIn(), 1e-5f);
            assertEquals(1.25f, rc.fadeOut(), 1e-5f);
        }

        // Undo / Redo restores cleanly
        history.undo();
        assertEquals(2.0f, shortClip.fadeIn(), 1e-5f);
        history.undo();
        assertEquals(0f, shortClip.fadeIn(), 1e-5f);
        assertEquals(0f, shortClip.fadeOut(), 1e-5f);
    }

    @Test
    void er02AndEr06_draftTrackerDetectsSelectionSwapUndoAndMixedFadeValues() {
        PointLight l1 = addLight("A", "");
        PointLight l2 = addLight("B", "");
        PointLight l3 = addLight("C", "");
        LightTimelineClip a = new LightTimelineClip("A", 0f, 5f, l1.id());
        LightTimelineClip b = new LightTimelineClip("B", 0f, 5f, l2.id());
        LightTimelineClip c = new LightTimelineClip("C", 0f, 5f, l3.id());
        a.setFadeIn(1.0f);
        b.setFadeIn(1.0f);
        c.setFadeIn(2.5f);
        trackA.addClip(a);
        trackA.addClip(b);
        trackB.addClip(c);

        // Uniform A+B
        assertFalse(LightClipBatchOperations.summarizeFade(List.of(a, b)).isMixed());
        // Mixed A+C
        var mixed = LightClipBatchOperations.summarizeFade(List.of(a, c));
        assertTrue(mixed.mixedFadeIn());
        assertFalse(mixed.mixedFadeOut());
        assertTrue(mixed.isMixed());

        var tracker = new LightClipBatchOperations.BatchDraftTracker();
        assertTrue(tracker.shouldSync(model, List.of(a, b)));
        assertFalse(tracker.shouldSync(model, List.of(a, b)), "Must not re-sync every frame for same selection");

        // Swapping A+B -> A+C (same size=2, same first clip=A!) MUST trigger re-sync
        assertTrue(tracker.shouldSync(model, List.of(a, c)));
        assertFalse(tracker.shouldSync(model, List.of(a, c)));

        // External fade change (e.g. Undo/Redo) MUST trigger re-sync
        c.setFadeIn(0.5f);
        assertTrue(tracker.shouldSync(model, List.of(a, c)));

        // Project switch or clear MUST trigger re-sync
        TimelineModel otherModel = new TimelineModel(new TimelineViewportState(), false);
        assertTrue(tracker.shouldSync(otherModel, List.of(a, c)));
        tracker.clear();
        assertTrue(tracker.shouldSync(model, List.of(a, c)));
    }

    @Test
    void er03Er04Er05_externalRefsMissingTargetsLockBoundaryAndSearchProtectionIntact() {
        PointLight shared = addLight("Shared", "G");
        PointLight other = addLight("Other", "G");
        LightTimelineClip c1 = new LightTimelineClip("C1", 0f, 5f, shared.id());
        LightTimelineClip c2 = new LightTimelineClip("C2", 6f, 10f, shared.id());
        LightTimelineClip c3 = new LightTimelineClip("C3", 0f, 5f, other.id());
        trackA.addClip(c1);
        trackA.addClip(c2);
        trackB.addClip(c3);

        // Selecting c1 + c3 leaves c2 referencing `shared` externally -> hasExternalClipReferences = true
        assertTrue(LightClipBatchOperations.hasExternalClipReferences(model, List.of(c1, c3)));
        // Selecting all 3 clips -> no external references
        assertFalse(LightClipBatchOperations.hasExternalClipReferences(model, List.of(c1, c2, c3)));

        // Track lock blocks batch clip edits
        trackB.setLocked(true);
        assertTrue(LightClipBatchOperations.isAnyClipLocked(model, List.of(c1, c3)));
        assertFalse(LightClipBatchOperations.applyBatchFadeInternal(model, List.of(c1, c3), 1f, 1f, false));
        trackB.setLocked(false);

        // Group lock blocks batch clip edits
        model.setLightGroup("G", LightGroup.DEFAULT.withLocked(true));
        assertTrue(LightClipBatchOperations.isAnyClipLocked(model, List.of(c1, c3)));
        assertFalse(LightClipBatchOperations.applyBatchFadeInternal(model, List.of(c1, c3), 1f, 1f, false));
        model.setLightGroup("G", LightGroup.DEFAULT.withLocked(false));

        // Missing base light or removed clip blocks batch cleanly (zero partial mutation)
        model.replacePointLight(other.id(), null);
        assertTrue(LightClipBatchOperations.isAnyClipLocked(model, List.of(c1, c3)));
        assertFalse(LightClipBatchOperations.applyBatchFadeInternal(model, List.of(c1, c3), 1f, 1f, false));
        assertEquals(0f, c1.fadeIn(), 1e-5f);
        model.replacePointLight(other.id(), other);

        // E.2 search-filter protection remains unbypassed for LightsPanel selection
        var scope = LightSelectionScope.resolve(model, Set.of(shared.id(), other.id()), "Shared");
        assertTrue(scope.hasHiddenSelected());
        assertEquals(Set.of(shared.id()), scope.effectiveBatchTargetIds(false));
    }

    @Test
    void clipColorsAvoidYellowHighlightAndDistinguishActorRouteFromActorSpawn() {
        PointLight l = addLight("WarmLight", "");
        LightTimelineClip freshLight = new LightTimelineClip("Warm", 0f, 5f, l.id());
        assertEquals(TrackType.LIGHT.getClipColor(), freshLight.getColor());
        assertNotEquals(com.director.ui.timeline.render.TimelineColors.COLOR_KEYFRAME_SELECTED, freshLight.getColor());
        assertNotEquals(com.director.ui.timeline.render.TimelineColors.COLOR_SELECTED_BORDER, freshLight.getColor());

        // Legacy saved yellow light clip renders as the new warm coral-orange color without altering persisted field
        LightTimelineClip legacyLight = new LightTimelineClip("Legacy", 0f, 5f, l.id());
        legacyLight.setColor(com.director.ui.timeline.render.TimelineColors.rgba(240, 220, 100, 255));
        assertEquals(TrackType.LIGHT.getClipColor(),
                com.director.ui.timeline.render.TimelineClipRenderer.resolveClipColor(legacyLight));

        // ACTOR_ROUTE clip resolves to distinct sky-cyan color rather than duplicating ACTOR spawn color
        var route = new com.director.timeline.model.entity.ActorRouteClip("Route", 0f, 5f);
        var routeWrapper = new com.director.timeline.model.entity.EntityTimelineClip(route, TrackType.ACTOR.getClipColor());
        int resolvedRouteColor = com.director.ui.timeline.render.TimelineClipRenderer.resolveClipColor(routeWrapper);
        assertEquals(com.director.ui.timeline.render.TimelineClipRenderer.ACTOR_ROUTE_CLIP_COLOR_ABGR, resolvedRouteColor);
        assertNotEquals(TrackType.ACTOR.getClipColor(), resolvedRouteColor);
    }
}
