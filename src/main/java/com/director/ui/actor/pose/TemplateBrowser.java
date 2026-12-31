package com.director.ui.actor.pose;

import com.director.actor.animation.pack.*;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.type.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.resource.language.I18n;

import java.util.*;

final class TemplateBrowser {
    private static final ImString query=new ImString(160);
    private static final ImInt kind=new ImInt(),scope=new ImInt(),category=new ImInt();
    private static final ImInt theme=new ImInt(),actors=new ImInt();
    private static List<String> categories=List.of();

    static void personalChanged() {
        reset();
        scope.set(3);
        catalog=null;
    }
    private static final Map<TemplateCatalog.Entry,PerformanceCards.Tile> tiles=new HashMap<>();
    private static final int PAGE=12;
    private static int page;
    private static ActorAssetShelf shelf;
    private static List<GlobalAnimationPackStore.Slot> installed;
    private static List<AnimationPackManifest> opened;
    private static TemplateCatalog catalog;
    private static String language,packId,packName;

    static void featured() {
        reset();
        theme.set(1);
    }

    static void focus(AnimationPackManifest pack) {
        reset();
        packId=pack.packId();
        packName=pack.name();
    }
    private static List<TemplateCatalog.Entry> results=List.of();
    private static boolean dirty=true,saveFailed,scroll;

    private static String tr(String key) { return I18n.translate("gui.director.actor.assets."+key); }
    private static String type(PerformanceTemplate.Kind k) {
        return tr("template_"+k.name().toLowerCase(Locale.ROOT));
    }

    static void clear() {
        installed=null;
        opened=null;
        catalog=null;
        results=List.of();
        tiles.clear();
        reset();
    }

    private static void reset() {
        packId=packName=null;
        query.set("");
        theme.set(0);
        actors.set(0);
        kind.set(0);
        scope.set(0);
        category.set(0);
        page=0;
        dirty=scroll=true;
    }

    private static ActorAssetShelf shelf() {
        if (shelf==null) shelf=new ActorAssetShelf(MinecraftClient.getInstance().runDirectory.toPath()
                .resolve("config/director/actor-template-shelf.json"));
        return shelf;
    }

    static void remember(PerformanceTemplate template) {
        saveFailed=!shelf().used(template.preferenceKey());
        dirty=true;
    }

