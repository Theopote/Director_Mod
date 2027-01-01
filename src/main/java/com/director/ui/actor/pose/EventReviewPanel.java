package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance.Recipe;
import com.director.actor.animation.asset.*;
import com.director.timeline.model.entity.EntityAnimationClip;
import com.director.ui.actor.pose.PerformanceEventEdits.Selection;
import imgui.ImGui;
import imgui.type.ImBoolean;
import java.util.*;

/** Staged decisions for one target. Discard them when the target or the proposed recipe changes. */
final class EventReviewPanel {

    private EntityAnimationClip target;
    private PerformanceEventEdits.Review review;
    private final Set<Integer> restore=new HashSet<>();
    private boolean conflictsOnly;
    private int page,restorableCount;
    private static final int PAGE=10;

    void clear() {
        target=null;
        review=null;
        restore.clear();
        page=0;
        restorableCount=0;
        conflictsOnly=false;
    }

    private static String tr(String key) {
        return com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.assets.review_"+key);
    }

    static String describe(AnimationMarker marker) {
        if (marker==null) return "—";
        var action=marker.resolvedAction();
        return String.format(Locale.ROOT,"%.3fs · %s %s",marker.time(),marker.name(),
                action==null?"":action.type().getDisplayName());
    }

    private static void details(AnimationMarker marker) {
        if (marker==null) return;
        var action=marker.resolvedAction();
        if (action!=null) ImGui.textWrapped(action.params().toString());
    }

    void prepare(EntityAnimationClip clip,AnimationAsset source,Recipe recipe) {
        if (target!=clip || review==null || !review.matches(source,recipe)) {
            clear();
            conflictsOnly=clip==null;
            target=clip;
            review=PerformanceEventEdits.review(source,recipe);
            for (var row:review.rows()) if (row.restorable()) restorableCount++;
        }
    }

    Selection selection() { return new Selection(review,restore); }
    int size() { return review.rows().size(); }
    int conflicts() { return restorableCount; }
    int selected() { return restore.size(); }
    void selectAll(boolean selected) {
        restore.clear();
        if (selected) for (int i=0;i<size();i++) if (review.rows().get(i).restorable()) restore.add(i);
    }

    Selection draw(EntityAnimationClip clip,AnimationAsset source,Recipe recipe) {
        prepare(clip,source,recipe);
        return drawPrepared();
    }

    Selection drawPrepared() {
        var clip=target;
        var rows=review.rows();
        if (rows.isEmpty()) return new Selection(review,restore);
        int conflicts=conflicts();
        if (clip==null && conflicts==0) return new Selection(review,restore);
        String title=tr("title")+"  "+rows.size()+" · "+tr("restore")+" "+restore.size()+"/"+conflicts;
        if (ImGui.treeNode(title+"###performanceEventReview")) {
            try {
                ImGui.textWrapped(tr(clip==null?"asset_hint":"hint"));
                var filter=new ImBoolean(conflictsOnly);
                if (ImGui.checkbox(tr("filter"),filter)) { conflictsOnly=filter.get(); page=0; }
                if (conflicts>0) {
                    if (ImGui.smallButton(tr("all"))) {
                        selectAll(true);
                    }
                    ImGui.sameLine();
                    if (ImGui.smallButton(tr("reset"))) restore.clear();
                }
                int count=conflictsOnly?conflicts:rows.size();
                if (count==0) ImGui.textDisabled(tr("empty"));
                if (count>PAGE) {
                    if (ImGui.smallButton("<##prevEvents")) page=Math.max(0,page-1);
                    ImGui.sameLine();
                    ImGui.text((page+1)+" / "+((count+PAGE-1)/PAGE));
                    ImGui.sameLine();
                    if (ImGui.smallButton(">##nextEvents")) page=Math.min((count-1)/PAGE,page+1);
                }
                int shown=0;
                for (int i=0;i<rows.size();i++) {
                    var row=rows.get(i);
                    if (conflictsOnly && !row.restorable()) continue;
                    if (shown++<page*PAGE) continue;
                    if (shown>(page+1)*PAGE) break;
                    ImGui.pushID(i);
                    try {
                        ImGui.separator();
                        ImGui.textDisabled(tr(row.kind().name().toLowerCase(Locale.ROOT)));
                        if (row.restorable()) {
                            var choice=new ImBoolean(restore.contains(i));
                            if (ImGui.checkbox(tr("restore"),choice)) {
                                if (choice.get()) restore.add(i); else restore.remove(i);
                            }
                            ImGui.textWrapped(tr("original")+"  "+describe(row.original()));
                            details(row.original());
                        }
                        var result=restore.contains(i)?row.original():row.after();
                        ImGui.textWrapped(describe(row.before())+"  →  "+describe(result));
                        if (row.kind()==PerformanceEventEdits.Kind.REPLACE || row.restorable()) {
                            if (row.before()!=null) { ImGui.textDisabled(tr("before")); details(row.before()); }
                            if (result!=null) { ImGui.textDisabled(tr("after")); details(result); }
                        }
                    } finally { ImGui.popID(); }
                }
            } finally { ImGui.treePop(); }
        }
        return new Selection(review,restore);
    }
}
