package com.director.ui.actor.pose;

import com.director.actor.animation.pack.PackCover;
import com.director.actor.animation.pack.GlobalAnimationPackStore;
import imgui.ImGui;
import imgui.type.ImString;
import net.minecraft.client.resource.language.I18n;
import java.nio.file.Path;
import java.util.List;

final class PackPublishing {
    private final ImString title=new ImString(512),author=new ImString(256),category=new ImString(160),
            tags=new ImString(512),description=new ImString(4096);
    private PackCover cover;
    private String error;

    private static String tr(String key) { return I18n.translate("gui.director.actor.assets."+key); }
    String title(String fallback) { return title.get().isBlank()?fallback:title.get().strip(); }
    String author() { return author.get().strip(); }
    String category() { return category.get().strip(); }
    String description() { return description.get().strip(); }
    List<String> tags() { return ActorActionPackExporter.parseTags(tags.get()); }
    PackCover cover() { return cover; }

    void draw() {
        if (!ImGui.treeNode(tr("publish_details")+"###publishDetails")) return;
        try {
            field("publish_title",title);
            if (!title.get().isBlank()) ImGui.textWrapped(GlobalAnimationPackStore.packIdForName(title.get()));
            field("pack_author",author);
            field("pack_category",category);
            field("pack_tags",tags);
            ImGui.textDisabled(tr("pack_desc"));
            ImGui.inputTextMultiline("##publishDescription",description,-1,ImGui.getTextLineHeightWithSpacing()*3);
            coverControls();
        } finally { ImGui.treePop(); }
    }

    private static void field(String key,ImString value) {
        ImGui.setNextItemWidth(-1);
        ImGui.inputTextWithHint("##publish_"+key,tr(key),value);
        if (ImGui.isItemHovered()) ImGui.setTooltip(tr(key));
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
