package com.director.ui.actor.selection;

import com.director.core.DirectorServices;
import com.director.ui.actor.pose.ActorKeyframeSelection;
import com.director.ui.properties.PropertyContext;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.timeline.render.ActorRootKeyPropertyUI;
/**
 * Single source of truth for which property page {@link com.director.ui.panels.PropertiesPanel}
 * draws. Tests must assert this path — not a parallel priority list.
 */
public final class ActorPropertyPanelArbitration {
    private ActorPropertyPanelArbitration() {}

    public static ActorPropertyPanelPage resolvePage() {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (ActorRootKeyPropertyUI.isInspecting(model))
            return ActorPropertyPanelPage.ROOT_KEYFRAME;
        var keys = ActorKeyframeSelection.getInstance().snapshot(model);
        if (keys != null && keys.focused() && !keys.keys().isEmpty())
            return ActorPropertyPanelPage.BONE_KEYFRAME;
        if (PropertyContextService.get().getActorInspection() != null)
            return ActorPropertyPanelPage.ACTOR_OR_GROUP_IDENTITY;
        PropertyContext ctx = PropertyContextService.get().getCurrentContext();
        // Match PropertiesPanel: any TOOL context (selection or non-selection tool).
        if (ctx == PropertyContext.TOOL)
            return ActorPropertyPanelPage.ACTIVE_TOOL;
        if (ctx == PropertyContext.NONE) return ActorPropertyPanelPage.PROJECT_OVERVIEW;
        if (ctx == PropertyContext.TIMELINE || ctx == PropertyContext.WORLD)
            return ActorPropertyPanelPage.TIMELINE_OR_WORLD;
        return ActorPropertyPanelPage.PROJECT_OVERVIEW;
    }
}
