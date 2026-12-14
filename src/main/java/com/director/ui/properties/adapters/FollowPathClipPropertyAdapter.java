package com.director.ui.properties.adapters;

import net.minecraft.entity.Entity;
import com.director.core.DirectorServices;
import com.director.i18n.CameraPropertyAdapterI18n;
import com.director.timeline.model.camera.path.FollowPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.ui.properties.IPropertyAdapter;
import imgui.ImGui;
import imgui.type.ImBoolean;
import net.minecraft.util.math.Vec3d;

public final class FollowPathClipPropertyAdapter implements IPropertyAdapter<FollowPathClip> {
    public Class<FollowPathClip> getTargetType() { return FollowPathClip.class; }
    public int getPriority() { return 80; }
    public boolean supports(Object target) { return target instanceof FollowPathClip; }

    private static String tr(String key) {
        return CameraPropertyAdapterI18n.tr("gui.director.camera.follow." + key);
    }

    private static <E extends Enum<E>> E choose(String label, E selected) {
        if (ImGui.beginCombo(tr(label), tr(selected.name()))) try {
            for (var item : selected.getDeclaringClass().getEnumConstants())
                if (ImGui.selectable(tr(item.name()), selected == item)) return item;
        } finally { ImGui.endCombo(); }
        return selected;
    }

    static boolean orbitDrive(OrbitPathClip clip) {
        var mode = choose("drive", clip.drive);
        boolean changed = mode != clip.drive;
        clip.drive = mode;
        var animate = new ImBoolean(clip.endRadius != null);
        if (ImGui.checkbox(tr("animateRadius"), animate)) {
            clip.endRadius = animate.get() ? Math.clamp(clip.getRadius(), .1f, 10000f) : null;
            changed = true;
        }
        if (clip.endRadius != null) {
            float[] radius = {clip.endRadius};
            if (ImGui.dragFloat(tr("endRadius"), radius, .05f, .1f, 10000f, "%.2f") && Float.isFinite(radius[0])) {
                clip.endRadius = Math.clamp(radius[0], .1f, 10000f);
                changed = true;
            }
        }
        float[] height = {clip.heightDelta};
        if (ImGui.dragFloat(tr("heightDelta"), height, .05f, -10000f, 10000f, "%.2f") && Float.isFinite(height[0])) {
            clip.heightDelta = Math.clamp(height[0], -10000f, 10000f);
            changed = true;
        }
        if (mode == OrbitPathClip.Drive.LEGACY) return changed;
        boolean turns = mode == OrbitPathClip.Drive.TURNS;
        float[] value = {turns ? clip.turns : clip.degreesPerSecond};
        float max = turns ? 1000 : 3600;
        if (ImGui.dragFloat(tr(turns ? "turns" : "speed"), value, turns ? .01f : .5f, 0, max, "%.2f")
                && Float.isFinite(value[0])) {
            if (turns) clip.turns = Math.clamp(value[0], 0, max);
            else clip.degreesPerSecond = Math.clamp(value[0], 0, max);
            changed = true;
        }
        ImGui.textDisabled(tr("ignoreEnd"));
        return changed;
    }

    private FollowPathClip recording;

    private static FollowPathClip.Target pose(Entity entity) {
        return new FollowPathClip.Target(entity.getEntityPos(), entity.getEyePos(), entity.getYaw());
    }

