package com.director.ui.panels;

import com.director.client.focus.WorldFocusService;
import com.director.core.DirectorServices;
import com.director.core.voxel.*;
import com.director.export.video.VideoExportManager;
import com.director.i18n.DirectorI18n;
import com.director.timeline.model.*;
import com.director.ui.*;
import com.director.ui.properties.adapters.VoxelPropertyAdapter;
import com.director.ui.selection.SelectionType;
import com.director.ui.timeline.commands.*;
import com.director.ui.voxel.*;
import imgui.ImGui;
import imgui.flag.*;
import imgui.type.*;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import org.lwjgl.util.tinyfd.TinyFileDialogs;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

public final class VoxelGraphicsPanel extends AbstractPanel {
    private TimelineModel model;
    private Object session;
    private final ImString search = new ImString(256), name = new ImString(1024), category = new ImString(384);
    private final ImInt type = new ImInt(), scope = new ImInt(), kind = new ImInt();
    private final VoxelThumbnails previews = new VoxelThumbnails();
    private UUID selected;
    private VoxelClip observed;
    private boolean stars, byTrack, revealLibrary, scroll;
    private List<VoxelAsset> builtins;
    private VoxelAssetFiles local;
    private String notice = "";
    private String prompt;
    private Runnable pending;
    private List<VoxelClip> painting;
    private com.director.ui.blocklibrary.BlockPicker picker;
    private List<VoxelStructure.State> blocks;
    private List<Integer> ratios;
    private boolean revealScene;

    private void attach(TimelineModel current) {
        if (session==current.voxelSession()) return;
        onContentUnavailable();
        model=current;
        session=model.voxelSession();
        selected=null;
        notice="";
        search.set("");
        type.set(0);
        kind.set(0);
        scope.set(0);
        stars=false;
        revealLibrary=false;
        scroll=false;
    }

    public static void open(TimelineModel model,VoxelClip clip,VoxelAsset.Kind save) {
        if (!(MinecraftClient.getInstance().currentScreen instanceof DirectorScreen screen)
                || model.findTrackForClip(clip)==null) return;
        var panel=screen.getUIManager().getPanelRegistry().getPanel(VoxelGraphicsPanel.class);
        if (panel==null) return;
        panel.setVisible(true);
        panel.attach(model);
        panel.pending=null;
        panel.painting=null;
        panel.revealScene=true;
        panel.revealLibrary=false;
        panel.type.set(0);
        panel.search.set("");
        VoxelCreation.select(model,clip,false);
        if (save!=null) panel.saveClip(clip,save);
    }

    private void saveClip(VoxelClip c,VoxelAsset.Kind k) {
        ask("saveHint",c.getLabel(),"",() -> {
            requireLive(c);
            var asset=VoxelAsset.capture(c,k,name.get());
            addAsset(asset.metadata(asset.id(),asset.name(),false,category.get()),0);
        });
    }

    private void paletteEditor() {
        ImGui.textWrapped(tr("paletteHint")+" ("+painting.size()+")");
        var updated=picker.draw(blocks,true,ratios);
        if (picker.confirmed()) {
            blocks=updated;
            ratios=picker.weights();
        }
        if (button("applyPalette")) {
            run(() -> {
                execute(VoxelEdits.palette(model,tr("applyPalette"),painting,blocks,ratios));
                painting=null;
            });
        }
        ImGui.sameLine();
        if (button("cancel")) painting=null;
    }
    private boolean editing, grouping;

    public VoxelGraphicsPanel() { initDefaultVisible(false); }
    @Override public String getPanelName() { return PanelId.VOXEL_GRAPHICS; }
    @Override public String getWindowName() { return PanelWindows.voxelGraphics(); }
    @Override public int getPriority() { return 147; }

