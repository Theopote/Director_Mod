package com.director.ui.properties.adapters;

import com.director.client.camera.BlueprintOverlayLayout;
import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.export.video.VideoExportManager;
import com.director.export.video.VideoExportSettings;
import com.director.i18n.DirectorI18n;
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
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.Set;

/**
 * OrthoPathClipPropertyAdapter — 正交投影相机片段属性面板（Phase 3.0）。
 *
 * <p>提供真正交 / 光影兼容超长焦切换、平面/立面/轴测/剖面四视图预设、
 * 容器/选区包围盒一键对齐、浅色图纸/深色蓝图双主题配置以及一键 PNG 图纸导出。</p>
 */
public final class OrthoPathClipPropertyAdapter implements IPropertyAdapter<OrthoPathClip> {

    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private final ImInt modeIdx = new ImInt(0);
    private final ImInt themeIdx = new ImInt(0);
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
        boolean trackLocked = ownerTrack != null && ownerTrack.isLocked();
        boolean playing = model != null && model.isPlaying();
        boolean scrubbing = model != null && model.isScrubbing();
        boolean exporting = VideoExportManager.getInstance().isExporting();
        boolean locked = trackLocked || playing || scrubbing || exporting;

        boolean modified = false;
        UITheme.title(Icons.CAMERA + " " + tr("gui.director.camera.ortho.title"));

        if (!exporting && (trackLocked || playing || scrubbing)) {
            InlineNotice.drawReason(tr(trackLocked
                    ? "gui.director.camera.convert.err_locked"
                    : playing ? "gui.director.properties.lock.playing"
                    : "gui.director.properties.lock.scrubbing"));
        }

