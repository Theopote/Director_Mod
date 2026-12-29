package com.director.lighting;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.ui.lighting.PointLightController;
import com.director.ui.lighting.PointLightEditor;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-C — Lighting World Space Editing automated regression suite (LS-01 .. LS-06).
 */
class Phase210CLightingWorldEditingTest {

    @Test
    void ls01_autoActivateRespectsAllWorldToolOwnershipGuards() {
        // Baseline: all clear -> allowed
        assertTrue(PointLightController.canAutoActivate(
                true, false, false, false, false, false, false, false, true, false, false));

        // Any blocking condition must prevent auto-activation (no tool hijacking)
        assertFalse(PointLightController.canAutoActivate(
                false, false, false, false, false, false, false, false, true, false, false), "Director closed");
        assertFalse(PointLightController.canAutoActivate(
                true, true, false, false, false, false, false, false, true, false, false), "Exporting");
        assertFalse(PointLightController.canAutoActivate(
                true, false, true, false, false, false, false, false, true, false, false), "Gizmo dragging");
        assertFalse(PointLightController.canAutoActivate(
                true, false, false, true, false, false, false, false, true, false, false), "Other tool owns Gizmo");
        assertFalse(PointLightController.canAutoActivate(
                true, false, false, false, true, false, false, false, true, false, false), "Non-selection tool active");
        assertFalse(PointLightController.canAutoActivate(
                true, false, false, false, false, true, false, false, true, false, false), "Placing actor");
        assertFalse(PointLightController.canAutoActivate(
                true, false, false, false, false, false, true, false, true, false, false), "Dragging actor");
        assertFalse(PointLightController.canAutoActivate(
                true, false, false, false, false, false, false, true, true, false, false), "Picking camera target");
        assertFalse(PointLightController.canAutoActivate(
                true, false, false, false, false, false, false, false, false, false, false), "No light selected");
    }

    @Test
    void ls02_dismissedLightSelectionDoesNotAutoReactivateNextFrame() {
        assertFalse(PointLightController.canAutoActivate(
                true, false, false, false, false, false, false, false, true, false, true),
                "Explicitly dismissed selection must not auto-reattach on next frame");
        assertTrue(PointLightController.canAutoActivate(
                true, false, false, false, false, false, false, false, true, false, false),
                "New selection clears dismissal and allows activation");
    }

    private static TimelineModel newModel(float duration) {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(duration);
        return model;
    }

    @Test
    void ls03_selectedKeyframeDisplayAndWriteTargetStayConsistentAcrossScrubAndPlayback() {
        TimelineModel model = newModel(10f);
        PointLight base = PointLight.create(0, 64, 0);
        model.replacePointLight(base.id(), base);

        TimelineTrack track = new TimelineTrack("Light", TrackType.LIGHT);
        LightTimelineClip clip = new LightTimelineClip("Anim", 0f, 10f, base.id());
        LightKeyframe kfStart = new LightKeyframe(0f, base.at(0, 64, 0));
        LightKeyframe kfEnd = new LightKeyframe(10f, base.at(20, 64, 0));
        clip.addKeyframe(kfStart);
        clip.addKeyframe(kfEnd);
        track.addClip(clip);
        model.addTrack(track);

        // Paused AT kfStart (t = 0s): pinned to kfStart
        model.setPlaying(false);
        assertTrue(LightEditContext.isPinnedToSelectedKeyframe(model, base.id(), kfStart, 0f));
        PointLight atZero = LightEditContext.resolveEffectiveLight(model, base.id(), kfStart, 0f);
        assertNotNull(atZero);
        assertEquals(0.0, atZero.x(), 1e-4);

        // Paused AWAY from kfStart (t = 5s): NOT pinned to kfStart; display follows live pose at t = 5s,
        // and write target routes to auto-key on the owning clip at t = 5s (never mutating kfStart at t = 0s)
        assertFalse(LightEditContext.isPinnedToSelectedKeyframe(model, base.id(), kfStart, 5f));
        PointLight atFive = LightEditContext.resolveEffectiveLight(model, base.id(), kfStart, 5f);
        assertNotNull(atFive);
        assertEquals(10.0, atFive.x(), 1e-4);

        var resolution = LightEditContext.resolveAutoKeyTarget(model, base.id(), kfStart, 5f);
        assertEquals(LightEditContext.AutoKeyStatus.TARGET, resolution.status());
        assertSame(clip, resolution.clip());

        // Even with a second overlapping animated clip on another track, selecting kfStart disambiguates its clip
        TimelineTrack track2 = new TimelineTrack("Light 2", TrackType.LIGHT);
        LightTimelineClip clip2 = new LightTimelineClip("Anim2", 0f, 10f, base.id());
        clip2.addKeyframe(new LightKeyframe(0f, base.at(0, 70, 0)));
        track2.addClip(clip2);
        model.addTrack(track2);

        var disambiguated = LightEditContext.resolveAutoKeyTarget(model, base.id(), kfStart, 5f);
        assertEquals(LightEditContext.AutoKeyStatus.TARGET, disambiguated.status());
        assertSame(clip, disambiguated.clip());

        // While playing AT t = 0s: NOT pinned to static keyframe
        model.setPlaying(true);
        assertFalse(LightEditContext.isPinnedToSelectedKeyframe(model, base.id(), kfStart, 0f));
    }