    private static String tr(String key) { return DirectorI18n.translate("gui.director.graphics."+key); }
    private static String voxel(String key) { return DirectorI18n.translate("gui.director.voxel."+key); }
    private static String safe(String s) { return s.replace("#","#\u200b").replace('\n',' '); }
    private static boolean button(String key) { return ImGui.button(tr(key)); }
    private static boolean menu(String key) { return ImGui.menuItem(tr(key)); }
    private boolean matches(String text) { return text.toLowerCase(Locale.ROOT).contains(search.get().strip().toLowerCase(Locale.ROOT)); }
    private static int typeOf(VoxelGraphic g) {
        return g.image()!=null ? 2 : g.structure()==null ? 1 : g.structure().geometry()!=null ? 3 : 4;
    }

    @Override protected void onContentUnavailable() {
        session=null;
        model=null;
        observed=null;
        painting=null;
        picker=null;
        revealScene=false;
        pending=null;
        previews.clear();
    }

    private void execute(TimelineCommand command) {
        if (command==null) { notice=tr("unchanged"); return; }
        if (TimelineCommandBridge.execute(command)!=TimelineCommand.Result.APPLIED) throw new IllegalStateException();
        notice=tr("done");
    }

    private void run(Runnable action) {
        try { action.run(); }
        catch (RuntimeException invalid) {
            org.slf4j.LoggerFactory.getLogger(VoxelGraphicsPanel.class).warn("Voxel operation failed",invalid);
            notice=tr("failed");
        }
    }

    private void ask(String key,String label,String group,Runnable action) {
        prompt=tr(key);
        editing=label!=null;
        grouping=group!=null;
        name.set(label==null ? "" : label);
        category.set(group==null ? "" : group);
        pending=action;
        notice="";
    }

    private void describeTargets(List<VoxelClip> clips) {
        prompt+="\n"+clips.size()+" · "+String.join(", ",clips.stream().limit(5).map(VoxelClip::getLabel).toList())
                +(clips.size()>5 ? " …" : "");
    }

    private void confirmation() {
        ImGui.textWrapped(prompt);
        if (editing) {
            ImGui.setNextItemWidth(Math.max(60,ImGui.getContentRegionAvailX()*.65f));
            ImGui.inputText(tr("name"),name);
        }
        if (grouping) {
            ImGui.setNextItemWidth(Math.max(60,ImGui.getContentRegionAvailX()*.65f));
            ImGui.inputText(tr("category"),category);
        }
        if (button("confirm")) {
            var action=pending;
            pending=null;
            run(() -> {
                if (editing && name.get().isBlank()) throw new IllegalArgumentException();
                action.run();
            });
        }
        ImGui.sameLine();
        if (button("cancel")) pending=null;
        ImGui.separator();
    }

    @Override protected void doRender() {
        var current=DirectorServices.get().containerTimeline().getTimelineModel();
        if (current==null) return;
        attach(current);
        boolean blocked=VideoExportManager.getInstance().isExporting() || model.isScrubbing()
                || com.director.client.gizmo.GizmoManager.get().isDraggingHandle();
        ImGui.beginDisabled(blocked);
        try {
            if (!notice.isEmpty()) {
                if (ImGui.smallButton("x##notice")) notice="";
                ImGui.sameLine();
                ImGui.textWrapped(notice);
            }
            if (painting!=null) { paletteEditor(); return; }
            if (pending!=null) { confirmation(); return; }
            ImGui.setNextItemWidth(-1);
            ImGui.inputTextWithHint("##search",tr("search"),search);
            ImGui.setNextItemWidth(-1);
            ImGui.combo("##filter",type,tr("types").split(","));
            if (!ImGui.beginTabBar("##voxelManager")) return;
            try {
                boolean activate=revealScene;
                revealScene=false;
                if (ImGui.beginTabItem(tr("scene"),activate ? ImGuiTabItemFlags.SetSelected : 0)) {
                    try { scene(); } finally { ImGui.endTabItem(); }
                }
                int flags=revealLibrary ? ImGuiTabItemFlags.SetSelected : 0;
                revealLibrary=false;
                if (ImGui.beginTabItem(tr("assets"),flags)) {
                    try { library(); } finally { ImGui.endTabItem(); }
                }
            } finally { ImGui.endTabBar(); }
        } finally { ImGui.endDisabled(); }
    }

