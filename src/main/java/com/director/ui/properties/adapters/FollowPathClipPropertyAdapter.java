package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.i18n.CameraPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.timeline.model.camera.path.FollowPathClip;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiSliderFlags;
import imgui.type.ImBoolean;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;

public final class FollowPathClipPropertyAdapter implements IPropertyAdapter<FollowPathClip> {
    private FollowPathClip undoTarget;
    private CameraInspectorSupport.PathClipSnapshot undoBefore;
    private final CameraInspectorSupport.BasicCardState basicState = new CameraInspectorSupport.BasicCardState();

    public Class<FollowPathClip> getTargetType() { return FollowPathClip.class; }
    public int getPriority() { return 80; }
    public boolean supports(Object target) { return target instanceof FollowPathClip; }

    private static String tr(String key) {
        return CameraPropertyAdapterI18n.tr("gui.director.camera.follow." + key);
    }

    private static <E extends Enum<E>> E choose(String label, E selected) {
        PropertyRow.field(tr(label));
        if (ImGui.beginCombo("##follow_" + label, tr(selected.name()))) try {
            for (var item : selected.getDeclaringClass().getEnumConstants())
                if (ImGui.selectable(tr(item.name()), selected == item)) return item;
        } finally { ImGui.endCombo(); }
        return selected;
    }

    private FollowPathClip recording;

    private static FollowPathClip.Target pose(Entity entity) {
        return new FollowPathClip.Target(entity.getEntityPos(), entity.getEyePos(), entity.getYaw());
    }

    private boolean entityControls(FollowPathClip clip, float time, boolean playing) {
        if (recording != clip || time < clip.getStartTime() || time > clip.getEndTime()) recording = null;
        var client = net.minecraft.client.MinecraftClient.getInstance();
        var world = client == null ? null : client.world;
        boolean inside = time >= clip.getStartTime() && time <= clip.getEndTime();
        float t = clip.getNormalizedTime(time);
        if (clip.entityId() == null) {
            boolean changed = CameraLookAtActorProperty.render(clip);
            if (inside && world != null) {
                PropertyRow.field(tr("entity"));
                if (ImGui.beginCombo("##follow_entity", tr("pick"))) try {
                    for (var entity : world.getEntities()) {
                        if (entity.isRemoved()) continue;
                        var id = entity.getUuid();
                        if (ImGui.selectable(entity.getName().getString() + " · " + id.toString().substring(0, 8))) {
                            clip.bindEntity(id);
                            clip.record(t, pose(entity));
                            changed = true;
                        }
                    }
                } finally { ImGui.endCombo(); }
            } else if (!inside) {
                ImGui.textDisabled(tr("outside"));
            }
            return changed;
        }
        String entityDisplay = clip.entityId().toString().substring(0, 8);
        if (world != null) {
            for (var entity : world.getEntities()) {
                if (clip.entityId().equals(entity.getUuid()) && !entity.isRemoved()) {
                    entityDisplay = entity.getName().getString();
                    break;
                }
            }
        }
        ImGui.textWrapped(tr("entity") + "：" + entityDisplay + " (" + clip.motion().size() + ")");
        ImGui.textWrapped(tr("recordHelp"));
        if (ImGui.button(tr("unbind") + "##follow_unbind", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
            recording = null;
            clip.bindEntity(null);
            return true;
        }
        if (world != null) for (var entity : world.getEntities()) {
            if (!clip.entityId().equals(entity.getUuid()) || entity.isRemoved()) continue;
            var enabled = new ImBoolean(recording == clip);
            PropertyRow.label(tr("record"));
            if (ImGui.checkbox("##follow_record", enabled)) recording = enabled.get() ? clip : null;
            if (inside && !com.director.export.video.VideoExportManager.getInstance().isExporting()
                    && (ImGui.button(tr("sample") + "##follow_sample", -1f, UITheme.Spacing.BUTTON_HEIGHT) || (recording == clip && playing))) {
                clip.record(t, pose(entity));
                return true;
            }
            return false;
        }
        recording = null;
        ImGui.textWrapped(tr("offline"));
        return false;
    }

    private static String bone(String label, String selected, java.util.UUID actor, float time) {
        PropertyRow.field(tr(label));
        if (ImGui.beginCombo("##follow_" + label, selected == null ? tr("baseAnchor") : selected)) try {
            if (ImGui.selectable(tr("baseAnchor"), selected == null)) return null;
            var sample = actor == null ? null : com.director.actor.runtime.ActorRuntimeController
                    .getInstance().sampleCameraTarget(actor, time);
            if (sample == null || sample.world() == null) ImGui.textDisabled(tr("noBones"));
            else for (var bone : sample.world().rig().bones()) {
                if (ImGui.selectable(bone.displayName() + " · " + bone.id(), bone.id().equals(selected)))
                    return bone.id();
            }
        } finally { ImGui.endCombo(); }
        return selected;
    }

    private static float snapNormalizedKey(FollowPathClip clip, float t) {
        var floor = clip.keys().floorKey(t);
        if (floor != null && Math.abs(floor - t) < 1e-4f) return floor;
        var ceil = clip.keys().ceilingKey(t);
        if (ceil != null && Math.abs(ceil - t) < 1e-4f) return ceil;
        return t;
    }

    public boolean renderProperties(FollowPathClip clip) {
        if (clip == null) {
            UITheme.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.NO_CLIP),
                    UITheme.DarkTheme.TEXT_DISABLED);
            undoTarget = null;
            undoBefore = null;
            basicState.reset();
            return false;
        }
        if (undoTarget != clip) {
            undoTarget = clip;
            undoBefore = null;
        }

        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        float time = model == null ? clip.getStartTime() : model.getCurrentTime();
        boolean playing = model != null && model.isPlaying();
        boolean scrubbing = model != null && model.isScrubbing();
        var ownerTrack = CameraInspectorSupport.findOwnerTrack(clip);
        boolean locked = ownerTrack != null && ownerTrack.isLocked();
        boolean disabled = locked || scrubbing || com.director.export.video.VideoExportManager.getInstance().isExporting();
        boolean nonRecordDisabled = disabled || playing;
        var frameBefore = CameraInspectorSupport.PathClipSnapshot.capture(clip);