    private boolean entityControls(FollowPathClip clip, float time, boolean playing) {
        if (recording != clip || time > clip.getEndTime()) recording = null;
        var client = net.minecraft.client.MinecraftClient.getInstance();
        var world = client == null ? null : client.world;
        boolean inside = time >= clip.getStartTime() && time <= clip.getEndTime();
        float t = clip.getNormalizedTime(time);
        if (clip.entityId() == null) {
            boolean changed = CameraLookAtActorProperty.render(clip);
            if (inside && world != null && ImGui.beginCombo(tr("entity"), tr("pick"))) try {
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
            return changed;
        }
        ImGui.textWrapped(tr("entity") + " " + clip.entityId() + " (" + clip.motion().size() + ")");
        ImGui.textWrapped(tr("recordHelp"));
        if (ImGui.button(tr("unbind"))) {
            recording = null;
            clip.bindEntity(null);
            return true;
        }
        if (world != null) for (var entity : world.getEntities()) {
            if (!clip.entityId().equals(entity.getUuid()) || entity.isRemoved()) continue;
            var enabled = new ImBoolean(recording == clip);
            if (ImGui.checkbox(tr("record"), enabled)) recording = enabled.get() ? clip : null;
            if (inside && !com.director.export.video.VideoExportManager.getInstance().isExporting()
                    && (ImGui.button(tr("sample")) || (recording == clip && playing))) {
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
        if (ImGui.beginCombo(tr(label), selected == null ? tr("baseAnchor") : selected)) try {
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

    public boolean renderProperties(FollowPathClip clip) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        float time = model == null ? clip.getStartTime() : model.getCurrentTime();
        boolean changed = entityControls(clip, time, model != null && model.isPlaying());
        var anchor = choose("anchor", clip.anchor);
        changed |= CameraLookAtActorProperty.picker(clip.aimActorId(), clip::setAimActorId,
                "gui.director.camera.follow.aimActor", "gui.director.camera.follow.same");
        var aim = choose("aim", clip.aim);
        var positionBone = bone("positionBone", clip.positionBone, clip.getLookAtActorId(), time);
        var aimBone = bone("aimBone", clip.aimBone,
                clip.aimActorId() == null ? clip.getLookAtActorId() : clip.aimActorId(), time);
        changed |= !java.util.Objects.equals(positionBone, clip.positionBone)
                || !java.util.Objects.equals(aimBone, clip.aimBone);
        clip.positionBone = positionBone;
        clip.aimBone = aimBone;
        float[] smoothing = {clip.smoothing()};
        if (ImGui.dragFloat(tr("smoothing"), smoothing, .01f, 0, 2, "%.2f")) {
            clip.setSmoothing(smoothing[0]);
            changed = true;
        }
        var easing = choose("easing", clip.easing);
        changed |= easing != clip.easing;
        clip.easing = easing;
        changed |= anchor != clip.anchor || aim != clip.aim;
        clip.anchor = anchor;
        clip.aim = aim;
        var local = new ImBoolean(clip.local);
        if (ImGui.checkbox(tr("local"), local)) {
            clip.local = local.get();
            changed = true;
        }
        float t = clip.getNormalizedTime(time);
        var target = clip.positionTargetAt(time);
        if (target == null) ImGui.textWrapped(tr("missing"));
        if (time >= clip.getStartTime() && time <= clip.getEndTime()) {
            Vec3d current = clip.offsetAt(t);
            float[] values = {(float)current.x, (float)current.y, (float)current.z};
            boolean edited = ImGui.dragFloat3(tr("offset"), values, .05f);
            Vec3d next = new Vec3d(values[0], values[1], values[2]);
            if (target != null && ImGui.button(tr("capture"))) {
                var camera = CameraRuntime.getInstance().getCurrentSample();
                if (camera != null) {
                    next = clip.relative(camera.position(), target);
                    clip.fallback = camera.position();
                    edited = true;
                }
            }
            if (edited && Double.isFinite(next.lengthSquared())) {
                if (clip.keys().isEmpty()) clip.offset = next;
                else clip.put(t, next);
                changed = true;
            }
            if (ImGui.button(tr("key"))) {
                clip.put(t, clip.offsetAt(t));
                changed = true;
            }
        } else ImGui.textDisabled(tr("outside"));
        Float remove = null;
        for (var key : clip.keys().keySet()) {
            ImGui.text(String.format("%.3f s", clip.getStartTime() + key * clip.getDuration()));
            ImGui.sameLine();
            if (ImGui.smallButton(tr("remove") + "##" + key)) remove = key;
        }
        if (remove != null) {
            if (clip.keys().size() == 1) clip.offset = clip.keys().get(remove);
            clip.remove(remove);
            changed = true;
        }
        if (changed) TimelineCameraController.getInstance().onKeyframeChanged();
        return changed;
    }
}
