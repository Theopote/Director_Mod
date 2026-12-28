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
import com.director.timeline.model.camera.path.DollyPathClip;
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
 * DollyPathClipPropertyAdapter - 推拉路径片段属性适配器
 * 
 * <p>按照导演视角的 UI 分区组织，提供友好的参数编辑体验。
 * 
 * <p>统一分区结构：
 * <ul>
 *   <li>Header: Camera Path · DOLLY · push / pull</li>
 *   <li>Timing: 时间信息（只读）</li>
 *   <li>Motion: 核心语义参数（Distance）</li>
 *   <li>Direction: 方向模式（如果需要）</li>
 *   <li>Advanced: 高级选项（对齐设置）</li>
 * </ul>
 * 
 * @author Director Team
 * @version 2.0
 */
public class DollyPathClipPropertyAdapter implements IPropertyAdapter<DollyPathClip> {
    
    private static final Logger LOGGER = LoggerFactory.getLogger(DollyPathClipPropertyAdapter.class);
    
    // ⭐ 性能优化：缓存 ImGui 对象
    private final ImFloat distanceFloat = new ImFloat(0f);
    private final ImFloat[] fixedDirectionArr = new ImFloat[]{new ImFloat(0f), new ImFloat(0f), new ImFloat(1f)};
    private DollyPathClip lastClip = null;
    
    // ⭐ 性能优化：跟踪滑动条拖动状态，避免拖动时频繁调用 markDirty()
    private boolean wasDistanceSliderActive = false;
    private boolean wasDirectionActive = false;
    private boolean editingThisFrame = false;
    private final ImBoolean alignBuffer = new ImBoolean(true);
    private final CameraInspectorSupport.BasicCardState basicState = new CameraInspectorSupport.BasicCardState();
    private CameraInspectorSupport.PathClipSnapshot undoBefore = null;
    
    @Override
    public Class<DollyPathClip> getTargetType() {
        return DollyPathClip.class;
    }

    @Override
    public int getPriority() { return 80; }
    
    @Override
    public boolean supports(Object target) {
        return target instanceof DollyPathClip;
    }
    
    @Override
    public boolean renderProperties(DollyPathClip clip) {
        if (clip == null) {
            ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Dolly.NO_CLIP));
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
            distanceFloat.set(clip.getDistance());
            Vec3d fixedDir = clip.getFixedDirection();
            fixedDirectionArr[0].set((float) fixedDir.x);
            fixedDirectionArr[1].set((float) fixedDir.y);
            fixedDirectionArr[2].set((float) fixedDir.z);
            lastClip = clip;
            
            // ⭐ 重置滑动条拖动状态（切换 clip 时）
            wasDistanceSliderActive = false;
            wasDirectionActive = false;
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
        CameraInspectorSupport.renderPathClipPreviewBar(clip, ownerTrack, "dolly");
        com.director.ui.theme.UITheme.spacingSmall();
        
