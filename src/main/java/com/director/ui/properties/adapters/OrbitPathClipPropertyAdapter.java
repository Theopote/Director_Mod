package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.i18n.CameraPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyEditCommit;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.Card;
import com.director.ui.properties.Vec3Field;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.camera.path.CameraPathEnterContext;
import com.director.timeline.model.camera.path.OrbitCenterResolver;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.playback.camera.CameraAccessor;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.TimelineCameraController;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiSliderFlags;
import imgui.type.ImBoolean;
import imgui.type.ImFloat;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * OrbitPathClipPropertyAdapter - 围绕路径片段属性适配器（重构版）
 * 
 * <p>按照导演视角的 UI 分区组织，提供友好的参数编辑体验。
 * 
 * <p>UI 分区：
 * <ul>
 *   <li>分区 1：路径类型与时间（只读）</li>
 *   <li>分区 2：围绕中心（Center / LookAt，支持 Pick From World）</li>
 *   <li>分区 3：运动形态（Radius, Height, Direction）</li>
 *   <li>分区 4：角度区间（Start/End Angle，带 Full Orbit 按钮）</li>
 *   <li>分区 5：调试与可视化（可选）</li>
 * </ul>
 * 
 * @author Director Team
 * @version 2.0
 */
public class OrbitPathClipPropertyAdapter implements IPropertyAdapter<OrbitPathClip> {
    
    private static final Logger LOGGER = LoggerFactory.getLogger(OrbitPathClipPropertyAdapter.class);
    
    // ⭐ 性能优化：缓存 ImGui 对象，避免每帧创建新对象
    private final ImFloat radiusFloat = new ImFloat(0f);
    private final ImFloat heightFloat = new ImFloat(0f);
    private final ImFloat startAngleFloat = new ImFloat(0f);
    private final ImFloat endAngleFloat = new ImFloat(0f);
    private OrbitPathClip lastClip = null; // 用于检测 clip 变化，只在变化时更新缓存
    
    
    // ⭐ 世界拾取状态
    private enum PickMode {
        NONE,           // 未激活
        PICK_CENTER,    // 拾取中心点
        PICK_LOOKAT     // 拾取注视点
    }
    private PickMode currentPickMode = PickMode.NONE;
    private OrbitPathClip pickingClip = null; // 正在拾取的 clip
    
    // ⭐ Edge trigger 状态跟踪（用于检测鼠标"刚按下"）
    private static boolean lastLeftMouseDown = false;
    
    private final PropertyEditCommit editCommit = new PropertyEditCommit();
    private boolean numericChanged;

    private boolean suppressPreviewAfterCapture = false;
    private final CameraInspectorSupport.BasicCardState basicState = new CameraInspectorSupport.BasicCardState();
    private CameraInspectorSupport.PathClipSnapshot undoBefore = null;
    
    @Override
    public Class<OrbitPathClip> getTargetType() {
        return OrbitPathClip.class;
    }

    @Override
    public int getPriority() { return 80; }
    
    @Override
    public boolean supports(Object target) {
        return target instanceof OrbitPathClip;
    }
    
