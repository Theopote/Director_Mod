package com.director.ui.properties.actor;

import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.ui.actor.pose.ActorMovementSource;
import imgui.ImGui;

import java.util.ArrayList;
import java.util.Locale;

/** One status line shared by the actor property pages. Longer copy stays in the tooltip unless showDetail is set. */
public final class ActorPanelChrome {
    private ActorPanelChrome() {}

    public static void status(TimelineModel model, TimelineTrack track, String detail, boolean showDetail) {
        if (model == null) {
            ImGui.textDisabled(ActorPropertyAdapterI18n.tr("gui.director.actor.tool.no_timeline"));
            return;
        }
        boolean route = track != null && ActorMovementSource.routeOwnsInterval(model, track);
        var parts = new ArrayList<String>();
        parts.add(String.format(Locale.ROOT, "%.2f s", model.getCurrentTime()));
        if (model.isPlaying()) parts.add(ActorPropertyAdapterI18n.tr("gui.director.actor.panel.status_playing"));
        else if (model.isScrubbing()) parts.add(ActorPropertyAdapterI18n.tr("gui.director.actor.panel.status_scrubbing"));
        if (track != null && track.isLocked()) parts.add(ActorPropertyAdapterI18n.tr("gui.director.actor.panel.status_locked"));
        if (track != null && track.isMuted()) parts.add(ActorPropertyAdapterI18n.tr("gui.director.actor.panel.status_muted"));
        if (route) parts.add(ActorPropertyAdapterI18n.tr("gui.director.actor.panel.status_route"));
        ImGui.textDisabled(String.join(" · ", parts));
        String hover = showDetail ? null : detail;
        if ((hover == null || hover.isBlank()) && route) {
            hover = ActorPropertyAdapterI18n.tr("gui.director.actor.movement.route_protected");
        }
        if (hover != null && !hover.isBlank() && ImGui.isItemHovered()) {
            ImGui.setTooltip(hover);
        }
        if (showDetail && detail != null && !detail.isBlank()) {
            ImGui.textWrapped(detail);
        }
    }
}