    private void createMenu() {
        if (button("new")) ImGui.openPopup("create");
        if (!ImGui.beginPopup("create")) return;
        try {
            float t=model.getCurrentTime();
            if (ImGui.menuItem(voxel("create"))) run(() -> VoxelCreation.create(model,null,t,false,null));
            if (ImGui.menuItem(voxel("import"))) run(() -> VoxelCreation.create(model,null,t,true,null));
            if (ImGui.beginMenu(voxel("geometry"))) {
                try {
                    var labels=voxel("geometryKinds").split(",");
                    for (var k:VoxelGeometry.Kind.values()) if (ImGui.menuItem(labels[k.ordinal()]))
                        run(() -> VoxelCreation.create(model,null,t,true,k));
                } finally { ImGui.endMenu(); }
            }
            if (menu("selection")) {
                try { VoxelCreation.createGraphic(model,null,t,StructureBlocks.captureSelection(tr("structure"))); }
                catch (IllegalStateException ex) { notice=voxel(ex.getMessage()); }
                catch (IllegalArgumentException ex) { notice=voxel("shapeLimit"); }
            }
            if (ImGui.beginMenu(voxel("fromContainer"))) {
                try {
                    for (var source:DirectorServices.get().containers().getAllContainers())
                        if (source.getType()!=com.director.core.container.ContainerType.DEMOLITION
                                && ImGui.menuItem(safe(source.getName())+"##"+source.getId()))
                            com.director.ui.container.VoxelImport.copy(source,null);
                } finally { ImGui.endMenu(); }
            }
        } finally { ImGui.endPopup(); }
    }

    private List<VoxelClip> selection() {
        return model.getSelectedItems().stream().filter(VoxelClip.class::isInstance).map(VoxelClip.class::cast)
                .filter(c -> model.findTrackForClip(c)!=null).toList();
    }

    private void locate(VoxelClip clip,boolean placement) {
        VoxelCreation.select(model,clip,true);
        if (MinecraftClient.getInstance().currentScreen instanceof DirectorScreen screen) {
            var registry=screen.getUIManager().getPanelRegistry();
            var timeline=registry.getPanel(TimelinePanel.class);
            if (timeline!=null) timeline.scrollToPlayhead();
            if (placement) {
                var properties=registry.getPanel(PropertiesPanel.class);
                if (properties!=null) properties.setVisible(true);
                VoxelPropertyAdapter.requestPlacement(clip);
            }
        }
    }

    private boolean included(VoxelClip c) {
        return (type.get()==0 || typeOf(c.graphic())==type.get())
                && matches(c.getLabel()+" "+c.getParentTrack().getName()+" "+c.graphic().text());
    }

