package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance.Recipe;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.pack.EnsembleTemplate;
import com.director.timeline.model.entity.EntityAnimationClip;
import imgui.ImGui;
import java.util.*;

/** A decision belongs to a clip, even when two actors share one source asset. */
final class CastEventReview {
    private record Role(String name,EntityAnimationClip clip,Recipe recipe) {}
    private final Map<EntityAnimationClip,EventReviewPanel> panels=new LinkedHashMap<>();
    private EntityAnimationClip current;

    void clear() { panels.clear(); current=null; }

    private static String label(String key) {
        return com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.assets.review_"+key);
    }

    PerformanceEventEdits.Batch ensemble(EnsembleDraft source,EnsembleTemplate template,AnimationAssetLibrary library) {
        var roles=new ArrayList<Role>();
        for (int i=0;i<source.tracks().size();i++) {
            var track=source.tracks().get(i);
            var role=template.roles().get(i);
            roles.add(new Role(role.name()+" · "+track.getName(),source.motions().get(track),role.recipe()));
        }
        return draw(roles,library);
    }

    PerformanceEventEdits.Batch crowd(ActorCrowdBatch batch,List<ActorCrowd.Part> parts,AnimationAssetLibrary library) {
        if (batch==null) { clear(); return PerformanceEventEdits.Batch.EMPTY; }
        var roles=parts.stream().map(p->new Role(p.name(),batch.members().get(p.track()).clip(),p.recipe())).toList();
        return draw(roles,library);
    }

    private PerformanceEventEdits.Batch draw(List<Role> roles,AnimationAssetLibrary library) {
        if (roles.size()!=panels.size() || roles.stream().anyMatch(role->!panels.containsKey(role.clip()))) clear();
        var visible=new ArrayList<Role>();
        int conflicts=0,selected=0;
        for (var role:roles) {
            var clip=role.clip();
            var asset=library.find(clip.getAnimationId()).orElse(null);
            if (asset==null || asset.recipe()==null) {
                clear();
                ImGui.textWrapped(label("missing"));
                return null;
            }
            var panel=panels.computeIfAbsent(clip,key->new EventReviewPanel());
            panel.prepare(clip,asset,role.recipe());
            if (panel.size()>0) visible.add(role);
            conflicts+=panel.conflicts();
            selected+=panel.selected();
        }
        if (visible.isEmpty()) return PerformanceEventEdits.Batch.EMPTY;
        if (ImGui.treeNode(label("cast")+" "+visible.size()+" · "+label("restore")+" "+selected+"/"+conflicts+"###castEventReview")) {
            try {
                ImGui.textWrapped(label("cast_hint"));
                if (conflicts>0) {
                    if (ImGui.smallButton(label("cast_all"))) panels.values().forEach(p->p.selectAll(true));
                    ImGui.sameLine();
                    if (ImGui.smallButton(label("cast_reset"))) panels.values().forEach(p->p.selectAll(false));
                }
                var active=visible.stream().filter(role->role.clip()==current).findFirst().orElse(visible.getFirst());
                current=active.clip();
                if (ImGui.beginCombo("##castEventRole",title(active))) {
                    try {
                        for (var role:visible) {
                            if (ImGui.selectable(title(role)+"##"+role.clip().getId(),current==role.clip())) current=role.clip();
                        }
                    } finally { ImGui.endCombo(); }
                }
                ImGui.pushID(current.getId().toString());
                try { panels.get(current).drawPrepared(); }
                finally { ImGui.popID(); }
            } finally { ImGui.treePop(); }
        }
        var choices=new LinkedHashMap<EntityAnimationClip,PerformanceEventEdits.Selection>();
        panels.forEach((clip,panel)->choices.put(clip,panel.selection()));
        return new PerformanceEventEdits.Batch(choices);
    }

    private String title(Role role) {
        var panel=panels.get(role.clip());
        return role.name()+" · "+panel.selected()+"/"+panel.conflicts();
    }
}
