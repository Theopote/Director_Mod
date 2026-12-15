package com.director.ui.properties.adapters;

import com.director.core.voxel.VoxelEffects;
import com.director.core.voxel.VoxelPresetLibrary;
import imgui.ImGui;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImString;
import net.fabricmc.loader.api.FabricLoader;
import java.io.IOException;
import static com.director.ui.properties.adapters.VoxelPropertyAdapter.tr;

/** Browsing the library never changes the current draft. Only Apply returns a value. */
final class VoxelPresetPanel {
    private final ImString name = new ImString(256);
    private VoxelPresetLibrary library;
    private VoxelPresetLibrary.Entry selected, deleting;
    private String message;
    private boolean loaded;

    private void select(VoxelPresetLibrary.Entry entry) {
        selected = entry;
        name.set(entry==null ? "" : entry.name());
        message = null;
    }

    private void reload() {
        loaded = true;
        deleting = null;
        try {
            library = new VoxelPresetLibrary(FabricLoader.getInstance().getConfigDir()
                    .resolve("director").resolve("voxel-presets.json"));
            select(library.entries().isEmpty() ? null : library.entries().getFirst());
        } catch (IOException | SecurityException failure) {
            library = null;
            message = "presetReadError";
        }
    }

    VoxelEffects draw(VoxelEffects draft) {
        if (!ImGui.collapsingHeader(tr("myPresets"))) return null;
        if (!loaded) reload();
        if (ImGui.button(tr("presetReload"))) reload();
        if (library==null) {
            ImGui.textWrapped(tr(message));
            return null;
        }
        ImGui.textWrapped(tr("libraryHint"));
        if (ImGui.beginCombo(tr("savedPreset"),selected==null ? tr("presetEmpty") : selected.name())) {
            for (var item : library.entries())
                if (ImGui.selectable(item.name(),item==selected)) select(item);
            ImGui.endCombo();
        }
        VoxelEffects result = null;
        if (selected!=null) {
            var value = selected.effects();
            var kinds = tr("effects").split(",");
            ImGui.textUnformatted(kinds[value.entrance().kind().ordinal()]+" / "+kinds[value.exit().kind().ordinal()]);
            ImGui.textUnformatted(tr("seed")+" "+value.seed()+" · "+tr("morphModes").split(",")[value.morph().ordinal()]);
            if (ImGui.button(tr("applySavedPreset"))) result = value;
        }
        if (ImGui.inputText(tr("presetName"),name)) message = null;
        String popup = tr("deletePreset")+"###voxelPresetDelete";
        ImGui.beginDisabled(draft==null);
        boolean save = ImGui.button(tr("savePreset"));
        ImGui.endDisabled();
        ImGui.beginDisabled(selected==null);
        ImGui.sameLine();
        boolean rename = ImGui.button(tr("renamePreset"));
        ImGui.sameLine();
        if (ImGui.button(tr("deletePreset"))) {
            deleting = selected;
            ImGui.openPopup(popup);
        }
        ImGui.endDisabled();
        boolean remove = false;
        if (ImGui.beginPopupModal(popup,ImGuiWindowFlags.AlwaysAutoResize)) {
            if (deleting==null) ImGui.closeCurrentPopup();
            else {
                ImGui.textUnformatted(tr("confirmPresetDelete"));
                ImGui.textUnformatted(deleting.name());
                if (ImGui.button(tr("deletePreset"))) {
                    remove = true;
                    ImGui.closeCurrentPopup();
                }
                ImGui.sameLine();
                if (ImGui.button(tr("cancel"))) {
                    deleting = null;
                    ImGui.closeCurrentPopup();
                }
            }
            ImGui.endPopup();
        }
        try {
            if (save) {
                select(library.save(name.get(),draft));
                message = "presetSaved";
            } else if (rename) {
                select(library.rename(selected,name.get()));
                message = "presetRenamed";
            } else if (remove) {
                library.delete(deleting);
                deleting = null;
                select(library.entries().isEmpty() ? null : library.entries().getFirst());
                message = "presetDeleted";
            }
        } catch (IllegalArgumentException invalid) {
            message = invalid.getMessage();
        } catch (IOException | SecurityException failure) {
            message = "presetWriteError";
        }
        if (message!=null) ImGui.textWrapped(tr(message));
        ImGui.separator();
        return result;
    }
}