    @Test
    void ls04_multiSelectionSuppressesSingleObjectGizmo() {
        TimelineModel model = newModel(10f);
        PointLight l1 = PointLight.create(1, 64, 1);
        PointLight l2 = PointLight.create(5, 64, 5);
        model.replacePointLight(l1.id(), l1);
        model.replacePointLight(l2.id(), l2);

        PointLightEditor.clearMultiSelection();
        PointLightEditor.toggleMultiSelect(model, l1);
        assertFalse(PointLightEditor.isMultiSelected(model));
        assertTrue(PointLightController.canAutoActivate(
                true, false, false, false, false, false, false, false, true,
                PointLightEditor.isMultiSelected(model), false));

        PointLightEditor.toggleMultiSelect(model, l2);
        assertTrue(PointLightEditor.isMultiSelected(model));
        assertFalse(PointLightController.canAutoActivate(
                true, false, false, false, false, false, false, false, true,
                PointLightEditor.isMultiSelected(model), false),
                "Multi-selection must suppress single-object Gizmo");

        // Returning to single selection re-enables Gizmo activation
        PointLightEditor.toggleMultiSelect(model, l2);
        assertFalse(PointLightEditor.isMultiSelected(model));
        assertTrue(PointLightController.canAutoActivate(
                true, false, false, false, false, false, false, false, true,
                PointLightEditor.isMultiSelected(model), false));
        PointLightEditor.clearMultiSelection();
    }

    @Test
    void ls05_placementPositionMatchesSurfaceOffsetAndMarkersHideInExportAndProgramPreview() {
        Vec3d hit = new Vec3d(10.0, 64.0, -5.0);
        Vec3d up = new Vec3d(0.0, 1.0, 0.0);
        Vec3d placed = PointLightController.computePlacementPosition(hit, up);
        assertNotNull(placed);
        assertEquals(10.0, placed.x, 1e-6);
        assertEquals(64.35, placed.y, 1e-6);
        assertEquals(-5.0, placed.z, 1e-6);
        assertNull(PointLightController.computePlacementPosition(null, up));

        assertTrue(PointLightMarkerRenderer.shouldRenderMarkers(true, false, false));
        assertFalse(PointLightMarkerRenderer.shouldRenderMarkers(false, false, false), "Director closed");
        assertFalse(PointLightMarkerRenderer.shouldRenderMarkers(true, true, false), "Exporting");
        assertFalse(PointLightMarkerRenderer.shouldRenderMarkers(true, false, true), "Program Preview");
    }

