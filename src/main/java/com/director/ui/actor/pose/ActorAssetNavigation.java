package com.director.ui.actor.pose;

import com.director.actor.animation.pack.PerformanceTemplate;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import java.util.EnumMap;
import java.util.function.Function;

/** Shared navigation for the docked and floating workbench. */
final class ActorAssetNavigation {
    enum Page { LIBRARY, PERFORMANCE, CROWD, PACKS }
    enum View {
        LIBRARY(Page.LIBRARY), SOLO(Page.PERFORMANCE), DUET(Page.PERFORMANCE), ENSEMBLE(Page.PERFORMANCE),
        STAGE(Page.CROWD), CAST(Page.CROWD), TRANSFER(Page.PACKS), INSTALLED(Page.PACKS), TEMPLATES(Page.PACKS);
        final Page page;
        View(Page page) { this.page=page; }
    }

    private final EnumMap<Page,View> last=new EnumMap<>(Page.class);
    private View current=View.LIBRARY;
    private View requested;
    private boolean resetScroll;

    void reset() {
        last.clear();
        current=View.LIBRARY;
        requested=null;
        resetScroll=true;
    }

    View current() { return current; }
    void select(View view) {
        current=view;
        last.put(view.page,view);
    }
    void visit(Page page) {
        select(last.getOrDefault(page,switch(page) {
            case LIBRARY -> View.LIBRARY;
            case PERFORMANCE -> View.SOLO;
            case CROWD -> View.STAGE;
            case PACKS -> View.TRANSFER;
        }));
    }
    void request(View view) { requested=view; }
    void request(PerformanceTemplate.Kind kind) {
        request(switch(kind) {
            case SOLO -> View.SOLO;
            case ENSEMBLE -> View.ENSEMBLE;
            case DUET -> View.DUET;
            case CAST -> View.CAST;
            case WARDROBE,CROWD -> View.STAGE;
        });
    }
    void applyRequest() {
        if (requested==null) return;
        select(requested);
        requested=null;
        resetScroll=true;
    }
    boolean consumeReset() {
        boolean result=resetScroll;
        resetScroll=false;
        return result;
    }

    static int columns(float available,float minimum,float gap,int count) {
        if (available>=minimum*count+gap*(count-1)) return count;
        return available>=minimum*2+gap ? 2 : 1;
    }

    void draw(Function<String,String> label,int draftSize,boolean pending) {
        applyRequest();
        String packs=label.apply("page_packs")+(draftSize==0?"":" ("+draftSize+")")+(pending?" *":"");
        int page=row("pages",current.page.ordinal(),new String[]{label.apply("page_library"),
                label.apply("page_performance"),label.apply("page_crowd"),packs});
        if (page!=current.page.ordinal()) visit(Page.values()[page]);
        switch(current.page) {
            case LIBRARY -> {}
            case PERFORMANCE -> {
                View[] tabs={View.SOLO,View.DUET,View.ENSEMBLE};
                int chosen=row("PERFORMANCE",java.util.List.of(tabs).indexOf(current),
                        new String[]{label.apply("performance"),label.apply("duet"),label.apply("template_ensemble")});
                if (chosen>=0) select(tabs[chosen]);
            }
            case CROWD -> pair(label,View.STAGE,View.CAST,"page_stage","page_cast");
            case PACKS -> {
                View[] tabs={View.TEMPLATES,View.TRANSFER,View.INSTALLED};
                int chosen=row("PACKS",java.util.List.of(tabs).indexOf(current),
                        new String[]{label.apply("page_templates"),label.apply("page_transfer"),label.apply("page_installed")});
                select(tabs[chosen]);
            }
        }
    }

    private void pair(Function<String,String> label,View a,View b,String first,String second) {
        int index=row(current.page.name(),current==a?0:1,new String[]{label.apply(first),label.apply(second)});
        select(index==0?a:b);
    }

    private static int row(String id,int active,String[] names) {
        float gap=ImGui.getStyle().getItemSpacing().x;
        float available=ImGui.getContentRegionAvailX();
        float min=0;
        for (var name:names) min=Math.max(min,ImGui.calcTextSize(name).x);
        int cols=columns(available,min+2*ImGui.getStyle().getFramePadding().x,gap,names.length);
        float width=Math.max(1,(available-(cols-1)*gap)/cols);
        int result=active;
        ImGui.pushID(id);
        try {
            for (int i=0;i<names.length;i++) {
                if (i%cols!=0) ImGui.sameLine();
                if (i==active) ImGui.pushStyleColor(ImGuiCol.Button,ImGui.getColorU32(ImGuiCol.ButtonActive));
                if (ImGui.button(names[i]+"###nav"+i,width,0)) result=i;
                if (i==active) ImGui.popStyleColor();
            }
        } finally { ImGui.popID(); }
        return result;
    }
}
