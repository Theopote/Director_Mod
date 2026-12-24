package com.director.ui.properties.adapters;

import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.Card;

import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.timeline.model.entity.ActorRouteClip;
import imgui.ImGui;
import imgui.type.ImInt;
import org.joml.Vector3f;

public final class ActorRouteClipPropertyAdapter implements IPropertyAdapter<ActorRouteClip> {
    private com.director.ui.actor.path.ActorRoutePropertyEditSession session;
    private int lastFrame = -1;
    private String error = "";
    private String durationError = "";
    private ActorRouteClip durationErrorClip;
    private String activeWidget;
    private boolean activeWidgetRendered, released;
    private boolean cancelledUntilRelease;
    /** UI-only; switching modes must not dirty the project by itself. */
    private com.director.ui.actor.path.ActorRouteMotionParams.ControlMode controlMode =
            com.director.ui.actor.path.ActorRouteMotionParams.ControlMode.BY_DURATION;
    private void observe(String widget) {
        if (widget.equals(activeWidget)) {
            activeWidgetRendered = true;
            released |= ImGui.isItemDeactivated();
        }
        if (ImGui.isItemActive()) { activeWidget = widget; activeWidgetRendered = true; }
    }
    @Override
    public Class<ActorRouteClip> getTargetType() {
        return ActorRouteClip.class;
    }

