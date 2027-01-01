package com.director.ui.actor.pose;

import com.director.actor.animation.pack.PackCover;
import com.director.actor.animation.pack.AnimationPackManifest.Terms;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.pack.GlobalAnimationPackStore;
import imgui.ImGui;
import imgui.type.ImString;
import net.minecraft.client.resource.language.I18n;
import java.nio.file.Path;
import java.util.List;

final class PackPublishing {
    private final ImString title=new ImString(512),author=new ImString(256),category=new ImString(160),
            tags=new ImString(512),description=new ImString(4096);
    private final ImString license=new ImString(4096),dependencies=new ImString(4096);
    private PackCover cover;
    private String originalId;
    private final java.util.Map<String,AnimationAsset> pool=new java.util.LinkedHashMap<>();
    private final java.util.Set<String> excluded=new java.util.HashSet<>();
    private final java.util.Map<String,AnimationAsset> originals=new java.util.LinkedHashMap<>();
    private List<String> originalTags;

    String packId(String name) { return originalId==null?GlobalAnimationPackStore.packIdForName(name):originalId; }

    void restore(PublicationDraft value) {
        originalId=value.packId();
        title.set(value.title());
        author.set(value.author());
        category.set(value.category());
        description.set(value.description());
        tags.set(value.tags());
        license.set(value.terms().license());
        dependencies.set(String.join("\n",value.terms().dependencies()));
        originalTags=value.originalTags();
        cover=value.cover();
        pool.clear();
        for (var motion:value.motions()) pool.put(motion.id(),motion);
        originals.clear();
        originals.putAll(pool);
        excluded.clear();
        excluded.addAll(value.excluded());
        PerformancePackPanel.restore(value);
        error=null;
    }

    PublicationDraft snapshot(List<AnimationAsset> selected,boolean custom) {
        var motions=new java.util.LinkedHashMap<>(pool);
        var omitted=new java.util.HashSet<>(custom?excluded:pool.keySet());
        if (!custom) for (var asset:selected) {
            motions.put(asset.id(),asset);
            omitted.remove(asset.id());
        }
        return new PublicationDraft(originalId,title.get(),author.get(),category.get(),description.get(),tags.get(),
                PerformancePackPanel.version.get(),cover,List.copyOf(motions.values()),
                PerformancePackPanel.candidates(),omitted,PerformancePackPanel.unchecked(),originalTags,terms());
    }

    void switchSource(AnimationAsset project) {
        var id=project.id();
        var original=originals.get(id);
        if (original==null) throw new IllegalArgumentException("No draft motion with that ID");
        pool.put(id,pool.get(id)==original?project:original);
    }

    List<AnimationAsset> selectedMotions() {
        return pool.values().stream().filter(m->!excluded.contains(m.id())).toList();
    }

    List<AnimationAsset> choose(List<AnimationAsset> project) {
        boolean all=ImGui.smallButton(tr("draft_all"));
        ImGui.sameLine();
        boolean none=ImGui.smallButton(tr("draft_none"));
        if (all) excluded.clear();
        if (none) excluded.addAll(pool.keySet());
        var items=new java.util.LinkedHashMap<>(pool);
        var live=new java.util.HashMap<String,AnimationAsset>();
        for (var asset:project) {
            items.putIfAbsent(asset.id(),asset);
            live.put(asset.id(),asset);
        }
        ImGui.beginChild("##motionChecklist",0,ImGui.getTextLineHeightWithSpacing()*7,true);
        try {
            int index=0;
            for (var item:items.values()) {
                String id=item.id();
                boolean existing=pool.containsKey(id);
                var check=new imgui.type.ImBoolean(all || existing && !excluded.contains(id));
                if (ImGui.checkbox("##include_"+(index++),check) || all) {
                    if (check.get()) {
                        pool.putIfAbsent(id,item);
                        excluded.remove(id);
                    } else excluded.add(id);
                }
                ImGui.sameLine();
                ImGui.textWrapped(item.name()+" · "+id);
                if (originals.containsKey(id) && live.containsKey(id)) {
                    boolean fromFile=item==originals.get(id);
                    ImGui.pushID(id);
                    if (ImGui.smallButton(tr(fromFile?"draft_use_project":"draft_use_file")))
                        switchSource(live.get(id));
                    ImGui.popID();
                }
            }
        } finally { ImGui.endChild(); }
        return selectedMotions();
    }
    private String error;

