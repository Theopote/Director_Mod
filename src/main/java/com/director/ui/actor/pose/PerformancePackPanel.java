package com.director.ui.actor.pose;

import com.director.actor.animation.pack.PerformanceTemplate;
import imgui.ImGui;
import imgui.type.*;
import net.minecraft.client.resource.language.I18n;
import java.util.*;

/** Explicit export selection, scoped to the open editor model. */
final class PerformancePackPanel {
    private static final Set<String> unchecked=new HashSet<>();
    private static final List<PerformanceTemplate> draft=new ArrayList<>();
    private static List<PerformanceTemplate> opened=List.of();
    private static List<com.director.actor.animation.pack.AnimationPackManifest> session=List.of();
    static final ImInt assetScope=new ImInt();
    static final ImString version=new ImString("1.0.0",48);
    private static PerformanceTemplate.Kind reveal;

    private static String tr(String key) { return I18n.translate("gui.director.actor.assets."+key); }
    static void clear() {
        draft.clear();
        unchecked.clear();
        opened=List.of();
        session=List.of();
        PersonalTemplatePanel.reset();
        assetScope.set(0);
        version.set("1.0.0");
        reveal=null;
    }
    static int draftSize() { return draft.size(); }
    static List<PerformanceTemplate> selection() { return draft.stream().filter(t->!unchecked.contains(t.name())).toList(); }
    static List<PerformanceTemplate> candidates() { return List.copyOf(draft); }
    static Set<String> unchecked() { return Set.copyOf(unchecked); }
    static void restore(PublicationDraft value) {
        draft.clear();
        draft.addAll(value.templates());
        unchecked.clear();
        unchecked.addAll(value.unchecked());
        version.set(value.version());
        assetScope.set(3);
    }
    static List<com.director.actor.animation.pack.AnimationPackManifest> session() { return session; }
    static void open(com.director.actor.animation.pack.AnimationPackManifest pack) {
        opened=pack.templates();
        var next=new ArrayList<com.director.actor.animation.pack.AnimationPackManifest>();
        next.add(pack);
        session.stream().filter(p->!p.packId().equals(pack.packId())).forEach(next::add);
        session=List.copyOf(next);
    }

    static void addButton(String name,String code) {
        PersonalTemplatePanel.saveButton(name,code);
        exportButton(name,code);
    }

    static void exportButton(String name,String code) {
        boolean present=draft.stream().anyMatch(t->t.code().equals(code));
        ImGui.beginDisabled(present || draft.size()>=256);
        if (ImGui.button(tr(present?"template_added":"template_add")+"##"+code.hashCode(),-1,0)) {
            String unique=name;
            var names=draft.stream().map(PerformanceTemplate::name).toList();
            for (int n=2;names.contains(unique);n++) {
                String suffix=" ("+n+")";
                unique=name.substring(0,Math.min(name.length(),128-suffix.length()))+suffix;
            }
            if (draft.isEmpty() && assetScope.get()!=3) assetScope.set(2);
            draft.add(new PerformanceTemplate(unique,code));
        }
        ImGui.endDisabled();
    }

    static void load(PerformanceTemplate t) {
        PersonalTemplatePanel.loaded(null);
        switch(t.kind()) {
            case SOLO -> {
                var solo=SoloTemplate.decode(t);
                ActorAnimationAssetPanel.loadRecipe(solo.recipe(),solo.speed(),t.name());
            }
            case ENSEMBLE -> ActorAnimationAssetPanel.ensemble.load(
                    com.director.actor.animation.pack.EnsembleTemplate.decode(t.code()),t.name());
            case DUET -> ActorAnimationAssetPanel.loadDuet(ActorDuet.Recipe.decode(t.code()));
            case WARDROBE -> CrowdStagePanel.loadWardrobe(CrowdWardrobe.decode(t.code()));
            case CAST -> ActorAnimationAssetPanel.loadCast(CrowdCastTemplate.decode(t.code()));
            case CROWD -> CrowdStagePanel.load(CrowdScene.Template.decode(t.code()));
        }
        TemplateBrowser.remember(t);
        reveal=t.kind();
        ActorAnimationAssetPanel.showTemplate(reveal);
    }

    static boolean revealWardrobe() {
        if (reveal==PerformanceTemplate.Kind.WARDROBE) {
            ImGui.setNextItemOpen(true,imgui.flag.ImGuiCond.Always);
            reveal=null;
            return true;
        }
        return false;
    }

    static void list(List<PerformanceTemplate> templates,boolean editing) {
        for (int i=0;i<templates.size();i++) {
            var t=templates.get(i);
            ImGui.pushID(i);
            try {
                if (editing) {
                    var checked=new ImBoolean(!unchecked.contains(t.name()));
                    if (ImGui.checkbox("##include",checked)) {
                        if (checked.get()) unchecked.remove(t.name()); else unchecked.add(t.name());
                    }
                    ImGui.sameLine();
                }
                ImGui.textWrapped(tr("template_"+t.kind().name().toLowerCase(Locale.ROOT))+" · "+t.name());
                if (ImGui.smallButton(tr("template_load"))) load(t);
                if (editing) {
                    ImGui.sameLine();
                    if (ImGui.smallButton(tr("template_remove"))) {
                        unchecked.remove(t.name());
                        draft.remove(i);
                        break;
                    }
                } else addButton(t.name(),t.code());
            } finally { ImGui.popID(); }
        }
    }

    static void draw() {
        if (!opened.isEmpty() && ImGui.treeNode(tr("template_recent")+"###recentTemplates")) {
            try { list(opened,false); } finally { ImGui.treePop(); }
        }
        if (!draft.isEmpty()) {
            ImGui.textUnformatted(tr("template_draft")+" · "+(draft.size()-unchecked.size())+" / "+draft.size());
            ImGui.pushID("templateDraft");
            try {
                if (ImGui.smallButton(tr("draft_all"))) unchecked.clear();
                ImGui.sameLine();
                if (ImGui.smallButton(tr("draft_none"))) for (var t:draft) unchecked.add(t.name());
                ImGui.beginChild("##templateChecklist",0,ImGui.getTextLineHeightWithSpacing()*Math.min(9,3*draft.size())+8,true);
                try { list(draft,true); } finally { ImGui.endChild(); }
            } finally { ImGui.popID(); }
        }
        ImGui.setNextItemWidth(-1);
        ImGui.combo("##exportScope",assetScope,new String[]{tr("pack_all"),tr("pack_selected"),tr("pack_none"),tr("draft_custom")});
        ImGui.inputText(tr("template_version")+"##bundle",version);
        String next=PublicationDraft.increment(version.get().strip());
        if (next!=null && ImGui.smallButton(tr("draft_increment")+" · "+next)) version.set(next);
    }
}
