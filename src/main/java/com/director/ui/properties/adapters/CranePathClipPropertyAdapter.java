package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.i18n.CameraPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.Card;

import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.camera.path.CameraPathEnterContext;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.TimelineCameraController;
import imgui.ImGui;
import imgui.type.ImBoolean;
import imgui.type.ImFloat;
import net.minecraft.util.math.Vec3d;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * CranePathClipPropertyAdapter - 升降路径片段属性适配器
 * 
 * <p>按照导演视角的 UI 分区组织，提供友好的参数编辑体验。
 * 
 * <p>统一分区结构：
 * <ul>
 *   <li>Header: Camera Path · CRANE · vertical move</li>
 *   <li>Timing: 时间信息（只读）</li>
 *   <li>Motion: 核心语义参数（Height Delta）</li>
 *   <li>Advanced: 高级选项（对齐设置）</li>
 * </ul>
 * 
 * <p>Crane 的导演语义：镜头只做升降，构图完全不动。
 * 
 * @author Director Team
 * @version 2.0
 */
public class CranePathClipPropertyAdapter implements IPropertyAdapter<CranePathClip> {
    
    private static final Logger LOGGER = LoggerFactory.getLogger(CranePathClipPropertyAdapter.class);
    
    // ⭐ 性能优化：缓存 ImGui 对象
    private final ImFloat heightDeltaFloat = new ImFloat(0f);
    private CranePathClip lastClip = null;
    
    // ⭐ 性能优化：跟踪滑动条拖动状态，避免拖动时频繁调用 markDirty()
    private boolean wasHeightDeltaSliderActive = false;
    private boolean editingThisFrame = false;
    private final ImBoolean alignBuffer = new ImBoolean(true);
    private final CameraInspectorSupport.BasicCardState basicState = new CameraInspectorSupport.BasicCardState();
    private CameraInspectorSupport.PathClipSnapshot undoBefore = null;
    
    @Override
    public Class<CranePathClip> getTargetType() {
        return CranePathClip.class;
    }

    @Override
    public int getPriority() { return 80; }
    
    @Override
    public boolean supports(Object target) {
        return target instanceof CranePathClip;
    }
    