    private void scene() {
        createMenu();
        ImGui.sameLine();
        if (ImGui.checkbox(tr("byTrack"),byTrack)) byTrack=!byTrack;
        var all=VoxelEdits.scene(model);
        var primary=com.director.client.gizmo.VoxelGizmo.selected(model);
        boolean follow=observed!=primary;
        observed=primary;
        var selectedClips=selection().stream().filter(this::included).toList();
        if (primary!=null && !included(primary)) primary=null;
        if (primary!=null && button("actions")) ImGui.openPopup("actions");
        if (primary!=null && ImGui.beginPopup("actions")) {
            try { actions(primary); } finally { ImGui.endPopup(); }
        }
        if (primary!=null) ImGui.sameLine();
        ImGui.textDisabled(selectedClips.size()+" / "+all.size());
        var groups=new LinkedHashMap<Object,List<VoxelClip>>();
        var types=tr("types").split(",");
        for (var c:all) {
            int n=typeOf(c.graphic());
            if (included(c))
                groups.computeIfAbsent(byTrack ? c.getParentTrack() : types[n],k -> new ArrayList<>()).add(c);
        }
        if (!groups.isEmpty() && ImGui.smallButton(tr("selectShown"))) {
            var shown=groups.values().stream().flatMap(List::stream).toList();
            model.addItemsToSelection(shown,true);
            DirectorServices.get().uiSelection().setSelection(SelectionType.CLIP,shown.getLast());
        }
        boolean open=ImGui.beginChild("##voxelList",0,0,true);
        try {
            if (!open) return;
            if (groups.isEmpty()) ImGui.textWrapped(tr("empty"));
            int index=0;
            for (var entry:groups.entrySet()) {
                var label=entry.getKey() instanceof TimelineTrack t ? t.getName() : entry.getKey().toString();
                ImGui.pushID(index++);
                try {
                    if (follow && entry.getValue().contains(primary)) ImGui.setNextItemOpen(true);
                    if (!ImGui.collapsingHeader(safe(label)+" ("+entry.getValue().size()+")###group",ImGuiTreeNodeFlags.DefaultOpen)) continue;
                    for (var c:entry.getValue()) {
                        var track=c.getParentTrack();
                        if (track==null) continue;
                        ImGui.pushID(System.identityHashCode(c));
                        try {
                            String prefix=(track.isLocked()?tr("locked"):"")+(c.hidden() || !track.isVisible() || track.isMuted()?tr("hidden"):"")
                                    +(c.sourceAsset()!=null?tr("linked"):"");
                            ImGui.selectable(prefix+safe(c.getLabel())+"###clip",model.isSelected(c) || primary==c);
                            if (follow && primary==c) ImGui.setScrollHereY(.5f);
                            if (ImGui.isItemHovered()) ImGui.setTooltip(safe(track.getName())+"  "+c.getStartTime()+" – "+c.getEndTime()+" s");
                            if (ImGui.isItemClicked()) {
                                if (ImGui.isMouseDoubleClicked(0)) locate(c,false);
                                else if (ImGui.getIO().getKeyCtrl()) {
                                    model.selectItem(c,true);
                                    var ui=DirectorServices.get().uiSelection();
                                    if (model.getSelectedClip()!=null) ui.setSelection(SelectionType.CLIP,model.getSelectedClip());
                                    else ui.clearSelection();
                                } else VoxelCreation.select(model,c,false);
                            }
                            if (ImGui.beginPopupContextItem("row")) {
                                try {
                                    if (!model.isSelected(c)) VoxelCreation.select(model,c,false);
                                    actions(c);
                                } finally { ImGui.endPopup(); }
                            }
                        } finally { ImGui.popID(); }
                    }
                } finally { ImGui.popID(); }
            }
        } finally { ImGui.endChild(); }
    }

    private void actions(VoxelClip c) {
        var track=c.getParentTrack();
        if (track==null) return;
        if (menu("locate")) locate(c,false);
        if (menu("focus")) {
            if (!c.containsTime(model.getCurrentTime())) locate(c,false);
            WorldFocusService.getInstance().focusClip(model,c,track);
        }
        if (menu(track.isVisible()?"hideTrack":"showTrack")) run(() -> execute(new SetTrackVisibleCommand(model,track,!track.isVisible())));
        if (menu(track.isLocked()?"unlockTrack":"lockTrack")) run(() -> execute(new ToggleTrackLockCommand(model,track)));
        if (menu("duplicate")) run(() -> {
            var asset=VoxelAsset.capture(c,VoxelAsset.Kind.ANIMATION,c.getLabel());
            VoxelCreation.insert(model,null,asset.instantiate(model.getCurrentTime(),c.graphic().from(),false));
        });
        for (var k:VoxelAsset.Kind.values()) {
            if (k==VoxelAsset.Kind.STYLE && typeOf(c.graphic())!=1) continue;
            if (menu("save"+k)) saveClip(c,k);
        }
        if (c.sourceAsset()!=null && menu("source")) showAsset(c.sourceAsset(),0);
        ImGui.beginDisabled(track.isLocked());
        try {
            if (menu("rename")) ask("rename",c.getLabel(),null,() -> {
                requireLive(c);
                execute(new RenameClipCommand(model,c,name.get().strip()));
            });
            if (!c.hidden() && track.isVisible() && !track.isMuted() && menu("place")) locate(c,true);
            if (c.sourceAsset()!=null && menu("detach"))
                run(() -> execute(VoxelEdits.change(model,tr("detach"),model.getVoxelAssets(),List.of(c),null,false)));
            var targets=model.isSelected(c) ? selection().stream().filter(this::included).toList() : List.of(c);
            boolean hide=!c.hidden();
            if (ImGui.menuItem(tr(hide?"hide":"show")+" ("+targets.size()+")")) run(() ->
                    execute(VoxelEdits.visibility(model,tr(hide?"hide":"show"),targets,hide)));
            if (targets.stream().allMatch(v -> typeOf(v.graphic())==1 || typeOf(v.graphic())==3)
                    && ImGui.menuItem(tr("palette")+" ("+targets.size()+")")) {
                painting=targets;
                picker=new com.director.ui.blocklibrary.BlockPicker();
                blocks=c.graphic().palette()==null ? List.of() : c.graphic().palette();
                ratios=c.graphic().weights();
            }
            if (ImGui.menuItem(tr("delete")+" ("+targets.size()+")")) {
                ask("deleteClips",null,null,() -> {
                    execute(VoxelEdits.delete(model,tr("delete"),targets));
                    DirectorServices.get().uiSelection().clearSelection();
                });
                describeTargets(targets);
            }
        } finally { ImGui.endDisabled(); }
    }

