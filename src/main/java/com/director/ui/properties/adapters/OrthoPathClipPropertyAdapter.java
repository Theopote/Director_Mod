package com.director.ui.properties.adapters;

import com.director.client.camera.BlueprintOverlayLayout;
import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.export.video.VideoExportManager;
import com.director.export.video.VideoExportSettings;
import com.director.i18n.DirectorI18n;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.camera.CameraProjectionMode;
import com.director.timeline.model.camera.path.BlueprintOverlayConfig;
import com.director.timeline.model.camera.path.OrthoPathClip;
import com.director.timeline.model.camera.path.OrthoViewPreset;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.NumericFieldReset;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.type.ImBoolean;
import imgui.type.ImInt;
import imgui.type.ImString;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * OrthoPathClipPropertyAdapter — 正交投影相机片段属性面板（Phase 3.0）。
 *
 * <p>提供真正交 / 光影兼容超长焦切换、平面/立面/轴测/剖面四视图预设、
 * 容器/选区包围盒一键对齐、浅色图纸/深色蓝图双主题配置以及一键 PNG 图纸导出。</p>
 */
public final class OrthoPathClipPropertyAdapter implements IPropertyAdapter<OrthoPathClip> {

    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");
    private static Path lastBlueprintExportDir;
    private static final int[] EXPORT_SHORT_EDGES = { 1080, 1440, 2160 };

    private final ImInt modeIdx = new ImInt(0);
    private final ImInt themeIdx = new ImInt(0);
    private final ImInt exportResIdx = new ImInt(0);
    private final ImBoolean manualClipping = new ImBoolean(false);
    private final ImBoolean waterFillEnabled = new ImBoolean(false);
    private final ImBoolean hideCloudsBox = new ImBoolean(false);
    private final ImBoolean bpEnabled = new ImBoolean(true);
    private final ImBoolean bpBorder = new ImBoolean(true);
    private final ImBoolean bpScaleBar = new ImBoolean(true);
    private final ImBoolean bpNorth = new ImBoolean(true);
    private final ImBoolean bpTitleBlock = new ImBoolean(true);
    private final ImString titleBuf = new ImString(128);
    private final ImString subtitleBuf = new ImString(128);
    private OrthoPathClip editingClip;
    private boolean titleActive;
    private boolean subtitleActive;

    private static String tr(String key) {
        return DirectorI18n.translate(key);
    }

    /**
     * 构造 ImGui 数值控件的 C printf 格式串（如 "%.1f 格"）。
     * 不能把 "%.1f" 放进 Minecraft lang JSON：Language.load() 会将 %.1f 重写为 %s，
     * 传给 ImGui.dragFloat 后会触发原生 msvcrt.dll %s 解引用崩溃。
     */
    static String blocksFormat(String numberFormat) {
        String unit = tr("gui.director.camera.ortho.unit.blocks");
        if (unit == null || unit.isEmpty() || unit.equals("gui.director.camera.ortho.unit.blocks")) {
            unit = "blocks";
        }
        return numberFormat + " " + unit.replace("%", "%%");
    }

    @Override
    public Class<OrthoPathClip> getTargetType() {
        return OrthoPathClip.class;
    }