    @Override
    public boolean renderProperties(CranePathClip clip) {
        if (clip == null) {
            ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Crane.NO_CLIP));
            com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().cancel();
            lastClip = null;
            basicState.reset();
            return false;
        }
        
        // ⭐ 性能优化：只在 clip 变化时更新缓存值
        if (clip != lastClip) {
            if (com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().isPicking()) {
                com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().cancel();
            }
            heightDeltaFloat.set(clip.getHeightDelta());
            lastClip = clip;
            
            // ⭐ 重置滑动条拖动状态（切换 clip 时）
            wasHeightDeltaSliderActive = false;
            undoBefore = null;
        }
        
        var ownerTrack = CameraInspectorSupport.findOwnerTrack(clip);
        boolean disabled = CameraInspectorSupport.isEditingDisabled(ownerTrack);
        var frameBefore = CameraInspectorSupport.PathClipSnapshot.capture(clip);
        editingThisFrame = false;
        boolean modified = false;
        
        // ⭐ 实时预览：检查播放头是否在当前 clip 上
        boolean isPlayheadOnClip = isPlayheadOnClip(clip);
        
        // ========== Header ==========
        renderHeader(clip);
        CameraInspectorSupport.renderDisabledReason(ownerTrack);
        CameraInspectorSupport.renderPathClipPreviewBar(clip, ownerTrack, "crane");
        com.director.ui.theme.UITheme.spacingSmall();
        
        ImGui.beginDisabled(disabled);
        try {
            float[] accent = com.director.ui.theme.UITheme.toFloatArrayPublic(com.director.ui.theme.UITheme.DarkTheme.TAB_ACTIVE);
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, accent[0], accent[1], accent[2], accent[3]);
            boolean alignClicked;
            try {
                alignClicked = ImGui.button(Icons.CAMERA + " "
                        + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.ALIGN_FROM_CAMERA)
                        + "##crane_top_align", -1f, com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT);
            } finally {
                ImGui.popStyleColor();
            }
            if (alignClicked) {
                alignFromCurrentCamera(clip);
                modified = true;
            }
            com.director.ui.theme.UITheme.spacingSmall();
        } finally {
            ImGui.endDisabled();
        }

        ImGui.beginDisabled(disabled);
        try {
            // ========== 1. Basic & Timing ==========
            var basicRes = CameraInspectorSupport.renderPathClipBasicCard(
                    clip, ownerTrack, "camera.crane.basic_section", basicState);
            editingThisFrame |= basicRes.editing();
            modified |= basicRes.committed();

            // ========== 2. Path & Motion ==========
            modified |= renderMotionSection(clip, ownerTrack);

            // ========== 3. Orientation & Target ==========
            if (Card.begin("camera.crane.target_section",
                    CameraPropertyAdapterI18n.tr("gui.director.camera.look_at_actor"), false)) {
                modified |= CameraLookAtActorProperty.render(clip);
            }
            Card.end();

            // ========== 4. Lens & Composition ==========
            var fovRes = CameraInspectorSupport.renderPathClipFovCard(clip, "camera.crane.fov_section");
            editingThisFrame |= fovRes.editing();
            modified |= fovRes.committed();

            // ========== 5. Advanced (collapsed by default) ==========
            modified |= renderAdvancedSection(clip);
        } finally {
            ImGui.endDisabled();
        }
        
        if (editingThisFrame && undoBefore == null) {
            undoBefore = frameBefore;
        }
        
        // ⭐ 性能优化：如果值被外部修改，同步更新缓存
        if (!modified && !editingThisFrame) {
            syncCacheFromClip(clip);
        }
        
        if (modified) {
            var before = undoBefore != null ? undoBefore : frameBefore;
            var after = CameraInspectorSupport.PathClipSnapshot.capture(clip);
            undoBefore = null;
            CameraInspectorSupport.recordStateChange(
                    CameraPropertyAdapterI18n.tr("gui.director.camera.undo.edit_crane"),
                    () -> before.restoreTo(clip), () -> after.restoreTo(clip));
            TimelineCameraController.getInstance().onKeyframeChanged();
        }
        
        // ⭐ 实时预览：拖拽中或提交时更新预览
        if ((modified || editingThisFrame) && isPlayheadOnClip) {
            updateCameraPreview(clip);
        }
        
        return modified;
    }
    
    // ========== UI Sections ==========
    
    private void renderHeader(CranePathClip clip) {
        CameraInspectorSupport.renderPathClipHeader(clip,
                CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Crane.TYPE_LABEL),
                CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Crane.SUBTITLE));
    }
    
    /**
     * Motion: 核心语义参数（Height Delta）
     * 增强升降语义：↓ Down     Height (blocks)     Up ↑
     */
    private boolean renderMotionSection(CranePathClip clip, com.director.timeline.model.TimelineTrack ownerTrack) {
        boolean modified = false;
        
        if (Card.begin("camera.crane.motion_section", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.MOTION_SECTION))) {
            // 方向提示独立占一行，避免被 PropertyRow.field(-1f) 挤出屏幕
            String downLabel = Icons.ARROW_DOWN + " " + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Crane.DOWN);
            String upLabel = CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Crane.UP) + " " + Icons.ARROW_UP;
            ImGui.textDisabled(downLabel + "   |   " + upLabel);

            String sliderLabel = CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Crane.HEIGHT_LABEL);
            PropertyRow.field(sliderLabel);
            boolean heightDeltaSliderChanged = ImGui.dragFloat("##heightDelta", heightDeltaFloat.getData(), 0.1f, -500f, 500f, "%.1f",
                    imgui.flag.ImGuiSliderFlags.AlwaysClamp);
            boolean isHeightDeltaSliderActive = ImGui.isItemActive();
            if (com.director.ui.properties.NumericFieldReset.apply(heightDeltaFloat.getData(), 3.0f)) {
                clip.setHeightDelta(3.0f);
                editingThisFrame = true;
                modified = true;
            }
            com.director.ui.properties.NumericFieldReset.tip("3.0");
            
            if (heightDeltaSliderChanged) {
                clip.setHeightDelta(heightDeltaFloat.get());
                editingThisFrame = true;
                if (!isHeightDeltaSliderActive) {
                    modified = true;
                }
            }
            
            if (wasHeightDeltaSliderActive && !isHeightDeltaSliderActive) {
                modified = true;
            }
            wasHeightDeltaSliderActive = isHeightDeltaSliderActive;

            // Phase 2.9-C.4 (C4-04): 世界空间起终点拾取、坐标联动与反向升降
            com.director.ui.theme.UITheme.spacingSmall();
            var picker = com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance();
            boolean pickStart = picker.isPickingFor(clip, "crane_start");
            boolean pickEnd = picker.isPickingFor(clip, "crane_end");
            float thirdW = Math.max(50f, (ImGui.getContentRegionAvailX() - ImGui.getStyle().getItemSpacingX() * 2f) / 3f);
            if (ImGui.button(CameraPropertyAdapterI18n.tr(pickStart
                    ? "gui.director.camera.custom.pick_target_cancel"
                    : "gui.director.camera.procedural.pick_start") + "##crane_pick_start",
                    thirdW, com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT)) {
                if (pickStart) picker.cancel();
                else picker.beginPick(clip, "crane_start", ownerTrack, picked -> {
                    var b = CameraInspectorSupport.PathClipSnapshot.capture(clip);
                    clip.setStartPositionExplicit(picked);
                    var a = CameraInspectorSupport.PathClipSnapshot.capture(clip);
                    CameraInspectorSupport.recordStateChange(
                            CameraPropertyAdapterI18n.tr("gui.director.camera.undo.edit_crane"),
                            () -> b.restoreTo(clip), () -> a.restoreTo(clip));
                    TimelineCameraController.getInstance().onKeyframeChanged();
                });
            }
            ImGui.sameLine();
            if (ImGui.button(CameraPropertyAdapterI18n.tr(pickEnd
                    ? "gui.director.camera.custom.pick_target_cancel"
                    : "gui.director.camera.procedural.pick_end") + "##crane_pick_end",
                    thirdW, com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT)) {
                if (pickEnd) picker.cancel();
                else picker.beginPick(clip, "crane_end", ownerTrack, picked -> {
                    var b = CameraInspectorSupport.PathClipSnapshot.capture(clip);
                    clip.setEndPositionExplicit(picked);
                    var a = CameraInspectorSupport.PathClipSnapshot.capture(clip);
                    CameraInspectorSupport.recordStateChange(
                            CameraPropertyAdapterI18n.tr("gui.director.camera.undo.edit_crane"),
                            () -> b.restoreTo(clip), () -> a.restoreTo(clip));
                    TimelineCameraController.getInstance().onKeyframeChanged();
                });
            }
            ImGui.sameLine();
            if (ImGui.button(CameraPropertyAdapterI18n.tr("gui.director.camera.procedural.reverse_motion")
                    + "##crane_reverse", -1f, com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT)) {
                if (clip.reverseMotion()) {
                    heightDeltaFloat.set(clip.getHeightDelta());
                    modified = true;
                }
            }
            if (pickStart || pickEnd) {
                com.director.ui.feedback.InlineNotice.draw(com.director.ui.feedback.InlineNotice.Level.INFO,
                        CameraPropertyAdapterI18n.tr("gui.director.camera.custom.pick_target_hint"));
            }

            Vec3d sp = clip.getStartPosition();
            if (sp != null) {
                float[] sArr = { (float) sp.x, (float) sp.y, (float) sp.z };
                PropertyRow.field(CameraPropertyAdapterI18n.tr("gui.director.camera.procedural.start_pos"));
                if (ImGui.dragFloat3("##crane_start_xyz", sArr, 0.1f, -30000000f, 30000000f, "%.2f")) {
                    clip.setStartPositionExplicit(new Vec3d(sArr[0], sArr[1], sArr[2]));
                    editingThisFrame = true;
                }
                if (ImGui.isItemDeactivatedAfterEdit()) modified = true;
            }

            modified |= CameraInspectorSupport.renderProceduralMotionOptions(clip, "crane");

            // ⭐ 解释性文本：强调 Crane 的构图稳定性
            ImGui.spacing();
            ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Crane.FRAMING_STABLE_HINT));
            
            // ⭐ 微调提示：告诉用户如何精确调整
            ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.TIP_CTRL_FINE));
        }
        Card.end();
        
        return modified;
    }
    
    /**
     * Advanced: 高级选项（对齐设置、调试信息）
     */
    private boolean renderAdvancedSection(CranePathClip clip) {
        boolean modified = false;
        
        if (Card.begin("camera.crane.advanced_section", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.ADVANCED_SECTION), false)) {
            alignBuffer.set(clip.isAlignStartToCurrentPosition());
            PropertyRow.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.ALIGN_START));
            if (ImGui.checkbox("##align_start", alignBuffer)) {
                clip.setAlignStartToCurrentPosition(alignBuffer.get());
                modified = true;
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.ALIGN_START_TOOLTIP));
            }
            
            // 调试信息（平铺在高级分组内，避免多层嵌套卡片）
            ImGui.separator();
            Vec3d startPos = clip.getStartPosition();
            if (startPos != null) {
                ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.START_POSITION_FMT,
                        startPos.x, startPos.y, startPos.z));
            } else {
                ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.DEBUG_NOT_INITIALIZED));
            }
        }
        Card.end();
        
        return modified;
    }
    
    // ========== Helper Methods ==========
    
    /**
     * 同步缓存值（从 clip 读取最新值）
     */
    private void syncCacheFromClip(CranePathClip clip) {
        if (Math.abs(heightDeltaFloat.get() - clip.getHeightDelta()) > 0.01f) {
            heightDeltaFloat.set(clip.getHeightDelta());
        }
    }
    
    /**
     * ⭐ 从当前摄像机状态立即对齐（UI 主动调用）
     */
    private void alignFromCurrentCamera(CranePathClip clip) {
        try {
            CameraRuntime runtime = CameraRuntime.getInstance();
            CameraSample currentSample = runtime.getCurrentSample();
            
            if (currentSample == null) {
                LOGGER.warn("[CranePathClipPropertyAdapter] 无法获取当前摄像机状态，无法对齐");
                return;
            }

            CameraPathEnterContext ctx = getCameraPathEnterContext(currentSample);

            clip.alignFromContext(ctx);
            
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[CranePathClipPropertyAdapter] 已从当前摄像机状态对齐: 位置 {}", 
                        clip.getStartPosition());
            }
        } catch (Exception e) {
            LOGGER.error("[CranePathClipPropertyAdapter] 对齐时发生错误", e);
        }
    }

    private static @NotNull CameraPathEnterContext getCameraPathEnterContext(CameraSample currentSample) {
        Vec3d currentPos = currentSample.position();
        // ⭐ 使用 yaw/pitch 构造函数，更精确且支持 CAMERA_FORWARD 模式
        return new CameraPathEnterContext(currentPos, currentSample.yaw(), currentSample.pitch());
    }

    /**
     * ⭐ 检查播放头是否在当前 clip 的时间范围内
     */
    private boolean isPlayheadOnClip(CranePathClip clip) {
        TimelineModel timelineModel = DirectorServices.get().containerTimeline().getTimelineModel();
        if (timelineModel == null) {
            return false;
        }
        
        float currentTime = timelineModel.getCurrentTime();
        float clipStartTime = clip.getStartTime();
        float clipEndTime = clip.getEndTime();
        
        return currentTime >= clipStartTime && currentTime <= clipEndTime;
    }
    
    /**
     * ⭐ 实时预览：当参数被修改且播放头在 clip 上时，立即更新摄像机
     */
    private void updateCameraPreview(CranePathClip clip) {
        try {
            TimelineModel timelineModel = DirectorServices.get().containerTimeline().getTimelineModel();
            if (timelineModel == null) {
                return;
            }
            
            TimelineCameraController controller = TimelineCameraController.getInstance();

            float currentTime = timelineModel.getCurrentTime();
            controller.previewAt(currentTime);
            
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[CranePathClipPropertyAdapter] 实时预览更新摄像机 @ {}s", currentTime);
            }
        } catch (Exception e) {
            LOGGER.error("[CranePathClipPropertyAdapter] 实时预览更新摄像机时发生错误", e);
        }
    }
}
