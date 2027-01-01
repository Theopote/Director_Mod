package com.director.ui.actor.pose;

import com.director.actor.animation.pack.PerformanceTemplate;
import com.director.actor.animation.pack.GlobalAnimationPackStore;
import com.director.actor.animation.pack.MotionLink;
import com.director.actor.animation.pack.StepLinks;
import com.director.actor.animation.pack.SequenceTemplate;
import com.director.actor.animation.pack.EnsembleTemplate;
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

    private static String linkIssue="";
    private static final ImString linkSearch=new ImString(256);
    private static final Map<PerformanceTemplate,List<StepLinks.Target>> targetCache=new WeakHashMap<>();

    private static void chooseSource(int replace,StepLinks.Target target) {
        if (ImGui.smallButton(tr(replace<0?"motion_link_add":"motion_link_replace"))) {
            linkIssue="";
            linkSearch.set("");
            ImGui.openPopup("##pickSource");
        }
        if (!ImGui.beginPopup("##pickSource")) return;
        try {
            ImGui.pushTextWrapPos(ImGui.getCursorPosX()+ImGui.getFontSize()*28);
            ImGui.textWrapped(tr("motion_link_hint"));
            ImGui.popTextWrapPos();
            ImGui.setNextItemWidth(ImGui.getFontSize()*28);
            ImGui.inputTextWithHint("##sourceSearch",tr("motion_link_search"),linkSearch);
            String query=linkSearch.get().strip().toLowerCase(Locale.ROOT);
            if (!linkIssue.isEmpty()) ImGui.textWrapped(linkIssue);
            var store=GlobalAnimationPackStore.getInstance();
            boolean found=false;
            int index=0;
            for (var slot:store.slots()) {
                if (!slot.active() || !slot.warnings().isEmpty()) continue;
                var pack=slot.manifest();
                for (var entry:pack.entries()) {
                    String text=pack.packId()+" / "+entry.assetId()+" · "+entry.name();
                    if (!query.isEmpty() && !(text+" "+pack.name()).toLowerCase(Locale.ROOT).contains(query)) continue;
                    found=true;
                    if (!ImGui.smallButton(text+"###source"+index++)) continue;
                    try {
                        String name=replace<0?entry.name():draft.get(replace).name();
                        if (name==null || name.isBlank()) name=entry.assetId();
                        if (name.length()>128) name=name.substring(0,128);
                        var item=target==null?store.link(name,pack.packId(),entry.assetId())
                                :store.linkStep(draft.get(replace),target.role(),target.step(),pack.packId(),entry.assetId());
                        if (replace<0) {
                            String base=item.name();
                            var names=draft.stream().map(PerformanceTemplate::name).toList();
                            for (int n=2;names.contains(name);n++) {
                                String suffix=" ("+n+")";
                                name=base.substring(0,Math.min(base.length(),128-suffix.length()))+suffix;
                            }
                            if (draft.isEmpty() && assetScope.get()!=3) assetScope.set(2);
                            draft.add(new PerformanceTemplate(name,item.code()));
                        } else draft.set(replace,item);
                        ImGui.closeCurrentPopup();
                        return;
                    } catch (IllegalArgumentException invalid) { linkIssue=invalid.getMessage(); }
                }
            }
            if (!found) ImGui.textWrapped(tr(query.isEmpty()?"motion_link_empty":"motion_link_no_results"));
        } finally { ImGui.endPopup(); }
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
                var resolved=GlobalAnimationPackStore.getInstance().resolveTemplate(t);
                if (t.code().startsWith(MotionLink.PREFIX)) {
                    var ref=MotionLink.decode(t.code());
                    ImGui.textWrapped(tr(resolved.isPresent()?"motion_link_source":"motion_link_missing")
                            +" · "+ref.packId()+" / "+ref.assetId());
                    if (editing) chooseSource(i,null);
                } else if ((editing || t.linked()) && (t.code().startsWith(SequenceTemplate.PREFIX)
                        || t.code().startsWith(EnsembleTemplate.PREFIX))) {
                    if (resolved.isEmpty()) ImGui.textWrapped(tr("motion_link_missing"));
                    if (ImGui.treeNode(tr("motion_link_steps")+"###stepLinks")) {
                        try {
                            var targets=targetCache.computeIfAbsent(t,StepLinks::targets);
                            for (var target:targets) {
                                ImGui.pushID(target.role()+"_"+target.step());
                                try {
                                    String role=target.roleName().isEmpty()?"":(target.role()+1)+" · "+target.roleName()+" / ";
                                    ImGui.textWrapped(role+"#"+(target.step()+1)+" · "+target.name());
                                    var ref=target.source();
                                    if (ref!=null) ImGui.textWrapped(tr(GlobalAnimationPackStore.getInstance().available(ref)
                                            ?"motion_link_source":"motion_link_missing")+" · "+ref.packId()+" / "+ref.assetId());
                                    if (editing) chooseSource(i,target);
                                } finally { ImGui.popID(); }
                            }
                        } finally { ImGui.treePop(); }
                    }
                }
                if (resolved.isPresent() && ImGui.smallButton(tr("template_load"))) load(resolved.get());
                if (editing) {
                    ImGui.sameLine();
                    if (ImGui.smallButton(tr("template_remove"))) {
                        unchecked.remove(t.name());
                        draft.remove(i);
                        break;
                    }
                } else if (t.linked()) {
                    resolved.ifPresent(snapshot->PersonalTemplatePanel.saveButton(snapshot.name(),snapshot.code()));
                    exportButton(t.name(),t.code());
                } else addButton(t.name(),t.code());
            } finally { ImGui.popID(); }
        }
    }

    static void draw() {
        if (draft.size()<256) chooseSource(-1,null);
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