        // ==================== 1. 投影模式与提示 ====================
        if (Card.begin("ortho.projection", tr("gui.director.camera.ortho.section.projection"))) {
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
                        commitSnapshot(model, clip, before, "Change Ortho Projection Mode");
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
                    InlineNotice.draw(InlineNotice.Level.INFO, tr("gui.director.camera.ortho.hint.telephoto"));
                }
            } finally {
                ImGui.endDisabled();
            }
        }
        Card.end();

        // ==================== 2. 标准四视图预设与一键对齐 ====================
        if (Card.begin("ortho.views", tr("gui.director.camera.ortho.section.views"))) {
            ImGui.beginDisabled(locked);
            try {
                float avail = ImGui.getContentRegionAvailX();
                float spacingX = ImGui.getStyle().getItemSpacingX();
                float btnW = Math.max(40f, (avail - spacingX * 3) / 4.0f);
                if (ImGui.button(tr("gui.director.camera.ortho.preset.plan"), btnW, 0)) {
                    applyPresetWithUndo(model, clip, OrthoViewPreset.PLAN_TOP);
                    modified = true;
                }
                ImGui.sameLine();
                if (ImGui.button(tr("gui.director.camera.ortho.preset.elevation_south"), btnW, 0)) {
                    applyPresetWithUndo(model, clip, OrthoViewPreset.ELEVATION_SOUTH);
                    modified = true;
                }
                ImGui.sameLine();
                if (ImGui.button(tr("gui.director.camera.ortho.preset.axonometric_sw"), btnW, 0)) {
                    applyPresetWithUndo(model, clip, OrthoViewPreset.AXONOMETRIC_SW);
                    modified = true;
                }
                ImGui.sameLine();
                if (ImGui.button(tr("gui.director.camera.ortho.preset.section"), btnW, 0)) {
                    applyPresetWithUndo(model, clip, OrthoViewPreset.SECTION_FRONT);
                    modified = true;
                }

                // 立面四向 / 轴测四象限子行
                if (clip.getViewPreset().isElevation()) {
                    if (ImGui.button("N", btnW, 0)) { applyPresetWithUndo(model, clip, OrthoViewPreset.ELEVATION_NORTH); modified = true; }
                    ImGui.sameLine();
                    if (ImGui.button("S", btnW, 0)) { applyPresetWithUndo(model, clip, OrthoViewPreset.ELEVATION_SOUTH); modified = true; }
                    ImGui.sameLine();
                    if (ImGui.button("E", btnW, 0)) { applyPresetWithUndo(model, clip, OrthoViewPreset.ELEVATION_EAST); modified = true; }
                    ImGui.sameLine();
                    if (ImGui.button("W", btnW, 0)) { applyPresetWithUndo(model, clip, OrthoViewPreset.ELEVATION_WEST); modified = true; }
                } else if (clip.getViewPreset().isAxonometric()) {
                    if (ImGui.button("SW", btnW, 0)) { applyPresetWithUndo(model, clip, OrthoViewPreset.AXONOMETRIC_SW); modified = true; }
                    ImGui.sameLine();
                    if (ImGui.button("SE", btnW, 0)) { applyPresetWithUndo(model, clip, OrthoViewPreset.AXONOMETRIC_SE); modified = true; }
                    ImGui.sameLine();
                    if (ImGui.button("NE", btnW, 0)) { applyPresetWithUndo(model, clip, OrthoViewPreset.AXONOMETRIC_NE); modified = true; }
                    ImGui.sameLine();
                    if (ImGui.button("NW", btnW, 0)) { applyPresetWithUndo(model, clip, OrthoViewPreset.AXONOMETRIC_NW); modified = true; }
                }

                ImGui.separator();
                float halfW = Math.max(60f, (avail - spacingX) * 0.5f);
                Container selectedContainer = DirectorServices.get().containers().getSelectedContainer();
                boolean hasContainerBlocks = selectedContainer != null && selectedContainer.getTotalBlockCount() > 0;
                ImGui.beginDisabled(!hasContainerBlocks);
                try {
                    if (ImGui.button(tr("gui.director.camera.ortho.align_container"), halfW, 0) && hasContainerBlocks) {
                        Box bounds = computeContainerBounds(selectedContainer);
                        if (bounds != null) {
                            OrthoPathClip before = clip.copy();
                            clip.setAlignedContainerId(selectedContainer.getId());
                            clip.fitToBox(bounds, 16.0f / 9.0f);
                            commitSnapshot(model, clip, before, "Align Ortho View to Container");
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
                    if (ImGui.button(tr("gui.director.camera.ortho.align_selection"), halfW, 0) && hasSelectionBlocks) {
                        Box bounds = computeBlockBounds(selectionBlocks);
                        if (bounds != null) {
                            OrthoPathClip before = clip.copy();
                            clip.fitToBox(bounds, 16.0f / 9.0f);
                            commitSnapshot(model, clip, before, "Align Ortho View to Selection");
                            modified = true;
                        }
                    }
                } finally {
                    ImGui.endDisabled();
                }

                float[] halfH = { clip.getOrthoHalfHeight() };
                PropertyRow.field(tr("gui.director.camera.ortho.half_height"));
                if (ImGui.dragFloat("##orthoHalfH", halfH, 0.25f, OrthoPathClip.MIN_ORTHO_HALF_HEIGHT,
                        OrthoPathClip.MAX_ORTHO_HALF_HEIGHT, "%.1f m")) {
                    clip.setOrthoHalfHeight(halfH[0]);
                    refreshPreview(model);
                    modified = true;
                }

                float[] padPct = { clip.getFramingPadding() * 100.0f };
                PropertyRow.field(tr("gui.director.camera.ortho.padding"));
                if (ImGui.sliderFloat("##orthoPad", padPct, 0.0f, 45.0f, "%.0f%%")) {
                    clip.setFramingPadding(padPct[0] / 100.0f);
                    modified = true;
                }

                Vec3d center = clip.getTargetCenter();
                float[] pos = { (float) center.x, (float) center.y, (float) center.z };
                PropertyRow.field(tr("gui.director.camera.ortho.target_center"));
                if (ImGui.dragFloat3("##orthoCenter", pos, 0.25f, -30_000_000f, 30_000_000f, "%.1f")) {
                    clip.setTargetCenter(new Vec3d(pos[0], pos[1], pos[2]));
                    refreshPreview(model);
                    modified = true;
                }

                if (clip.getViewPreset().isSection()) {
                    float[] secOffset = { clip.getSectionNearOffset() };
                    PropertyRow.field(tr("gui.director.camera.ortho.section_offset"));
                    if (ImGui.dragFloat("##orthoSecOffset", secOffset, 0.5f, 0.0f, 256.0f, "%.1f m")) {
                        clip.setSectionNearOffset(secOffset[0]);
                        refreshPreview(model);
                        modified = true;
                    }
                }
            } finally {
                ImGui.endDisabled();
            }
        }
        Card.end();

        // ==================== 3. 图纸叠加层与 PNG 导出 ====================
        if (Card.begin("ortho.blueprint", tr("gui.director.camera.ortho.section.blueprint"))) {
            ImGui.beginDisabled(locked);
            try {
                BlueprintOverlayConfig bp = clip.getBlueprintConfig();
                bpEnabled.set(bp.isEnabled());
                if (ImGui.checkbox(tr("gui.director.camera.ortho.bp.enable"), bpEnabled)) {
                    bp.setEnabled(bpEnabled.get());
                    if (model != null) model.markDirty();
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
                        bp.setTheme(themeIdx.get() == 1
                                ? BlueprintOverlayConfig.Theme.DARK_BLUEPRINT
                                : BlueprintOverlayConfig.Theme.LIGHT_DRAFT);
                        if (model != null) model.markDirty();
                        modified = true;
                    }

                    bpBorder.set(bp.isShowBorder());
                    if (ImGui.checkbox(tr("gui.director.camera.ortho.bp.border"), bpBorder)) { bp.setShowBorder(bpBorder.get()); modified = true; }
                    ImGui.sameLine();
                    bpScaleBar.set(bp.isShowScaleBar());
                    if (ImGui.checkbox(tr("gui.director.camera.ortho.bp.scale_bar"), bpScaleBar)) { bp.setShowScaleBar(bpScaleBar.get()); modified = true; }

                    bpNorth.set(bp.isShowNorthArrow());
                    if (ImGui.checkbox(tr("gui.director.camera.ortho.bp.north_arrow"), bpNorth)) { bp.setShowNorthArrow(bpNorth.get()); modified = true; }
                    ImGui.sameLine();
                    bpTitleBlock.set(bp.isShowTitleBlock());
                    if (ImGui.checkbox(tr("gui.director.camera.ortho.bp.title_block"), bpTitleBlock)) { bp.setShowTitleBlock(bpTitleBlock.get()); modified = true; }

                    if (!titleActive) titleBuf.set(bp.getCustomTitle());
                    PropertyRow.field(tr("gui.director.camera.ortho.bp.custom_title"));
                    ImGui.inputText("##bpTitle", titleBuf);
                    titleActive = ImGui.isItemActive();
                    if (ImGui.isItemDeactivatedAfterEdit() && !Objects.equals(titleBuf.get(), bp.getCustomTitle())) {
                        bp.setCustomTitle(titleBuf.get());
                        if (model != null) model.markDirty();
                        modified = true;
                    }

                    if (!subtitleActive) subtitleBuf.set(bp.getSubtitle());
                    PropertyRow.field(tr("gui.director.camera.ortho.bp.subtitle"));
                    ImGui.inputText("##bpSubtitle", subtitleBuf);
                    subtitleActive = ImGui.isItemActive();
                    if (ImGui.isItemDeactivatedAfterEdit() && !Objects.equals(subtitleBuf.get(), bp.getSubtitle())) {
                        bp.setSubtitle(subtitleBuf.get());
                        if (model != null) model.markDirty();
                        modified = true;
                    }
                }

                ImGui.separator();
                if (ImGui.button(tr("gui.director.camera.ortho.export_png"), -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                    exportBlueprintPng(model, clip);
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
        clip.applyPreset(preset);
        commitSnapshot(model, clip, before, "Apply Ortho View Preset");
    }

    private void commitSnapshot(TimelineModel model, OrthoPathClip target, OrthoPathClip before, String desc) {
        OrthoPathClip after = target.copy();
        if (model != null) {
            TimelineCommandBridge.execute(new StateChangeCommand(
                    model, desc,
                    () -> { copyInto(target, before); refreshPreview(model); },
                    () -> { copyInto(target, after); refreshPreview(model); }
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
        dst.setAlignedContainerId(src.getAlignedContainerId());
        dst.setBlueprintConfig(src.getBlueprintConfig());
    }

    private static void refreshPreview(TimelineModel model) {
        if (model != null) {
            model.markDirty();
            TimelineCameraController.getInstance().previewAt(model.getCurrentTime());
        }
    }

    private static void exportBlueprintPng(TimelineModel model, OrthoPathClip clip) {
        float time = model != null ? Math.clamp(model.getCurrentTime(), clip.getStartTime(), clip.getEndTime()) : clip.getStartTime();
        Path exportDir = FabricLoader.getInstance().getGameDir().resolve("director").resolve("blueprints");
        String fileName = "blueprint_" + clip.getViewPreset().name().toLowerCase(java.util.Locale.ROOT)
                + "_" + LocalDateTime.now().format(FILE_TS) + ".png";

        VideoExportSettings settings = new VideoExportSettings();
        settings.format = VideoExportSettings.FORMAT_PNG_STILL;
        settings.width = 1920;
        settings.height = 1080;
        settings.stillTime = time;
        settings.cameraMode = VideoExportSettings.CAMERA_TRACK;
        settings.outputPath = exportDir.resolve(fileName).toString();
        if (clip.getBlueprintConfig().isEnabled()) {
            settings.blueprintOverlayLayout = BlueprintOverlayLayout.compute(
                    settings.width, settings.height,
                    clip.sampleOrthoHalfHeight(time),
                    clip.getYaw(),
                    clip.getViewPreset(),
                    clip.getBlueprintConfig(),
                    clip.getName(),
                    tr(clip.getViewPreset().i18nKey())
            );
        }
        VideoExportManager.getInstance().start(settings, new VideoExportManager.ProgressListener() {
            @Override public void onProgress(float progress01, String message) {}
            @Override public void onCompleted(boolean success, String errorMessage) {
                com.director.core.container.ContainerStatusFeedback.show(success
                        ? tr("gui.director.camera.ortho.export_success") + ": " + fileName
                        : tr("gui.director.camera.ortho.export_failed") + ": " + (errorMessage != null ? errorMessage : ""));
            }
        });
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