    @Override
    public boolean renderProperties(OrbitPathClip clip) {
        if (clip != lastClip) finishEditing();
        if (clip == null) {
            ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.NO_CLIP));
            lastClip = null;
            basicState.reset();
            currentPickMode = PickMode.NONE;
            pickingClip = null;
            return false;
        }
        
        // ⭐ 性能优化：只在 clip 变化时更新缓存值，避免每帧都更新
        if (clip != lastClip) {
            radiusFloat.set(clip.getRadius());
            // ⭐ 高度：只在 ABSOLUTE 模式下更新缓存
            if (clip.getHeightMode() == com.director.timeline.model.camera.path.OrbitPathClip.HeightMode.ABSOLUTE) {
                heightFloat.set(clip.getHeight());
            }
            startAngleFloat.set(clip.getStartAngle());
            endAngleFloat.set(clip.getEndAngle());
            lastClip = clip;
            
            // 如果切换了 clip，取消拾取模式
            if (pickingClip != clip) {
                currentPickMode = PickMode.NONE;
                pickingClip = null;
            }
            undoBefore = null;
        }
        
        var ownerTrack = CameraInspectorSupport.findOwnerTrack(clip);
        boolean disabled = CameraInspectorSupport.isEditingDisabled(ownerTrack);
        if (disabled && currentPickMode != PickMode.NONE) {
            currentPickMode = PickMode.NONE;
            pickingClip = null;
            lastLeftMouseDown = false;
        }
        var frameBefore = CameraInspectorSupport.PathClipSnapshot.capture(clip);

        // ⭐ 处理世界拾取（在 UI 渲染之前检查）
        boolean modified = !disabled && handleWorldPick(clip);
        editCommit.beginFrame();
        numericChanged = false;
        
        // ⭐ 实时预览：检查播放头是否在当前 clip 上
        boolean isPlayheadOnClip = isPlayheadOnClip(clip);
        
        // ========== 分区 1：路径类型与时间（只读）==========
        renderHeader(clip);
        CameraInspectorSupport.renderDisabledReason(ownerTrack);
        CameraInspectorSupport.renderPathClipPreviewBar(clip, ownerTrack, "orbit");
        ImGui.beginDisabled(disabled);
        try {
            modified |= renderQuickAlignSection(clip);
            UITheme.spacingSmall();

            // ========== 1. 基础属性（名称 / 时间 / 持续时间）==========
            var basicRes = CameraInspectorSupport.renderPathClipBasicCard(
                    clip, ownerTrack, "camera.orbit.basic_section", basicState);
            numericChanged |= basicRes.editing();
            modified |= basicRes.committed();
            UITheme.spacingSmall();

            // ========== 分区 2：围绕中心 ==========
            modified |= renderCenterSection(clip);
            UITheme.spacingSmall();
            
            // ========== 分区 3：运动形态 ==========
            modified |= renderMotionSection(clip);
            UITheme.spacingSmall();
            
            // ========== 分区 4：角度区间 ==========
            modified |= renderAngleSection(clip);
            modified |= renderDriveSection(clip);
            modified |= CameraInspectorSupport.renderProceduralMotionOptions(clip, "orbit");
            UITheme.spacingSmall();

            if (Card.begin("camera.orbit.target_section",
                    CameraPropertyAdapterI18n.tr("gui.director.camera.look_at_actor"), false)) {
                modified |= CameraLookAtActorProperty.render(clip);
            }
            Card.end();

            var fovRes = CameraInspectorSupport.renderPathClipFovCard(clip, "camera.orbit.fov_section");
            numericChanged |= fovRes.editing();
            modified |= fovRes.committed();
        } finally {
            ImGui.endDisabled();
        }
        
        if (numericChanged && undoBefore == null) {
            undoBefore = frameBefore;
        }
        
        // ⭐ 性能优化：如果值被外部修改，同步更新缓存（避免显示过时值）
        if (!modified && !numericChanged) {
            syncCacheFromClip(clip);
        }
        
        // ⭐ 实时预览：如果参数被修改且播放头在当前 clip 上，立即更新摄像机
        // 捕获视角时只写参数，不预览（否则会立刻用轨道采样覆盖玩家视角）
        modified |= editCommit.endFrame();
        if (modified) {
            var before = undoBefore != null ? undoBefore : frameBefore;
            var after = CameraInspectorSupport.PathClipSnapshot.capture(clip);
            undoBefore = null;
            CameraInspectorSupport.recordStateChange(
                    CameraPropertyAdapterI18n.tr("gui.director.camera.undo.edit_orbit"),
                    () -> before.restoreTo(clip), () -> after.restoreTo(clip));
            TimelineCameraController.getInstance().onKeyframeChanged();
        }
        if ((modified || numericChanged) && isPlayheadOnClip && !suppressPreviewAfterCapture) {
            updateCameraPreview(clip);
        }
        suppressPreviewAfterCapture = false;
        
        return modified;
    }
    
    public void finishEditing() {
        boolean changed = editCommit.finish();
        currentPickMode = PickMode.NONE;
        pickingClip = null;
        if (!changed || lastClip == null) return;

        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model != null && model.getTracks().stream().anyMatch(track -> track.getCameraPathClips().contains(lastClip))) {
            model.markDirty();
        }
    }

    private void observeNumericEdit(boolean changed) {
        editCommit.observe(changed, ImGui.isItemActive());
        numericChanged |= changed;
    }

    private static void sameLineForChoice(String label) {
        sameLineIfFits(ImGui.getFrameHeight() + ImGui.getStyle().getItemInnerSpacing().x + ImGui.calcTextSize(label).x);
    }

    private static void sameLineForButton(String label) {
        sameLineIfFits(2 * ImGui.getStyle().getFramePadding().x + ImGui.calcTextSize(label).x);
    }

    private static void sameLineIfFits(float width) {
        float available = ImGui.getWindowPosX() + ImGui.getWindowContentRegionMaxX() - ImGui.getItemRectMax().x;
        if (available >= width + ImGui.getStyle().getItemSpacing().x) {
            ImGui.sameLine();
        }
    }

    private void renderHeader(OrbitPathClip clip) {
        CameraInspectorSupport.renderPathClipHeader(clip,
                CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.TITLE),
                CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.DURATION_FMT, clip.getDuration()));
        if (ImGui.isItemHovered()) {
            ImGui.beginTooltip();
            ImGui.textUnformatted(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.START_FMT, clip.getStartTime()));
            ImGui.textUnformatted(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.END_FMT, clip.getEndTime()));
            ImGui.textUnformatted(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.TIMING_HINT));
            ImGui.endTooltip();
        }
    }

    /**
     * 快捷操作：从当前玩家视角捕获环绕参数（只写参数，不移动镜头）。
     */
    private boolean renderQuickAlignSection(OrbitPathClip clip) {
        float[] accent = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
        ImGui.pushStyleColor(ImGuiCol.Button, accent[0], accent[1], accent[2], accent[3]);
        boolean capture;
        try {
            capture = ImGui.button(Icons.CAMERA + " " + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.CAPTURE_FROM_VIEW) + "##orbit_top_capture",
                    -1f, UITheme.Spacing.BUTTON_HEIGHT);
        } finally {
            ImGui.popStyleColor();
        }
        if (capture) {
            if (captureFromCurrentView(clip)) {
                syncCacheFromClip(clip);
                suppressPreviewAfterCapture = true;
                return true;
            }
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(CameraPropertyAdapterI18n.tr(
                    DirectorLang.Properties.AdapterCamera.Orbit.CAPTURE_TOOLTIP,
                    (int) OrbitCenterResolver.DEFAULT_AIR_LOOK_DISTANCE));
        }
        return false;
    }
    
    /**
     * 分区 2：围绕中心（Center / LookAt）
     */
    private boolean renderCenterSection(OrbitPathClip clip) {
        boolean modified = false;
        
        // 中心点微调属低频参数，默认折叠以缩短首屏滚动长度
        if (Card.begin("orbit.center", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.SECTION_CENTER), false)) {
            boolean actorCentered = clip.hasLookAtTarget() && clip.centerOnActor;
            if (actorCentered) {
                if (pickingClip == clip && currentPickMode != PickMode.NONE) {
                    currentPickMode = PickMode.NONE;
                    pickingClip = null;
                }
                ImGui.textDisabled(CameraPropertyAdapterI18n.tr("gui.director.camera.orbit.center_overridden_by_actor"));
            }
            ImGui.beginDisabled(actorCentered);
            try {
            // Center
            Vec3d center = clip.getCenter();
            boolean lookAtWasSyncedToCenter = clip.getLookAt().equals(center);
            PropertyRow.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.CENTER_LABEL));
            Vec3d editedCenter = Vec3Field.drag("center", center, 0.1f);
            boolean centerChanged = editedCenter != center;
            observeNumericEdit(centerChanged);
            if (centerChanged) {
                clip.setCenter(editedCenter);
                if (lookAtWasSyncedToCenter) {
                    clip.setLookAt(editedCenter);
                }
            }
            boolean isPickingCenter = currentPickMode == PickMode.PICK_CENTER && pickingClip == clip;
            // ⭐ 改进：按钮显示当前状态
            if (ImGui.button(isPickingCenter
                    ? CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.CANCEL_PICK)
                    : CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.PICK_FROM_WORLD))) {
                if (isPickingCenter) {
                    currentPickMode = PickMode.NONE;
                    pickingClip = null;
                } else {
                    currentPickMode = PickMode.PICK_CENTER;
                    pickingClip = clip;
                }
            }
            if (isPickingCenter) {
                UITheme.label(Icons.CROSSHAIR + " " + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.PICK_HINT), UITheme.Semantic.WARNING);
            }
            
            UITheme.spacingSmall();
            
            // Look At
            Vec3d lookAt = clip.getLookAt();
            Vec3d center2 = clip.getCenter();
            boolean lookAtSameAsCenter = lookAt.equals(center2);
            
            // 单选按钮：Same as Center / Custom Point
            if (ImGui.radioButton(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.SAME_AS_CENTER), lookAtSameAsCenter)) {
                if (!lookAtSameAsCenter) {
                    clip.setLookAt(center2);
                    modified = true;
                }
            }
            sameLineForChoice(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.CUSTOM_POINT));
            if (ImGui.radioButton(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.CUSTOM_POINT), !lookAtSameAsCenter)) {
                if (lookAtSameAsCenter) {
                    // 切换到自定义时，保持当前 lookAt（如果等于 center，则稍微偏移）
                    if (lookAt.equals(center2)) {
                        clip.setLookAt(center2.add(0, 5, 0)); // 默认向上偏移 5 格
                        modified = true;
                    }
                }
            }
            
            if (!lookAtSameAsCenter) {
                PropertyRow.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.LOOK_AT_LABEL));
                Vec3d editedLookAt = Vec3Field.drag("lookAt", lookAt, 0.1f);
                boolean lookAtChanged = editedLookAt != lookAt;
                observeNumericEdit(lookAtChanged);
                if (lookAtChanged) {
                    clip.setLookAt(editedLookAt);
                }
                boolean isPickingLookAt = currentPickMode == PickMode.PICK_LOOKAT && pickingClip == clip;
                // ⭐ 改进：按钮显示当前状态
                if (ImGui.button(isPickingLookAt
                        ? CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.CANCEL_PICK) + "##lookAt"
                        : CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.PICK_FROM_WORLD) + "##lookAt")) {
                    if (isPickingLookAt) {
                        currentPickMode = PickMode.NONE;
                        pickingClip = null;
                    } else {
                        currentPickMode = PickMode.PICK_LOOKAT;
                        pickingClip = clip;
                    }
                }
                if (isPickingLookAt) {
                    UITheme.label(Icons.CROSSHAIR + " " + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.PICK_HINT), UITheme.Semantic.WARNING);
                }
            }
            } finally {
                ImGui.endDisabled();
            }
        }
        Card.end();
        
        return modified;
    }
    
    /**
     * 分区 3：运动形态（Radius, Height, Direction）
     */
    private boolean renderMotionSection(OrbitPathClip clip) {
        boolean modified = false;
        
        if (Card.begin("orbit.motion", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.SECTION_MOTION))) {
            // Radius（模式选择 + Slider）
            
            // ⭐ 半径模式选择（From Current Position / Custom Radius）
            com.director.timeline.model.camera.path.OrbitPathClip.RadiusMode radiusMode = clip.getRadiusMode();
            boolean isFromCurrent = radiusMode == com.director.timeline.model.camera.path.OrbitPathClip.RadiusMode.FROM_CURRENT_POSITION;
            
            if (ImGui.radioButton(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.FROM_CURRENT_RADIUS), isFromCurrent)) {
                if (!isFromCurrent) {
                    clip.setRadiusMode(com.director.timeline.model.camera.path.OrbitPathClip.RadiusMode.FROM_CURRENT_POSITION);
                }
                alignRadiusFromCurrentCamera(clip);
                modified = true;
            }
            sameLineForChoice(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.CUSTOM_RADIUS));
            if (ImGui.radioButton(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.CUSTOM_RADIUS), !isFromCurrent)) {
                if (isFromCurrent) {
                    clip.setRadiusMode(com.director.timeline.model.camera.path.OrbitPathClip.RadiusMode.ABSOLUTE);
                    modified = true;
                }
            }
            
            // ⭐ 只有在 Custom Radius 模式下才显示滑动条
            if (!isFromCurrent) {
                PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.RADIUS_LABEL));
                boolean radiusSliderChanged = ImGui.dragFloat("##radius", radiusFloat.getData(), 0.1f, 0.1f, 500f, "%.1f",
                        imgui.flag.ImGuiSliderFlags.AlwaysClamp);
                observeNumericEdit(radiusSliderChanged);
                if (radiusSliderChanged) {
                    clip.setRadius(radiusFloat.get());
                }
                if (com.director.ui.properties.NumericFieldReset.apply(radiusFloat.getData(), 5.0f)) {
                    clip.setRadius(5.0f);
                    modified = true;
                }
                com.director.ui.properties.NumericFieldReset.tip("5.0");
                float stepBtnW = UITheme.scaled(42f);
                if (ImGui.button("+1##radius", stepBtnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                    float newRadius = Math.min(500f, radiusFloat.get() + 1f);
                    clip.setRadius(newRadius);
                    radiusFloat.set(newRadius);
                    modified = true;
                }
                ImGui.sameLine();
                if (ImGui.button("-1##radius", stepBtnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                    float newRadius = Math.max(0.1f, radiusFloat.get() - 1f);
                    clip.setRadius(newRadius);
                    radiusFloat.set(newRadius);
                    modified = true;
                }
            } else {
                // ⭐ From Current Position 模式：显示当前半径值（只读，但可以实时更新）
                // ⭐ 实时计算并显示当前半径（如果可能）
                float displayRadius = getDisplayRadius(clip);

                ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.RADIUS_FROM_CURRENT_FMT, displayRadius));
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.RADIUS_FROM_CURRENT_TOOLTIP));
                }
            }
            
            UITheme.spacingSmall();
            
            // Height（Keep Current / Custom）
            com.director.timeline.model.camera.path.OrbitPathClip.HeightMode heightMode = clip.getHeightMode();
            boolean isKeepCurrent = heightMode == com.director.timeline.model.camera.path.OrbitPathClip.HeightMode.KEEP_CURRENT;
            
            if (ImGui.radioButton(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.KEEP_CURRENT_HEIGHT), isKeepCurrent)) {
                if (!isKeepCurrent) {
                    // 切换到 KEEP_CURRENT 模式
                    clip.setHeightMode(com.director.timeline.model.camera.path.OrbitPathClip.HeightMode.KEEP_CURRENT);
                    // 立即缓存当前高度
                    com.director.timeline.playback.camera.CameraRuntime runtime = 
                        com.director.timeline.playback.camera.CameraRuntime.getInstance();
                    com.director.timeline.playback.camera.CameraSample currentSample = runtime.getCurrentSample();
                    if (currentSample != null) {
                        float currentHeight = (float) currentSample.position().y;
                        clip.setCachedHeight(currentHeight);
                    }
                    modified = true;
                }
            }
            sameLineForChoice(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.CUSTOM_HEIGHT));
            if (ImGui.radioButton(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.CUSTOM_HEIGHT), !isKeepCurrent)) {
                if (isKeepCurrent) {
                    // 切换到 ABSOLUTE 模式
                    clip.setHeightMode(com.director.timeline.model.camera.path.OrbitPathClip.HeightMode.ABSOLUTE);
                    // 如果有缓存的高度，使用它；否则使用当前高度值
                    Float cached = clip.getCachedHeight();
                    if (cached != null) {
                        clip.setHeight(cached);
                        heightFloat.set(cached);
                    }
                    modified = true;
                }
            }
            
            if (!isKeepCurrent) {
                // ABSOLUTE 模式：显示高度输入框（使用 dragFloat 便于拖动调整，支持右键重置为环绕中心高度）
                float defaultHeight = (float) clip.getCenter().y;
                PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.HEIGHT_LABEL));
                boolean heightChanged = ImGui.dragFloat("##height", heightFloat.getData(), 0.1f, -1000f, 1000f, "%.1f",
                        imgui.flag.ImGuiSliderFlags.AlwaysClamp);
                observeNumericEdit(heightChanged);
                if (heightChanged) {
                    clip.setHeight(heightFloat.get());
                }
                if (com.director.ui.properties.NumericFieldReset.apply(heightFloat.getData(), defaultHeight)) {
                    clip.setHeight(defaultHeight);
                    modified = true;
                }
                com.director.ui.properties.NumericFieldReset.tip(String.format(java.util.Locale.ROOT, "%.1f", defaultHeight));
            } else {
                // KEEP_CURRENT 模式：显示当前缓存的高度（只读）
                Float cached = clip.getCachedHeight();
                if (cached != null) {
                    ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.HEIGHT_CACHED_FMT, cached));
                } else {
                    ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.HEIGHT_AUTO_HINT));
                }
            }
            
            UITheme.spacingSmall();
            
            // Direction（Clockwise / Counter-clockwise）
            ImGui.text(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.DIRECTION_LABEL));
            boolean clockwise = clip.isClockwise();
            if (ImGui.radioButton(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.CLOCKWISE), clockwise)) {
                if (!clockwise) {
                    clip.setClockwise(true);
                    modified = true;
                }
            }
            ImGui.sameLine();
            if (ImGui.radioButton(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.COUNTER_CLOCKWISE), !clockwise)) {
                if (clockwise) {
                    clip.setClockwise(false);
                    modified = true;
                }
            }
        }
        Card.end();
        
        return modified;
    }

    private static float getDisplayRadius(OrbitPathClip clip) {
        float displayRadius = clip.getRadius();
        try {
            // 尝试从当前摄像机位置实时计算半径（用于显示）
            CameraRuntime runtime =
                CameraRuntime.getInstance();
            CameraSample currentSample = runtime.getCurrentSample();
            if (currentSample != null) {
                Vec3d currentPos = currentSample.position();
                Vec3d c = clip.getCenter();
                double dx = currentPos.x - c.x;
                double dz = currentPos.z - c.z;
                double dist = Math.sqrt(dx * dx + dz * dz);
                if (dist > 1e-3) {
                    displayRadius = (float) dist;
                }
            }
        } catch (Exception e) {
            // 如果获取失败，使用 clip 中的值
        }
        return displayRadius;
    }

    /**
     * 分区 4：角度区间（Start/End Angle，带 Full Orbit 按钮）
     */
    private boolean renderAngleSection(OrbitPathClip clip) {
        boolean modified = false;
        
        // 角度区间微调属低频参数，默认折叠，首屏聚焦注视目标与环绕运动
        if (Card.begin("orbit.angle", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.SECTION_ANGLE), false)) {
            boolean legacyDrive = clip.drive == OrbitPathClip.Drive.LEGACY;
            if (legacyDrive) {
                // ⭐ 快捷按钮：Full Orbit / 90° Sweep / 180° Sweep（仅 LEGACY 模式生效）
                if (ImGui.button(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.FULL_ORBIT_BTN))) {
                    clip.setStartAngle(0f);
                    clip.setEndAngle(360f);
                    startAngleFloat.set(0f);
                    endAngleFloat.set(360f);
                    modified = true;
                }
                sameLineForButton(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.SWEEP_90));
                if (ImGui.button(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.SWEEP_90))) {
                    float currentStart = startAngleFloat.get();
                    clip.setStartAngle(currentStart);
                    clip.setEndAngle(currentStart + 90f);
                    endAngleFloat.set(currentStart + 90f);
                    modified = true;
                }
                sameLineForButton(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.SWEEP_180));
                if (ImGui.button(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.SWEEP_180))) {
                    float currentStart = startAngleFloat.get();
                    clip.setStartAngle(currentStart);
                    clip.setEndAngle(currentStart + 180f);
                    endAngleFloat.set(currentStart + 180f);
                    modified = true;
                }
                UITheme.spacingSmall();
            }
            
            // ⭐ Start Angle 模式选择（From Current Position / Custom Angle）
            com.director.timeline.model.camera.path.OrbitPathClip.StartAngleMode startAngleMode = clip.getStartAngleMode();
            boolean isStartAngleFromCurrent = startAngleMode == com.director.timeline.model.camera.path.OrbitPathClip.StartAngleMode.FROM_CURRENT_POSITION;
            
            if (ImGui.radioButton(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.FROM_CURRENT_ANGLE), isStartAngleFromCurrent)) {
                if (!isStartAngleFromCurrent) {
                    clip.setStartAngleMode(com.director.timeline.model.camera.path.OrbitPathClip.StartAngleMode.FROM_CURRENT_POSITION);
                }
                alignStartAngleFromCurrentCamera(clip);
                modified = true;
            }
            sameLineForChoice(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.CUSTOM_ANGLE));
            if (ImGui.radioButton(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.CUSTOM_ANGLE), !isStartAngleFromCurrent)) {
                if (isStartAngleFromCurrent) {
                    clip.setStartAngleMode(com.director.timeline.model.camera.path.OrbitPathClip.StartAngleMode.CUSTOM);
                    modified = true;
                }
            }
            
            if (isStartAngleFromCurrent) {
                float currentAngle = clip.getStartAngle();
                ImGui.text(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.CURRENT_START_ANGLE_FMT, currentAngle));
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.START_ANGLE_TOOLTIP));
                }
                startAngleFloat.set(currentAngle);
            } else {
                if (Math.abs(startAngleFloat.get() - clip.getStartAngle()) > 0.01f) {
                    startAngleFloat.set(clip.getStartAngle());
                }
                
                PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.START_ANGLE_LABEL));
                boolean startAngleSliderChanged = ImGui.sliderFloat(
                        "##startAngle",
                        startAngleFloat.getData(), 0f, 360f, "%.1f°");
                observeNumericEdit(startAngleSliderChanged);
                if (startAngleSliderChanged) {
                    clip.setStartAngle(startAngleFloat.get());
                }
                if (com.director.ui.properties.NumericFieldReset.apply(startAngleFloat.getData(), 0.0f)) {
                    clip.setStartAngle(0.0f);
                    modified = true;
                }
                com.director.ui.properties.NumericFieldReset.tip("0.0°");
            }
            
            if (legacyDrive) {
                UITheme.spacingSmall();
                if (Math.abs(endAngleFloat.get() - clip.getEndAngle()) > 0.01f) {
                    endAngleFloat.set(clip.getEndAngle());
                }
                
                PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.END_ANGLE_SLIDER));
                boolean endAngleSliderChanged = ImGui.sliderFloat(
                        "##endAngle",
                        endAngleFloat.getData(), 0f, 720f, "%.1f°");
                observeNumericEdit(endAngleSliderChanged);
                if (endAngleSliderChanged) {
                    clip.setEndAngle(endAngleFloat.get());
                }
                if (com.director.ui.properties.NumericFieldReset.apply(endAngleFloat.getData(), 360.0f)) {
                    clip.setEndAngle(360.0f);
                    modified = true;
                }
                com.director.ui.properties.NumericFieldReset.tip("360.0°");
                
                // 与 interpolateOrbitAngle 一致的实际扫过角度显示
                float rawSweep = endAngleFloat.get() - startAngleFloat.get();
                float effectiveSweep;
                if (Math.abs(rawSweep) >= 360f - 0.1f) {
                    effectiveSweep = Math.abs(Math.abs(rawSweep) - 360f) < 0.1f ? 360f : Math.abs(rawSweep);
                } else {
                    float s = rawSweep;
                    while (s > 180f) s -= 360f;
                    while (s < -180f) s += 360f;
                    effectiveSweep = Math.abs(s);
                }
                ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Orbit.ANGLE_RANGE_FMT, effectiveSweep));
            }
        }
        Card.end();
        
        return modified;
    }

    private static String followTr(String key) {
        return CameraPropertyAdapterI18n.tr("gui.director.camera.follow." + key);
    }

    /**
     * 分区 5：驱动模式与螺旋渐变（从 FollowPathClipPropertyAdapter 迁回并接入 observeNumericEdit 合并撤销）
     */
    private boolean renderDriveSection(OrbitPathClip clip) {
        boolean modified = false;
        if (Card.begin("camera.orbit.drive_section", followTr("drive"))) {
            OrbitPathClip.Drive currentDrive = clip.drive;
            PropertyRow.field(followTr("drive"));
            if (ImGui.beginCombo("##orbit_drive_mode", followTr(currentDrive.name()))) {
                try {
                    for (var item : OrbitPathClip.Drive.values()) {
                        if (ImGui.selectable(followTr(item.name()), currentDrive == item) && currentDrive != item) {
                            clip.drive = item;
                            modified = true;
                        }
                    }
                } finally {
                    ImGui.endCombo();
                }
            }

            var animate = new ImBoolean(clip.endRadius != null);
            PropertyRow.label(followTr("animateRadius"));
            if (ImGui.checkbox("##orbit_animate_radius", animate)) {
                clip.endRadius = animate.get() ? Math.clamp(clip.getRadius(), 0.1f, 500f) : null;
                modified = true;
            }
            if (clip.endRadius != null) {
                float[] radius = {clip.endRadius};
                float defaultEndR = Math.clamp(clip.getRadius(), 0.1f, 500f);
                PropertyRow.field(followTr("endRadius"));
                boolean changed = ImGui.dragFloat("##orbit_end_radius", radius, 0.05f, 0.1f, 500f, "%.2f", ImGuiSliderFlags.AlwaysClamp)
                        && Float.isFinite(radius[0]);
                observeNumericEdit(changed);
                if (changed) {
                    clip.endRadius = Math.clamp(radius[0], 0.1f, 500f);
                }
                if (com.director.ui.properties.NumericFieldReset.apply(radius, defaultEndR)) {
                    clip.endRadius = defaultEndR;
                    modified = true;
                }
                com.director.ui.properties.NumericFieldReset.tip(String.format(java.util.Locale.ROOT, "%.2f", defaultEndR));
            }
            float[] height = {clip.heightDelta};
            PropertyRow.field(followTr("heightDelta"));
            boolean heightChanged = ImGui.dragFloat("##orbit_height_delta", height, 0.05f, -500f, 500f, "%.2f", ImGuiSliderFlags.AlwaysClamp)
                    && Float.isFinite(height[0]);
            observeNumericEdit(heightChanged);
            if (heightChanged) {
                clip.heightDelta = Math.clamp(height[0], -500f, 500f);
            }
            if (com.director.ui.properties.NumericFieldReset.apply(height, 0.0f)) {
                clip.heightDelta = 0.0f;
                modified = true;
            }
            com.director.ui.properties.NumericFieldReset.tip("0.00");
            if (clip.drive != OrbitPathClip.Drive.LEGACY) {
                boolean turns = clip.drive == OrbitPathClip.Drive.TURNS;
                float[] value = {turns ? clip.turns : clip.degreesPerSecond};
                float max = turns ? 100f : 720f;
                float defVal = turns ? 1.0f : 45.0f;
                PropertyRow.field(followTr(turns ? "turns" : "speed"));
                boolean driveValChanged = ImGui.dragFloat("##orbit_drive_val", value, turns ? 0.05f : 1f, 0.01f, max, "%.2f", ImGuiSliderFlags.AlwaysClamp)
                        && Float.isFinite(value[0]);
                observeNumericEdit(driveValChanged);
                if (driveValChanged) {
                    if (turns) clip.turns = Math.clamp(value[0], 0.01f, max);
                    else clip.degreesPerSecond = Math.clamp(value[0], 0.01f, max);
                }
                if (com.director.ui.properties.NumericFieldReset.apply(value, defVal)) {
                    if (turns) clip.turns = defVal;
                    else clip.degreesPerSecond = defVal;
                    modified = true;
                }
                com.director.ui.properties.NumericFieldReset.tip(turns ? "1.00" : "45.00");
                ImGui.textDisabled(followTr("ignoreEnd"));
            }
        }
        Card.end();
        return modified;
    }
    
    
    /**
     * 处理世界拾取（在 UI 渲染后检查鼠标点击）
     * 
     * <p>注意：这个方法在 renderProperties 中调用，但实际的鼠标点击检测
     * 应该在外部系统（如 MouseMixin 或专门的拾取管理器）中处理。
     * 这里只做状态检查和提示显示。
     */
    private boolean handleWorldPick(OrbitPathClip clip) {
        if (currentPickMode == PickMode.NONE || pickingClip != clip) {
            return false;
        }
        
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.player == null) {
            return false;
        }
        
        // ⭐ 使用 GLFW 检查 ESC 取消拾取或鼠标左键按下（edge trigger）
        long windowHandle = client.getWindow().getHandle();
        if (org.lwjgl.glfw.GLFW.glfwGetKey(windowHandle, org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) == org.lwjgl.glfw.GLFW.GLFW_PRESS) {
            currentPickMode = PickMode.NONE;
            pickingClip = null;
            return false;
        }
        int leftButtonState = org.lwjgl.glfw.GLFW.glfwGetMouseButton(windowHandle, org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT);
        boolean currentLeftMouseDown = (leftButtonState == org.lwjgl.glfw.GLFW.GLFW_PRESS);
        
        // Sync edge while over UI so sticky WantCapture cannot permanently eat the press.
        if (com.director.core.DirectorServices.get().imgui().isPointerOverDirectorUi()) {
            lastLeftMouseDown = currentLeftMouseDown;
            return false;
        }
        boolean justPressed = currentLeftMouseDown && !lastLeftMouseDown;
        lastLeftMouseDown = currentLeftMouseDown;

        if (justPressed) {
            // 获取射线命中结果
            BlockHitResult hit = com.director.client.input.DirectorInputSystem.getCurrentRay();
            if (hit == null && client.crosshairTarget instanceof BlockHitResult crosshairHit) {
                hit = crosshairHit;
            }
            
            if (hit != null && hit.getType() == HitResult.Type.BLOCK) {
                BlockPos blockPos = hit.getBlockPos();
                // ⭐ 计算方块中心：BlockPos 转 Vec3d 中心坐标
                Vec3d blockCenter = new Vec3d(
                    blockPos.getX() + 0.5,
                    blockPos.getY() + 0.5,
                    blockPos.getZ() + 0.5
                );
                
                boolean center = currentPickMode == PickMode.PICK_CENTER;
                Vec3d previous = center ? clip.getCenter() : clip.getLookAt();
                currentPickMode = PickMode.NONE;
                pickingClip = null;
                if (blockCenter.equals(previous)) return false;
                if (center) {
                    clip.setCenter(blockCenter);
                } else {
                    clip.setLookAt(blockCenter);
                }
                return true;
            }
        }
        return false;
    }
    
    /**
     * 同步缓存值（从 clip 读取最新值）
     */
    private void syncCacheFromClip(OrbitPathClip clip) {
        if (radiusFloat.get() != clip.getRadius()) {
            radiusFloat.set(clip.getRadius());
        }
        // ⭐ 高度：只在 ABSOLUTE 模式下同步
        if (clip.getHeightMode() == com.director.timeline.model.camera.path.OrbitPathClip.HeightMode.ABSOLUTE) {
            if (heightFloat.get() != clip.getHeight()) {
                heightFloat.set(clip.getHeight());
            }
        }
        if (startAngleFloat.get() != clip.getStartAngle()) {
            startAngleFloat.set(clip.getStartAngle());
        }
        if (endAngleFloat.get() != clip.getEndAngle()) {
            endAngleFloat.set(clip.getEndAngle());
        }
    }
    
    /**
     * 从当前玩家视角捕获环绕参数。
     *
     * <p>只更新 OrbitPathClip 的数值，不触发时间线预览，避免镜头跳变。
     *
     * @return 是否成功捕获
     */
    private boolean captureFromCurrentView(OrbitPathClip clip) {
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            CameraRuntime runtime = CameraRuntime.getInstance();

            // 时间线接管时先释放，确保读到的是玩家正在看的画面
            if (!runtime.isPlayerOwner()) {
                TimelineCameraController.getInstance().releaseCameraToPlayer();
            }

            CameraSample sample = null;
            if (client != null) {
                sample = CameraAccessor.sampleFromGameCamera(client);
            }
            if (sample == null) {
                sample = runtime.getCurrentSample();
            }
            if (sample == null || sample == CameraSample.EMPTY) {
                LOGGER.warn("[OrbitPathClipPropertyAdapter] 无法获取当前摄像机状态，无法捕获");
                return false;
            }

            Vec3d cameraPos = sample.position();
            CameraPathEnterContext ctx = new CameraPathEnterContext(cameraPos, sample.yaw(), sample.pitch());
            Vec3d orbitCenter = OrbitCenterResolver.resolve(client, ctx);

            clip.alignFromCurrentCamera(ctx, orbitCenter);
            return true;
        } catch (Exception e) {
            LOGGER.error("[OrbitPathClipPropertyAdapter] 从当前视角捕获失败", e);
            return false;
        }
    }

    /**
     * ⭐ 从当前摄像机状态立即对齐起始角（UI 主动调用）
     * 
     * <p>当用户在属性面板中切换到 "From Current Camera Position" 模式时，
     * 立即使用当前摄像机状态重新计算起始角，而不需要等待 onEnter()。
     * 
     * @param clip 要对齐的 OrbitPathClip
     */
    private void alignStartAngleFromCurrentCamera(OrbitPathClip clip) {
        try {
            // 从 CameraRuntime 获取当前摄像机状态
            CameraRuntime runtime = CameraRuntime.getInstance();
            CameraSample currentSample = runtime.getCurrentSample();
            
            if (currentSample == null) {
                LOGGER.warn("[OrbitPathClipPropertyAdapter] 无法获取当前摄像机状态，无法对齐起始角");
                return;
            }

            Vec3d currentPos = currentSample.position();

            // 从 yaw/pitch 计算 lookAt（与 CameraTrackSampler 中的逻辑一致）
            double yawRad = Math.toRadians(currentSample.yaw());
            double pitchRad = Math.toRadians(currentSample.pitch());
            double cosPitch = Math.cos(pitchRad);
            Vec3d currentLookAt = currentPos.add(
                -Math.sin(yawRad) * cosPitch * 10.0,  // 向前看 10 个单位
                -Math.sin(pitchRad) * 10.0,
                Math.cos(yawRad) * cosPitch * 10.0
            );

            // 构造 CameraPathEnterContext
            CameraPathEnterContext ctx = new CameraPathEnterContext(currentPos, currentLookAt);

            // 调用对齐方法
            clip.alignStartAngleFromCamera(ctx);
            
            // ⭐ 同步更新 UI 缓存值，确保滑动条显示正确的值
            startAngleFloat.set(clip.getStartAngle());
            endAngleFloat.set(clip.getEndAngle());
            
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[OrbitPathClipPropertyAdapter] 已从当前摄像机状态对齐起始角: {}°", clip.getStartAngle());
            }
        } catch (Exception e) {
            LOGGER.error("[OrbitPathClipPropertyAdapter] 对齐起始角时发生错误", e);
        }
    }

    /**
     * ⭐ 从当前摄像机状态立即对齐半径（UI 主动调用）
     */
    private void alignRadiusFromCurrentCamera(OrbitPathClip clip) {
        try {
            // 从 CameraRuntime 获取当前摄像机状态
            CameraRuntime runtime = CameraRuntime.getInstance();
            CameraSample currentSample = runtime.getCurrentSample();
            
            if (currentSample == null) {
                LOGGER.warn("[OrbitPathClipPropertyAdapter] 无法获取当前摄像机状态，无法对齐半径");
                return;
            }
            
            Vec3d currentPos = currentSample.position();
            
            // 从 yaw/pitch 计算 lookAt（与 CameraTrackSampler 中的逻辑一致）
            double yawRad = Math.toRadians(currentSample.yaw());
            double pitchRad = Math.toRadians(currentSample.pitch());
            double cosPitch = Math.cos(pitchRad);
            Vec3d currentLookAt = currentPos.add(
                -Math.sin(yawRad) * cosPitch * 10.0,  // 向前看 10 个单位
                -Math.sin(pitchRad) * 10.0,
                Math.cos(yawRad) * cosPitch * 10.0
            );
            
            // 构造 CameraPathEnterContext
            CameraPathEnterContext ctx = new CameraPathEnterContext(currentPos, currentLookAt);
            
            // 调用对齐方法
            clip.alignRadiusFromCamera(ctx);
            
            // ⭐ 同步更新 UI 缓存值，确保滑动条显示正确的值
            radiusFloat.set(clip.getRadius());
            
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[OrbitPathClipPropertyAdapter] 已从当前摄像机状态对齐半径: {} blocks", clip.getRadius());
            }
        } catch (Exception e) {
            LOGGER.error("[OrbitPathClipPropertyAdapter] 对齐半径时发生错误", e);
        }
    }
    
    /**
     * ⭐ 检查播放头是否在当前 clip 的时间范围内
     * 
     * @param clip 要检查的 OrbitPathClip
     * @return 如果播放头在 clip 的时间范围内返回 true，否则返回 false
     */
    private boolean isPlayheadOnClip(OrbitPathClip clip) {
        TimelineModel timelineModel = DirectorServices.get().containerTimeline().getTimelineModel();
        if (timelineModel == null) {
            return false;
        }
        
        float currentTime = timelineModel.getCurrentTime();
        float clipStartTime = clip.getStartTime();
        float clipEndTime = clip.getEndTime();
        
        // 检查播放头是否在 clip 的时间范围内（包含边界）
        return currentTime >= clipStartTime && currentTime <= clipEndTime;
    }
    
    /**
     * ⭐ 实时预览：当参数被修改且播放头在 clip 上时，立即更新摄像机
     * 
     * @param clip 要预览的 OrbitPathClip
     */
    private void updateCameraPreview(OrbitPathClip clip) {
        try {
            TimelineModel timelineModel = DirectorServices.get().containerTimeline().getTimelineModel();
            if (timelineModel == null) {
                return;
            }
            
            TimelineCameraController controller = TimelineCameraController.getInstance();

            // ⭐ 使用 TimelineCameraController 的 previewAt() 来实时预览
            // previewAt() 会自动处理采样和应用，适用于所有状态（静止/播放/scrubbing）
            float currentTime = timelineModel.getCurrentTime();
            controller.previewAt(currentTime);
            
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[OrbitPathClipPropertyAdapter] 实时预览更新摄像机 @ {}s (clip: {} - {})", 
                    currentTime, clip.getStartTime(), clip.getEndTime());
            }
        } catch (Exception e) {
            LOGGER.error("[OrbitPathClipPropertyAdapter] 实时预览更新摄像机时发生错误", e);
        }
    }
}
