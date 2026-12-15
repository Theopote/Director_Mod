package com.director.ui.properties.adapters;

import com.director.i18n.DirectorI18n;
import com.director.timeline.model.camera.path.RecordedPathClip;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.ui.properties.IPropertyAdapter;
import imgui.ImGui;
import imgui.type.ImBoolean;

public final class RecordedPathClipPropertyAdapter implements IPropertyAdapter<RecordedPathClip> {
    public Class<RecordedPathClip> getTargetType() { return RecordedPathClip.class; }
    public int getPriority() { return 80; }
    public boolean supports(Object target) { return target instanceof RecordedPathClip; }
    private static String label(String id) { return DirectorI18n.translate("gui.director.take." + id); }

    public boolean renderProperties(RecordedPathClip take) {
        ImGui.textUnformatted(take.getName());
        ImGui.textDisabled(String.format("%.2f s · %d · %.2fx", take.sourceDuration(), take.size(),
                (take.outPoint() - take.inPoint()) / Math.max(.001f, take.getDuration())));
        boolean changed = false;
        var reverse = new ImBoolean(take.reverse);
        var fov = new ImBoolean(take.dynamicFov);
        if (ImGui.checkbox(label("reverse"), reverse)) { take.reverse = reverse.get(); changed = true; }
        if (ImGui.checkbox(label("fov"), fov)) { take.dynamicFov = fov.get(); changed = true; }
        float[] start = {take.inPoint()}, end = {take.outPoint()}, smooth = {take.smoothing()};
        if (ImGui.dragFloat(label("in"), start, .01f, 0, take.outPoint(), "%.3f")) {
            take.trim(start[0], take.outPoint());
            changed = true;
        }
        if (ImGui.dragFloat(label("out"), end, .01f, take.inPoint(), take.sourceDuration(), "%.3f")) {
            take.trim(take.inPoint(), end[0]);
            changed = true;
        }
        if (ImGui.dragFloat(label("smooth"), smooth, .01f, 0, 1, "%.2f")) {
            take.smooth(smooth[0]);
            changed = true;
        }
        if (ImGui.button(label("reset"))) {
            take.trim(0, take.sourceDuration());
            take.smooth(0);
            take.dynamicFov = true;
            take.reverse = false;
            changed = true;
        }
        changed |= CameraLookAtActorProperty.render(take);
        if (changed) TimelineCameraController.getInstance().onKeyframeChanged();
        return changed;
    }
}
