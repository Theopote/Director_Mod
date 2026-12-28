package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.export.video.VideoExportManager;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.FollowPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.model.camera.path.RecordedPathClip;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Shared helpers for all camera property adapters:
 * owning track resolution, lock/playback/export guards, Undo/Redo snapshots, and crosshair focus picking.
 */
final class CameraInspectorSupport {

    private CameraInspectorSupport() {
    }

    static TimelineModel findModel() {
        try {
            var svc = DirectorServices.get().containerTimeline();
            if (svc != null && svc.getTimelineModel() != null) {
                return svc.getTimelineModel();
            }
        } catch (Exception ignored) {
        }
        return TimelineCameraController.getInstance().getTimelineModel();
    }

    static TimelineTrack findOwnerTrack(CameraKeyframe keyframe) {
        if (keyframe == null) return null;
        TimelineTrack active = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (active != null && (active.getAutomationKeyframes().contains(keyframe)
                || active.findCustomPathClipForKeyframe(keyframe) != null)) {
            return active;
        }
        TimelineModel model = findModel();
        if (model == null) return active;
        for (TimelineTrack track : model.getTracks()) {
            if (track == null || track.getType() != TrackType.CAMERA) continue;
            if (track.getAutomationKeyframes().contains(keyframe)
                    || track.findCustomPathClipForKeyframe(keyframe) != null) {
                return track;
            }
        }
        return active;
    }

    static TimelineTrack findOwnerTrack(CameraPathClip clip) {
        if (clip == null) return null;
        TimelineTrack active = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (active != null && active.getCameraPathClips().contains(clip)) {
            return active;
        }
        TimelineModel model = findModel();
        if (model == null) return active;
        for (TimelineTrack track : model.getTracks()) {
            if (track == null || track.getType() != TrackType.CAMERA) continue;
            if (track.getCameraPathClips().contains(clip)) {
                return track;
            }
        }
        return active;
    }

    static boolean isEditingDisabled(TimelineTrack track) {
        return disabledReason(track) != null;
    }

    static String disabledReason(TimelineTrack track) {
        if (track != null && track.isLocked()) {
            return com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.disabled.locked");
        }
        if (VideoExportManager.getInstance().isExporting()) {
            return com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.disabled.exporting");
        }
        TimelineModel model = findModel();
        if (model != null && model.isPlaying()) {
            return com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.disabled.playing");
        }
        if (model != null && model.isScrubbing()) {
            return com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.disabled.scrubbing");
        }
        return null;
    }

    static void renderDisabledReason(TimelineTrack track) {
        String reason = disabledReason(track);
        if (reason != null) {
            InlineNotice.drawReason(reason);
        }
    }

    static void recordStateChange(String description, Runnable undo, Runnable redo) {
        TimelineModel model = findModel();
        if (model == null) return;
        TimelineCommandBridge.execute(new StateChangeCommand(model, description, undo, redo));
    }

    static void refreshCameraAfterEdit() {
        TimelineCameraController.getInstance().onKeyframeChanged();
    }

    record FovEditResult(boolean editing, boolean committed) {}

    /**
     * Phase 2.9-B.3 (B.3.2 / B.3.4): Renders a compact, low-saturation track context badge
     * showing owning camera track name, active output vs inactive status, editability, and mute state.
     */
    static void renderTrackContextBadge(TimelineTrack ownerTrack) {
        if (ownerTrack == null || ownerTrack.getType() != TrackType.CAMERA) {
            return;
        }
        boolean isActive = TimelineCameraController.getInstance().getActiveCameraTrack() == ownerTrack;
        boolean locked = ownerTrack.isLocked();
        boolean muted = ownerTrack.isMuted();
        String trackName = ownerTrack.getName() != null ? ownerTrack.getName() : "Camera";
        String activeText = com.director.i18n.CameraPropertyAdapterI18n.tr(
                isActive ? "gui.director.camera.badge.active" : "gui.director.camera.badge.inactive");
        String editText = com.director.i18n.CameraPropertyAdapterI18n.tr(
                locked ? "gui.director.camera.badge.locked" : "gui.director.camera.badge.editable");
        String status = activeText + " · " + editText;
        if (muted) {
            status += " · " + com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.badge.muted");
        }
        int accentColor = isActive && !muted
                ? com.director.ui.theme.UITheme.DarkTheme.TAB_ACTIVE
                : com.director.ui.theme.UITheme.DarkTheme.TEXT_DISABLED;
        com.director.ui.theme.UITheme.label(
                com.director.ui.theme.Icons.CAMERA + " " + trackName + "  |  " + status,
                accentColor);
    }