    @Test
    void ls06_lineLightWholeMoveSingleAnchorMoveAndBoundsValidation() {
        PointLight line = PointLight.createLine(List.of(
                new LightPoint(10, 64, 0),
                new LightPoint(14, 66, 2),
                new LightPoint(18, 64, 4)));

        // Local-to-world round-trip
        assertEquals(new LightPoint(10, 64, 0), line.worldAnchor(0));
        assertEquals(new LightPoint(14, 66, 2), line.worldAnchor(1));
        assertEquals(new LightPoint(18, 64, 4), line.worldAnchor(2));

        // Whole-light move preserves local offsets and shifts all vertices uniformly
        PointLight movedWhole = line.at(20, 74, 10);
        assertEquals(new LightPoint(20, 74, 10), movedWhole.worldAnchor(0));
        assertEquals(new LightPoint(24, 76, 12), movedWhole.worldAnchor(1));
        assertEquals(new LightPoint(28, 74, 14), movedWhole.worldAnchor(2));

        // Single-anchor move only changes the targeted anchor in world space
        PointLight movedAnchor = line.withAnchor(1, new LightPoint(15, 70, 3));
        assertEquals(new LightPoint(10, 64, 0), movedAnchor.worldAnchor(0));
        assertEquals(new LightPoint(15, 70, 3), movedAnchor.worldAnchor(1));
        assertEquals(new LightPoint(18, 64, 4), movedAnchor.worldAnchor(2));

        // Insert & remove anchor respect 2..128 bounds
        PointLight inserted = line.insertAnchor(2, new LightPoint(16, 65, 3));
        assertEquals(4, inserted.anchors().size());
        assertEquals(new LightPoint(16, 65, 3), inserted.worldAnchor(2));

        PointLight removed = inserted.removeAnchor(2);
        assertEquals(3, removed.anchors().size());
        assertEquals(new LightPoint(18, 64, 4), removed.worldAnchor(2));

        PointLight twoPoint = removed.removeAnchor(1);
        assertEquals(2, twoPoint.anchors().size());
        assertThrows(IllegalArgumentException.class, () -> twoPoint.removeAnchor(0), "Cannot shrink below 2 anchors");

        // Non-LINE rejects anchor insert/remove
        PointLight point = PointLight.create(0, 64, 0);
        assertThrows(IllegalStateException.class, () -> point.insertAnchor(0, new LightPoint(1, 64, 0)));
        assertThrows(IllegalStateException.class, () -> point.removeAnchor(0));
    }

    @Test
    void spotlightAimAndConeHandleExtremeAnglesAndCoincidentTarget() {
        // Coincident target returns null (no NaN / no edit)
        assertNull(PointLightMarkerRenderer.computeAimYawPitch(new Vec3d(5, 64, 5), new Vec3d(5, 64, 5)));
        assertNull(PointLightMarkerRenderer.computeAimYawPitch(null, new Vec3d(5, 64, 5)));

        // Straight up and straight down
        float[] up = PointLightMarkerRenderer.computeAimYawPitch(new Vec3d(0, 64, 0), new Vec3d(0, 74, 0));
        assertNotNull(up);
        assertEquals(-90f, up[1], 1e-3f);
        float[] down = PointLightMarkerRenderer.computeAimYawPitch(new Vec3d(0, 64, 0), new Vec3d(0, 54, 0));
        assertNotNull(down);
        assertEquals(90f, down[1], 1e-3f);

        // Extreme cone angles & vertical pitches produce finite, non-NaN rings
        for (float angle : new float[]{0f, 1f, 45f, 175f, 180f}) {
            for (float pitch : new float[]{-90f, 0f, 90f}) {
                List<Vec3d> ring = PointLightMarkerRenderer.computeSpotlightConeRing(
                        new Vec3d(10, 64, -5), 35f, pitch, angle, 12.0, 24);
                assertEquals(24, ring.size());
                for (Vec3d v : ring) {
                    assertTrue(Double.isFinite(v.x) && Double.isFinite(v.y) && Double.isFinite(v.z),
                            "Cone vertex must be finite for angle=" + angle + ", pitch=" + pitch);
                }
            }
        }
    }

