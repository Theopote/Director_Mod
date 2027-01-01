package com.director.ui.actor.pose;

import com.director.actor.animation.pack.PerformanceTemplate;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImString;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.resource.language.I18n;

import java.io.IOException;

final class PersonalTemplatePanel {
    private enum Mode { SAVE, COPY, EDIT, DELETE, UPDATE }
    private static PersonalTemplates store;
    private static final ImString name=new ImString(520),category=new ImString(208);
    private static PersonalTemplates.Item target,loaded;
    private static Mode mode;
    private static String code,error;
    private static boolean opening;

    static PersonalTemplates store() {
        if (store==null) store=new PersonalTemplates(MinecraftClient.getInstance().runDirectory.toPath()
                .resolve("config/director/actor-personal-templates.json"));
        return store;
    }
    static void reset() {
        mode=null;
        target=loaded=null;
        opening=false;
        code=error=null;
        store=null;
    }
    private static String tr(String key) { return I18n.translate("gui.director.actor.assets."+key); }

    static void loaded(PersonalTemplates.Item item) { loaded=item; }

    static void saveButton(String title,String recipe) {
        if (ImGui.button(tr("personal_save")+"##"+recipe.hashCode(),-1,0))
            open(Mode.SAVE,title,recipe,null);
        if (loaded!=null && !loaded.template().code().equals(recipe)
                && recipe.startsWith(loaded.template().code().substring(0,loaded.template().code().indexOf('|')+1))) {
            if (ImGui.button(tr("personal_update")+"##"+recipe.hashCode(),-1,0))
                open(Mode.UPDATE,loaded.template().name(),recipe,loaded);
        }
    }

    static void menu(TemplateCatalog.Entry row,int index) {
        if (!ImGui.beginPopupContextItem("##templateMenu"+index)) return;
        try {
            var item=row.personal();
            var template=row.template();
            ImGui.textUnformatted(template.name());
            ImGui.separator();
            if (ImGui.menuItem(tr("personal_copy"))) open(Mode.COPY,template.name(),template.code(),item);
            if (item!=null) {
                if (ImGui.menuItem(tr("personal_edit"))) open(Mode.EDIT,template.name(),template.code(),item);
                if (ImGui.menuItem(tr("personal_delete"))) open(Mode.DELETE,template.name(),template.code(),item);
            }
            PerformancePackPanel.exportButton(row.publication().name(),row.publication().code());
        } finally { ImGui.endPopup(); }
    }

    private static void open(Mode next,String title,String recipe,PersonalTemplates.Item item) {
        mode=next;
        target=item;
        name.set(next==Mode.COPY?title+tr("copy_suffix"):title);
        category.set(item==null?"":item.category());
        code=recipe;
        error=null;
        opening=true;
    }

    static void modal() {
        if (mode==null) return;
        String action=tr("personal_"+mode.name().toLowerCase(java.util.Locale.ROOT));
        String title=action+"###personalTemplate";
        if (opening) {
            ImGui.openPopup(title);
            opening=false;
        }
        ImGui.setNextWindowSizeConstraints(UITheme.scaled(320),0,UITheme.scaled(480),Float.MAX_VALUE);
        if (!ImGui.beginPopupModal(title,ImGuiWindowFlags.AlwaysAutoResize)) return;
        try {
            if (mode==Mode.DELETE || mode==Mode.UPDATE) {
                ImGui.textWrapped(tr(mode==Mode.DELETE?"personal_confirm":"personal_overwrite"));
                ImGui.textUnformatted(target.template().name());
            } else {
                ImGui.textUnformatted(tr("personal_name"));
                ImGui.setNextItemWidth(-1);
                ImGui.inputText("##name",name);
                ImGui.textUnformatted(tr("personal_category"));
                ImGui.setNextItemWidth(-1);
                ImGui.inputText("##category",category);
            }
            if (store().unreadable()) ImGui.textWrapped(tr("personal_io"));
            else if (error!=null) ImGui.textWrapped(tr(error));
            ImGui.beginDisabled(store().unreadable());
            boolean submit=ImGui.button(action);
            ImGui.endDisabled();
            ImGui.sameLine();
            boolean close=ImGui.button(tr("personal_cancel"));
            if (submit) {
                try {
                    if (mode==Mode.DELETE) {
                        store().delete(target);
                        if (target.equals(loaded)) loaded=null;
                    } else {
                        boolean replace=mode==Mode.EDIT || mode==Mode.UPDATE;
                        var saved=store().save(replace?target:null,new PerformanceTemplate(name.get().strip(),code),category.get());
                        if (mode==Mode.SAVE || mode==Mode.UPDATE || mode==Mode.EDIT && target.equals(loaded)) loaded=saved;
                    }
                    TemplateBrowser.personalChanged();
                    ActorAnimationAssetPanel.personalNotice(tr(mode==Mode.DELETE?"personal_deleted":"personal_saved"));
                    close=true;
                } catch (IllegalArgumentException invalid) {
                    error="personal_duplicate".equals(invalid.getMessage())?"personal_duplicate":"personal_invalid";
                } catch (IOException failure) {
                    error="personal_io";
                }
            }
            if (close) {
                mode=null;
                target=null;
                ImGui.closeCurrentPopup();
            }
        } finally { ImGui.endPopup(); }
    }
}