    /**
     * Renders a unified 2-column quick action bar for any {@link CameraPathClip}:
     * "Preview Clip" (jumps into the clip and previews its shot without changing active output track)
     * and "Free Look" (seamlessly hands camera control back to the player at the current viewpoint).
     */
    static void renderPathClipPreviewBar(CameraPathClip clip, TimelineTrack ownerTrack, String idSuffix) {
        if (clip == null) return;
        renderTrackContextBadge(ownerTrack);
        com.director.ui.theme.UITheme.spacingSmall();
        float spx = imgui.ImGui.getStyle().getItemSpacing().x;
        float halfW = Math.max(com.director.ui.theme.UITheme.scaled(60f),
                (imgui.ImGui.getContentRegionAvailX() - spx) * 0.5f);
        float btnH = com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT;

        TimelineModel model = findModel();
        boolean previewBlocked = VideoExportManager.getInstance().isExporting()
                || (model != null && (model.isPlaying() || model.isScrubbing()))
                || (ownerTrack != null && ownerTrack.isMuted());
        imgui.ImGui.beginDisabled(previewBlocked);
        if (imgui.ImGui.button(com.director.ui.theme.Icons.PREVIEW + " "
                + com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.preview_clip")
                + "##previewClip_" + idSuffix, halfW, btnH)) {
            TimelineCameraController controller = TimelineCameraController.getInstance();
            float previewTime = clip.getStartTime();
            if (model != null) {
                float cur = model.getCurrentTime();
                if (cur >= clip.getStartTime() && cur < clip.getEndTime()) {
                    previewTime = cur;
                } else {
                    model.setCurrentTime(previewTime);
                }
            }
            // Phase 2.9-B.3 (B.3.4): Temporary preview of an inactive track must NOT switch active output track.
            controller.previewTrackAt(ownerTrack, previewTime);
        }
        imgui.ImGui.endDisabled();
        if (imgui.ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
            imgui.ImGui.setTooltip(com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.preview_clip_tooltip"));
        }

        imgui.ImGui.sameLine();
        boolean isTimelineControlled = !com.director.timeline.playback.camera.CameraRuntime.getInstance().isPlayerOwner();
        imgui.ImGui.beginDisabled(!isTimelineControlled);
        if (imgui.ImGui.button(com.director.ui.theme.Icons.UNLOCK + " "
                + com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.release_to_free")
                + "##releaseClip_" + idSuffix, halfW, btnH)) {
            com.director.client.camera.CameraRenderOverride.releaseToPlayerOnUserInput();
        }
        imgui.ImGui.endDisabled();
        if (imgui.ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
            imgui.ImGui.setTooltip(com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.release_to_free_tooltip"));
        }
        com.director.ui.theme.UITheme.spacingSmall();
    }

    /**
     * Renders an equal-width 5-column focal length preset row ({@code 35° 50° 70° 90° 110°})
     * using standard {@code UITheme.Spacing.BUTTON_HEIGHT}. Returns the chosen FOV or {@code Float.NaN}.
     */
    static float renderFovPresetRow(String idPrefix) {
        float[] presets = {35f, 50f, 70f, 90f, 110f};
        float spx = imgui.ImGui.getStyle().getItemSpacing().x;
        float btnW = Math.max(com.director.ui.theme.UITheme.scaled(32f),
                (imgui.ImGui.getContentRegionAvailX() - spx * (presets.length - 1)) / presets.length);
        float btnH = com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT;
        float picked = Float.NaN;
        for (int i = 0; i < presets.length; i++) {
            if (i > 0) imgui.ImGui.sameLine();
            if (imgui.ImGui.button(String.format(java.util.Locale.ROOT, "%.0f°##%s_%d",
                    presets[i], idPrefix, i), btnW, btnH)) {
                picked = presets[i];
            }
        }
        return picked;
    }

    /**
     * Renders a unified FOV override card for any {@link CameraPathClip}
     * (Orbit / Dolly / Crane / Follow / Recorded / Custom).
     * Dragging updates {@link CameraPathClip#setFovOverride(Float)} immediately so the
     * 3D camera frustum wireframe and static camera preview respond in real time.
     * Right-clicking the FOV drag field resets it to 70.0°.
     */
    static FovEditResult renderPathClipFovCard(CameraPathClip clip, String cardId) {
        boolean editing = false;
        boolean committed = false;
        if (clip == null) {
            return new FovEditResult(false, false);
        }
        if (com.director.ui.properties.Card.begin(cardId,
                com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.fov_section"), true)) {
            boolean customEnabled = clip.hasFovOverride();
            var enabledBox = new imgui.type.ImBoolean(customEnabled);
            com.director.ui.properties.PropertyRow.label(
                    com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.fov_override"));
            if (imgui.ImGui.checkbox("##clip_fov_en_" + cardId, enabledBox)) {
                if (enabledBox.get()) {
                    float initial = 70.0f;
                    var cur = TimelineCameraController.getInstance().getCurrentSample();
                    if (cur != null && cur != com.director.timeline.playback.camera.CameraSample.EMPTY
                            && Float.isFinite(cur.fov())) {
                        initial = Math.clamp(cur.fov(), 5.0f, 170.0f);
                    }
                    clip.setFovOverride(initial);
                } else {
                    clip.setFovOverride(null);
                }
                editing = true;
                committed = true;
            }

            if (clip.hasFovOverride()) {
                float[] fovVal = {clip.getFovOverride()};
                com.director.ui.properties.PropertyRow.field("FOV");
                if (imgui.ImGui.dragFloat("##clip_fov_val_" + cardId, fovVal, 0.25f, 5.0f, 170.0f,
                        "%.1f°", imgui.flag.ImGuiSliderFlags.AlwaysClamp)) {
                    clip.setFovOverride(fovVal[0]);
                    editing = true;
                }
                if (imgui.ImGui.isItemDeactivatedAfterEdit()) {
                    committed = true;
                }
                if (com.director.ui.properties.NumericFieldReset.apply(fovVal, 70.0f)) {
                    clip.setFovOverride(fovVal[0]);
                    editing = true;
                    committed = true;
                }
                com.director.ui.properties.NumericFieldReset.tip("70.0°");

                com.director.ui.theme.UITheme.spacingSmall();
                float pickedPreset = renderFovPresetRow("clip_fov_p_" + cardId);
                if (Float.isFinite(pickedPreset)) {
                    clip.setFovOverride(pickedPreset);
                    editing = true;
                    committed = true;
                }
            } else {
                imgui.ImGui.textDisabled(
                        com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.fov_inherit_hint"));
            }
        }
        com.director.ui.properties.Card.end();
        if (editing && !committed) {
            TimelineCameraController.getInstance().onKeyframePreviewMoved();
        }
        return new FovEditResult(editing, committed);
    }

    /**
     * Computes focus distance from the active game camera to the crosshair/raycast target.
     * Returns Float.NaN if unavailable.
     */
    static float pickFocusDistanceFromCrosshair(float minDistance, float maxDistance) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.gameRenderer == null || client.gameRenderer.getCamera() == null) {
            return Float.NaN;
        }
        Vec3d camPos = client.gameRenderer.getCamera().getPos();
        HitResult hit = null;
        try {
            hit = com.director.client.input.DirectorInputSystem.getCurrentRay();
        } catch (Exception ignored) {
        }
        if ((hit == null || hit.getType() == HitResult.Type.MISS) && client.crosshairTarget != null) {
            hit = client.crosshairTarget;
        }
        if (hit == null || hit.getType() == HitResult.Type.MISS || hit.getPos() == null) {
            return Float.NaN;
        }
        double dist = camPos.distanceTo(hit.getPos());
        if (!Double.isFinite(dist)) {
            return Float.NaN;
        }
        return Math.clamp((float) dist, minDistance, maxDistance);
    }

    /**
     * Captures and restores mutable fields of any {@link CameraPathClip} for Undo/Redo.
     */
    static final class PathClipSnapshot {
        private final String name;
        private final boolean enabled;
        private final float startTime;
        private final float endTime;
        private final UUID lookAtActorId;
        private final UUID lookAtGroupId;
        private final boolean followActorMovement;
        private final Float fovOverride;

        // Custom
        private Map<UUID, Float> customKeyframeTimes;

        // Orbit
        private Vec3d orbitCenter;
        private Vec3d orbitLookAt;
        private float orbitRadius;
        private OrbitPathClip.RadiusMode orbitRadiusMode;
        private OrbitPathClip.HeightMode orbitHeightMode;
        private float orbitHeight;
        private Float orbitCachedHeight;
        private OrbitPathClip.StartAngleMode orbitStartAngleMode;
        private float orbitStartAngle;
        private float orbitEndAngle;
        private boolean orbitClockwise;
        private OrbitPathClip.Drive orbitDrive;
        private boolean orbitCenterOnActor;
        private Float orbitEndRadius;
        private float orbitHeightDelta;
        private float orbitTurns;
        private float orbitDegreesPerSecond;

        // Dolly
        private float dollyDistance;
        private DollyPathClip.DirectionMode dollyDirectionMode;
        private Vec3d dollyFixedDirection;
        private boolean dollyAlignStart;
        private Vec3d dollyStartPosition;
        private Vec3d dollyDirection;

        // Crane
        private float craneHeightDelta;
        private boolean craneAlignStart;
        private Vec3d craneStartPosition;

        // Follow
        private FollowPathClip.Anchor followAnchor;
        private FollowPathClip.Anchor followAim;
        private String followPositionBone;
        private String followAimBone;
        private UUID followAimActorId;
        private float followSmoothing;
        private FollowPathClip.Easing followEasing;
        private boolean followLocal;
        private Vec3d followOffset;
        private Vec3d followFallback;
        private UUID followEntityId;
        private NavigableMap<Float, Vec3d> followKeys;

        // Recorded
        private float recordedIn;
        private float recordedOut;
        private float recordedSmoothing;
        private boolean recordedReverse;
        private boolean recordedDynamicFov;

        private PathClipSnapshot(CameraPathClip clip) {
            this.name = clip.getName();
            this.enabled = clip.isEnabled();
            this.startTime = clip.getStartTime();
            this.endTime = clip.getEndTime();
            this.lookAtActorId = clip.getLookAtActorId();
            this.lookAtGroupId = clip.getLookAtGroupId();
            this.followActorMovement = clip.isFollowActorMovement();
            this.fovOverride = clip.getFovOverride();

            if (clip instanceof CustomPathClip custom) {
                this.customKeyframeTimes = new HashMap<>();
                for (CameraKeyframe kf : custom.getKeyframes()) {
                    if (kf != null && kf.getId() != null) {
                        this.customKeyframeTimes.put(kf.getId(), kf.getTime());
                    }
                }
            } else if (clip instanceof OrbitPathClip o) {
                this.orbitCenter = o.getCenter();
                this.orbitLookAt = o.getLookAt();
                this.orbitRadius = o.getRadius();
                this.orbitRadiusMode = o.getRadiusMode();
                this.orbitHeightMode = o.getHeightMode();
                this.orbitHeight = o.getHeight();
                this.orbitCachedHeight = o.getCachedHeight();
                this.orbitStartAngleMode = o.getStartAngleMode();
                this.orbitStartAngle = o.getStartAngle();
                this.orbitEndAngle = o.getEndAngle();
                this.orbitClockwise = o.isClockwise();
                this.orbitDrive = o.drive;
                this.orbitCenterOnActor = o.centerOnActor;
                this.orbitEndRadius = o.endRadius;
                this.orbitHeightDelta = o.heightDelta;
                this.orbitTurns = o.turns;
                this.orbitDegreesPerSecond = o.degreesPerSecond;
            } else if (clip instanceof DollyPathClip d) {
                this.dollyDistance = d.getDistance();
                this.dollyDirectionMode = d.getDirectionMode();
                this.dollyFixedDirection = d.getFixedDirection();
                this.dollyAlignStart = d.isAlignStartToCurrentPosition();
                this.dollyStartPosition = d.getStartPosition();
                this.dollyDirection = d.getDollyDirection();
            } else if (clip instanceof CranePathClip c) {
                this.craneHeightDelta = c.getHeightDelta();
                this.craneAlignStart = c.isAlignStartToCurrentPosition();
                this.craneStartPosition = c.getStartPosition();
            } else if (clip instanceof FollowPathClip f) {
                this.followAnchor = f.anchor;
                this.followAim = f.aim;
                this.followPositionBone = f.positionBone;
                this.followAimBone = f.aimBone;
                this.followAimActorId = f.aimActorId();
                this.followSmoothing = f.smoothing();
                this.followEasing = f.easing;
                this.followLocal = f.local;
                this.followOffset = f.offset;
                this.followFallback = f.fallback;
                this.followEntityId = f.entityId();
                this.followKeys = new TreeMap<>(f.keys());
            } else if (clip instanceof RecordedPathClip r) {
                this.recordedIn = r.inPoint();
                this.recordedOut = r.outPoint();
                this.recordedSmoothing = r.smoothing();
                this.recordedReverse = r.reverse;
                this.recordedDynamicFov = r.dynamicFov;
            }
        }

        static PathClipSnapshot capture(CameraPathClip clip) {
            return new PathClipSnapshot(clip);
        }

        void restoreTo(CameraPathClip clip) {
            clip.setName(name);
            clip.setEnabled(enabled);
            clip.setStartTime(startTime);
            clip.setEndTime(endTime);
            clip.setLookAtActorId(lookAtActorId);
            if (lookAtGroupId != null) clip.setLookAtGroupId(lookAtGroupId);
            else if (lookAtActorId == null) clip.setLookAtGroupId(null);
            clip.setFollowActorMovement(followActorMovement);
            clip.setFovOverride(fovOverride);

            if (clip instanceof CustomPathClip custom && customKeyframeTimes != null) {
                for (CameraKeyframe kf : custom.getKeyframes()) {
                    if (kf != null && kf.getId() != null && customKeyframeTimes.containsKey(kf.getId())) {
                        kf.setTime(customKeyframeTimes.get(kf.getId()));
                    }
                }
                custom.onKeyframeChanged();
            } else if (clip instanceof OrbitPathClip o) {
                o.setCenter(orbitCenter);
                o.setLookAt(orbitLookAt);
                o.setRadiusMode(orbitRadiusMode);
                o.setRadius(orbitRadius);
                o.setHeightMode(orbitHeightMode);
                o.setHeight(orbitHeight);
                o.setCachedHeight(orbitCachedHeight);
                o.setStartAngleMode(orbitStartAngleMode);
                o.setStartAngle(orbitStartAngle);
                o.setEndAngle(orbitEndAngle);
                o.setClockwise(orbitClockwise);
                o.drive = orbitDrive;
                o.centerOnActor = orbitCenterOnActor;
                o.endRadius = orbitEndRadius;
                o.heightDelta = orbitHeightDelta;
                o.turns = orbitTurns;
                o.degreesPerSecond = orbitDegreesPerSecond;
            } else if (clip instanceof DollyPathClip d) {
                d.setDistance(dollyDistance);
                d.setDirectionMode(dollyDirectionMode);
                d.setFixedDirection(dollyFixedDirection);
                d.setStartPosition(dollyStartPosition);
                d.setDollyDirection(dollyDirection);
                d.setAlignStartToCurrentPosition(dollyAlignStart);
            } else if (clip instanceof CranePathClip c) {
                c.setHeightDelta(craneHeightDelta);
                c.setStartPosition(craneStartPosition);
                c.setAlignStartToCurrentPosition(craneAlignStart);
            } else if (clip instanceof FollowPathClip f) {
                f.anchor = followAnchor;
                f.aim = followAim;
                f.positionBone = followPositionBone;
                f.aimBone = followAimBone;
                f.setAimActorId(followAimActorId);
                f.setSmoothing(followSmoothing);
                f.easing = followEasing;
                f.local = followLocal;
                f.offset = followOffset;
                f.fallback = followFallback;
                f.bindEntity(followEntityId);
                for (Float key : java.util.List.copyOf(f.keys().keySet())) {
                    f.remove(key);
                }
                if (followKeys != null) {
                    followKeys.forEach(f::put);
                }
            } else if (clip instanceof RecordedPathClip r) {
                r.trim(recordedIn, recordedOut);
                r.smooth(recordedSmoothing);
                r.reverse = recordedReverse;
                r.dynamicFov = recordedDynamicFov;
            }
            refreshCameraAfterEdit();
        }
    }
}
