package com.director.ui.properties.adapters;

import com.director.i18n.CameraPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.Card;

import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.ui.tools.ToolRegistry;
import com.director.ui.tools.impl.CameraPathEditTool;
import imgui.ImGui;
import imgui.type.ImBoolean;
import imgui.type.ImFloat;
import imgui.type.ImInt;
import org.joml.Vector3f;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * CameraKeyframePropertyAdapter v3.0
 * ---------------------------------
 * 
 * <p>全面重构版本，具备以下特点：
 * <ul>
 *   <li>✅ 模块化设计：每一部分 UI 为独立方法，易维护易扩展</li>
 *   <li>✅ 性能优化：鼠标松开才触发 PathManager 重建，拖动时不再疯狂重建</li>
 *   <li>✅ HandleMode 逻辑增强：AUTO 隐藏手柄，ALIGNED 自动对齐</li>
 *   <li>✅ 专业 UI 结构：曲线插值独立分区，符合 Blender/UE Sequencer 设计</li>
 *   <li>✅ 通用 UI Helper：提取常用组件方法，代码复用性高</li>
 * </ul>
 * 
 * <p>相比 v2.0 的主要改进：
 * <ul>
 *   <li>代码从 600+ 行巨型方法拆分为 150 行模块化方法</li>
 *   <li>拖动属性时不再每帧重建路径，只在鼠标松开时刷新</li>
 *   <li>控制柄模式（AUTO/FREE/ALIGNED）逻辑完善，有实际的联动效果</li>
 *   <li>UI 分区更专业，位置曲线和旋转曲线分开显示</li>
 * </ul>
 * 
 * @author Director Team
 * @version 3.0
 */
public final class CameraKeyframePropertyAdapter implements IPropertyAdapter<CameraKeyframe> {

    // 复用的临时对象，减少 GC 压力
    private final ImFloat f1 = new ImFloat();
    private final ImFloat f2 = new ImFloat();
    private final ImInt i1 = new ImInt();
    private final ImBoolean dofEnabled = new ImBoolean();
    private CameraKeyframe undoTarget;
    private CameraKeyframe undoBeforeSnapshot;

    private void revertPendingDragIfNeeded() {
        if (undoTarget != null && undoBeforeSnapshot != null) {
            undoTarget.copyFrom(undoBeforeSnapshot);
        }
        undoBeforeSnapshot = null;
    }