        CameraInspectorSupport.renderPathClipHeader(clip,
                tr("type_label"),
                tr("subtitle"));
        if (playing && !disabled && clip.entityId() != null) {
            com.director.ui.feedback.InlineNotice.draw(
                    com.director.ui.feedback.InlineNotice.Level.INFO,
                    tr("playing_record_only"));
        } else {
            CameraInspectorSupport.renderDisabledReason(ownerTrack);
        }
        CameraInspectorSupport.renderPathClipPreviewBar(clip, ownerTrack, "follow");

        boolean editing = false;
        boolean committed = false;

        ImGui.beginDisabled(disabled);
        try {
            ImGui.beginDisabled(nonRecordDisabled && !disabled);
            try {
                var basicRes = CameraInspectorSupport.renderPathClipBasicCard(
                        clip, ownerTrack, "camera.follow.basic_section", basicState);
                editing |= basicRes.editing();
                committed |= basicRes.committed();
            } finally {
                ImGui.endDisabled();
            }

            if (Card.begin("camera.follow.target", tr("subject"))) {
                if (entityControls(clip, time, model != null && model.isPlaying())) {
                    committed = true;
                }
                var anchor = choose("anchor", clip.anchor);
                if (anchor != clip.anchor) { clip.anchor = anchor; committed = true; }
                if (CameraLookAtActorProperty.picker(clip.aimActorId(), clip::setAimActorId,
                        "gui.director.camera.follow.aimActor", "gui.director.camera.follow.same")) {
                    committed = true;
                }
                var aim = choose("aim", clip.aim);
                if (aim != clip.aim) { clip.aim = aim; committed = true; }
                if (clip.entityId() == null) {
                    var positionBone = bone("positionBone", clip.positionBone, clip.getLookAtActorId(), time);
                    var aimBone = bone("aimBone", clip.aimBone,
                            clip.aimActorId() == null ? clip.getLookAtActorId() : clip.aimActorId(), time);
                    if (!java.util.Objects.equals(positionBone, clip.positionBone)
                            || !java.util.Objects.equals(aimBone, clip.aimBone)) {
                        clip.positionBone = positionBone;
                        clip.aimBone = aimBone;
                        committed = true;
                    }
                }
            }
            Card.end();

            ImGui.beginDisabled(nonRecordDisabled && !disabled);
            try {
            if (Card.begin("camera.follow.motion", tr("smoothing"))) {
                float[] smoothing = {clip.smoothing()};
                PropertyRow.field(tr("smoothing"));
                if (ImGui.dragFloat("##follow_smoothing", smoothing, 0.01f, 0f, 2f, "%.2f", ImGuiSliderFlags.AlwaysClamp)) {
                    clip.setSmoothing(smoothing[0]);
                    editing = true;
                }
                if (ImGui.isItemDeactivatedAfterEdit()) committed = true;
                if (com.director.ui.properties.NumericFieldReset.apply(smoothing, 0.25f)) {
                    clip.setSmoothing(0.25f);
                    committed = true;
                }
                com.director.ui.properties.NumericFieldReset.tip("0.25");

                var easing = choose("easing", clip.easing);
                if (easing != clip.easing) { clip.easing = easing; committed = true; }

                var local = new ImBoolean(clip.local);
                PropertyRow.label(tr("local"));
                if (ImGui.checkbox("##follow_local", local)) {
                    clip.local = local.get();
                    committed = true;
                }
            }
            Card.end();

            if (Card.begin("camera.follow.offset", tr("offset"))) {
                float t = clip.getNormalizedTime(time);
                var target = clip.positionTargetAt(time);
                if (target == null) UITheme.label(tr("missing"), UITheme.DarkTheme.TEXT_WARNING);
                if (time >= clip.getStartTime() && time <= clip.getEndTime()) {
                    Vec3d current = clip.offsetAt(t);
                    float[] values = {(float) current.x, (float) current.y, (float) current.z};
                    PropertyRow.field(tr("offset"));
                    boolean dragged = ImGui.dragFloat3("##follow_offset", values, 0.05f);
                    boolean released = ImGui.isItemDeactivatedAfterEdit();
                    boolean offsetReset = false;
                    if (com.director.ui.properties.NumericFieldReset.requested()) {
                        values[0] = 0f;
                        values[1] = 1.5f;
                        values[2] = -4f;
                        offsetReset = true;
                    }
                    com.director.ui.properties.NumericFieldReset.tip("0.00, 1.50, -4.00");
                    Vec3d next = new Vec3d(values[0], values[1], values[2]);
                    boolean captured = offsetReset;
                    boolean drewCapture = false;
                    float spx = ImGui.getStyle().getItemSpacing().x;
                    float btnW = target != null
                            ? Math.max(UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f)
                            : -1f;
                    float btnH = UITheme.Spacing.BUTTON_HEIGHT;
                    if (target != null) {
                        drewCapture = true;
                        if (ImGui.button(tr("capture") + "##follow_capture", btnW, btnH)) {
                            var camera = CameraRuntime.getInstance().getCurrentSample();
                            if (camera != null) {
                                next = clip.relative(camera.position(), target);
                                clip.fallback = camera.position();
                                captured = true;
                            }
                        }
                    }
                    if ((dragged || captured) && Double.isFinite(next.lengthSquared())) {
                        if (clip.keys().isEmpty()) clip.offset = next;
                        else clip.put(snapNormalizedKey(clip, t), next);
                        if (captured) committed = true;
                        else editing = true;
                    }
                    if (released) committed = true;

                    if (drewCapture) {
                        ImGui.sameLine();
                    }
                    if (ImGui.button(tr("key") + "##follow_key", btnW, btnH)) {
                        clip.put(snapNormalizedKey(clip, t), clip.offsetAt(t));
                        committed = true;
                    }
                } else {
                    ImGui.textDisabled(tr("outside"));
                }

                Float remove = null;
                boolean scrollableKeys = clip.keys().size() > 4;
                boolean openKeys = !scrollableKeys || ImGui.beginChild("##follow_keys_list", 0f, UITheme.scaled(130f), true);
                if (openKeys) {
                    float spx = ImGui.getStyle().getItemSpacing().x;
                    float padX = ImGui.getStyle().getFramePadding().x * 2f;
                    String rmLabel = tr("remove");
                    float rmW = ImGui.calcTextSize(rmLabel).x + padX;
                    for (var entry : clip.keys().entrySet()) {
                        float key = entry.getKey();
                        float absTime = clip.getStartTime() + key * clip.getDuration();
                        Vec3d off = entry.getValue();
                        float rowRightX = ImGui.getCursorPosX() + ImGui.getContentRegionAvailX();
                        if (ImGui.smallButton(String.format(java.util.Locale.ROOT, "%.3f s (%.1f, %.1f, %.1f)##seek_%f",
                                absTime, off.x, off.y, off.z, key)) && model != null) {
                            model.setCurrentTime(absTime);
                            TimelineCameraController.getInstance().jumpToTimeAsPlayer(absTime);
                        }
                        ImGui.sameLine(Math.max(ImGui.getCursorPosX() + spx, rowRightX - rmW));
                        if (ImGui.smallButton(rmLabel + "##" + key)) remove = key;
                    }
                }
                if (scrollableKeys) {
                    ImGui.endChild();
                }
                if (remove != null) {
                    if (clip.keys().size() == 1) clip.offset = clip.keys().get(remove);
                    clip.remove(remove);
                    committed = true;
                }
            }
            Card.end();
            var fovRes = CameraInspectorSupport.renderPathClipFovCard(clip, "camera.follow.fov_section");
            editing |= fovRes.editing();
            committed |= fovRes.committed();
            } finally {
                ImGui.endDisabled();
            }
        } finally {
            ImGui.endDisabled();
        }

        if (editing && undoBefore == null) {
            undoBefore = frameBefore;
        }
        if (committed) {
            if (!(recording == clip && model != null && model.isPlaying())) {
                var before = undoBefore != null ? undoBefore : frameBefore;
                var after = CameraInspectorSupport.PathClipSnapshot.capture(clip);
                undoBefore = null;
                CameraInspectorSupport.recordStateChange(
                        CameraPropertyAdapterI18n.tr("gui.director.camera.undo.edit_follow"),
                        () -> before.restoreTo(clip), () -> after.restoreTo(clip));
            }
            TimelineCameraController.getInstance().onKeyframeChanged();
        } else if (editing) {
            TimelineCameraController.getInstance().onKeyframePreviewMoved();
        }
        // 拖拽偏移 / 平滑 / FOV 等参数时实时刷新镜头预览（与 Dolly/Orbit/Crane 一致，松手后合并为单次 Undo）
        if ((committed || editing) && ownerTrack != null && !playing && !scrubbing
                && time >= clip.getStartTime() && time <= clip.getEndTime()) {
            TimelineCameraController.getInstance().previewTrackAt(ownerTrack, time);
        }
        return committed;
    }
}