    private void requireLive(VoxelClip c) {
        if (model.findTrackForClip(c)==null) throw new IllegalStateException();
    }

    private List<VoxelAsset> items(int source) {
        if (source==0) return model.getVoxelAssets();
        if (source==1) {
            if (local==null) try {
                local=new VoxelAssetFiles(FabricLoader.getInstance().getConfigDir().resolve("director/voxel-assets.json"));
            } catch (IOException error) { throw new java.io.UncheckedIOException(error); }
            return local.items();
        }
        if (builtins==null) {
            var list=new ArrayList<VoxelAsset>();
            var p=new VoxelGraphic.Pose(0,0,0,0,.125f);
            var title=new VoxelClip("Director",0,5,VoxelGraphic.create("Director",16,2,VoxelGraphic.Material.GOLD_BLOCK,p,p));
            title.setEffects(VoxelPreset.TITLE.apply(title.effects()));
            list.add(VoxelAsset.capture(title,VoxelAsset.Kind.ANIMATION,"Director"));
            var labels=voxel("geometryKinds").split(",");
            for (var k:VoxelGeometry.Kind.values()) {
                var label=labels[k.ordinal()];
                var g=VoxelGeometry.defaults(k).generate(label,VoxelGraphic.Material.DIAMOND_BLOCK,p,p,VoxelGraphic.Anchor.CENTER);
                list.add(VoxelAsset.capture(new VoxelClip(label,0,5,g),VoxelAsset.Kind.GRAPHIC,label));
            }
            builtins=List.copyOf(list);
        }
        return builtins;
    }

    private void save(int source,List<VoxelAsset> values,String label) {
        if (source==0) execute(VoxelEdits.change(model,label,values,List.of(),null,false));
        else if (source==1) execute(VoxelEdits.local(local,values,label));
        else throw new IllegalArgumentException();
    }

    private void showAsset(UUID id,int source) {
        selected=id;
        scope.set(source);
        search.set("");
        type.set(0);
        kind.set(0);
        stars=false;
        revealLibrary=true;
        scroll=true;
    }

    private void addAsset(VoxelAsset asset,int source) {
        var next=new ArrayList<>(items(source));
        next.add(asset);
        save(source,next,tr("assets"));
        showAsset(asset.id(),source);
    }

    private List<VoxelAsset> replacing(int source,VoxelAsset asset,VoxelAsset replacement) {
        var next=new ArrayList<>(items(source));
        int i=next.indexOf(asset);
        if (i<0) throw new IllegalStateException();
        if (replacement==null) next.remove(i);
        else next.set(i,replacement);
        return next;
    }