    private static String tr(String key) { return I18n.translate("gui.director.actor.assets."+key); }
    String title(String fallback) { return title.get().isBlank()?fallback:title.get().strip(); }
    String author() { return author.get().strip(); }
    String category() { return category.get().strip(); }
    String description() { return description.get().strip(); }
    List<String> tags() {
        if (originalTags!=null && tags.get().equals(String.join(", ",originalTags))) return originalTags;
        return ActorActionPackExporter.parseTags(tags.get());
    }
    PackCover cover() { return cover; }

    void draw() {
        if (!ImGui.treeNode(tr("publish_details")+"###publishDetails")) return;
        try {
            field("publish_title",title);
            if (originalId!=null || !title.get().isBlank()) ImGui.textWrapped(packId(title.get()));
            if (originalId!=null && ImGui.smallButton(tr("draft_new_id"))) originalId=null;
            field("pack_author",author);
            field("pack_category",category);
            field("pack_tags",tags);
            ImGui.textDisabled(tr("pack_desc"));
            ImGui.inputTextMultiline("##publishDescription",description,-1,ImGui.getTextLineHeightWithSpacing()*3);
            termsControls();
            coverControls();
        } finally { ImGui.treePop(); }
    }

    private static void field(String key,ImString value) {
        ImGui.setNextItemWidth(-1);
        ImGui.inputTextWithHint("##publish_"+key,tr(key),value);
        if (ImGui.isItemHovered()) ImGui.setTooltip(tr(key));
    }

    Terms terms() {
        return new Terms(license.get(),dependencies.get().lines().filter(s->!s.isBlank()).toList());
    }

    void termsControls() {
        if (!ImGui.treeNode(tr("pack_terms")+"###packTerms")) return;
        try {
            ImGui.textWrapped(tr("pack_license"));
            ImGui.inputTextMultiline("##license",license,-1,ImGui.getTextLineHeightWithSpacing()*3);
            ImGui.textWrapped(tr("pack_dependencies"));
            ImGui.inputTextMultiline("##dependencies",dependencies,-1,ImGui.getTextLineHeightWithSpacing()*3);
        } finally { ImGui.treePop(); }
    }

    void coverControls() {
        if (ImGui.button(tr("publish_cover"),-1,0)) {
            try (var stack=org.lwjgl.system.MemoryStack.stackPush()) {
                var filters=stack.mallocPointer(1);
                filters.put(stack.UTF8("*.png")).flip();
                var file=org.lwjgl.util.tinyfd.TinyFileDialogs.tinyfd_openFileDialog(
                        tr("publish_cover"),"",filters,"PNG (*.png)",false);
                if (file!=null) {
                    cover=PackCover.read(Path.of(file));
                    error=null;
                }
            } catch (java.io.IOException | RuntimeException failure) {
                error=tr("publish_invalid");
            }
        }
        if (error!=null) ImGui.textWrapped(error);
        if (cover!=null) {
            preview(cover.thumbnail());
            if (ImGui.smallButton(tr("publish_remove"))) { cover=null; error=null; }
        }
    }

    static void preview(PackCover.Thumbnail thumb) {
        if (thumb==null) return;
        float scale=Math.min(2,Math.max(1,ImGui.getContentRegionAvailX())/thumb.width());
        float x=ImGui.getCursorScreenPosX(),y=ImGui.getCursorScreenPosY();
        ImGui.dummy(thumb.width()*scale,thumb.height()*scale);
        if (!ImGui.isItemVisible()) return;
        var draw=ImGui.getWindowDrawList();
        for (int row=0;row<thumb.height();row++) {
            for (int col=0;col<thumb.width();) {
                int color=thumb.color(col,row),end=col+1;
                while (end<thumb.width() && thumb.color(end,row)==color) end++;
                if ((color>>>24)!=0) draw.addRectFilled(x+col*scale,y+row*scale,x+end*scale,y+(row+1)*scale,color);
                col=end;
            }
        }
    }
}