    @Override
    public String getAdapterName() {
        return Icons.PATH + " " + ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Route.ADAPTER_NAME);
    }

    @Override
    public boolean renderProperties(ActorRouteClip source) {
        com.director.ui.properties.actor.ActorRuntimeDiagnosticsUI.render(source);
        if (source == null) {
            ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.NO_CLIP));
            return false;
        }
        if (durationErrorClip != source) {
            durationError = "";
            durationErrorClip = source;
        }

        var routeOwner = source.getTimelineClip() == null ? null : source.getTimelineClip().getParentTrack();
        if (routeOwner != null && routeOwner.getActorTrackPayload() != null && routeOwner.getActorTrackPayload().getActorRef() != null)
            com.director.ui.properties.actor.ActorPathMovementPropertyUI.render(routeOwner.getActorTrackPayload().getActorRef().getActorId());
        var model = com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
        var owner = source.getTimelineClip() == null ? null : source.getTimelineClip().getParentTrack();
        ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.movement.route_source"));
        if (model != null && com.director.ui.actor.pose.ActorMovementSource.transformOverridesRoute(owner, model.getCurrentTime()))
            InlineNotice.draw(InlineNotice.Level.WARNING, ActorPropertyAdapterI18n.tr("gui.director.actor.movement.route_conflict"));
        int frame = ImGui.getFrameCount();
        if (session != null && (frame != lastFrame + 1 || !session.isCurrent(model, source))) {
            session.cancel(); session = null;
            cancelledUntilRelease = true;
        }
        lastFrame = frame;
        activeWidgetRendered = false; released = false;
        if (cancelledUntilRelease) {
            if (ImGui.isMouseDown(0) || ImGui.isAnyItemActive()) {
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr("gui.director.actor.route.cancelled"));
                return false;
            }
            cancelledUntilRelease = false;
        }
        if (ImGui.isKeyPressed(imgui.flag.ImGuiKey.Escape)) {
            if (session != null) session.cancel();
            session = null;
            cancelledUntilRelease = true;
            return false;
        }
        if (session == null) {
            activeWidget = null;
            try {
                session = new com.director.ui.actor.path.ActorRoutePropertyEditSession(model,
                        source.getTimelineClip() == null ? null : source.getTimelineClip().getParentTrack(), source);
            } catch (RuntimeException failure) {
                ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.route.unavailable"));
                ImGui.text(ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.range", source.getStartTime(), source.getEndTime()));
                ImGui.text(ActorPropertyAdapterI18n.tr("gui.director.actor.route.readonly_speed", source.getSpeed()));
                ImGui.text(ActorPropertyAdapterI18n.tr("gui.director.actor.route.readonly_loop",
                        ActorPropertyAdapterI18n.routeLoopLabel(source.getLoopMode())));
                ImGui.text(ActorPropertyAdapterI18n.tr(source.isAlignRotationToRoute()
                        ? "gui.director.actor.route.align_on" : "gui.director.actor.route.align_off"));
                ImGui.text(ActorPropertyAdapterI18n.tr("gui.director.actor.route.readonly_smooth",
                        ActorPropertyAdapterI18n.tr(source.isSmoothTravel()
                                ? "gui.director.actor.state_edit.on" : "gui.director.actor.state_edit.off")));
                ImGui.text(ActorPropertyAdapterI18n.tr("gui.director.actor.route.readonly_turn", source.getEndpointTurnDuration()));
                int index = 0;
                for (var point : source.getWaypoints())
                    ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Route.WAYPOINT_FMT, ++index) + " · " + point);
                return false;
            }
        }
        ActorRouteClip clip = session.draft();
        UITheme.title(getAdapterName());
        float curveLen = com.director.ui.actor.path.ActorRouteMotionParams.curveLength(clip);
        boolean once = clip.getLoopMode() == ActorRouteClip.LoopMode.ONCE;
        float avgSpeed = com.director.ui.actor.path.ActorRouteMotionParams.averageSpeed(clip, curveLen);

        if (Card.begin("actor_route_clip.section_asset", ActorPropertyAdapterI18n.tr("gui.director.actor.route.section_asset"))) {
            java.util.UUID sourcePathId = source.getSourcePathId();
            var bound = sourcePathId == null ? null
                    : com.director.actor.path.ActorPathLibraryManager.getPath(sourcePathId);
            if (sourcePathId != null && bound == null) {
                ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.route.ownership_missing"));
            } else {
                ImGui.textWrapped(ActorPropertyAdapterI18n.tr(bound == null
                        ? "gui.director.actor.route.ownership_independent"
                        : "gui.director.actor.route.ownership_shared"));
                if (bound != null) ImGui.textWrapped(bound.getName());
            }
            ImGui.text(ActorPropertyAdapterI18n.tr("gui.director.actor.route.curve_length_fmt", curveLen));
            ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.WAYPOINT_COUNT_FMT,
                    clip.getWaypoints().size()));
            boolean canEditAsset = model != null && !model.isPlaying() && !model.isScrubbing()
                    && owner != null && !owner.isLocked() && !owner.isMuted() && !source.isMuted();
            ImGui.beginDisabled(!canEditAsset);
            if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.route.edit_path") + "##routeEditPath")) {
                String openError = openPathEditor(source);
                if (!openError.isEmpty()) durationError = openError;
            }
            if (bound != null) {
                ImGui.sameLine();
                if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.route.make_independent")
                        + "##routeMakeIndependent")) {
                    try {
                        // Commit pending gesture first so independent bake does not discard legal edits.
                        if (session != null) {
                            try { session.commit(); }
                            catch (RuntimeException pending) { session.cancel(); throw pending; }
                            session = null;
                        }
                        com.director.ui.actor.path.ActorPathEditing.makeIndependent(model, owner, source);
                        durationError = "";
                        error = "";
                        com.director.ui.actor.path.ActorRouteMotionParams.invalidateLengthCache();
                        // Drop stale draft; next frame re-resolves an independent edit session.
                        ImGui.endDisabled();
                        Card.end();
                        return false;
                    } catch (RuntimeException failure) {
                        durationError = failure.getMessage() == null ? "" : failure.getMessage();
                    }
                }
            }
            ImGui.endDisabled();
        }
        Card.end();

        if (Card.begin("actor_route_clip.section_motion", ActorPropertyAdapterI18n.tr("gui.director.actor.route.section_motion"))) {
            ActorRouteClip.LoopMode[] loopModes = ActorRouteClip.LoopMode.values();
            ImInt loop = new ImInt(clip.getLoopMode().ordinal());
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Route.LOOP_MODE));
            if (ImGui.combo("##routeLoop", loop, ActorPropertyAdapterI18n.routeLoopLabels())) {
                clip.setLoopMode(loopModes[Math.max(0, Math.min(loop.get(), loopModes.length - 1))]);
            }
            observe("loop");
            once = clip.getLoopMode() == ActorRouteClip.LoopMode.ONCE;
            avgSpeed = com.director.ui.actor.path.ActorRouteMotionParams.averageSpeed(clip, curveLen);

            if (once) {
                PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.route.control_mode"));
                ImInt mode = new ImInt(controlMode.ordinal());
                String[] modeLabels = {
                        ActorPropertyAdapterI18n.tr("gui.director.actor.route.control_by_duration"),
                        ActorPropertyAdapterI18n.tr("gui.director.actor.route.control_by_speed")
                };
                if (ImGui.combo("##routeControlMode", mode, modeLabels)) {
                    controlMode = com.director.ui.actor.path.ActorRouteMotionParams.ControlMode.values()[
                            Math.max(0, Math.min(mode.get(), modeLabels.length - 1))];
                }
                // Switching control mode is UI-only — do not observe/commit.

                float sourceDur = com.director.ui.actor.path.ActorRouteMotionParams.sourceLength(clip);
                if (controlMode == com.director.ui.actor.path.ActorRouteMotionParams.ControlMode.BY_DURATION) {
                    imgui.type.ImFloat duration = new imgui.type.ImFloat(sourceDur);
                    PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.route.source_duration"));
                    if (ImGui.dragFloat("##routeSourceDuration", duration.getData(), 0.05f, 0.1f, 10000f, "%.2f s",
                            imgui.flag.ImGuiSliderFlags.AlwaysClamp)) {
                        if (!com.director.ui.actor.path.ActorRouteMotionParams.setOnceSourceDuration(clip, duration.get())) {
                            durationError = ActorPropertyAdapterI18n.tr("gui.director.actor.route.invalid_duration");
                        } else {
                            durationError = "";
                        }
                    }
                    observe("sourceDuration");
                    ImGui.text(ActorPropertyAdapterI18n.tr("gui.director.actor.route.average_speed_fmt",
                            com.director.ui.actor.path.ActorRouteMotionParams.averageSpeed(clip, curveLen)));
                } else {
                    float[] speed = {Math.clamp(avgSpeed, 0.05f, 20f)};
                    PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.route.average_speed"));
                    if (ImGui.sliderFloat("##routeAvgSpeed", speed, 0.05f, 20.0f, "%.2f /s")) {
                        if (!com.director.ui.actor.path.ActorRouteMotionParams.setOnceAverageSpeed(clip, speed[0])) {
                            durationError = ActorPropertyAdapterI18n.tr("gui.director.actor.route.invalid_speed");
                        } else {
                            durationError = "";
                        }
                    }
                    observe("avgSpeed");
                    ImGui.text(ActorPropertyAdapterI18n.tr("gui.director.actor.route.source_duration_fmt",
                            com.director.ui.actor.path.ActorRouteMotionParams.sourceLength(clip)));
                }
                if (avgSpeed > 20f + 1e-3f) {
                    ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.route.once_speed_uncapped_hint", avgSpeed));
                }
                ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.route.source_speed_hint"));
                PropertyRow.label(ActorPropertyAdapterI18n.tr("gui.director.actor.route.smooth_travel"));
                if (ImGui.checkbox("##actor_route_clip_smooth_travel", clip.isSmoothTravel()))
                    clip.setSmoothTravel(!clip.isSmoothTravel());
                observe("smoothTravel");
            } else {
                float[] speed = {clip.getSpeed()};
                PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Route.SPEED));
                if (ImGui.sliderFloat("##routeSpeed", speed, 0.05f, 20.0f, "%.2f /s")) {
                    clip.setSpeed(speed[0]);
                }
                observe("speed");
                ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.route.loop_speed_hint"));
            }
            boolean align = clip.isAlignRotationToRoute();
            PropertyRow.label(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Route.ALIGN_ROTATION));
            if (ImGui.checkbox("##routeAlign", align)) {
                clip.setAlignRotationToRoute(!align);
            }
            observe("align");
            if (model != null) {
                float playhead = model.getCurrentTime();
                boolean transformOwns = com.director.ui.actor.pose.ActorMovementSource
                        .transformOverridesRoute(owner, playhead);
                float instant = com.director.ui.actor.path.ActorRouteMotionParams
                        .playheadSampleSpeed(clip, playhead);
                ImGui.text(ActorPropertyAdapterI18n.tr("gui.director.actor.route.path_sample_speed_fmt", instant));
                if (transformOwns) {
                    InlineNotice.draw(InlineNotice.Level.WARNING,
                            ActorPropertyAdapterI18n.tr("gui.director.actor.route.path_sample_speed_overridden"));
                }
            }
            if (!durationError.isEmpty()) {
                InlineNotice.draw(InlineNotice.Level.ERROR, durationError);
            }
        }
        Card.end();

        if (Card.begin("actor_route_clip.section_timeline", ActorPropertyAdapterI18n.tr("gui.director.actor.route.section_timeline"))) {
            ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.START_FMT, clip.getStartTime()));
            imgui.type.ImFloat visible = new imgui.type.ImFloat(clip.getLength());
            PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.route.visible_duration"));
            if (ImGui.dragFloat("##routeVisibleDuration", visible.getData(), 0.05f, 0.1f, 10000f, "%.2f s",
                    imgui.flag.ImGuiSliderFlags.AlwaysClamp)) {
                if (!com.director.ui.actor.path.ActorRouteMotionParams.trimVisibleDuration(clip, visible.get())) {
                    durationError = ActorPropertyAdapterI18n.tr("gui.director.actor.route.invalid_duration");
                } else {
                    durationError = "";
                }
            }
            observe("visibleDuration");
            ImGui.text(ActorPropertyAdapterI18n.tr("gui.director.actor.route.source_offset_fmt", clip.getSourceOffset()));
            if (once) {
                ImGui.text(ActorPropertyAdapterI18n.tr("gui.director.actor.route.trim_avg_speed_fmt",
                        com.director.ui.actor.path.ActorRouteMotionParams.averageSpeed(clip, curveLen)));
                if (com.director.ui.actor.path.ActorRouteMotionParams.isFullyPastSource(clip)) {
                    InlineNotice.draw(InlineNotice.Level.WARNING,
                            ActorPropertyAdapterI18n.tr("gui.director.actor.route.source_fully_past"));
                } else if (com.director.ui.actor.path.ActorRouteMotionParams.isPartiallyPastSource(clip)) {
                    InlineNotice.draw(InlineNotice.Level.WARNING,
                            ActorPropertyAdapterI18n.tr("gui.director.actor.route.source_partially_past"));
                }
            }
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.route.visible_duration_hint"));
        }
        Card.end();

        if (ImGui.collapsingHeader(ActorPropertyAdapterI18n.tr("gui.director.actor.route.section_advanced"))) {
            ImGui.beginDisabled(source.getSourcePathId() != null);
            ActorRouteClip.InterpolationMode[] interpolationModes = ActorRouteClip.InterpolationMode.values();
            ImInt interpolation = new ImInt(clip.getInterpolationMode().ordinal());
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Route.INTERPOLATION));
            if (ImGui.combo("##routeInterpolation",
                    interpolation, ActorPropertyAdapterI18n.routeInterpolationLabels())) {
                clip.setInterpolationMode(interpolationModes[Math.max(0, Math.min(interpolation.get(), interpolationModes.length - 1))]);
            }
            observe("interpolation"); ImGui.endDisabled();
            if (clip.getLoopMode() == ActorRouteClip.LoopMode.PING_PONG) {
                boolean stopTurn = clip.getEndpointTurnDuration() > 0;
                PropertyRow.label(ActorPropertyAdapterI18n.tr("gui.director.actor.route.stop_turn"));
                if (ImGui.checkbox("##routeStopTurn", stopTurn)) clip.setEndpointTurnDuration(stopTurn ? 0 : .35f);
                observe("stopTurn");
                if (clip.getEndpointTurnDuration() > 0) {
                    float[] seconds = {clip.getEndpointTurnDuration()};
                    PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.route.turn_duration"));
                    if (ImGui.sliderFloat("##routeTurnDuration", seconds, .1f, 2f, "%.2f s"))
                        clip.setEndpointTurnDuration(seconds[0]);
                    observe("turnDuration");
                }
            }
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.route.legacy_jump_hidden"));
        }

        try {
            if (Card.begin("actor_route_clip.section_waypoints", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Route.SECTION_WAYPOINTS))) {
                if (source.getSourcePathId() != null) ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.route.linked_hint"));
                ImGui.beginDisabled(source.getSourcePathId() != null);
                boolean scrollableWaypoints = clip.getWaypoints().size() > 5;
                boolean openWaypoints = !scrollableWaypoints || ImGui.beginChild("##route_waypoints_list", 0f, UITheme.scaled(180f), true);
                if (openWaypoints) {
                    for (int i = 0; i < clip.getWaypoints().size(); i++) {
                        Vector3f point = clip.getWaypoints().get(i);
                        float[] xyz = {point.x, point.y, point.z};
                        PropertyRow.label(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Route.WAYPOINT_FMT, i + 1));
                        float buttonWidth = ImGui.calcTextSize(Icons.DELETE).x + 2f * ImGui.getStyle().getFramePadding().x;
                        float available = ImGui.getContentRegionAvailX();
                        float fieldWidth = available - buttonWidth - ImGui.getStyle().getItemSpacing().x;
                        boolean inline = fieldWidth >= UITheme.scaled(72f);
                        ImGui.setNextItemWidth(inline ? fieldWidth : -1f);
                        if (ImGui.dragFloat3("##routePoint" + i, xyz, 0.1f, 0f, 0f, "%.2f")) {
                            if (new Vector3f(xyz[0], xyz[1], xyz[2]).isFinite()) clip.setWaypoint(i, xyz[0], xyz[1], xyz[2]);
                        }
                        observe("point" + i);
                        if (inline) ImGui.sameLine();
                        ImGui.beginDisabled(clip.getWaypoints().size() <= 2);
                        if (ImGui.button(Icons.DELETE + "##deleteRoutePoint" + i)) {
                            clip.removeWaypoint(i);
                            ImGui.endDisabled();
                            break;
                        }
                        ImGui.endDisabled();
                    }
                }
                if (scrollableWaypoints) {
                    ImGui.endChild();
                }
                ImGui.beginDisabled(clip.getWaypoints().size() >= 2048);
                if (ImGui.button(Icons.ADD + " "
                        + ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Route.ADD_WAYPOINT) + "##addRoutePoint")) {
                    Vector3f last = clip.getWaypoints().isEmpty()
                            ? new Vector3f()
                            : clip.getWaypoints().getLast();
                    clip.addWaypoint(last.x, last.y, last.z);
                }
                ImGui.endDisabled();
                ImGui.endDisabled();
            }
        } finally {
            Card.end();
        }

        if (session != null && activeWidget != null && !activeWidgetRendered) {
            session.cancel(); session = null;
        }
        if (session != null && (released || !ImGui.isAnyItemActive())) {
            try {
                if (!session.commit()) error = ActorPropertyAdapterI18n.tr("gui.director.actor.route.cancelled");
                else error = "";
            } catch (RuntimeException failure) { error = failure.getMessage(); session.cancel(); }
            session = null;
        }
        if (!error.isEmpty()) InlineNotice.draw(InlineNotice.Level.ERROR, error);
        // Commands mark the model dirty; do not trigger per-frame inspector persistence.
        return false;
    }

    private static String openPathEditor(ActorRouteClip source) {
        var client = net.minecraft.client.MinecraftClient.getInstance();
        if (client == null || client.world == null)
            return ActorPropertyAdapterI18n.tr("gui.director.actor.path.tool_inactive");
        var model = com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null)
            return ActorPropertyAdapterI18n.tr("gui.director.actor.route.unavailable");
        if (model.isPlaying() || model.isScrubbing())
            return ActorPropertyAdapterI18n.tr("gui.director.actor.path.pause");
        var owner = source.getTimelineClip() == null ? null : source.getTimelineClip().getParentTrack();
        if (owner != null && (owner.isLocked() || owner.isMuted()) || source.isMuted())
            return ActorPropertyAdapterI18n.tr("gui.director.actor.route.unavailable");
        java.util.UUID pathId = source.getSourcePathId();
        if (pathId != null) {
            var bound = com.director.actor.path.ActorPathLibraryManager.getPath(pathId);
            if (bound == null)
                return ActorPropertyAdapterI18n.tr("gui.director.actor.path_movement.missing");
            if (bound.isLocked())
                return ActorPropertyAdapterI18n.tr("gui.director.actor.path.locked_edit");
        }
        var tools = com.director.ui.tools.ToolRegistry.get();
        tools.initializeIfNeeded();
        String previousTool = tools.getActiveNonSelectionToolId();
        boolean wasPathTool = com.director.ui.tools.ToolRegistry.ACTOR_PATH_TOOL_ID.equals(previousTool);
        var controller = com.director.ui.actor.path.ActorPathController.getInstance();
        java.util.UUID previousLib = controller.getEditingLibraryPathId();
        ActorRouteClip previousClip = controller.getEditingClip();
        if (!wasPathTool) {
            if (!tools.activate(com.director.ui.tools.ToolRegistry.ACTOR_PATH_TOOL_ID) || !controller.isActive()) {
                restoreAfterOpenFailure(tools, previousTool, wasPathTool, controller, previousLib, previousClip);
                return ActorPropertyAdapterI18n.tr("gui.director.actor.path.tool_inactive");
            }
        } else if (!controller.isActive()) {
            if (!tools.activate(com.director.ui.tools.ToolRegistry.ACTOR_PATH_TOOL_ID) || !controller.isActive()) {
                restoreAfterOpenFailure(tools, previousTool, wasPathTool, controller, previousLib, previousClip);
                return ActorPropertyAdapterI18n.tr("gui.director.actor.path.tool_inactive");
            }
        }
        if (pathId != null) {
            controller.loadPathForEditing(pathId);
            if (!pathId.equals(controller.getEditingLibraryPathId())) {
                restoreAfterOpenFailure(tools, previousTool, wasPathTool, controller, previousLib, previousClip);
                String reason = controller.getLastError();
                return reason == null || reason.isEmpty()
                        ? ActorPropertyAdapterI18n.tr("gui.director.actor.path_movement.missing") : reason;
            }
            return "";
        }
        var wrapper = source.getTimelineClip();
        if (wrapper != null) model.selectItem(wrapper, false);
        if (!controller.loadRouteClipForEditing(source) || controller.getEditingClip() != source
                || controller.getEditingLibraryPathId() != null) {
            restoreAfterOpenFailure(tools, previousTool, wasPathTool, controller, previousLib, previousClip);
            String reason = controller.getLastError();
            return reason == null || reason.isEmpty()
                    ? ActorPropertyAdapterI18n.tr("gui.director.actor.route.unavailable") : reason;
        }
        return "";
    }

    /**
     * On failure: if the user was already on the path tool, restore the prior edit target
     * instead of clearing the tool. Otherwise restore the previous non-path tool.
     */
    private static void restoreAfterOpenFailure(
            com.director.ui.tools.ToolRegistry tools, String previousTool, boolean wasPathTool,
            com.director.ui.actor.path.ActorPathController controller,
            java.util.UUID previousLib, ActorRouteClip previousClip) {
        if (wasPathTool) {
            if (previousLib != null) controller.loadPathForEditing(previousLib);
            else if (previousClip != null) controller.loadRouteClipForEditing(previousClip);
            return;
        }
        if (previousTool == null || previousTool.isBlank()) {
            tools.clearNonSelectionActiveTool();
            return;
        }
        tools.activate(previousTool);
    }
}