    @Override
    public boolean renderProperties(OrthoPathClip clip) {
        if (clip == null) {
            editingClip = null;
            UITheme.label(tr("gui.director.camera.ortho.none"), UITheme.DarkTheme.TEXT_DISABLED);
            return false;
        }
        if (editingClip != clip) {
            editingClip = clip;
            titleActive = false;
            subtitleActive = false;
        }

        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        TimelineTrack ownerTrack = model != null ? findOwnerTrack(model, clip) : null;
        float trackAspect = resolveTrackAspect(ownerTrack);
        boolean trackLocked = ownerTrack != null && ownerTrack.isLocked();
        boolean playing = model != null && model.isPlaying();
        boolean scrubbing = model != null && model.isScrubbing();
        boolean exporting = VideoExportManager.getInstance().isExporting();
        boolean locked = trackLocked || playing || scrubbing || exporting;
        OrthoPathClip.OrthoKeyframe selectedKf = findSelectedKeyframe(model, clip);
        float playhead = selectedKf != null
                ? selectedKf.getTime()
                : clampEditTimeInsideClip(clip, model != null ? model.getCurrentTime() : clip.getStartTime());
        OrthoPathClip.SampledState live = clip.sampleState(playhead);

        boolean modified = false;
        String modeSubtitle = tr(clip.getProjectionMode() == CameraProjectionMode.SHADER_COMPAT_TELEPHOTO
                ? "gui.director.camera.ortho.mode.telephoto"
                : "gui.director.camera.ortho.mode.true_ortho");
        CameraInspectorSupport.renderPathClipHeader(clip, tr("gui.director.camera.ortho.title"), modeSubtitle);
        CameraInspectorSupport.renderDisabledReason(ownerTrack);
        CameraInspectorSupport.renderPathClipPreviewBar(clip, ownerTrack, "ortho");

        // ==================== 0. 顶部关键帧快捷栏（免滚动直接打关键帧） ====================
        ImGui.beginDisabled(locked);
        try {
            float topAvail = ImGui.getContentRegionAvailX();
            float topSpacing = ImGui.getStyle().getItemSpacingX();
            float topHalfW = Math.max(UITheme.scaled(60f), (topAvail - topSpacing) * 0.5f);
            if (ImGui.button("+ " + tr("gui.director.camera.ortho.kf.add_current") + "##orthoTopAddKf", topHalfW, UITheme.Spacing.BUTTON_HEIGHT)) {
                addKeyframeAtPlayhead(model, clip, playhead, live);
                modified = true;
            }
            ImGui.sameLine();
            if (ImGui.button(tr("gui.director.camera.ortho.kf.capture_view") + "##orthoTopCaptureKf", topHalfW, UITheme.Spacing.BUTTON_HEIGHT)) {
                captureViewKeyframe(model, clip, playhead, live);
                modified = true;
            }
        } finally {
            ImGui.endDisabled();
        }
        ImGui.spacing();

        float btnH = UITheme.Spacing.BUTTON_HEIGHT;

        // ==================== 1. 投影与视图预设（默认展开） ====================
        if (Card.begin("ortho.projection", tr("gui.director.camera.ortho.section.projection_presets"), true)) {
            ImGui.beginDisabled(locked);
            try {
                modeIdx.set(clip.getProjectionMode() == CameraProjectionMode.SHADER_COMPAT_TELEPHOTO ? 1 : 0);
                String[] modes = {
                        tr("gui.director.camera.ortho.mode.true_ortho"),
                        tr("gui.director.camera.ortho.mode.telephoto")
                };
                PropertyRow.field(tr("gui.director.camera.ortho.projection_mode"));
                if (ImGui.combo("##orthoMode", modeIdx, modes)) {
                    CameraProjectionMode next = modeIdx.get() == 1
                            ? CameraProjectionMode.SHADER_COMPAT_TELEPHOTO
                            : CameraProjectionMode.TRUE_ORTHO;
                    if (next != clip.getProjectionMode()) {
                        OrthoPathClip before = clip.copy();
                        clip.setProjectionMode(next);
                        commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.projection_mode"));
                        modified = true;
                    }
                }
                if (clip.getProjectionMode() == CameraProjectionMode.TRUE_ORTHO) {
                    InlineNotice.draw(InlineNotice.Level.INFO, tr("gui.director.camera.ortho.hint.true_ortho"));
                } else {
                    float[] fov = { clip.getTelephotoFov() };
                    PropertyRow.field(tr("gui.director.camera.ortho.telephoto_fov"));
                    if (ImGui.sliderFloat("##teleFov", fov, OrthoPathClip.MIN_TELEPHOTO_FOV,
                            OrthoPathClip.MAX_TELEPHOTO_FOV, "%.1f°")) {
                        clip.setTelephotoFov(fov[0]);
                        refreshPreview(model);
                        modified = true;
                    }
                    if (NumericFieldReset.apply(fov, OrthoPathClip.DEFAULT_TELEPHOTO_FOV)) {
                        OrthoPathClip before = clip.copy();
                        clip.setTelephotoFov(fov[0]);
                        commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.reset_param"));
                        modified = true;
                    }
                    NumericFieldReset.tip("2.0°");
                    InlineNotice.draw(InlineNotice.Level.INFO, tr("gui.director.camera.ortho.hint.telephoto"));
                }

                ImGui.separator();
                float avail = ImGui.getContentRegionAvailX();
                float spacingX = ImGui.getStyle().getItemSpacingX();
                float btnW = Math.max(UITheme.scaled(40f), (avail - spacingX * 3f) / 4.0f);
                if (ImGui.button(tr("gui.director.camera.ortho.preset.plan") + "##presetPlan", btnW, btnH)) {
                    applyPresetWithUndo(model, clip, OrthoViewPreset.PLAN_TOP);
                    modified = true;
                }
                ImGui.sameLine();
                if (ImGui.button(tr("gui.director.camera.ortho.preset.elevation_south") + "##presetElev", btnW, btnH)) {
                    applyPresetWithUndo(model, clip, OrthoViewPreset.ELEVATION_SOUTH);
                    modified = true;
                }
                ImGui.sameLine();
                if (ImGui.button(tr("gui.director.camera.ortho.preset.axonometric_sw") + "##presetAxon", btnW, btnH)) {
                    applyPresetWithUndo(model, clip, OrthoViewPreset.AXONOMETRIC_SW);
                    modified = true;
                }
                ImGui.sameLine();
                if (ImGui.button(tr("gui.director.camera.ortho.preset.section") + "##presetSec", btnW, btnH)) {
                    applyPresetWithUndo(model, clip, OrthoViewPreset.SECTION_FRONT);
                    modified = true;
                }

                // 立面四向 / 轴测四象限子行（中文化方向标签）
                if (clip.getViewPreset().isElevation()) {
                    if (ImGui.button(tr("gui.director.camera.ortho.dir.n") + "##dirN", btnW, btnH)) { applyPresetWithUndo(model, clip, OrthoViewPreset.ELEVATION_NORTH); modified = true; }
                    ImGui.sameLine();
                    if (ImGui.button(tr("gui.director.camera.ortho.dir.s") + "##dirS", btnW, btnH)) { applyPresetWithUndo(model, clip, OrthoViewPreset.ELEVATION_SOUTH); modified = true; }
                    ImGui.sameLine();
                    if (ImGui.button(tr("gui.director.camera.ortho.dir.e") + "##dirE", btnW, btnH)) { applyPresetWithUndo(model, clip, OrthoViewPreset.ELEVATION_EAST); modified = true; }
                    ImGui.sameLine();
                    if (ImGui.button(tr("gui.director.camera.ortho.dir.w") + "##dirW", btnW, btnH)) { applyPresetWithUndo(model, clip, OrthoViewPreset.ELEVATION_WEST); modified = true; }
                } else if (clip.getViewPreset().isAxonometric()) {
                    if (ImGui.button(tr("gui.director.camera.ortho.dir.sw") + "##dirSW", btnW, btnH)) { applyPresetWithUndo(model, clip, OrthoViewPreset.AXONOMETRIC_SW); modified = true; }
                    ImGui.sameLine();
                    if (ImGui.button(tr("gui.director.camera.ortho.dir.se") + "##dirSE", btnW, btnH)) { applyPresetWithUndo(model, clip, OrthoViewPreset.AXONOMETRIC_SE); modified = true; }
                    ImGui.sameLine();
                    if (ImGui.button(tr("gui.director.camera.ortho.dir.ne") + "##dirNE", btnW, btnH)) { applyPresetWithUndo(model, clip, OrthoViewPreset.AXONOMETRIC_NE); modified = true; }
                    ImGui.sameLine();
                    if (ImGui.button(tr("gui.director.camera.ortho.dir.nw") + "##dirNW", btnW, btnH)) { applyPresetWithUndo(model, clip, OrthoViewPreset.AXONOMETRIC_NW); modified = true; }
                }

                float halfW = Math.max(UITheme.scaled(60f), (avail - spacingX) * 0.5f);
                Container selectedContainer = DirectorServices.get().containers().getSelectedContainer();
                boolean hasContainerBlocks = selectedContainer != null && selectedContainer.getTotalBlockCount() > 0;
                ImGui.beginDisabled(!hasContainerBlocks);
                try {
                    if (ImGui.button(tr("gui.director.camera.ortho.align_container") + "##alignContainer", halfW, btnH) && hasContainerBlocks) {
                        Box bounds = computeContainerBounds(selectedContainer);
                        if (bounds != null) {
                            OrthoPathClip before = clip.copy();
                            clip.setAlignedContainerId(selectedContainer.getId());
                            clip.fitToBox(bounds, trackAspect);
                            syncActiveKeyframeIfAnimated(clip, playhead);
                            commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.align_container"));
                            modified = true;
                        }
                    }
                } finally {
                    ImGui.endDisabled();
                }
                ImGui.sameLine();
                Set<BlockPos> selectionBlocks = DirectorServices.get().selection().getSelectionSet().asUnmodifiableSet();
                boolean hasSelectionBlocks = selectionBlocks != null && !selectionBlocks.isEmpty();
                ImGui.beginDisabled(!hasSelectionBlocks);
                try {
                    if (ImGui.button(tr("gui.director.camera.ortho.align_selection") + "##alignSelection", halfW, btnH) && hasSelectionBlocks) {
                        Box bounds = computeBlockBounds(selectionBlocks);
                        if (bounds != null) {
                            OrthoPathClip before = clip.copy();
                            clip.fitToBox(bounds, trackAspect);
                            syncActiveKeyframeIfAnimated(clip, playhead);
                            commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.align_selection"));
                            modified = true;
                        }
                    }
                } finally {
                    ImGui.endDisabled();
                }
            } finally {
                ImGui.endDisabled();
            }
        }
        Card.end();

        // ==================== 2. 构图与微调（默认展开） ====================
        if (Card.begin("ortho.framing", tr("gui.director.camera.ortho.section.framing"), true)) {
            ImGui.beginDisabled(locked);
            try {
                float spacingX = ImGui.getStyle().getItemSpacingX();

                float[] halfH = { live.orthoHalfHeight() };
                float dragSpeed = Math.max(0.25f, live.orthoHalfHeight() * 0.02f);
                PropertyRow.field(tr("gui.director.camera.ortho.half_height"));
                if (ImGui.dragFloat("##orthoHalfH", halfH, dragSpeed, OrthoPathClip.MIN_ORTHO_HALF_HEIGHT,
                        OrthoPathClip.MAX_ORTHO_HALF_HEIGHT, blocksFormat("%.1f"))) {
                    applyLiveChange(clip, playhead, live.targetCenter(), live.yaw(), live.pitch(),
                            halfH[0], clip.isManualClippingPlanes(), live.nearPlane(), live.farPlane());
                    refreshPreview(model, playhead);
                    modified = true;
                }
                if (NumericFieldReset.apply(halfH, OrthoPathClip.DEFAULT_ORTHO_HALF_HEIGHT)) {
                    OrthoPathClip before = clip.copy();
                    applyLiveChange(clip, playhead, live.targetCenter(), live.yaw(), live.pitch(),
                            halfH[0], clip.isManualClippingPlanes(), live.nearPlane(), live.farPlane());
                    commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.reset_param"));
                    modified = true;
                }
                NumericFieldReset.tip("16.0");

                // 快捷视野缩放（0.5x 放大细节 / 2x 扩大范围）
                PropertyRow.field(tr("gui.director.camera.ortho.quick_zoom"));
                float zoomAvail = ImGui.getContentRegionAvailX();
                float zoomBtnW = Math.max(UITheme.scaled(36f), (zoomAvail - spacingX) * 0.5f);
                if (ImGui.button("0.5x (-)##orthoZoomIn", zoomBtnW, btnH)) {
                    OrthoPathClip before = clip.copy();
                    applyLiveChange(clip, playhead, live.targetCenter(), live.yaw(), live.pitch(),
                            live.orthoHalfHeight() * 0.5f, clip.isManualClippingPlanes(), live.nearPlane(), live.farPlane());
                    commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.zoom_in"));
                    modified = true;
                }
                ImGui.sameLine();
                if (ImGui.button("2.0x (+)##orthoZoomOut", zoomBtnW, btnH)) {
                    OrthoPathClip before = clip.copy();
                    applyLiveChange(clip, playhead, live.targetCenter(), live.yaw(), live.pitch(),
                            live.orthoHalfHeight() * 2.0f, clip.isManualClippingPlanes(), live.nearPlane(), live.farPlane());
                    commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.zoom_out"));
                    modified = true;
                }

                // 屏幕方向平移（按当前视口半高的 25% 平移）
                PropertyRow.field(tr("gui.director.camera.ortho.screen_pan"));
                float panAvail = ImGui.getContentRegionAvailX();
                float panBtnW = Math.max(UITheme.scaled(28f), (panAvail - spacingX * 3f) * 0.25f);
                float panStep = Math.max(1.0f, live.orthoHalfHeight() * 0.25f);
                if (ImGui.button("←##panL", panBtnW, btnH)) {
                    OrthoPathClip before = clip.copy();
                    Vec3d nextCenter = live.targetCenter().add(OrthoViewPreset.rightFromYawPitch(live.yaw(), live.pitch()).multiply(-panStep));
                    applyLiveChange(clip, playhead, nextCenter, live.yaw(), live.pitch(),
                            live.orthoHalfHeight(), clip.isManualClippingPlanes(), live.nearPlane(), live.farPlane());
                    commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.pan"));
                    modified = true;
                }
                ImGui.sameLine();
                if (ImGui.button("↑##panU", panBtnW, btnH)) {
                    OrthoPathClip before = clip.copy();
                    Vec3d nextCenter = live.targetCenter().add(OrthoViewPreset.upFromYawPitch(live.yaw(), live.pitch()).multiply(panStep));
                    applyLiveChange(clip, playhead, nextCenter, live.yaw(), live.pitch(),
                            live.orthoHalfHeight(), clip.isManualClippingPlanes(), live.nearPlane(), live.farPlane());
                    commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.pan"));
                    modified = true;
                }
                ImGui.sameLine();
                if (ImGui.button("↓##panD", panBtnW, btnH)) {
                    OrthoPathClip before = clip.copy();
                    Vec3d nextCenter = live.targetCenter().add(OrthoViewPreset.upFromYawPitch(live.yaw(), live.pitch()).multiply(-panStep));
                    applyLiveChange(clip, playhead, nextCenter, live.yaw(), live.pitch(),
                            live.orthoHalfHeight(), clip.isManualClippingPlanes(), live.nearPlane(), live.farPlane());
                    commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.pan"));
                    modified = true;
                }
                ImGui.sameLine();
                if (ImGui.button("→##panR", panBtnW, btnH)) {
                    OrthoPathClip before = clip.copy();
                    Vec3d nextCenter = live.targetCenter().add(OrthoViewPreset.rightFromYawPitch(live.yaw(), live.pitch()).multiply(panStep));
                    applyLiveChange(clip, playhead, nextCenter, live.yaw(), live.pitch(),
                            live.orthoHalfHeight(), clip.isManualClippingPlanes(), live.nearPlane(), live.farPlane());
                    commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.pan"));
                    modified = true;
                }

                float[] pullbackArr = { clip.getPullbackDistance() };
                PropertyRow.field(tr("gui.director.camera.ortho.pullback_distance"));
                if (ImGui.dragFloat("##orthoPullback", pullbackArr, Math.max(1.0f, clip.getPullbackDistance() * 0.02f),
                        16.0f, 4096.0f, blocksFormat("%.0f"))) {
                    clip.setPullbackDistance(pullbackArr[0]);
                    refreshPreview(model, playhead);
                    modified = true;
                }
                if (NumericFieldReset.apply(pullbackArr, 64.0f)) {
                    OrthoPathClip before = clip.copy();
                    clip.setPullbackDistance(pullbackArr[0]);
                    commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.reset_param"));
                    modified = true;
                }
                NumericFieldReset.tip("64");

                // 实时显示正交摄像机世界坐标，并在落入虚空/实心方块或近裁切面越过目标时给出警告
                Vec3d camPos = live.cameraPosition();
                PropertyRow.value(tr("gui.director.camera.ortho.camera_world_pos"),
                        String.format(java.util.Locale.ROOT, "%.1f, %.1f, %.1f", camPos.x, camPos.y, camPos.z));
                MinecraftClient mcCheck = MinecraftClient.getInstance();
                if (mcCheck != null && mcCheck.world != null) {
                    if (camPos.y < mcCheck.world.getBottomY()) {
                        InlineNotice.draw(InlineNotice.Level.WARNING, tr("gui.director.camera.ortho.warn.below_world"));
                    } else if (camPos.y > mcCheck.world.getTopYInclusive() + OrthoPathClip.HIGH_ALTITUDE_WARN_MARGIN) {
                        InlineNotice.draw(InlineNotice.Level.WARNING, tr("gui.director.camera.ortho.warn.above_world"));
                    } else {
                        BlockPos camBlock = BlockPos.ofFloored(camPos.x, camPos.y, camPos.z);
                        if (mcCheck.world.isChunkLoaded(camBlock.getX() >> 4, camBlock.getZ() >> 4)
                                && mcCheck.world.getBlockState(camBlock).isOpaqueFullCube()) {
                            InlineNotice.draw(InlineNotice.Level.WARNING, tr("gui.director.camera.ortho.warn.inside_block"));
                        }
                    }
                }
                if (clip.isManualClippingPlanes()
                        && live.nearPlane() >= (float) camPos.distanceTo(live.targetCenter())) {
                    InlineNotice.draw(InlineNotice.Level.WARNING, tr("gui.director.camera.ortho.warn.near_past_target"));
                }
                if (mcCheck != null && mcCheck.options != null) {
                    float renderDistBlocks = mcCheck.options.getClampedViewDistance() * 16.0f;
                    if (live.orthoHalfHeight() > renderDistBlocks) {
                        InlineNotice.draw(InlineNotice.Level.INFO, tr("gui.director.camera.ortho.warn.exceeds_render_distance"));
                    }
                }

                float[] padPct = { clip.getFramingPadding() * 100.0f };
                PropertyRow.field(tr("gui.director.camera.ortho.padding"));
                if (ImGui.sliderFloat("##orthoPad", padPct, 0.0f, 45.0f, "%.0f%%")) {
                    clip.setFramingPadding(padPct[0] / 100.0f);
                    modified = true;
                }
                if (NumericFieldReset.apply(padPct, OrthoPathClip.DEFAULT_FRAMING_PADDING * 100.0f)) {
                    OrthoPathClip before = clip.copy();
                    clip.setFramingPadding(padPct[0] / 100.0f);
                    commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.reset_param"));
                    modified = true;
                }
                NumericFieldReset.tip("15%");

                Vec3d center = live.targetCenter();
                float[] pos = { (float) center.x, (float) center.y, (float) center.z };
                PropertyRow.field(tr("gui.director.camera.ortho.target_center"));
                if (ImGui.dragFloat3("##orthoCenter", pos, 0.25f, -30_000_000f, 30_000_000f, "%.1f")) {
                    double clampedY = (mcCheck != null && mcCheck.world != null)
                            ? OrthoPathClip.clampTargetYForWorld(pos[1], mcCheck.world.getBottomY(), mcCheck.world.getTopYInclusive())
                            : OrthoPathClip.clampTargetY(pos[1]);
                    applyLiveChange(clip, playhead, new Vec3d(pos[0], clampedY, pos[2]), live.yaw(), live.pitch(),
                            live.orthoHalfHeight(), clip.isManualClippingPlanes(), live.nearPlane(), live.farPlane());
                    refreshPreview(model, playhead);
                    modified = true;
                }

                float[] yawArr = { live.yaw() };
                PropertyRow.field(tr("gui.director.camera.ortho.yaw"));
                if (ImGui.dragFloat("##orthoYaw", yawArr, 0.5f, -180.0f, 180.0f, "%.1f°")) {
                    applyLiveChange(clip, playhead, live.targetCenter(), yawArr[0], live.pitch(),
                            live.orthoHalfHeight(), clip.isManualClippingPlanes(), live.nearPlane(), live.farPlane());
                    refreshPreview(model, playhead);
                    modified = true;
                }
                float defaultYaw = clip.getViewPreset().defaultYaw();
                if (NumericFieldReset.apply(yawArr, defaultYaw)) {
                    OrthoPathClip before = clip.copy();
                    applyLiveChange(clip, playhead, live.targetCenter(), yawArr[0], live.pitch(),
                            live.orthoHalfHeight(), clip.isManualClippingPlanes(), live.nearPlane(), live.farPlane());
                    commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.reset_param"));
                    modified = true;
                }
                NumericFieldReset.tip(String.format(java.util.Locale.ROOT, "%.1f°", defaultYaw));

                float[] pitchArr = { live.pitch() };
                PropertyRow.field(tr("gui.director.camera.ortho.pitch"));
                if (ImGui.dragFloat("##orthoPitch", pitchArr, 0.5f, -89.9f, 89.9f, "%.1f°")) {
                    applyLiveChange(clip, playhead, live.targetCenter(), live.yaw(), pitchArr[0],
                            live.orthoHalfHeight(), clip.isManualClippingPlanes(), live.nearPlane(), live.farPlane());
                    refreshPreview(model, playhead);
                    modified = true;
                }
                float defaultPitch = clip.getViewPreset().defaultPitch();
                if (NumericFieldReset.apply(pitchArr, defaultPitch)) {
                    OrthoPathClip before = clip.copy();
                    applyLiveChange(clip, playhead, live.targetCenter(), live.yaw(), pitchArr[0],
                            live.orthoHalfHeight(), clip.isManualClippingPlanes(), live.nearPlane(), live.farPlane());
                    commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.reset_param"));
                    modified = true;
                }
                NumericFieldReset.tip(String.format(java.util.Locale.ROOT, "%.1f°", defaultPitch));
            } finally {
                ImGui.endDisabled();
            }
        }
        Card.end();

        // ==================== 3. 裁切与渲染增强（默认折叠） ====================
        if (Card.begin("ortho.clipping_render", tr("gui.director.camera.ortho.section.clipping_render"), false)) {
            ImGui.beginDisabled(locked);
            try {
                manualClipping.set(clip.isManualClippingPlanes());
                if (ImGui.checkbox(tr("gui.director.camera.ortho.manual_clipping"), manualClipping)) {
                    OrthoPathClip before = clip.copy();
                    applyLiveChange(clip, playhead, live.targetCenter(), live.yaw(), live.pitch(),
                            live.orthoHalfHeight(), manualClipping.get(), live.nearPlane(), live.farPlane());
                    commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.manual_clipping"));
                    modified = true;
                }
                if (clip.isManualClippingPlanes()) {
                    float[] nearArr = { live.nearPlane() };
                    PropertyRow.field(tr("gui.director.camera.ortho.near_plane"));
                    if (ImGui.dragFloat("##orthoNear", nearArr, 0.5f, OrthoPathClip.MIN_NEAR_PLANE,
                            OrthoPathClip.MAX_NEAR_PLANE, blocksFormat("%.2f"))) {
                        applyLiveChange(clip, playhead, live.targetCenter(), live.yaw(), live.pitch(),
                                live.orthoHalfHeight(), true, nearArr[0], live.farPlane());
                        refreshPreview(model, playhead);
                        modified = true;
                    }
                    if (NumericFieldReset.apply(nearArr, 0.1f)) {
                        OrthoPathClip before = clip.copy();
                        applyLiveChange(clip, playhead, live.targetCenter(), live.yaw(), live.pitch(),
                                live.orthoHalfHeight(), true, nearArr[0], live.farPlane());
                        commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.reset_param"));
                        modified = true;
                    }
                    NumericFieldReset.tip("0.10");
                    float[] farArr = { live.farPlane() };
                    PropertyRow.field(tr("gui.director.camera.ortho.far_plane"));
                    if (ImGui.dragFloat("##orthoFar", farArr, 2.0f, Math.max(OrthoPathClip.MIN_FAR_PLANE, live.nearPlane() + 0.5f),
                            OrthoPathClip.MAX_FAR_PLANE, blocksFormat("%.1f"))) {
                        applyLiveChange(clip, playhead, live.targetCenter(), live.yaw(), live.pitch(),
                                live.orthoHalfHeight(), true, live.nearPlane(), farArr[0]);
                        refreshPreview(model, playhead);
                        modified = true;
                    }
                    if (NumericFieldReset.apply(farArr, 1000.0f)) {
                        OrthoPathClip before = clip.copy();
                        applyLiveChange(clip, playhead, live.targetCenter(), live.yaw(), live.pitch(),
                                live.orthoHalfHeight(), true, live.nearPlane(), farArr[0]);
                        commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.reset_param"));
                        modified = true;
                    }
                    NumericFieldReset.tip("1000.0");
                } else if (clip.getViewPreset().isSection()) {
                    float[] secOffset = { clip.getSectionNearOffset() };
                    PropertyRow.field(tr("gui.director.camera.ortho.section_offset"));
                    if (ImGui.dragFloat("##orthoSecOffset", secOffset, 0.5f, 0.0f, 256.0f,
                            blocksFormat("%.1f"))) {
                        clip.setSectionNearOffset(secOffset[0]);
                        refreshPreview(model, playhead);
                        modified = true;
                    }
                    if (NumericFieldReset.apply(secOffset, 0.0f)) {
                        OrthoPathClip before = clip.copy();
                        clip.setSectionNearOffset(secOffset[0]);
                        commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.reset_param"));
                        modified = true;
                    }
                    NumericFieldReset.tip("0.0");
                }

                waterFillEnabled.set(clip.isWaterSectionFillEnabled());
                if (ImGui.checkbox(tr("gui.director.camera.ortho.water_fill"), waterFillEnabled)) {
                    OrthoPathClip before = clip.copy();
                    clip.setWaterSectionFillEnabled(waterFillEnabled.get());
                    commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.water_fill"));
                    modified = true;
                }
                if (clip.isWaterSectionFillEnabled()) {
                    float[] opacityPct = { clip.getWaterSectionFillOpacity() * 100.0f };
                    PropertyRow.field(tr("gui.director.camera.ortho.water_fill_opacity"));
                    if (ImGui.sliderFloat("##orthoWaterOpacity", opacityPct, 10.0f, 90.0f, "%.0f%%")) {
                        clip.setWaterSectionFillOpacity(opacityPct[0] / 100.0f);
                        refreshPreview(model, playhead);
                        modified = true;
                    }
                    if (NumericFieldReset.apply(opacityPct, 42.0f)) {
                        OrthoPathClip before = clip.copy();
                        clip.setWaterSectionFillOpacity(opacityPct[0] / 100.0f);
                        commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.reset_param"));
                        modified = true;
                    }
                    NumericFieldReset.tip("42%");
                }

                hideCloudsBox.set(clip.isHideClouds());
                if (ImGui.checkbox(tr("gui.director.camera.ortho.hide_clouds"), hideCloudsBox)) {
                    OrthoPathClip before = clip.copy();
                    clip.setHideClouds(hideCloudsBox.get());
                    commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.hide_clouds"));
                    modified = true;
                }
            } finally {
                ImGui.endDisabled();
            }
        }
        Card.end();

        // ==================== 4. 关键帧动画（有关键帧时默认展开） ====================
        if (Card.begin("ortho.keyframes", tr("gui.director.camera.ortho.section.keyframes"), clip.hasKeyframes())) {
            ImGui.beginDisabled(locked);
            try {
                float avail = ImGui.getContentRegionAvailX();
                float spacingX = ImGui.getStyle().getItemSpacingX();
                float halfW = Math.max(UITheme.scaled(60f), (avail - spacingX) * 0.5f);

                if (ImGui.button(tr("gui.director.camera.ortho.kf.capture_view") + "##orthoCardCaptureKf", halfW, btnH)) {
                    captureViewKeyframe(model, clip, playhead, clip.sampleState(playhead));
                    modified = true;
                }
                ImGui.sameLine();
                if (ImGui.button(tr("gui.director.camera.ortho.kf.add_current") + "##orthoCardAddKf", halfW, btnH)) {
                    addKeyframeAtPlayhead(model, clip, playhead, clip.sampleState(playhead));
                    modified = true;
                }

                List<OrthoPathClip.OrthoKeyframe> kfs = clip.getKeyframes();
                if (kfs.isEmpty()) {
                    UITheme.label(tr("gui.director.camera.ortho.kf.empty"), UITheme.DarkTheme.TEXT_DISABLED);
                } else {
                    UUID deleteId = null;
                    UUID cycleInterpId = null;
                    float seekTime = Float.NaN;
                    for (int i = 0; i < kfs.size(); i++) {
                        OrthoPathClip.OrthoKeyframe kf = kfs.get(i);
                        boolean isSelected = model != null && model.isSelected(kf);
                        ImGui.pushID(kf.getId().toString());
                        try {
                            String prefix = isSelected ? "* " : "";
                            String label = String.format(java.util.Locale.ROOT, "%s#%d  %.2fs  |  H=%.1f  Y=%.0f° P=%.0f°",
                                    prefix, i + 1, kf.getTime(), kf.getOrthoHalfHeight(), kf.getYaw(), kf.getPitch());
                            float rowAvail = ImGui.getContentRegionAvailX();
                            float interpW = UITheme.scaled(64f);
                            float delW = UITheme.scaled(28f);
                            float selectW = Math.max(UITheme.scaled(80f), rowAvail - interpW - delW - spacingX * 2f);
                            if (ImGui.button(label, selectW, btnH)) {
                                seekTime = kf.getTime();
                                if (model != null) {
                                    model.selectItem(kf, false);
                                }
                            }
                            ImGui.sameLine();
                            String interpLabel = switch (kf.getInterpolation()) {
                                case LINEAR -> tr("gui.director.camera.ortho.kf.interp.linear");
                                case STEP -> tr("gui.director.camera.ortho.kf.interp.step");
                                default -> tr("gui.director.camera.ortho.kf.interp.smooth");
                            };
                            if (ImGui.button(interpLabel, interpW, btnH)) {
                                cycleInterpId = kf.getId();
                            }
                            ImGui.sameLine();
                            if (ImGui.button(Icons.DELETE + "##delKf", delW, btnH)) {
                                deleteId = kf.getId();
                            }
                        } finally {
                            ImGui.popID();
                        }
                    }
                    if (Float.isFinite(seekTime) && model != null) {
                        model.setCurrentTime(seekTime);
                        TimelineCameraController.getInstance().previewAt(safePreviewTimeForClip(clip, seekTime));
                    }
                    if (cycleInterpId != null) {
                        OrthoPathClip before = clip.copy();
                        for (OrthoPathClip.OrthoKeyframe kf : clip.getKeyframes()) {
                            if (kf.getId().equals(cycleInterpId)) {
                                TimelineInterpolation nextInterp = switch (kf.getInterpolation()) {
                                    case SMOOTH -> TimelineInterpolation.LINEAR;
                                    case LINEAR -> TimelineInterpolation.STEP;
                                    default -> TimelineInterpolation.SMOOTH;
                                };
                                kf.setInterpolation(nextInterp);
                                break;
                            }
                        }
                        commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.kf_interp"));
                        modified = true;
                    }
                    if (deleteId != null) {
                        OrthoPathClip before = clip.copy();
                        if (clip.removeKeyframe(deleteId)) {
                            commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.kf_remove"));
                            modified = true;
                        }
                    }
                    if (ImGui.button(tr("gui.director.camera.ortho.kf.clear_all") + "##orthoClearKfs", -1f, btnH)) {
                        OrthoPathClip before = clip.copy();
                        clip.clearKeyframes();
                        commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.kf_clear"));
                        modified = true;
                    }
                }
            } finally {
                ImGui.endDisabled();
            }
        }
        Card.end();

        // ==================== 5. 图纸叠加层与 PNG 导出（默认折叠） ====================
        if (Card.begin("ortho.blueprint", tr("gui.director.camera.ortho.section.blueprint"), false)) {
            ImGui.beginDisabled(locked);
            try {
                BlueprintOverlayConfig bp = clip.getBlueprintConfig();
                bpEnabled.set(bp.isEnabled());
                if (ImGui.checkbox(tr("gui.director.camera.ortho.bp.enable"), bpEnabled)) {
                    OrthoPathClip before = clip.copy();
                    bp.setEnabled(bpEnabled.get());
                    commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.blueprint"));
                    modified = true;
                }
                if (bp.isEnabled()) {
                    themeIdx.set(bp.getTheme() == BlueprintOverlayConfig.Theme.DARK_BLUEPRINT ? 1 : 0);
                    String[] themes = {
                            tr("gui.director.camera.ortho.bp.theme.light"),
                            tr("gui.director.camera.ortho.bp.theme.dark")
                    };
                    PropertyRow.field(tr("gui.director.camera.ortho.bp.theme"));
                    if (ImGui.combo("##bpTheme", themeIdx, themes)) {
                        BlueprintOverlayConfig.Theme nextTheme = themeIdx.get() == 1
                                ? BlueprintOverlayConfig.Theme.DARK_BLUEPRINT
                                : BlueprintOverlayConfig.Theme.LIGHT_DRAFT;
                        if (nextTheme != bp.getTheme()) {
                            OrthoPathClip before = clip.copy();
                            bp.setTheme(nextTheme);
                            commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.blueprint"));
                            modified = true;
                        }
                    }

                    bpBorder.set(bp.isShowBorder());
                    if (ImGui.checkbox(tr("gui.director.camera.ortho.bp.border"), bpBorder)) {
                        OrthoPathClip before = clip.copy();
                        bp.setShowBorder(bpBorder.get());
                        commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.blueprint"));
                        modified = true;
                    }
                    ImGui.sameLine();
                    boolean trueOrthoMode = clip.getProjectionMode() == CameraProjectionMode.TRUE_ORTHO;
                    bpScaleBar.set(trueOrthoMode && bp.isShowScaleBar());
                    ImGui.beginDisabled(!trueOrthoMode);
                    if (ImGui.checkbox(tr("gui.director.camera.ortho.bp.scale_bar"), bpScaleBar)) {
                        OrthoPathClip before = clip.copy();
                        bp.setShowScaleBar(bpScaleBar.get());
                        commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.blueprint"));
                        modified = true;
                    }
                    ImGui.endDisabled();

                    bpNorth.set(bp.isShowNorthArrow());
                    if (ImGui.checkbox(tr("gui.director.camera.ortho.bp.north_arrow"), bpNorth)) {
                        OrthoPathClip before = clip.copy();
                        bp.setShowNorthArrow(bpNorth.get());
                        commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.blueprint"));
                        modified = true;
                    }
                    ImGui.sameLine();
                    bpTitleBlock.set(bp.isShowTitleBlock());
                    if (ImGui.checkbox(tr("gui.director.camera.ortho.bp.title_block"), bpTitleBlock)) {
                        OrthoPathClip before = clip.copy();
                        bp.setShowTitleBlock(bpTitleBlock.get());
                        commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.blueprint"));
                        modified = true;
                    }

                    if (!titleActive) titleBuf.set(bp.getCustomTitle());
                    PropertyRow.field(tr("gui.director.camera.ortho.bp.custom_title"));
                    ImGui.inputText("##bpTitle", titleBuf);
                    titleActive = ImGui.isItemActive();
                    if (ImGui.isItemDeactivatedAfterEdit() && !Objects.equals(titleBuf.get(), bp.getCustomTitle())) {
                        OrthoPathClip before = clip.copy();
                        bp.setCustomTitle(titleBuf.get());
                        commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.blueprint"));
                        modified = true;
                    }

                    if (!subtitleActive) subtitleBuf.set(bp.getSubtitle());
                    PropertyRow.field(tr("gui.director.camera.ortho.bp.subtitle"));
                    ImGui.inputText("##bpSubtitle", subtitleBuf);
                    subtitleActive = ImGui.isItemActive();
                    if (ImGui.isItemDeactivatedAfterEdit() && !Objects.equals(subtitleBuf.get(), bp.getSubtitle())) {
                        OrthoPathClip before = clip.copy();
                        bp.setSubtitle(subtitleBuf.get());
                        commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.blueprint"));
                        modified = true;
                    }
                }

                ImGui.separator();
                int[] dim1080 = BlueprintOverlayLayout.computeExportDimensions(trackAspect, EXPORT_SHORT_EDGES[0]);
                int[] dim1440 = BlueprintOverlayLayout.computeExportDimensions(trackAspect, EXPORT_SHORT_EDGES[1]);
                int[] dim2160 = BlueprintOverlayLayout.computeExportDimensions(trackAspect, EXPORT_SHORT_EDGES[2]);
                String[] resLabels = {
                        dim1080[0] + " x " + dim1080[1] + " (1080)",
                        dim1440[0] + " x " + dim1440[1] + " (1440)",
                        dim2160[0] + " x " + dim2160[1] + " (4K)"
                };
                PropertyRow.field(tr("gui.director.camera.ortho.export_resolution"));
                ImGui.combo("##bpExportRes", exportResIdx, resLabels);
                if (ImGui.button(tr("gui.director.camera.ortho.export_png"), -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                    int idx = Math.clamp(exportResIdx.get(), 0, EXPORT_SHORT_EDGES.length - 1);
                    int[] dims = BlueprintOverlayLayout.computeExportDimensions(trackAspect, EXPORT_SHORT_EDGES[idx]);
                    exportBlueprintPng(model, clip, dims[0], dims[1]);
                }
            } finally {
                ImGui.endDisabled();
            }
        }
        Card.end();

        return modified;
    }

    private void applyPresetWithUndo(TimelineModel model, OrthoPathClip clip, OrthoViewPreset preset) {
        OrthoPathClip before = clip.copy();
        OrthoPathClip.OrthoKeyframe selectedKf = findSelectedKeyframe(model, clip);
        float editTime = selectedKf != null
                ? selectedKf.getTime()
                : (model != null
                    ? Math.clamp(model.getCurrentTime(), clip.getStartTime(), clip.getEndTime())
                    : clip.getStartTime());
        OrthoPathClip.SampledState live = clip.sampleState(editTime);
        clip.applyPreset(preset);
        if (clip.hasKeyframes()) {
            // 仅更新当前关键帧的朝向角度，保留其原有的目标中心与视口半高，防止视口跳变
            clip.upsertKeyframeFromState(
                    editTime,
                    live.targetCenter(),
                    clip.getYaw(),
                    clip.getPitch(),
                    live.orthoHalfHeight(),
                    clip.isManualClippingPlanes(),
                    live.nearPlane(),
                    live.farPlane()
            );
        }
        commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.apply_preset"));
    }

    private void addKeyframeAtPlayhead(TimelineModel model, OrthoPathClip clip, float playhead, OrthoPathClip.SampledState state) {
        OrthoPathClip before = clip.copy();
        clip.upsertKeyframeFromState(playhead, state.targetCenter(), state.yaw(), state.pitch(),
                state.orthoHalfHeight(), clip.isManualClippingPlanes(),
                state.nearPlane(), state.farPlane());
        commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.add_kf"));
    }

    private void captureViewKeyframe(TimelineModel model, OrthoPathClip clip, float playhead, OrthoPathClip.SampledState state) {
        OrthoPathClip before = clip.copy();
        Vec3d targetCenter = state.targetCenter();
        float kfYaw = state.yaw();
        float kfPitch = state.pitch();
        MinecraftClient client = MinecraftClient.getInstance();
        if (client != null && client.player != null) {
            kfYaw = client.player.getYaw();
            kfPitch = Math.clamp(client.player.getPitch(), -89.9f, 89.9f);
            Vec3d eye = client.player.getEyePos();
            Vec3d forward = Vec3d.fromPolar(kfPitch, kfYaw).normalize();
            double dist = Math.max(8.0, clip.getPullbackDistance());
            targetCenter = eye.add(forward.multiply(dist));
        }
        clip.upsertKeyframeFromState(playhead, targetCenter, kfYaw, kfPitch,
                state.orthoHalfHeight(), clip.isManualClippingPlanes(),
                state.nearPlane(), state.farPlane());
        commitSnapshot(model, clip, before, tr("gui.director.camera.ortho.undo.capture_kf"));
    }

    private static OrthoPathClip.OrthoKeyframe findSelectedKeyframe(TimelineModel model, OrthoPathClip clip) {
        if (model == null || clip == null || !clip.hasKeyframes()) {
            return null;
        }
        for (OrthoPathClip.OrthoKeyframe kf : clip.getKeyframes()) {
            if (kf != null && model.isSelected(kf)) {
                return kf;
            }
        }
        return null;
    }

    private static void syncActiveKeyframeIfAnimated(OrthoPathClip clip, float playhead) {
        if (clip.hasKeyframes()) {
            clip.upsertKeyframeFromState(
                    playhead,
                    clip.getTargetCenter(),
                    clip.getYaw(),
                    clip.getPitch(),
                    clip.getOrthoHalfHeight(),
                    clip.isManualClippingPlanes(),
                    clip.getNearPlane(),
                    clip.getFarPlane()
            );
        }
    }

    private static void applyLiveChange(OrthoPathClip clip, float playhead,
                                        Vec3d center, float yaw, float pitch,
                                        float halfH, boolean manualClip, float near, float far) {
        clip.setTargetCenter(center);
        clip.setYaw(yaw);
        clip.setPitch(pitch);
        clip.setOrthoHalfHeight(halfH);
        clip.setManualClippingPlanes(manualClip);
        if (manualClip) {
            clip.setNearPlane(near);
            clip.setFarPlane(far);
        }
        if (clip.hasKeyframes()) {
            clip.upsertKeyframeFromState(playhead, center, yaw, pitch, halfH, manualClip, near, far);
        }
    }

    private void commitSnapshot(TimelineModel model, OrthoPathClip target, OrthoPathClip before, String desc) {
        OrthoPathClip after = target.copy();
        if (model != null) {
            TimelineCommandBridge.execute(new StateChangeCommand(
                    model, desc,
                    () -> { copyInto(target, before); refreshPreview(model, target, model.getCurrentTime()); },
                    () -> { copyInto(target, after); refreshPreview(model, target, model.getCurrentTime()); }
            ));
        } else {
            refreshPreview(null);
        }
    }

    private static void copyInto(OrthoPathClip dst, OrthoPathClip src) {
        dst.setProjectionMode(src.getProjectionMode());
        dst.setViewPreset(src.getViewPreset());
        dst.setTargetCenter(src.getTargetCenter());
        dst.setYaw(src.getYaw());
        dst.setPitch(src.getPitch());
        dst.setOrthoHalfHeight(src.getOrthoHalfHeight());
        dst.setEndOrthoHalfHeight(src.getEndOrthoHalfHeight());
        dst.setFramingPadding(src.getFramingPadding());
        dst.setTelephotoFov(src.getTelephotoFov());
        dst.setPullbackDistance(src.getPullbackDistance());
        dst.setSectionNearOffset(src.getSectionNearOffset());
        dst.setWaterSectionFillEnabled(src.isWaterSectionFillEnabled());
        dst.setWaterSectionFillOpacity(src.getWaterSectionFillOpacity());
        dst.setHideClouds(src.isHideClouds());
        dst.setManualClippingPlanes(src.isManualClippingPlanes());
        dst.setNearPlane(src.getNearPlane());
        dst.setFarPlane(src.getFarPlane());
        dst.setKeyframes(src.getKeyframes());
        dst.setAlignedContainerId(src.getAlignedContainerId());
        dst.setBlueprintConfig(src.getBlueprintConfig());
    }

    private static void refreshPreview(TimelineModel model) {
        if (model != null) {
            model.markDirty();
            TimelineCameraController.getInstance().previewAt(model.getCurrentTime());
        }
    }

    private static void refreshPreview(TimelineModel model, float previewTime) {
        if (model != null) {
            model.markDirty();
            if (Math.abs(model.getCurrentTime() - previewTime) > 1e-4f) {
                model.setCurrentTime(previewTime);
            }
            OrthoPathClip active = findActiveOrSelectedOrtho(model, previewTime);
            float safeTime = active != null ? safePreviewTimeForClip(active, previewTime) : previewTime;
            TimelineCameraController.getInstance().previewAt(safeTime);
        }
    }

    private static void refreshPreview(TimelineModel model, OrthoPathClip clip, float previewTime) {
        if (model != null) {
            model.markDirty();
            TimelineCameraController.getInstance().previewAt(safePreviewTimeForClip(clip, previewTime));
        }
    }

    private static OrthoPathClip findActiveOrSelectedOrtho(TimelineModel model, float time) {
        Object sel = DirectorServices.get().uiSelection().getCurrentSelection();
        if (sel instanceof OrthoPathClip ortho) {
            return ortho;
        }
        return null;
    }

    /** PathClip 区间为左闭右开 [start, end)，位于右侧边界的关键帧需向内偏移极小 epsilon 才能命中当前片段预览。 */
    private static float safePreviewTimeForClip(OrthoPathClip clip, float time) {
        if (clip == null) return time;
        float start = clip.getStartTime();
        float end = clip.getEndTime();
        if (end <= start) return start;
        float maxInclusive = Math.max(start, end - 0.001f);
        return Math.clamp(time, start, maxInclusive);
    }

    private static float clampEditTimeInsideClip(OrthoPathClip clip, float time) {
        return safePreviewTimeForClip(clip, time);
    }

    static String normalizePngOutputPath(String rawPath) {
        if (rawPath == null) return null;
        String trimmed = rawPath.trim();
        if (trimmed.isEmpty()) return null;
        return trimmed.toLowerCase(java.util.Locale.ROOT).endsWith(".png") ? trimmed : trimmed + ".png";
    }

    private static void exportBlueprintPng(TimelineModel model, OrthoPathClip clip, int width, int height) {
        if (VideoExportManager.getInstance().isExporting()) {
            return;
        }
        float time = model != null ? safePreviewTimeForClip(clip, model.getCurrentTime()) : clip.getStartTime();
        Path defaultDir = lastBlueprintExportDir != null
                ? lastBlueprintExportDir
                : FabricLoader.getInstance().getGameDir().resolve("director").resolve("blueprints");
        try {
            java.nio.file.Files.createDirectories(defaultDir);
        } catch (Exception ignored) {
        }
        String fileName = "blueprint_" + clip.getViewPreset().name().toLowerCase(java.util.Locale.ROOT)
                + "_" + LocalDateTime.now().format(FILE_TS) + ".png";
        Path defaultFile = defaultDir.resolve(fileName);

        String chosenOutputPath;
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var filters = stack.mallocPointer(1);
            filters.put(stack.UTF8("*.png")).flip();
            String dialogResult = org.lwjgl.util.tinyfd.TinyFileDialogs.tinyfd_saveFileDialog(
                    tr("gui.director.camera.ortho.export_png"),
                    defaultFile.toAbsolutePath().toString(),
                    filters,
                    "PNG Image");
            chosenOutputPath = normalizePngOutputPath(dialogResult);
            if (chosenOutputPath == null) {
                return;
            }
        } catch (Throwable t) {
            chosenOutputPath = defaultFile.toAbsolutePath().toString();
        }

        Path finalOutput = Path.of(chosenOutputPath).toAbsolutePath();
        if (finalOutput.getParent() != null) {
            lastBlueprintExportDir = finalOutput.getParent();
        }

        OrthoPathClip.SampledState state = clip.sampleState(time);
        VideoExportSettings settings = new VideoExportSettings();
        settings.format = VideoExportSettings.FORMAT_PNG_STILL;
        settings.skipBlockParticleDiagnostics = true;
        settings.nativeResolution = true;
        settings.enableAudio = false;
        settings.width = width;
        settings.height = height;
        settings.stillTime = time;
        settings.cameraMode = VideoExportSettings.CAMERA_TRACK;
        if (model != null) {
            TimelineTrack ownerTrack = findOwnerTrack(model, clip);
            if (ownerTrack != null) {
                int camIdx = 0;
                for (TimelineTrack t : model.getAllTracks()) {
                    if (t != null && t.getType() == com.director.timeline.model.TrackType.CAMERA) {
                        if (t == ownerTrack) {
                            settings.cameraTrackIndex = camIdx;
                            settings.cameraTrackName = ownerTrack.getName() != null ? ownerTrack.getName() : "";
                            break;
                        }
                        camIdx++;
                    }
                }
            }
        }
        settings.outputPath = finalOutput.toString();
        if (clip.getBlueprintConfig().isEnabled()) {
            settings.blueprintOverlayLayout = BlueprintOverlayLayout.compute(
                    settings.width, settings.height, settings.height,
                    state.orthoHalfHeight(),
                    state.yaw(),
                    state.pitch(),
                    clip.getProjectionMode(),
                    clip.getViewPreset(),
                    clip.getBlueprintConfig(),
                    clip.getName(),
                    tr(clip.getViewPreset().i18nKey())
            );
        }
        final String displayPath = finalOutput.toString();
        VideoExportManager.getInstance().start(settings, new VideoExportManager.ProgressListener() {
            @Override public void onProgress(float progress01, String message) {}
            @Override public void onCompleted(boolean success, String errorMessage) {
                com.director.core.container.ContainerStatusFeedback.show(success
                        ? tr("gui.director.camera.ortho.export_success") + ": " + displayPath
                        : tr("gui.director.camera.ortho.export_failed") + ": " + (errorMessage != null ? errorMessage : ""));
            }
        });
    }

