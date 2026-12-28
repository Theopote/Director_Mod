package com.director.ui.properties.adapters;

import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.CameraPathType;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.RecordedPathClip;
import net.minecraft.util.math.Vec3d;

import java.util.UUID;

/**
 * Phase 2.9-C.5 (C5-06): 轻量安全的摄像机片段属性复制/粘贴剪贴板。
 * <ul>
 *   <li>通用镜头属性（FOV 覆盖、观察演员/组绑定、运动缓动、水平地平线）支持跨任意摄像机片段复用；</li>
 *   <li>类型专属属性（Custom 朝向/速度/固定目标，Recorded 平滑/倒放/动态 FOV）仅在同类型之间安全粘贴，不做脆弱的跨类型猜测；</li>
 *   <li>不共享任何可变引用，不持久化为全局资产库。</li>
 * </ul>
 */
public final class CameraClipPropertyClipboard {

    private record Entry(
            CameraPathType sourceType,
            Float fovOverride,
            UUID lookAtActorId,
            UUID lookAtGroupId,
            boolean followActorMovement,
            CameraKeyframe.TimeEasing motionEasing,
            boolean keepLevelHorizon,
            // Custom-only
            CustomPathClip.SpeedMode customSpeedMode,
            CustomPathClip.OrientationMode customOrientationMode,
            CustomPathClip.HorizonMode customHorizonMode,
            float customLookAhead,
            Vec3d customLookAtPosition,
            float customLookAtHeightOffset,
            // Recorded-only
            float recordedSmoothing,
            boolean recordedReverse,
            boolean recordedDynamicFov
    ) {}

    private static volatile Entry current;

    private CameraClipPropertyClipboard() {}

    public static boolean hasData() {
        return current != null;
    }

    public static void clear() {
        current = null;
    }

    public static void copyFrom(CameraPathClip source) {
        if (source == null) return;
        CustomPathClip.SpeedMode cSpeed = null;
        CustomPathClip.OrientationMode cOrient = null;
        CustomPathClip.HorizonMode cHorizon = null;
        float cLookAhead = 0f;
        Vec3d cLookPos = null;
        float cHeightOff = 0f;
        if (source instanceof CustomPathClip custom) {
            cSpeed = custom.getSpeedMode();
            cOrient = custom.getOrientationMode();
            cHorizon = custom.getHorizonMode();
            cLookAhead = custom.getPathLookAheadSeconds();
            Vec3d p = custom.getLookAtPosition();
            cLookPos = p != null ? new Vec3d(p.x, p.y, p.z) : null;
            cHeightOff = custom.getLookAtTargetHeightOffset();
        }
        float rSmooth = 0f;
        boolean rReverse = false;
        boolean rDynFov = true;
        if (source instanceof RecordedPathClip rec) {
            rSmooth = rec.smoothing();
            rReverse = rec.reverse;
            rDynFov = rec.dynamicFov;
        }
        current = new Entry(
                source.getPathType(),
                source.getFovOverride(),
                source.getLookAtActorId(),
                source.getLookAtGroupId(),
                source.isFollowActorMovement(),
                source.getMotionEasing(),
                source.isKeepLevelHorizon(),
                cSpeed, cOrient, cHorizon, cLookAhead, cLookPos, cHeightOff,
                rSmooth, rReverse, rDynFov
        );
    }

    public static Runnable captureSnapshot(CameraPathClip clip) {
        return CameraInspectorSupport.capturePathClipSnapshot(clip);
    }

    /**
     * 将剪贴板属性粘贴至目标片段；若目标内容无实质变化返回 {@code false}（不产生冗余 Undo/Dirty）。
     */
    public static boolean pasteTo(CameraPathClip target) {
        Entry e = current;
        if (e == null || target == null) return false;

        boolean changed = false;

        if (!java.util.Objects.equals(target.getFovOverride(), e.fovOverride)) {
            target.setFovOverride(e.fovOverride);
            changed = true;
        }
        if (!java.util.Objects.equals(target.getLookAtActorId(), e.lookAtActorId)) {
            target.setLookAtActorId(e.lookAtActorId);
            changed = true;
        }
        UUID desiredGroupId = e.lookAtGroupId != null ? e.lookAtGroupId : (e.lookAtActorId == null ? null : target.getLookAtGroupId());
        if (!java.util.Objects.equals(target.getLookAtGroupId(), desiredGroupId)) {
            target.setLookAtGroupId(desiredGroupId);
            changed = true;
        }
        if (target.isFollowActorMovement() != e.followActorMovement) {
            target.setFollowActorMovement(e.followActorMovement);
            changed = true;
        }
        if (target.getMotionEasing() != e.motionEasing && e.motionEasing != null) {
            target.setMotionEasing(e.motionEasing);
            changed = true;
        }
        if (target.isKeepLevelHorizon() != e.keepLevelHorizon) {
            target.setKeepLevelHorizon(e.keepLevelHorizon);
            changed = true;
        }

        if (target instanceof CustomPathClip custom && e.sourceType == CameraPathType.CUSTOM) {
            if (e.customSpeedMode != null && custom.getSpeedMode() != e.customSpeedMode) {
                custom.setSpeedMode(e.customSpeedMode);
                changed = true;
            }
            if (e.customOrientationMode != null && custom.getOrientationMode() != e.customOrientationMode) {
                custom.setOrientationMode(e.customOrientationMode);
                changed = true;
            }
            if (e.customHorizonMode != null && custom.getHorizonMode() != e.customHorizonMode) {
                custom.setHorizonMode(e.customHorizonMode);
                changed = true;
            }
            if (Float.compare(custom.getPathLookAheadSeconds(), e.customLookAhead) != 0) {
                custom.setPathLookAheadSeconds(e.customLookAhead);
                changed = true;
            }
            if (!java.util.Objects.equals(custom.getLookAtPosition(), e.customLookAtPosition)) {
                custom.setLookAtPosition(e.customLookAtPosition != null
                        ? new Vec3d(e.customLookAtPosition.x, e.customLookAtPosition.y, e.customLookAtPosition.z)
                        : null);
                changed = true;
            }
            if (Float.compare(custom.getLookAtTargetHeightOffset(), e.customLookAtHeightOffset) != 0) {
                custom.setLookAtTargetHeightOffset(e.customLookAtHeightOffset);
                changed = true;
            }
        } else if (target instanceof RecordedPathClip rec && e.sourceType == CameraPathType.RECORDED) {
            if (Float.compare(rec.smoothing(), e.recordedSmoothing) != 0) {
                rec.smooth(e.recordedSmoothing);
                changed = true;
            }
            if (rec.reverse != e.recordedReverse) {
                rec.reverse = e.recordedReverse;
                changed = true;
            }
            if (rec.dynamicFov != e.recordedDynamicFov) {
                rec.dynamicFov = e.recordedDynamicFov;
                changed = true;
            }
        }

        return changed;
    }
}