    @Test
    void areaLightNormalIsOrthogonalToEmitterPlaneAcrossOrientations() {
        for (float yaw : new float[]{-135f, 0f, 42f, 90f, 180f}) {
            for (float pitch : new float[]{-60f, 0f, 35f, 89f}) {
                PointLight area = PointLight.createArea(10, 64, -4, yaw, pitch).area(4f, 2f, yaw, pitch);
                List<LightPoint> corners = LightGeometry.vertices(area);
                assertEquals(4, corners.size());
                Vec3d normal = PointLightMarkerRenderer.computeSpotlightDirection(yaw, pitch);
                Vec3d edgeU = new Vec3d(corners.get(1).x() - corners.get(0).x(),
                        corners.get(1).y() - corners.get(0).y(),
                        corners.get(1).z() - corners.get(0).z());
                Vec3d edgeV = new Vec3d(corners.get(3).x() - corners.get(0).x(),
                        corners.get(3).y() - corners.get(0).y(),
                        corners.get(3).z() - corners.get(0).z());
                assertEquals(0.0, edgeU.dotProduct(normal), 1e-5, "Normal must be orthogonal to area width edge");
                assertEquals(0.0, edgeV.dotProduct(normal), 1e-5, "Normal must be orthogonal to area height edge");
            }
        }
    }

    @Test
    void attachedLightPreservesBindingAndLockedTrackBlocksWorldEditWithoutBreakingPlayback() {
        UUID actorId = UUID.randomUUID();
        PointLight attached = PointLight.create(0, 2, 1)
                .withRig(new LightRig(false, 45f, 0.3f, 0f, actorId));
        PointLight worldPose = LightAttachments.transform(attached, new Vec3d(100, 64, 200), 90f, 0f);
        assertEquals(actorId, worldPose.rig().actorId(), "Transform must never detach actor binding");
        assertTrue(Double.isFinite(worldPose.x()) && Double.isFinite(worldPose.y()) && Double.isFinite(worldPose.z()));

        // Locked track blocks auto-key write while timeline sampling still outputs active light for playback/export
        TimelineModel model = newModel(10f);
        PointLight light = PointLight.create(5, 64, 5);
        model.replacePointLight(light.id(), light);
        TimelineTrack track = new TimelineTrack("Locked Light", TrackType.LIGHT);
        LightTimelineClip clip = new LightTimelineClip("LockedClip", 0f, 5f, light.id());
        clip.addKeyframe(new LightKeyframe(0f, light.at(5, 64, 5)));
        track.addClip(clip);
        track.setLocked(true);
        model.addTrack(track);

        var res = LightEditContext.resolveAutoKeyTarget(model, light.id(), null, 2f);
        assertEquals(LightEditContext.AutoKeyStatus.LOCKED, res.status());
        assertEquals(1, LightTimelineSampler.sample(model, 2f).size(),
                "Locked track must still illuminate playback and export");
    }

    @Test
    void spotlightPresetReusesPointGeometryWithValidDefaultsAndSurfaceDirection() {
        // Ceiling hit normal (0, -1, 0) -> pitch = +90 deg -> aims straight down (0, -1, 0)
        PointLight ceilingSpot = PointLight.createSpotlight(10, 70, -5, 0f, 90f);
        assertEquals(LightType.POINT, ceilingSpot.type());
        assertTrue(ceilingSpot.rig().spotlight());
        assertEquals(45f, ceilingSpot.rig().angle(), 1e-4f);
        assertEquals(0.3f, ceilingSpot.rig().softness(), 1e-4f);
        Vec3d down = PointLightMarkerRenderer.computeSpotlightDirection(ceilingSpot.yaw(), ceilingSpot.pitch());
        assertEquals(-1.0, down.y, 1e-5);

        // East wall hit normal (+1, 0, 0) -> yaw = +90 deg, pitch = 0 deg -> aims (+1, 0, 0)
        PointLight wallSpot = PointLight.createSpotlight(10, 66, -5, 90f, 0f);
        Vec3d east = PointLightMarkerRenderer.computeSpotlightDirection(wallSpot.yaw(), wallSpot.pitch());
        assertEquals(1.0, east.x, 1e-5);
        assertEquals(0.0, east.y, 1e-5);
    }
}
