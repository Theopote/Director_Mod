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
    static final ImInt assetScope=new ImInt();
    static final ImString version=new ImString("1.0.0",48);
    private static PerformanceTemplate.Kind reveal;

    private static String tr(String key) { return I18n.translate("gui.director.actor.assets."+key); }
    static void clear() {
        draft.clear();
        opened=List.of();
        assetScope.set(0);
        version.set("1.0.0");
        reveal=null;
    }
    static List<PerformanceTemplate> selection() { return List.copyOf(draft); }
    static void open(List<PerformanceTemplate> templates) { opened=List.copyOf(templates); }

    static void addButton(String name,String code) {
        boolean present=draft.stream().anyMatch(t->t.code().equals(code));
        ImGui.beginDisabled(present || draft.size()>=256);
        if (ImGui.button(tr(present?"template_added":"template_add")+"##"+code,-1,0)) {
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
        switch(t.kind()) {
            case DUET -> ActorAnimationAssetPanel.loadDuet(ActorDuet.Recipe.decode(t.code()));
            case WARDROBE -> CrowdStagePanel.loadWardrobe(CrowdWardrobe.decode(t.code()));
            case CROWD -> CrowdStagePanel.load(CrowdScene.Template.decode(t.code()));
        }
        reveal=t.kind();
    }

    static void reveal(String section) {
        if (reveal==null) return;
        boolean duet=reveal==PerformanceTemplate.Kind.DUET;
        if (duet!=section.equals("duet")) return;
        ImGui.setNextItemOpen(true,imgui.flag.ImGuiCond.Always);
        if (duet || section.equals("wardrobe") || section.equals("stage") && reveal==PerformanceTemplate.Kind.CROWD)
            reveal=null;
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