    private void library() {
        ImGui.setNextItemWidth(-1);
        if (ImGui.combo("##scope",scope,tr("scope").split(","))) {
            selected=null;
            stars=false;
        }
        int source=scope.get();
        ImGui.setNextItemWidth(-1);
        ImGui.combo("##kind",kind,tr("kinds").split(","));
        if (source!=2) {
            if (ImGui.checkbox(tr("stars"),stars)) stars=!stars;
            ImGui.sameLine();
            if (button("import")) run(() -> transfer(null,source));
        }
        List<VoxelAsset> list;
        try { list=items(source); }
        catch (RuntimeException error) { ImGui.textWrapped(tr("readError")); return; }
        var labels=tr("kinds").split(",");
        var filtered=list.stream().filter(a -> (!stars || a.favorite()) && (type.get()==0 || type.get()==typeOf(a.graphic()))
                && (kind.get()==0 || kind.get()==a.kind().ordinal()+1)
                && matches(a.name()+" "+a.category()+" "+a.graphic().text())).toList();
        var current=filtered.stream().filter(a -> a.id().equals(selected)).findFirst().orElse(null);
        if (current!=null) {
            if (current.kind()!=VoxelAsset.Kind.STYLE) {
                if (button("insert")) insert(current,false);
                ImGui.sameLine();
            }
            if (button("actions")) ImGui.openPopup("assetActions");
            if (ImGui.beginPopup("assetActions")) {
                try { assetActions(current,source); } finally { ImGui.endPopup(); }
            }
        }
        boolean open=ImGui.beginChild("##assetList",0,0,true);
        try {
            if (!open) return;
            if (filtered.isEmpty()) ImGui.textWrapped(tr("emptyAssets"));
            for (var a:filtered) {
                ImGui.pushID(a.id().toString());
                try {
                    previews.draw(a.id(),a.graphic());
                    ImGui.sameLine();
                    ImGui.selectable((a.favorite()?"* ":"")+safe(a.name())+"\n"+labels[1+a.kind().ordinal()]
                            +"  "+safe(a.category())+"###asset",a==current,0,0,Math.max(36,ImGui.getTextLineHeight()*2));
                    if (scroll && a==current) { ImGui.setScrollHereY(.5f); scroll=false; }
                    if (ImGui.isItemClicked()) {
                        selected=a.id();
                        if (ImGui.isMouseDoubleClicked(0) && a.kind()!=VoxelAsset.Kind.STYLE) insert(a,false);
                    }
                    if (ImGui.isItemHovered()) ImGui.setTooltip(safe(a.name())+"  "+a.graphic().width()+" × "+a.graphic().height()
                            +" × "+a.graphic().depth()+"\n"+tr(a.kind()==VoxelAsset.Kind.STYLE?"styleHint":"dragHint"));
                    if (a.kind()!=VoxelAsset.Kind.STYLE && ImGui.beginDragDropSource()) {
                        try {
                            ImGui.setDragDropPayload(VoxelAssetDrop.TYPE,new VoxelAssetDrop(session,a));
                            ImGui.textUnformatted(a.name());
                        } finally { ImGui.endDragDropSource(); }
                    }
                    if (ImGui.beginPopupContextItem("asset")) {
                        try { selected=a.id(); assetActions(a,source); } finally { ImGui.endPopup(); }
                    }
                } finally { ImGui.popID(); }
            }
        } finally { ImGui.endChild(); }
    }

    private void insert(VoxelAsset asset,boolean link) {
        if (!new VoxelAssetDrop(session,asset).insert(model,null,model.getCurrentTime(),link)) notice=tr("noSpace");
        else notice=tr("done");
    }