    static void draw(boolean readOnly,Runnable transfer) {
        var slots=GlobalAnimationPackStore.getInstance().slots();
        var packs=PerformancePackPanel.session();
        if (catalog==null || slots!=installed || packs!=opened || !tr("page_templates").equals(language)) {
            language=tr("page_templates");
            var local=PersonalTemplatePanel.store().items();
            catalog=new TemplateCatalog(TemplateBrowser::tr,slots,packs,local);
            categories=local.stream().map(PersonalTemplates.Item::category).distinct().sorted().toList();
            category.set(0);
            installed=slots;
            opened=packs;
            dirty=true;
        }
        if (packId!=null) {
            if (ImGui.smallButton("X##allPacks")) reset();
            else {
                ImGui.sameLine();
                ImGui.textWrapped(packName);
            }
        }
        ImGui.setNextItemWidth(-1);
        boolean changed=ImGui.inputTextWithHint("##templateSearch",tr("browser_search"),query);
        var kinds=PerformanceTemplate.Kind.values();
        var labels=new String[kinds.length+1];
        labels[0]=tr("browser_types");
        for (int i=0;i<kinds.length;i++) labels[i+1]=type(kinds[i]);
        float gap=ImGui.getStyle().getItemSpacing().x;
        float width=ImGui.getContentRegionAvailX();
        boolean wide=width>=UITheme.scaled(260);
        ImGui.setNextItemWidth(wide?(width-gap)*.52f:-1);
        changed|=ImGui.combo("##templateKind",kind,labels);
        if (wide) ImGui.sameLine();
        ImGui.setNextItemWidth(-1);
        if (ImGui.combo("##templateScope",scope,new String[]{tr("browser_all"),tr("favorites"),tr("recent"),tr("personal_scope")})) {
            changed=true;
            if (scope.get()==3) packId=packName=null;
        }
        var themes=StoryLibrary.Theme.values();
        String[] scenes=new String[themes.length+2];
        scenes[0]=tr("story_all");
        scenes[1]=tr("story_featured");
        for (var item:themes) scenes[item.ordinal()+2]=tr("story_theme_"+item.name().toLowerCase(Locale.ROOT));
        ImGui.setNextItemWidth(wide?(width-gap)*.52f:-1);
        changed|=ImGui.combo("##storyTheme",theme,scenes);
        if (wide) ImGui.sameLine();
        ImGui.setNextItemWidth(-1);
        changed|=ImGui.combo("##storyCount",actors,new String[]{tr("story_any"),tr("story_1"),tr("story_2"),
                tr("story_3"),tr("story_4"),tr("story_5")});
        if (scope.get()==3 && !categories.isEmpty()) {
            String[] names=new String[categories.size()+1];
            names[0]=tr("personal_all");
            for (int i=0;i<categories.size();i++) names[i+1]=categories.get(i).isBlank()?tr("personal_none"):categories.get(i);
            ImGui.setNextItemWidth(-1);
            changed|=ImGui.combo("##personalCategory",category,names);
        }
        if (PersonalTemplatePanel.store().unreadable()) ImGui.textWrapped(tr("personal_io"));
        if (changed) { page=0; dirty=scroll=true; }
        if (dirty) {
            results=catalog.filter(query.get(),kind.get()==0?null:kinds[kind.get()-1],scope.get(),shelf(),packId,category.get()==0?null:categories.get(category.get()-1),theme.get(),actors.get());
            page=Math.min(page,Math.max(0,(results.size()-1)/PAGE));
            tiles.clear();
            dirty=false;
        }
        if (ImGui.smallButton(tr("browser_reset"))) { reset(); return; }
        ImGui.sameLine();
        ImGui.textDisabled(tr("template_count")+" "+results.size());
        if (results.size()>PAGE) {
            ImGui.beginDisabled(page==0);
            boolean prev=ImGui.smallButton("<##prev");
            ImGui.endDisabled();
            ImGui.sameLine();
            ImGui.textUnformatted((page+1)+" / "+((results.size()+PAGE-1)/PAGE));
            ImGui.sameLine();
            ImGui.beginDisabled((page+1)*PAGE>=results.size());
            boolean next=ImGui.smallButton(">##next");
            ImGui.endDisabled();
            if (prev || next) {
                page+=prev?-1:1;
                tiles.clear();
                scroll=true;
            }
        }
        if (saveFailed) ImGui.textWrapped(tr("prefs_error"));
        if (results.isEmpty()) {
            ImGui.textWrapped(tr("browser_empty"));
            if (ImGui.button(tr("page_transfer"),-1,0)) transfer.run();
            return;
        }
        ImGui.textWrapped(tr("browser_hint"));
        float height=UITheme.scaled(86)+2*ImGui.getTextLineHeightWithSpacing();
        boolean show=ImGui.beginChild("##templates",0,Math.max(height+4,ImGui.getContentRegionAvailY()),false);
        try {
            if (scroll) { ImGui.setScrollY(0); scroll=false; }
            if (!show) return;
            width=ImGui.getContentRegionAvailX();
            int cols=PerformanceCards.columns(width,gap,UITheme.scaled(148),results.size());
            float cell=Math.max(1,(width-gap*(cols-1))/cols);
            for (int i=page*PAGE;i<Math.min(results.size(),(page+1)*PAGE);i++) {
                if ((i-page*PAGE)%cols!=0) ImGui.sameLine();
                var entry=results.get(i);
                var t=entry.template();
                float x=ImGui.getCursorScreenPosX(),y=ImGui.getCursorScreenPosY();
                boolean hit=ImGui.invisibleButton("##template"+i,cell,height);
                if (!ImGui.isItemVisible()) continue;
                boolean hover=ImGui.isItemHovered();
                float button=UITheme.scaled(27);
                boolean star=hover && ImGui.getMousePosX()>x+cell-button && ImGui.getMousePosY()<y+button;
                if (hit && star) {
                    saveFailed=!shelf().toggle(entry.key());
                    dirty=true;
                } else if (hit && !readOnly) {
                    PerformancePackPanel.load(t);
                    PersonalTemplatePanel.loaded(entry.personal());
                }
                PersonalTemplatePanel.menu(entry,i);
                card(entry,x,y,cell,height,hover,star,readOnly);
            }
        } finally { ImGui.endChild(); }
    }

