package com.director.ui.blocklibrary;

import imgui.ImGui;
import imgui.type.ImInt;
import imgui.type.ImString;
import imgui.flag.ImGuiWindowFlags;
import java.io.IOException;
import java.util.*;
import static com.director.ui.blocklibrary.BlockPicker.tr;

final class BlockFilterControls {
    private final ImInt color = new ImInt(), material = new ImInt(), source = new ImInt();
    private final ImString label = new ImString(200);
    private String[] namespaces = {""};
    private String category;
    private boolean onlyMembers;
    private String removing;
    private String message;

    void open(Collection<String> sources) {
        namespaces = new String[sources.size()+1];
        int i=1;
        for (String id : sources) namespaces[i++]=id;
        reset();
    }

    void reset() {
        color.set(0);
        material.set(0);
        source.set(0);
        category = removing = message = null;
        onlyMembers = false;
        label.set("");
    }

    BlockFacets.Filter snapshot(BlockLibraryStore library) {
        String prefix = source.get()==0 ? "" : namespaces[source.get()]+":";
        Set<String> members = onlyMembers && category!=null && library!=null
                ? library.data().categories().getOrDefault(category,Set.of()) : null;
        return new BlockFacets.Filter(prefix,material.get(),color.get(),members);
    }

    private boolean active() {
        return color.get()!=0 || material.get()!=0 || source.get()!=0 || category!=null;
    }

    private static boolean menu(String key,ImInt index,String[] options,float width) {
        ImGui.setNextItemWidth(width);
        return ImGui.combo("##"+key,index,options);
    }

    boolean draw(BlockLibraryStore library,Collection<String> selected,float width) {
        boolean changed = false;
        boolean open = ImGui.treeNode(tr("facets")+"###blockFacets");
        if (active()) {
            ImGui.sameLine();
            if (ImGui.smallButton(tr("clearFacets"))) { reset(); changed=true; }
        }
        if (!open) return changed;
        try {
            float w = Math.max(1f,width-ImGui.getStyle().getIndentSpacing());
            namespaces[0]=tr("allSources");
            changed |= menu("namespace",source,namespaces,w);
            changed |= menu("material",material,tr("materials").split(","),w);
            changed |= menu("color",color,tr("colors").split(","),w);
            if (library==null) return changed;
            ImGui.setNextItemWidth(w);
            if (ImGui.beginCombo("##customCategory",category==null ? tr("allFolders") : category)) {
                try {
                    if (ImGui.selectable(tr("allFolders")+"###allCategories",category==null)) {
                        category=null;
                        label.set("");
                        message=null;
                        onlyMembers=false;
                        changed=true;
                    }
                    for (var entry : library.data().categories().entrySet()) {
                        String key=entry.getKey();
                        if (ImGui.selectable(key+" ("+entry.getValue().size()+")",key.equals(category))) {
                            message=null;
                            category=key;
                            onlyMembers=true;
                            label.set(key);
                            changed=true;
                        }
                    }
                } finally { ImGui.endCombo(); }
            }
            if (category!=null && ImGui.checkbox(tr("onlyMembers"),onlyMembers)) {
                onlyMembers=!onlyMembers;
                changed=true;
            }
            if (ImGui.treeNode(tr("manageFolders"))) {
                try {
                    changed |= manage(library,selected,Math.max(1f,w-ImGui.getStyle().getIndentSpacing()));
                } catch (IOException | SecurityException failure) { message="io"; }
                catch (IllegalArgumentException invalid) { message="invalidFolder"; }
                finally { ImGui.treePop(); }
            }
            if (message!=null) ImGui.textWrapped(tr(message));
            return changed;
        } finally { ImGui.treePop(); }
    }

    private boolean manage(BlockLibraryStore library,Collection<String> selected,float width) throws IOException {
        ImGui.textWrapped(tr("folderHint"));
        ImGui.setNextItemWidth(width);
        ImGui.inputTextWithHint("##categoryName",tr("folderName"),label);
        String value=label.get().strip();
        if (ImGui.button(tr("createFolder"))) {
            library.createCategory(value,selected);
            category=value;
            onlyMembers=false;
            message="categorySaved";
            return true;
        }
        if (category==null) return false;
        ImGui.sameLine();
        if (ImGui.button(tr("renameFolder"))) {
            library.renameCategory(category,value);
            category=value;
            message="categorySaved";
            return true;
        }
        ImGui.beginDisabled(selected.isEmpty());
        try {
            boolean add = ImGui.button(tr("addMembers"));
            if (ImGui.getItemRectSize().x + ImGui.calcTextSize(tr("removeMembers")).x
                    + ImGui.getStyle().getItemSpacingX()+2*ImGui.getStyle().getFramePaddingX()<=width)
                ImGui.sameLine();
            boolean remove = ImGui.button(tr("removeMembers"));
            if (add || remove) {
                library.changeCategory(category,selected,add);
                message="categorySaved";
                return true;
            }
        } finally { ImGui.endDisabled(); }
        if (ImGui.button(tr("deleteFolder"))) {
            removing=category;
            ImGui.openPopup("##deleteCategory");
        }
        if (ImGui.beginPopupModal("##deleteCategory",ImGuiWindowFlags.AlwaysAutoResize)) {
            try {
                ImGui.textUnformatted(tr("deleteFolder")+" "+removing+"?");
                ImGui.textUnformatted(tr("folderSafe"));
                if (ImGui.button(tr("cancel"))) ImGui.closeCurrentPopup();
                ImGui.sameLine();
                if (ImGui.button(tr("confirm"))) {
                    ImGui.closeCurrentPopup();
                    library.deleteCategory(removing);
                    category=removing=null;
                    label.set("");
                    message="categorySaved";
                    return true;
                }
            } finally { ImGui.endPopup(); }
        }
        return false;
    }
}