    private void assetActions(VoxelAsset asset,int source) {
        boolean shape=asset.kind()!=VoxelAsset.Kind.STYLE;
        if (shape && menu("insert")) insert(asset,false);
        if (source==0 && shape && menu("insertLink")) insert(asset,true);
        var targets=selection().stream().filter(this::included).toList();
        if (!targets.isEmpty() && ImGui.menuItem(tr(shape?"replace":"style")+" ("+targets.size()+")")) {
            ask("replaceHint",null,null,() -> {
                if (!items(source).contains(asset)) throw new IllegalStateException();
                execute(VoxelEdits.change(model,tr("replace"),model.getVoxelAssets(),targets,asset,false));
            });
            describeTargets(targets);
        }
        if (source==0 && shape) {
            var linked=VoxelEdits.linked(model,asset.id());
            if (!linked.isEmpty() && ImGui.menuItem(tr("instances")+" ("+linked.size()+")")) {
                model.addItemsToSelection(linked,true);
                DirectorServices.get().uiSelection().setSelection(SelectionType.CLIP,linked.getLast());
            }
            if (targets.size()==1 && menu("publish")) {
                var clip=targets.getFirst();
                ask("publishHint",null,null,() -> {
                    requireLive(clip);
                    var updated=VoxelAsset.capture(clip,asset.kind(),asset.name())
                            .metadata(asset.id(),asset.name(),asset.favorite(),asset.category());
                    execute(VoxelEdits.change(model,tr("publish"),replacing(source,asset,updated),
                            VoxelEdits.linked(model,asset.id()),updated,true));
                });
                prompt+="\n"+clip.getLabel()+" → "+asset.name();
                describeTargets(linked);
            }
            if (!linked.isEmpty() && menu("refresh")) ask("publishHint",null,null,() ->
                    execute(VoxelEdits.change(model,tr("refresh"),items(0),VoxelEdits.linked(model,asset.id()),asset,true)));
        }
        if (source!=2) {
            if (menu("metadata")) ask("metadata",asset.name(),asset.category(),() -> save(source,replacing(source,asset,
                    asset.metadata(asset.id(),name.get(),asset.favorite(),category.get())),tr("metadata")));
            if (menu(asset.favorite()?"unstar":"star")) run(() -> save(source,replacing(source,asset,
                    asset.metadata(asset.id(),asset.name(),!asset.favorite(),asset.category())),tr("stars")));
        }
        if (source!=0 && menu("toProject")) run(() -> addAsset(asset.metadata(UUID.randomUUID(),asset.name(),false,asset.category()),0));
        if (source!=1 && menu("toLocal")) run(() -> addAsset(asset.metadata(UUID.randomUUID(),asset.name(),false,asset.category()),1));
        if (menu("export")) run(() -> transfer(asset,source));
        if (source!=2 && menu("delete")) {
            ask("deleteAsset",null,null,() -> {
                var next=replacing(source,asset,null);
                if (source==0) execute(VoxelEdits.change(model,tr("delete"),next,VoxelEdits.linked(model,asset.id()),null,false));
                else save(source,next,tr("delete"));
                selected=null;
            });
            prompt+="\n"+asset.name();
        }
    }

    private void transfer(VoxelAsset asset,int source) {
        boolean output=asset!=null;
        try (var stack=org.lwjgl.system.MemoryStack.stackPush()) {
            var filters=stack.mallocPointer(1);
            filters.put(stack.UTF8("*.json")).flip();
            String file=output ? TinyFileDialogs.tinyfd_saveFileDialog(tr("export"),"voxel.json",filters,"JSON")
                    : TinyFileDialogs.tinyfd_openFileDialog(tr("import"),"",filters,"JSON",false);
            if (file==null || file.isBlank()) return;
            var path=Path.of(file);
            if (output) {
                if (Files.exists(path)) { notice=tr("exists"); return; }
                new VoxelAssetFiles(path).save(List.of(asset));
                notice=tr("done");
            } else {
                var imported=new VoxelAssetFiles(path).items();
                if (imported.isEmpty()) throw new IOException();
                var next=new ArrayList<>(items(source));
                for (var a:imported) next.add(a.metadata(UUID.randomUUID(),a.name(),a.favorite(),a.category()));
                save(source,next,tr("import"));
                showAsset(next.getLast().id(),source);
            }
        } catch (IOException e) { notice=tr("failed"); }
    }
}