    private static void card(TemplateCatalog.Entry entry,float x,float y,float w,float h,
                             boolean hover,boolean star,boolean readOnly) {
        var t=entry.template();
        var tile=tiles.computeIfAbsent(entry,id->new PerformanceCards.Tile());
        var draw=ImGui.getWindowDrawList();
        float line=ImGui.getTextLineHeightWithSpacing();
        String info=t.name()+"\n"+type(t.kind())+" · "+entry.source();
        String stats=entry.count()==0?"":entry.count()==1?tr("story_1"):entry.count()+tr("story_people");
        if (entry.duration()>0) stats+=String.format(Locale.ROOT," · %.1f s",entry.duration());
        if (!stats.isEmpty()) info+="\n"+stats;
        if (!entry.summary().isEmpty()) info+="\n"+entry.summary();
        if (t.kind()==PerformanceTemplate.Kind.WARDROBE) {
            var wardrobe=CrowdWardrobe.decode(t.code());
            info+="\n"+tr("stage_"+wardrobe.cast().name().toLowerCase(Locale.ROOT))+" · "+
                    tr("stage_"+(wardrobe.gear()==CrowdWardrobe.Gear.NONE?"empty":wardrobe.gear().name().toLowerCase(Locale.ROOT)));
            wardrobe(x,y,w,h-line,t.name(),wardrobe,hover);
        } else {
            try {
                var demo=tile.demo==null?TemplateCatalog.preview(t):tile.demo;
                tile.update(demo,hover && !star);
                PerformanceCards.paint(x,y,w,h-line,t.name(),false,hover,tile);
            } catch (IllegalArgumentException invalid) {
                PerformanceCards.paint(x,y,w,h-line,t.name(),false,hover,null);
                info+="\n"+invalid.getMessage();
            }
        }
        draw.pushClipRect(x,y,x+w,y+h,true);
        try {
            draw.addText(x+3,y+h-line,ImGui.getColorU32(ImGuiCol.TextDisabled),(stats.isEmpty()?type(t.kind()):stats)+" · "+entry.source());
            float r=UITheme.scaled(8),cx=x+w-1.6f*r,cy=y+1.6f*r;
            draw.addCircleFilled(cx,cy,r*1.45f,ImGui.getColorU32(ImGuiCol.WindowBg));
            int color=shelf().favorite(entry.key())?0xff4bccff:ImGui.getColorU32(star?ImGuiCol.Text:ImGuiCol.TextDisabled);
            for (int i=0;i<5;i++) {
                double a=i*2*Math.PI/5,b=(i+2)*2*Math.PI/5;
                draw.addLine(cx+r*(float)Math.sin(a),cy-r*(float)Math.cos(a),
                        cx+r*(float)Math.sin(b),cy-r*(float)Math.cos(b),color,star?2.2f:1.5f);
            }
        } finally { draw.popClipRect(); }
        if (hover) ImGui.setTooltip(star?tr("favorites"):info+(readOnly?"":"\n"+tr("template_load")));
    }

    private static void wardrobe(float x,float y,float w,float h,String name,CrowdWardrobe wardrobe,boolean hover) {
        var draw=ImGui.getWindowDrawList();
        draw.pushClipRect(x,y,x+w,y+h,true);
        try {
            draw.addRectFilled(x,y,x+w,y+h,ImGui.getColorU32(hover?ImGuiCol.FrameBgHovered:ImGuiCol.FrameBg),5);
            float body=h-ImGui.getTextLineHeightWithSpacing()-6;
            float u=Math.min(w/18,body/9);
            for (int i=0;i<3;i++) {
                var types=wardrobe.cast().types;
                int face=switch(types.get(i%types.size())) {
                    case ZOMBIE -> 0xff67ad70;
                    case SKELETON -> 0xffc0c6ce;
                    default -> 0xff92bfe5;
                };
                float cx=x+w/2+(i-1)*5*u,top=y+body*.15f;
                draw.addRectFilled(cx-u,top,cx+u,top+2*u,face);
                draw.addRectFilled(cx-1.6f*u,top+2.2f*u,cx+1.6f*u,top+5*u,0xff9f9070);
                for (int side:new int[]{-1,1})
                    draw.addRectFilled(cx+side*.55f*u-.46f*u,top+5*u,cx+side*.55f*u+.46f*u,top+6.8f*u,0xff976758);
                if (wardrobe.gear()!=CrowdWardrobe.Gear.NONE) {
                    draw.addLine(cx+u,top+4*u,cx+2*u,top+u,0xff83afda,2);
                    if (wardrobe.gear()==CrowdWardrobe.Gear.TORCH)
                        draw.addCircleFilled(cx+2*u,top+u,.55f*u,0xff42baff);
                    else if (wardrobe.gear()==CrowdWardrobe.Gear.WORK)
                        draw.addLine(cx+u,top+.65f*u,cx+2.7f*u,top+1.3f*u,0xffcccccc,3);
                    else draw.addLine(cx+u,top+2.7f*u,cx+2*u,top+3*u,0xffcccccc,2);
                }
            }
            draw.addText(x+Math.max(4,(w-ImGui.calcTextSize(name).x)/2),y+body,ImGui.getColorU32(ImGuiCol.Text),name);
        } finally { draw.popClipRect(); }
    }
}
