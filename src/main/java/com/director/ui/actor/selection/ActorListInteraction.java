package com.director.ui.actor.selection;

import com.director.actor.Actor;
import com.director.core.DirectorServices;
import com.director.ui.actor.pose.ActorKeyframeSelection;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.timeline.render.ActorRootKeyPropertyUI;
import com.director.ui.tools.ToolRegistry;

/**
 * Actor-list gestures. A row click keeps the current tool, or opens the actor track when no
 * tool is active. Identity editing is a separate gesture.
 */
public final class ActorListInteraction {
    private ActorListInteraction() {}

    public static void selectRow(Actor actor) {
        if (actor == null) return;
        ActorSelectionHub.selectActor(actor.getActorId());
        if (ToolRegistry.get().hasNonSelectionActiveTool()) {
            PropertyContextService.get().releaseActorInspection();
            return;
        }
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        var track = ActorSelectionTarget.resolve(model, actor.getActorId());
        if (model == null || track == null) return;
        model.selectItem(track, false);
        DirectorServices.get().uiSelection().selectTrack(track);
    }

    public static void edit(Actor actor) {
        if (actor == null) return;
        ActorKeyframeSelection.getInstance().clear();
        ActorRootKeyPropertyUI.leave();
        ActorSelectionHub.selectActor(actor.getActorId());
        PropertyContextService.get().inspectActorObject(actor);
    }
}