    private static float resolveTrackAspect(TimelineTrack ownerTrack) {
        if (ownerTrack != null && ownerTrack.getCameraViewportProfile() != null) {
            float aspect = ownerTrack.getCameraViewportProfile().getAspectRatio();
            if (Float.isFinite(aspect) && aspect > 1e-4f) {
                return aspect;
            }
        }
        return 16.0f / 9.0f;
    }

    private static TimelineTrack findOwnerTrack(TimelineModel model, OrthoPathClip clip) {
        for (TimelineTrack track : model.getAllTracks()) {
            if (track != null && track.getCameraPathClips().contains(clip)) {
                return track;
            }
        }
        return null;
    }

    private static Box computeContainerBounds(Container container) {
        if (container == null) return null;
        return computeBlockBounds(container.getBlocksView());
    }

    private static Box computeBlockBounds(java.util.Collection<BlockPos> positions) {
        if (positions == null || positions.isEmpty()) return null;
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (BlockPos p : positions) {
            if (p == null) continue;
            if (p.getX() < minX) minX = p.getX();
            if (p.getY() < minY) minY = p.getY();
            if (p.getZ() < minZ) minZ = p.getZ();
            if (p.getX() > maxX) maxX = p.getX();
            if (p.getY() > maxY) maxY = p.getY();
            if (p.getZ() > maxZ) maxZ = p.getZ();
        }
        if (minX > maxX) return null;
        return new Box(minX, minY, minZ, maxX + 1.0, maxY + 1.0, maxZ + 1.0);
    }
}