        ImGui.beginDisabled(disabled);
        try {
            float[] accent = com.director.ui.theme.UITheme.toFloatArrayPublic(com.director.ui.theme.UITheme.DarkTheme.TAB_ACTIVE);
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, accent[0], accent[1], accent[2], accent[3]);
            boolean alignClicked;
            try {
                alignClicked = ImGui.button(Icons.CAMERA + " "
                        + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.ALIGN_FROM_CAMERA)
                        + "##dolly_top_align", -1f, com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT);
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
                    clip, ownerTrack, "camera.dolly.basic_section", basicState);
            editingThisFrame |= basicRes.editing();
            modified |= basicRes.committed();

            // ========== 2. Path & Motion ==========
            modified |= renderMotionSection(clip, ownerTrack);
            modified |= renderDirectionSection(clip);

            // ========== 3. Orientation & Target ==========
            if (Card.begin("camera.dolly.target_section",
                    CameraPropertyAdapterI18n.tr("gui.director.camera.look_at_actor"), false)) {
                modified |= CameraLookAtActorProperty.render(clip);
            }
            Card.end();

            // ========== 4. Lens & Composition ==========
            var fovRes = CameraInspectorSupport.renderPathClipFovCard(clip, "camera.dolly.fov_section");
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
                    CameraPropertyAdapterI18n.tr("gui.director.camera.undo.edit_dolly"),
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
    
    private void renderHeader(DollyPathClip clip) {
        CameraInspectorSupport.renderPathClipHeader(clip,
                CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Dolly.TYPE_LABEL),
                CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Dolly.SUBTITLE));
    }
    
    /**
     * Motion: 核心语义参数（Distance）
     * 添加方向视觉提示：← Pull Back     Distance (blocks)     Push In →
     */
    private boolean renderMotionSection(DollyPathClip clip, com.director.timeline.model.TimelineTrack ownerTrack) {
        boolean modified = false;
        
        if (Card.begin("camera.dolly.motion_section", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.MOTION_SECTION))) {
            // 方向提示独立占一行，避免被 PropertyRow.field(-1f) 挤出屏幕
            String pullBackLabel = Icons.ARROW_LEFT + " " + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Dolly.PULL_BACK);
            String pushInLabel = CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Dolly.PUSH_IN) + " " + Icons.ARROW_RIGHT;
            ImGui.textDisabled(pullBackLabel + "   |   " + pushInLabel);

            String sliderLabel = CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Dolly.DISTANCE_LABEL);
            PropertyRow.field(sliderLabel);
            boolean distanceSliderChanged = ImGui.dragFloat("##distance", distanceFloat.getData(), 0.1f, -500f, 500f, "%.1f",
                    imgui.flag.ImGuiSliderFlags.AlwaysClamp);
            boolean isDistanceSliderActive = ImGui.isItemActive();
            if (com.director.ui.properties.NumericFieldReset.apply(distanceFloat.getData(), 5.0f)) {
                clip.setDistance(5.0f);
                editingThisFrame = true;
                modified = true;
            }
            com.director.ui.properties.NumericFieldReset.tip("5.0");
            
            if (distanceSliderChanged) {
                clip.setDistance(distanceFloat.get());
                editingThisFrame = true;
                if (!isDistanceSliderActive) {
                    modified = true;
                }
            }
            
            if (wasDistanceSliderActive && !isDistanceSliderActive) {
                modified = true;
            }
            wasDistanceSliderActive = isDistanceSliderActive;

            // Phase 2.9-C.4 (C4-02): 世界空间起终点拾取、坐标联动与反向运动
            com.director.ui.theme.UITheme.spacingSmall();
            var picker = com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance();
            boolean pickStart = picker.isPickingFor(clip, "dolly_start");
            boolean pickEnd = picker.isPickingFor(clip, "dolly_end");
            float thirdW = Math.max(50f, (ImGui.getContentRegionAvailX() - ImGui.getStyle().getItemSpacingX() * 2f) / 3f);
            if (ImGui.button(CameraPropertyAdapterI18n.tr(pickStart
                    ? "gui.director.camera.custom.pick_target_cancel"
                    : "gui.director.camera.procedural.pick_start") + "##dolly_pick_start",
                    thirdW, com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT)) {
                if (pickStart) picker.cancel();
                else picker.beginPick(clip, "dolly_start", ownerTrack, picked -> {
                    var b = CameraInspectorSupport.PathClipSnapshot.capture(clip);
                    clip.setStartPositionExplicit(picked);
                    var a = CameraInspectorSupport.PathClipSnapshot.capture(clip);
                    CameraInspectorSupport.recordStateChange(
                            CameraPropertyAdapterI18n.tr("gui.director.camera.undo.edit_dolly"),
                            () -> b.restoreTo(clip), () -> a.restoreTo(clip));
                    TimelineCameraController.getInstance().onKeyframeChanged();
                });
            }
            ImGui.sameLine();
            if (ImGui.button(CameraPropertyAdapterI18n.tr(pickEnd
                    ? "gui.director.camera.custom.pick_target_cancel"
                    : "gui.director.camera.procedural.pick_end") + "##dolly_pick_end",
                    thirdW, com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT)) {
                if (pickEnd) picker.cancel();
                else picker.beginPick(clip, "dolly_end", ownerTrack, picked -> {
                    var b = CameraInspectorSupport.PathClipSnapshot.capture(clip);
                    clip.setEndPositionExplicit(picked);
                    var a = CameraInspectorSupport.PathClipSnapshot.capture(clip);
                    CameraInspectorSupport.recordStateChange(
                            CameraPropertyAdapterI18n.tr("gui.director.camera.undo.edit_dolly"),
                            () -> b.restoreTo(clip), () -> a.restoreTo(clip));
                    TimelineCameraController.getInstance().onKeyframeChanged();
                });
            }
            ImGui.sameLine();
            if (ImGui.button(CameraPropertyAdapterI18n.tr("gui.director.camera.procedural.reverse_motion")
                    + "##dolly_reverse", -1f, com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT)) {
                if (clip.reverseMotion()) {
                    distanceFloat.set(clip.getDistance());
                    modified = true;
                }
            }
            if (pickStart || pickEnd) {
                com.director.ui.feedback.InlineNotice.draw(com.director.ui.feedback.InlineNotice.Level.INFO,
                        CameraPropertyAdapterI18n.tr("gui.director.camera.custom.pick_target_hint"));
            }

            Vec3d sp = clip.getStartPosition();
            Vec3d ep = clip.getEndPosition();
            if (sp != null) {
                float[] sArr = { (float) sp.x, (float) sp.y, (float) sp.z };
                PropertyRow.field(CameraPropertyAdapterI18n.tr("gui.director.camera.procedural.start_pos"));
                if (ImGui.dragFloat3("##dolly_start_xyz", sArr, 0.1f, -30000000f, 30000000f, "%.2f")) {
                    clip.setStartPositionExplicit(new Vec3d(sArr[0], sArr[1], sArr[2]));
                    editingThisFrame = true;
                }
                if (ImGui.isItemDeactivatedAfterEdit()) modified = true;
            }
            if (ep != null) {
                float[] eArr = { (float) ep.x, (float) ep.y, (float) ep.z };
                PropertyRow.field(CameraPropertyAdapterI18n.tr("gui.director.camera.procedural.end_pos"));
                if (ImGui.dragFloat3("##dolly_end_xyz", eArr, 0.1f, -30000000f, 30000000f, "%.2f")) {
                    clip.setEndPositionExplicit(new Vec3d(eArr[0], eArr[1], eArr[2]));
                    editingThisFrame = true;
                }
                if (ImGui.isItemDeactivatedAfterEdit()) modified = true;
            }

            modified |= CameraInspectorSupport.renderProceduralMotionOptions(clip, "dolly");

            // ⭐ 微调提示：告诉用户如何精确调整
            ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.TIP_CTRL_FINE));
        }
        Card.end();
        
        return modified;
    }
    
    /**
     * Direction: 方向模式（语义化改进）
     * 改成意图式选择，对导演更友好
     */
    private boolean renderDirectionSection(DollyPathClip clip) {
        boolean modified = false;
        
        if (Card.begin("camera.dolly.direction_section", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Dolly.DIRECTION_SECTION))) {
            DollyPathClip.DirectionMode mode = clip.getDirectionMode();
            
            // ⭐ 语义化选项 1：沿镜头朝向（最常用，标记为推荐）
            if (ImGui.radioButton(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Dolly.DIRECTION_ALONG_VIEW), mode == DollyPathClip.DirectionMode.CAMERA_FORWARD)) {
                if (mode != DollyPathClip.DirectionMode.CAMERA_FORWARD) {
                    clip.setDirectionMode(DollyPathClip.DirectionMode.CAMERA_FORWARD);
                    modified = true;
                }
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Dolly.DIRECTION_ALONG_VIEW_TOOLTIP));
            }
            
            // ⭐ 语义化选项 2：向焦点推拉
            if (ImGui.radioButton(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Dolly.DIRECTION_TOWARDS_FOCUS), mode == DollyPathClip.DirectionMode.TOWARDS_TARGET)) {
                if (mode != DollyPathClip.DirectionMode.TOWARDS_TARGET) {
                    clip.setDirectionMode(DollyPathClip.DirectionMode.TOWARDS_TARGET);
                    modified = true;
                }
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Dolly.DIRECTION_TOWARDS_FOCUS_TOOLTIP));
            }
            if (clip.getDirectionMode() == DollyPathClip.DirectionMode.TOWARDS_TARGET && !clip.hasLookAtTarget()) {
                ImGui.textDisabled(CameraPropertyAdapterI18n.tr("gui.director.camera.dolly.towards_target_no_actor_hint"));
            }
            
            // ⭐ 语义化选项 3：自定义方向（高级，默认折叠）
            if (ImGui.radioButton(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Dolly.DIRECTION_CUSTOM), mode == DollyPathClip.DirectionMode.FIXED_DIRECTION)) {
                if (mode != DollyPathClip.DirectionMode.FIXED_DIRECTION) {
                    clip.setDirectionMode(DollyPathClip.DirectionMode.FIXED_DIRECTION);
                    modified = true;
                }
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Dolly.DIRECTION_CUSTOM_TOOLTIP));
            }
            
            // ⭐ Custom Direction 输入（仅在 FIXED_DIRECTION 模式下显示，平铺避免多层嵌套卡片）
            if (clip.getDirectionMode() == DollyPathClip.DirectionMode.FIXED_DIRECTION) {
                ImGui.spacing();
                float[] dirArr = {fixedDirectionArr[0].get(), fixedDirectionArr[1].get(), fixedDirectionArr[2].get()};
                PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Dolly.CUSTOM_DIRECTION_VECTOR));
                boolean directionChanged = ImGui.dragFloat3("##direction_vector", dirArr, 0.01f);
                boolean isDirectionActive = ImGui.isItemActive();
                
                if (directionChanged) {
                    Vec3d newDir = new Vec3d(dirArr[0], dirArr[1], dirArr[2]);
                    clip.setFixedDirection(newDir);
                    fixedDirectionArr[0].set(dirArr[0]);
                    fixedDirectionArr[1].set(dirArr[1]);
                    fixedDirectionArr[2].set(dirArr[2]);
                    editingThisFrame = true;
                    if (!isDirectionActive) {
                        modified = true;
                    }
                }
                
                if (wasDirectionActive && !isDirectionActive) {
                    modified = true;
                }
                wasDirectionActive = isDirectionActive;
                
                if (clip.getFixedDirection().lengthSquared() < 1e-6) {
                    com.director.ui.theme.UITheme.label(
                            CameraPropertyAdapterI18n.tr("gui.director.camera.dolly.zero_direction_warning"),
                            com.director.ui.theme.UITheme.DarkTheme.TEXT_WARNING);
                }
                ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Dolly.NORMALIZE_HINT));
            }
        }
        Card.end();
        
        return modified;
    }
    
    /**
     * Advanced: 高级选项（对齐设置、调试信息）
     */
    private boolean renderAdvancedSection(DollyPathClip clip) {
        boolean modified = false;
        
        if (Card.begin("camera.dolly.advanced_section", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.ADVANCED_SECTION), false)) {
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
            Vec3d dollyDir = clip.getDollyDirection();
            if (startPos != null && dollyDir != null) {
                ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.START_POSITION_FMT,
                        startPos.x, startPos.y, startPos.z));
                ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.DOLLY_DIRECTION_FMT,
                        dollyDir.x, dollyDir.y, dollyDir.z));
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
    private void syncCacheFromClip(DollyPathClip clip) {
        if (Math.abs(distanceFloat.get() - clip.getDistance()) > 0.01f) {
            distanceFloat.set(clip.getDistance());
        }
        Vec3d fixedDir = clip.getFixedDirection();
        if (Math.abs(fixedDirectionArr[0].get() - (float) fixedDir.x) > 0.01f ||
            Math.abs(fixedDirectionArr[1].get() - (float) fixedDir.y) > 0.01f ||
            Math.abs(fixedDirectionArr[2].get() - (float) fixedDir.z) > 0.01f) {
            fixedDirectionArr[0].set((float) fixedDir.x);
            fixedDirectionArr[1].set((float) fixedDir.y);
            fixedDirectionArr[2].set((float) fixedDir.z);
        }
    }
    
    /**
     * ⭐ 从当前摄像机状态立即对齐（UI 主动调用）
     */
    private void alignFromCurrentCamera(DollyPathClip clip) {
        try {
            CameraRuntime runtime = CameraRuntime.getInstance();
            CameraSample currentSample = runtime.getCurrentSample();
            
            if (currentSample == null) {
                LOGGER.warn("[DollyPathClipPropertyAdapter] 无法获取当前摄像机状态，无法对齐");
                return;
            }

            CameraPathEnterContext ctx = getCameraPathEnterContext(clip, currentSample);

            clip.alignFromContext(ctx);
            
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[DollyPathClipPropertyAdapter] 已从当前摄像机状态对齐: 位置 {}, 方向 {}", 
                        clip.getStartPosition(), clip.getDollyDirection());
            }
        } catch (Exception e) {
            LOGGER.error("[DollyPathClipPropertyAdapter] 对齐时发生错误", e);
        }
    }

    private static @NotNull CameraPathEnterContext getCameraPathEnterContext(DollyPathClip clip, CameraSample currentSample) {
        Vec3d currentPos = currentSample.position();
        if (clip != null && clip.getDirectionMode() == DollyPathClip.DirectionMode.TOWARDS_TARGET && clip.hasLookAtTarget()) {
            Vec3d target = resolveFocusTarget(clip);
            if (target != null && Double.isFinite(target.lengthSquared())) {
                return new CameraPathEnterContext(currentPos, target);
            }
        }
        // ⭐ 使用 yaw/pitch 构造函数，更精确且支持 CAMERA_FORWARD 模式
        return new CameraPathEnterContext(currentPos, currentSample.yaw(), currentSample.pitch());
    }

    private static Vec3d resolveFocusTarget(DollyPathClip clip) {
        var controller = com.director.actor.runtime.ActorRuntimeController.getInstance();
        float time = clip.getStartTime();
        if (clip.getLookAtGroupId() != null) {
            var groupOpt = com.director.actor.ActorRegistryManager.getInstance().getGroup(clip.getLookAtGroupId());
            if (groupOpt.isEmpty()) return null;
            double sx = 0, sy = 0, sz = 0;
            int count = 0;
            for (var memberId : groupOpt.get().getActorIds()) {
                Vec3d p = controller.sampleHistoricalActorEye(memberId, time);
                if (p != null && Double.isFinite(p.lengthSquared())) {
                    sx += p.x; sy += p.y; sz += p.z; count++;
                }
            }
            return count > 0 ? new Vec3d(sx / count, sy / count, sz / count) : null;
        }
        if (clip.getLookAtActorId() != null) {
            return controller.sampleHistoricalActorEye(clip.getLookAtActorId(), time);
        }
        return null;
    }

    /**
     * ⭐ 检查播放头是否在当前 clip 的时间范围内
     */
    private boolean isPlayheadOnClip(DollyPathClip clip) {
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
    private void updateCameraPreview(DollyPathClip clip) {
        try {
            TimelineModel timelineModel = DirectorServices.get().containerTimeline().getTimelineModel();
            if (timelineModel == null) {
                return;
            }
            
            TimelineCameraController controller = TimelineCameraController.getInstance();

            float currentTime = timelineModel.getCurrentTime();
            controller.previewAt(currentTime);
            
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[DollyPathClipPropertyAdapter] 实时预览更新摄像机 @ {}s", currentTime);
            }
        } catch (Exception e) {
            LOGGER.error("[DollyPathClipPropertyAdapter] 实时预览更新摄像机时发生错误", e);
        }
    }
}
