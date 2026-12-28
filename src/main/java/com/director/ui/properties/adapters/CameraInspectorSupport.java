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
            return "摄像机轨道已锁定，当前不可编辑";
        }
        if (VideoExportManager.getInstance().isExporting()) {
            return "视频导出进行中，当前不可编辑";
        }
        TimelineModel model = findModel();
        if (model != null && model.isPlaying()) {
            return "时间线正在播放，暂停后可编辑";
        }
        if (model != null && model.isScrubbing()) {
            return "正在拖动时间线播放头";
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
