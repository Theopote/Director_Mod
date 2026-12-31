package com.director.ui.actor.pose;

import com.director.actor.animation.pack.PerformanceTemplate;
import imgui.ImGui;
import imgui.type.*;
import net.minecraft.client.resource.language.I18n;
import java.util.*;

/** Explicit export selection, scoped to the open editor model. */
final class PerformancePackPanel {
    private static final List<PerformanceTemplate> draft=new ArrayList<>();
    private static List<PerformanceTemplate> opened=List.of();
    private static List<com.director.actor.animation.pack.AnimationPackManifest> session=List.of();
    static final ImInt assetScope=new ImInt();
    static final ImString version=new ImString("1.0.0",48);
    private static PerformanceTemplate.Kind reveal;

    private static String tr(String key) { return I18n.translate("gui.director.actor.assets."+key); }
    static void clear() {
        draft.clear();
        opened=List.of();
        session=List.of();
        PersonalTemplatePanel.reset();
        assetScope.set(0);
        version.set("1.0.0");
        reveal=null;
    }
    static int draftSize() { return draft.size(); }
    static List<PerformanceTemplate> selection() { return List.copyOf(draft); }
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
            if (draft.isEmpty()) assetScope.set(2);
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
                ImGui.textUnformatted(tr("template_"+t.kind().name().toLowerCase(Locale.ROOT))+" · "+t.name());
                if (ImGui.smallButton(tr("template_load"))) load(t);
                if (editing) {
                    ImGui.sameLine();
                    if (ImGui.smallButton(tr("template_remove"))) {
                        draft.remove(i);
                        if (draft.isEmpty() && assetScope.get()==2) assetScope.set(0);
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
            ImGui.textUnformatted(tr("template_draft")+" · "+draft.size());
            ImGui.pushID("templateDraft");
            try { list(draft,true); } finally { ImGui.popID(); }
        }
        ImGui.setNextItemWidth(-1);
        ImGui.combo("##exportScope",assetScope,new String[]{tr("pack_all"),tr("pack_selected"),tr("pack_none")});
        ImGui.inputText(tr("template_version")+"##bundle",version);
    }
}