    @Override
    public boolean renderProperties(CameraKeyframe kf) {
        if (kf == null) {
            revertPendingDragIfNeeded();
            undoTarget = null;
            UITheme.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.NO_SELECTION),
                    UITheme.DarkTheme.TEXT_DISABLED);
            return false;
        }

        if (undoTarget != kf) {
            revertPendingDragIfNeeded();
            undoTarget = kf;
        }
        TimelineTrack ownerTrack = CameraInspectorSupport.findOwnerTrack(kf);
        if (ownerTrack == null) {
            revertPendingDragIfNeeded();
            undoTarget = null;
            UITheme.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.NO_SELECTION),
                    UITheme.DarkTheme.TEXT_DISABLED);
            return false;
        }
        boolean disabled = CameraInspectorSupport.isEditingDisabled(ownerTrack);
        if (disabled) {
            revertPendingDragIfNeeded();
        }
        CameraKeyframe frameBefore = kf.copy();

        AtomicBoolean changed = new AtomicBoolean(false);
        // ⭐ 实时编辑标志：dragFloat/dragFloat3 返回 true 时设为 true（包含拖拽中的值变化）
        AtomicBoolean editing = new AtomicBoolean(false);

        // 标题
        UITheme.title(Icons.CLIPBOARD + " "
                + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.TITLE));
        CameraInspectorSupport.renderTrackContextBadge(ownerTrack);
        CameraInspectorSupport.renderDisabledReason(ownerTrack);

        ImGui.beginDisabled(disabled);
        try {
            // 渲染各个 UI 区域
            basicInfoSection(kf, ownerTrack, changed, editing);
            interpolationSection(kf, changed, editing);
            transformSection(kf, changed, editing);
            bezierHandleSection(kf, ownerTrack, changed, editing);
            projectionSection(kf, changed, editing);
            depthOfFieldSection(kf, changed, editing);
        } finally {
            ImGui.endDisabled();
        }

        if (editing.get() && undoBeforeSnapshot == null) {
            undoBeforeSnapshot = frameBefore;
        }

        // ---------------------------------------------------------------------------------
        // 性能优化：只有在鼠标松开时才刷新 PathManager 并记录撤销命令
        // ---------------------------------------------------------------------------------
        if (changed.get()) {
            CameraKeyframe before = undoBeforeSnapshot != null ? undoBeforeSnapshot : frameBefore;
            CameraKeyframe after = kf.copy();
            undoBeforeSnapshot = null;
            CameraInspectorSupport.recordStateChange("Edit camera keyframe",
                    () -> { kf.copyFrom(before); CameraInspectorSupport.refreshCameraAfterEdit(); },
                    () -> { kf.copyFrom(after); CameraInspectorSupport.refreshCameraAfterEdit(); });
            TimelineCameraController.getInstance().onKeyframeChanged();
        }

        // 修改时预览当前参数；仅显示属性时不重新夺取玩家控制权。
        if (editing.get()) {
            TimelineCameraController.getInstance().onKeyframePreviewMoved();
            if (!CameraPathEditTool.ID.equals(ToolRegistry.get().getActiveNonSelectionToolId()))
                TimelineCameraController.getInstance().previewKeyframeDirect(kf);
        }

        return changed.get();
    }

    // ============================================================================
    // ① 基础信息（时间、关键帧类型）
    // ============================================================================
    private void basicInfoSection(CameraKeyframe kf, TimelineTrack ownerTrack, AtomicBoolean changed, AtomicBoolean editing) {
        if (!Card.begin("camera.keyframe.section_basic", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.SECTION_BASIC))) { Card.end(); return; }
        try {

            var model = CameraInspectorSupport.findModel();
            float maxTime = model != null && model.getDuration() > 0f ? model.getDuration() : 10000f;

            // ----- 时间 -----
            f1.set(kf.getTime());
            if (dragFloat(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.TIME),
                    f1, 0.02f, 0f, maxTime, "%.2f")) {
                float clampedTime = clampTimeToOwnerClip(kf, ownerTrack, Math.clamp(f1.get(), 0f, maxTime));
                if (Math.abs(clampedTime - f1.get()) > 0.0001f) {
                    f1.set(clampedTime);
                }
                kf.setTime(clampedTime);
                editing.set(true);
            }
            if (ImGui.isItemDeactivatedAfterEdit()) changed.set(true);
            tooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.TIME_TOOLTIP));

            ImGui.spacing();

            // ----- 关键帧类型 -----
            String[] keyTypeLabels = CameraPropertyAdapterI18n.keyframeTypeLabels();
            i1.set(kf.getKeyType().ordinal());
            if (enumCombo(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.KEY_TYPE),
                    i1, keyTypeLabels)) {
                kf.setKeyType(CameraKeyframe.KeyType.values()[i1.get()]);
                changed.set(true);
                editing.set(true);
            }
            tooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.KEY_TYPE_TOOLTIP));

        } finally {
            Card.end();
        }
    }

    private float clampTimeToOwnerClip(CameraKeyframe keyframe, TimelineTrack ownerTrack, float time) {
        if (ownerTrack != null) {
            CustomPathClip ownerClip = ownerTrack.findCustomPathClipForKeyframe(keyframe);
            if (ownerClip != null) {
                return Math.max(ownerClip.getStartTime(), Math.min(ownerClip.getEndTime(), time));
            }
        }
        return time;
    }

    // ============================================================================
    // ② 曲线插值（位置 + 旋转）
    // ============================================================================
    private void interpolationSection(CameraKeyframe kf, AtomicBoolean changed, AtomicBoolean editing) {
        if (!Card.begin("camera.keyframe.section_interpolation", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.SECTION_INTERPOLATION))) { Card.end(); return; }
        try {


            // --- Segment Path Type（位置曲线） ---
            String[] segLabels = CameraPropertyAdapterI18n.segmentPathTypeLabels();
            i1.set(kf.getSegmentPathType().ordinal());
            if (enumCombo(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.POSITION_CURVE),
                    i1, segLabels)) {
                kf.setSegmentPathType(CameraKeyframe.SegmentPathType.values()[i1.get()]);
                changed.set(true);
                editing.set(true);
            }
            tooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.POSITION_CURVE_TOOLTIP));

            ImGui.spacing();

            // --- RotationInterpolation（旋转曲线） ---
            String[] rLabels = CameraPropertyAdapterI18n.rotationInterpolationLabels();
            i1.set(kf.getRotationInterpolation().ordinal());
            if (enumCombo(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.ROTATION_CURVE),
                    i1, rLabels)) {
                kf.setRotationInterpolation(CameraKeyframe.RotationInterpolation.values()[i1.get()]);
                changed.set(true);
                editing.set(true);
            }
            tooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.ROTATION_CURVE_TOOLTIP));

            ImGui.spacing();

            // --- TimeEasing（独立时间缓动，不改变空间路径几何） ---
            String[] easingLabels = {
                    CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.time_easing.linear"),
                    CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.time_easing.ease_in"),
                    CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.time_easing.ease_out"),
                    CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.time_easing.ease_in_out")
            };
            i1.set(kf.getTimeEasing().ordinal());
            if (enumCombo(CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.time_easing"),
                    i1, easingLabels)) {
                kf.setTimeEasing(CameraKeyframe.TimeEasing.values()[i1.get()]);
                changed.set(true);
                editing.set(true);
            }
            tooltip(CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.time_easing_tooltip"));

        } finally {
            Card.end();
        }
    }

    // ============================================================================
    // ③ 位置（Position）与旋转（Rotation）
    // ============================================================================
    private void transformSection(CameraKeyframe kf, AtomicBoolean changed, AtomicBoolean editing) {
        if (!Card.begin("camera.keyframe.section_transform", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.SECTION_TRANSFORM))) { Card.end(); return; }
        try {


            // ---- Capture & Preview 快捷操作栏 ----
            if (ImGui.button(Icons.CAMERA + " "
                    + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.CAPTURE_FROM_VIEW),
                    -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                boolean ok = com.director.ui.camera.path.CameraCaptureFeedback.capture(kf);
                if (ok) {
                    changed.set(true);
                    editing.set(true);
                }
            }
            tooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.CAPTURE_TOOLTIP));

            float spx = ImGui.getStyle().getItemSpacing().x;
            float halfW = Math.max(UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
            if (ImGui.button(Icons.PREVIEW + " "
                    + CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.preview_shot") + "##kfPreviewShot",
                    halfW, UITheme.Spacing.BUTTON_HEIGHT)) {
                TimelineCameraController.getInstance().previewKeyframeDirect(kf);
            }
            tooltip(CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.preview_shot_tooltip"));
            ImGui.sameLine();
            boolean isTimelineControlled = !com.director.timeline.playback.camera.CameraRuntime.getInstance().isPlayerOwner();
            ImGui.beginDisabled(!isTimelineControlled);
            if (ImGui.button(Icons.UNLOCK + " "
                    + CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.release_to_free") + "##kfReleaseFree",
                    halfW, UITheme.Spacing.BUTTON_HEIGHT)) {
                com.director.client.camera.CameraRenderOverride.releaseToPlayerOnUserInput();
            }
            ImGui.endDisabled();
            if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.release_to_free_tooltip"));
            }

            ImGui.spacing();

            // ----- Position -----
            if (vector3(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.POSITION),
                    kf.getPosition(), kf::setPosition, 0.05f,
                    CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.POSITION_TOOLTIP), editing)) {
                changed.set(true);
            }

            ImGui.spacing();

            // ----- Rotation (Pitch clamped to [-90, 90], Yaw, Roll + Reset Roll) -----
            float[] rotArr = {kf.getRotation().x, kf.getRotation().y, kf.getRotation().z};
            PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.ROTATION));
            if (ImGui.dragFloat3("##" + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.ROTATION), rotArr, 0.1f)) {
                kf.setRotation(new Vector3f(Math.clamp(rotArr[0], -90f, 90f), rotArr[1], rotArr[2]));
                editing.set(true);
            }
            if (ImGui.isItemDeactivatedAfterEdit()) changed.set(true);
            if (com.director.ui.properties.NumericFieldReset.applyAll(rotArr, 0f)) {
                kf.setRotation(new Vector3f(0f, 0f, 0f));
                editing.set(true);
                changed.set(true);
            }
            com.director.ui.properties.NumericFieldReset.hover(
                    CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.ROTATION_TOOLTIP), "0, 0, 0");
            if (Math.abs(kf.getRotation().z) > 0.01f) {
                UITheme.spacingSmall();
                if (ImGui.button(CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.reset_roll") + "##reset_cam_roll",
                        -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                    Vector3f r = kf.getRotation();
                    kf.setRotation(new Vector3f(r.x, r.y, 0f));
                    editing.set(true);
                    changed.set(true);
                }
            }

        } finally {
            Card.end();
        }
    }

    // ============================================================================
    // ④ 控制柄（Bezier Handles）
    // ============================================================================
    private void bezierHandleSection(CameraKeyframe kf, TimelineTrack ownerTrack, AtomicBoolean changed, AtomicBoolean editing) {
        boolean inheritedBezier = kf.getSegmentPathType() == CameraKeyframe.SegmentPathType.DEFAULT
                && ownerTrack != null
                && ownerTrack.getCameraDefaultInterpolation() == CameraKeyframe.SegmentPathType.BEZIER;
        boolean show = kf.getSegmentPathType() == CameraKeyframe.SegmentPathType.BEZIER
                || kf.getKeyType() == CameraKeyframe.KeyType.MANUAL_BEZIER
                || inheritedBezier;
        
        if (!Card.beginIf(show, "camera.keyframe.section_bezier", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.SECTION_BEZIER))) { Card.end(); return; }
        try {


            // 手柄模式
            String[] modeLabels = CameraPropertyAdapterI18n.handleModeLabels();
            i1.set(kf.getHandleMode().ordinal());
            if (enumCombo(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.HANDLE_MODE),
                    i1, modeLabels)) {
                kf.setHandleMode(CameraKeyframe.HandleMode.values()[i1.get()]);
                changed.set(true);
                editing.set(true);
            }
            tooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.HANDLE_MODE_TOOLTIP));

            ImGui.spacing();

            // AUTO 模式：隐藏手柄编辑，提示用户
            boolean auto = kf.getHandleMode() == CameraKeyframe.HandleMode.AUTO;
            if (auto) {
                UITheme.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.HANDLE_AUTO_HINT),
                        UITheme.DarkTheme.TEXT_DISABLED);
                return;
            }

            // In handle (ALIGNED mode mirrors Out handle live during drag)
            boolean inChanged = vector3(
                    CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.HANDLE_IN),
                    kf.getBezierInHandle(),
                    v -> {
                        kf.setBezierInHandle(v);
                        if (kf.getHandleMode() == CameraKeyframe.HandleMode.ALIGNED && v.lengthSquared() > 0.0001f) {
                            kf.setBezierOutHandle(new Vector3f(v).negate());
                        }
                    },
                    0.05f,
                    CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.HANDLE_AUTO_GENERATED_HINT),
                    editing);
            if (inChanged) {
                changed.set(true);
            }

            ImGui.spacing();

            // Out handle (ALIGNED mode mirrors In handle live during drag)
            boolean outChanged = vector3(
                    CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.HANDLE_OUT),
                    kf.getBezierOutHandle(),
                    v -> {
                        kf.setBezierOutHandle(v);
                        if (kf.getHandleMode() == CameraKeyframe.HandleMode.ALIGNED && v.lengthSquared() > 0.0001f) {
                            kf.setBezierInHandle(new Vector3f(v).negate());
                        }
                    },
                    0.05f,
                    CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.HANDLE_AUTO_GENERATED_HINT),
                    editing);
            if (outChanged) {
                changed.set(true);
            }

            ImGui.spacing();
            ImGui.text(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.HANDLE_RELATIVE_HINT));
            ImGui.text(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.HANDLE_AUTO_GENERATED_HINT));

        } finally {
            Card.end();
        }
    }

    // ============================================================================
    // ⑤ 投影参数（FOV / near / far）
    // ============================================================================
    private void projectionSection(CameraKeyframe kf, AtomicBoolean changed, AtomicBoolean editing) {
        if (!Card.begin("camera.keyframe.section_projection", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.SECTION_PROJECTION))) { Card.end(); return; }
        try {


            // FOV (安全范围 5°..170° + 常用焦段预设 + 右键重置 70°)
            f1.set(kf.getFov());
            if (dragFloat(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.FOV),
                    f1, 0.1f, 5f, 170f, "%.1f°")) {
                kf.setFov(f1.get());
                editing.set(true);
            }
            if (ImGui.isItemDeactivatedAfterEdit()) changed.set(true);
            if (com.director.ui.properties.NumericFieldReset.apply(f1.getData(), 70.0f)) {
                kf.setFov(70.0f);
                editing.set(true);
                changed.set(true);
            }
            com.director.ui.properties.NumericFieldReset.hover(
                    CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.FOV_TOOLTIP), "70.0°");

            UITheme.spacingSmall();
            float pickedFov = CameraInspectorSupport.renderFovPresetRow("kf_fov");
            if (Float.isFinite(pickedFov)) {
                kf.setFov(pickedFov);
                editing.set(true);
                changed.set(true);
            }

            ImGui.spacing();

            // near plane (自动推挤 far >= near + 0.1 + 右键重置 0.100)
            f1.set(kf.getNearPlane());
            if (dragFloat(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.NEAR),
                    f1, 0.01f, 0.05f, 10f, "%.3f")) {
                float near = Math.clamp(f1.get(), 0.05f, 10f);
                kf.setNearPlane(near);
                if (kf.getFarPlane() < near + 0.1f) {
                    kf.setFarPlane(near + 0.1f);
                }
                editing.set(true);
            }
            if (ImGui.isItemDeactivatedAfterEdit()) changed.set(true);
            if (com.director.ui.properties.NumericFieldReset.apply(f1.getData(), 0.1f)) {
                kf.setNearPlane(0.1f);
                if (kf.getFarPlane() < 0.2f) kf.setFarPlane(0.2f);
                editing.set(true);
                changed.set(true);
            }
            com.director.ui.properties.NumericFieldReset.hover(
                    CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.NEAR_TOOLTIP), "0.100");

            ImGui.spacing();

            // far plane (自动保证 far >= near + 0.1 + 右键重置 1000.0)
            float minFar = Math.max(1f, kf.getNearPlane() + 0.1f);
            f2.set(kf.getFarPlane());
            if (dragFloat(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.FAR),
                    f2, 1.0f, minFar, 10000f, "%.1f")) {
                float far = Math.clamp(f2.get(), minFar, 10000f);
                kf.setFarPlane(far);
                editing.set(true);
            }
            if (ImGui.isItemDeactivatedAfterEdit()) changed.set(true);
            if (com.director.ui.properties.NumericFieldReset.apply(f2.getData(), 1000.0f)) {
                kf.setFarPlane(Math.max(minFar, 1000.0f));
                editing.set(true);
                changed.set(true);
            }
            com.director.ui.properties.NumericFieldReset.hover(
                    CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.FAR_TOOLTIP), "1000.0");

        } finally {
            Card.end();
        }
    }

    // ============================================================================
    // ⑥ 景深（DOF）
    // ============================================================================
    private void depthOfFieldSection(CameraKeyframe kf, AtomicBoolean changed, AtomicBoolean editing) {
        if (!Card.begin("camera.keyframe.section_dof", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.SECTION_DOF), false)) { Card.end(); return; }
        try {


            // 复用 ImBoolean 对象
            dofEnabled.set(kf.isDepthOfFieldEnabled());
            PropertyRow.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.DOF_ENABLED));
            if (ImGui.checkbox("##dof_enabled",
                    dofEnabled)) {
                kf.setDepthOfFieldEnabled(dofEnabled.get());
                editing.set(true);
                changed.set(true);
            }
            tooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.DOF_TOOLTIP));

            if (!dofEnabled.get()) {
                return;
            }

            if (com.director.client.camera.CameraDepthOfField.isBlockedByIrisShader()) {
                var reason = com.director.client.camera.CameraDepthOfField.lastFallbackReason();
                String detail = reason != null && reason != com.director.client.camera.IrisDepthOfFieldCompat.FallbackReason.NONE
                        ? CameraPropertyAdapterI18n.tr(reason.translationKey())
                        : CameraPropertyAdapterI18n.tr("gui.director.camera.dof.fallback.iris_bridge_unavailable");
                com.director.ui.feedback.InlineNotice.draw(
                        com.director.ui.feedback.InlineNotice.Level.WARNING,
                        com.director.i18n.DirectorI18n.translate("gui.director.camera.dof.iris_fallback_notice", detail));
            } else if (com.director.client.camera.CameraDepthOfField.isIrisCompatActive()) {
                com.director.ui.feedback.InlineNotice.draw(
                        com.director.ui.feedback.InlineNotice.Level.INFO,
                        CameraPropertyAdapterI18n.tr("gui.director.camera.dof.iris_compat_notice"));
            }

            // 焦距（对数拖动，兼顾近景与远景，并提供准星测距按钮 + 右键重置 10.00）
            float minFocus = Math.max(0.1f, kf.getNearPlane());
            float maxFocus = Math.max(minFocus + 1f, Math.min(2000f, kf.getFarPlane()));
            f1.set(Math.clamp(kf.getFocusDistance(), minFocus, maxFocus));
            if (dragFloatLog(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.FOCUS),
                    f1, 0.05f, minFocus, maxFocus, "%.2f")) {
                kf.setFocusDistance(f1.get());
                editing.set(true);
            }
            if (ImGui.isItemDeactivatedAfterEdit()) changed.set(true);
            float defaultFocus = Math.clamp(10.0f, minFocus, maxFocus);
            if (com.director.ui.properties.NumericFieldReset.apply(f1.getData(), defaultFocus)) {
                kf.setFocusDistance(defaultFocus);
                editing.set(true);
                changed.set(true);
            }
            com.director.ui.properties.NumericFieldReset.hover(
                    CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.FOCUS_TOOLTIP), "10.00");

            UITheme.spacingSmall();
            if (ImGui.button(Icons.CROSSHAIR + " "
                    + CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.pick_focus_distance")
                    + "##pick_kf_focus", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                float picked = CameraInspectorSupport.pickFocusDistanceFromCrosshair(minFocus, maxFocus);
                if (Float.isFinite(picked)) {
                    kf.setFocusDistance(picked);
                    editing.set(true);
                    changed.set(true);
                }
            }

            ImGui.spacing();

            // 光圈（统一 f-stop 区间 [1.4, 22.0]，右键重置 f/2.8）
            f1.set(Math.clamp(kf.getAperture(), 1.4f, 22.0f));
            if (dragFloat(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.APERTURE),
                    f1, 0.1f, 1.4f, 22.0f, "f/%.1f")) {
                kf.setAperture(f1.get());
                editing.set(true);
            }
            if (ImGui.isItemDeactivatedAfterEdit()) changed.set(true);
            if (com.director.ui.properties.NumericFieldReset.apply(f1.getData(), 2.8f)) {
                kf.setAperture(2.8f);
                editing.set(true);
                changed.set(true);
            }
            com.director.ui.properties.NumericFieldReset.hover(
                    CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Keyframe.APERTURE_TOOLTIP), "f/2.8");


        } finally {
            Card.end();
        }
    }

    // ============================================================================
    // ✦ 通用 UI Helper（最核心）
    // ============================================================================

    /**
     * 拖拽 Float 控件，返回是否发生了改变
     * <p>
     * 注意：调用此方法前，应该先调用 value.set() 从 keyframe 同步值。
     * ImGui 会智能处理：如果控件正在被拖动，它会忽略新值并保持拖动状态；
     * 如果控件未激活，它会使用我们传入的新值更新显示。
     */
    private boolean dragFloat(String label, ImFloat value, float speed, float min, float max, String fmt) {
        PropertyRow.field(label);
        return ImGui.dragFloat("##" + label, value.getData(), speed, min, max, fmt,
                imgui.flag.ImGuiSliderFlags.AlwaysClamp);
    }

    private boolean dragFloatLog(String label, ImFloat value, float speed, float min, float max, String fmt) {
        PropertyRow.field(label);
        return ImGui.dragFloat("##" + label, value.getData(), speed, min, max, fmt,
                imgui.flag.ImGuiSliderFlags.AlwaysClamp | imgui.flag.ImGuiSliderFlags.Logarithmic);
    }

    /**
     * 枚举下拉框，只在鼠标松开时才返回 true
     */
    private boolean enumCombo(String label, ImInt idx, String[] labels) {
        // 下拉框选择后立即生效，不需要等待鼠标松开
        PropertyRow.field(label);
        return ImGui.combo("##" + label, idx, labels, labels.length);
    }

    /**
     * Vector3 拖拽控件，只在鼠标松开时才返回 true（性能优化）
     * <p>
     * ⭐ 拖拽过程中会设置 editing 标志，用于触发实时相机预览。
     * 返回 true 仅在 isItemDeactivatedAfterEdit()（鼠标松开）时，用于触发 PathManager 重建。
     */
    private boolean vector3(String label, Vector3f vec, VectorSetter setter, float speed,
                            String tooltipText, AtomicBoolean editing) {
        float[] arr = {vec.x, vec.y, vec.z};
        PropertyRow.field(label);
        if (ImGui.dragFloat3("##" + label, arr, speed)) {
            setter.set(new Vector3f(arr[0], arr[1], arr[2]));
            editing.set(true);
        }
        boolean committed = ImGui.isItemDeactivatedAfterEdit();
        if (ImGui.isItemHovered() && tooltipText != null) ImGui.setTooltip(tooltipText);
        return committed;
    }

    /**
     * 为上一个 UI 项添加 tooltip（如果鼠标悬停）
     */
    private void tooltip(String text) {
        if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
            ImGui.setTooltip(text);
        }
    }

    // ============================================================================
    // 函数接口
    // ============================================================================

    /**
     * Vector3f 设置器函数接口
     */
    @FunctionalInterface
    private interface VectorSetter {
        void set(Vector3f vec);
    }

    @Override
    public Class<CameraKeyframe> getTargetType() {
        return CameraKeyframe.class;
    }

    @Override
    public int getPriority() { return 70; }
}
