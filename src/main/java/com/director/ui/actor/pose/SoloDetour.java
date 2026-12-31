package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance.Recipe;
import com.director.timeline.model.*;
import imgui.ImGui;
import net.minecraft.client.resource.language.I18n;
import org.joml.Vector3f;

/** A proposal belongs to one actor, one recipe and one obstruction. */
final class SoloDetour {
    private record Context(TimelineTrack track,Recipe recipe,SoloStaging.Plan plan,long revision,long sampling,
                           Vector3f from,Vector3f goal,Vector3f scale,int completed) {}
    private Context context;
    private java.lang.ref.WeakReference<Object> world=new java.lang.ref.WeakReference<>(null);
    private SequenceDetour search;
    private Recipe proposal;
    private String error;
    private int move;
    private static String label(String key) { return I18n.translate("gui.director.actor.assets.ensemble_"+key); }

    void reset() {
        context=null;
        search=null;
        proposal=null;
        error=null;
    }

    boolean draw(TimelineModel model,TimelineTrack track,Recipe recipe,SoloSequenceEditor editor,
                 SequenceTerrain.Blocked block,SoloStaging.Plan plan,SequenceTerrain terrain) {
        var payload=track.getActorTrackPayload();
        var current=new Context(track,recipe,plan,model.getEditRevision(),payload.samplingRevision(),
                block.from,block.goal,block.scale,block.completed.size());
        var scene=net.minecraft.client.MinecraftClient.getInstance().world;
        if (!current.equals(context) || world.get()!=scene) {
            reset();
            world=new java.lang.ref.WeakReference<>(scene);
            context=current;
        }
        try {
            if (search!=null) {
                if (ImGui.button(label("cancel_search"),-1,0)) { reset(); return false; }
                if (!search.advance(EnsembleGround.terrain(track,block.scale))) return false;
                move=search.move;
                var controls=search.controls();
                search=null;
                proposal=SequenceDetour.replace(recipe,move,d->d.withVia(controls));
            }
            if (proposal!=null) {
                var routes=SequenceRoutes.build(payload,plan,proposal,terrain);
                SequenceRoutePreview.show(model,routes,null);
                ImGui.textWrapped(label("proposal"));
                if (ImGui.button(label("discard_fix"),-1,0)) reset();
                else if (ImGui.button(label("accept_fix"),-1,0)) {
                    SequenceRoutes.build(payload,plan,proposal);
                    editor.applyRoute(proposal,move);
                    reset();
                    return true;
                }
            } else if (ImGui.button(label("find_route"),-1,0)) {
                error=null;
                search=new SequenceDetour(block,EnsembleGround.terrain(track,block.scale),recipe);
            }
        } catch (IllegalArgumentException invalid) {
            reset();
            context=current;
            error=invalid.getMessage();
        }
        if (error!=null) ImGui.textWrapped(error);
        return false;
    }
}
