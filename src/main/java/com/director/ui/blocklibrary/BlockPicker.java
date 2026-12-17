package com.director.ui.blocklibrary;

import com.director.core.voxel.StructureBlocks;
import com.director.core.voxel.VoxelStructure.State;
import com.director.i18n.DirectorI18n;
import imgui.ImGui;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImInt;
import imgui.type.ImString;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.GlTexture;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import java.util.*;

/** Per-caller draft. Registry names and capabilities are rebuilt on opening, sprites on visible pages. */
public final class BlockPicker {
    private static final int PAGE = 40;
    private static final Identifier ATLAS = Identifier.ofVanilla("textures/atlas/blocks.png");
    private record Row(State value,String name,String search,int category) {}
    private final ImString query = new ImString(192);
    private final ImInt category = new ImInt();
    private final List<Row> rows = new ArrayList<>(), filtered = new ArrayList<>();
    private final Map<String,State> draft = new LinkedHashMap<>();
    private int page;
    private final BlockThumbnail thumbnails = new BlockThumbnail();
    private final Map<String,ImInt> ratios = new HashMap<>();
    private final ImString name = new ImString(200);
    private BlockLibraryStore library;
    private String status, favorite, pendingDelete;
    private boolean confirmed;

    public boolean confirmed() { return confirmed; }
    public List<Integer> weights() {
        var result = draft.keySet().stream().map(this::weight).toList();
        return result.stream().allMatch(w->w==1) ? null : result;
    }

    private int weight(String id) {
        return Math.clamp(ratios.computeIfAbsent(id,key->new ImInt(1)).get(),1,100);
    }

    private void sample(boolean fill) {
        status = "miss";
        var mc = MinecraftClient.getInstance();
        if (mc.world==null || mc.player==null) return;
        var camera = mc.gameRenderer.getCamera();
        var from = camera.getPos();
        var to = from.add(net.minecraft.util.math.Vec3d.fromPolar(camera.getPitch(),camera.getYaw()).multiply(128));
        var hit = mc.world.raycast(new net.minecraft.world.RaycastContext(from,to,
                net.minecraft.world.RaycastContext.ShapeType.OUTLINE,
                net.minecraft.world.RaycastContext.FluidHandling.NONE,mc.player));
        if (hit.getType()!=net.minecraft.util.hit.HitResult.Type.BLOCK) return;
        var state = mc.world.getBlockState(hit.getBlockPos());
        if (fill && !StructureBlocks.fillable(state)) { status="unsupported"; return; }
        var value = StructureBlocks.describe(state);
        if (draft.size()>=64 && !draft.containsKey(value.id())) { status="full"; return; }
        draft.put(value.id(),value);
        status="sampled";
    }

    private void groupControls(boolean fill) throws java.io.IOException {
        if (library==null) return;
        if (ImGui.beginCombo(tr("groups"),name.get())) {
            for (var group : library.data().groups().entrySet()) {
                if (!ImGui.selectable(group.getKey())) continue;
                var choices = group.getValue();
                boolean ok = choices.stream().allMatch(c->rows.stream().anyMatch(r->r.value.id().equals(c.block().id())));
                if (ok && fill) {
                    try { ok = choices.stream().allMatch(c->StructureBlocks.fillable(StructureBlocks.resolve(c.block()))); }
                    catch (RuntimeException invalid) { ok = false; }
                }
                if (!ok) { status="unsupported"; continue; }
                draft.clear();
                ratios.clear();
                for (var c : choices) {
                    draft.put(c.block().id(),c.block());
                    ratios.put(c.block().id(),new ImInt(c.weight()));
                }
                name.set(group.getKey());
                status=null;
            }
            ImGui.endCombo();
        }
        ImGui.setNextItemWidth(165);
        ImGui.inputTextWithHint("##paletteName",tr("name"),name);
        if (ImGui.isItemHovered()) ImGui.setTooltip(tr("name"));
        String key = name.get().strip();
        ImGui.sameLine();
        ImGui.beginDisabled(draft.isEmpty());
        boolean save = ImGui.button(tr("save"));
        ImGui.endDisabled();
        ImGui.sameLine();
        if (ImGui.button(tr("delete"))) {
            pendingDelete = library.data().groups().keySet().stream().filter(key::equals).findFirst().orElse(null);
            if (pendingDelete!=null) ImGui.openPopup("##removeGroup");
            else status = "chooseGroup";
        }
        boolean remove=false;
        if (ImGui.beginPopupModal("##removeGroup",ImGuiWindowFlags.AlwaysAutoResize)) {
            ImGui.textUnformatted(tr("delete")+" "+pendingDelete+"?");
            if (ImGui.button(tr("cancel"))) ImGui.closeCurrentPopup();
            ImGui.sameLine();
            if (ImGui.button(tr("confirm"))) { remove=true; ImGui.closeCurrentPopup(); }
            ImGui.endPopup();
        }
        if (remove) {
            library.delete(pendingDelete);
            name.set("");
            status="deleted";
        }
        if (save) {
            try {
                library.save(key,draft.values().stream().map(s->new BlockLibraryStore.Choice(s,weight(s.id()))).toList());
                status="saved";
            } catch (IllegalArgumentException invalid) { status="invalid"; }
        }
    }

    public static String tr(String key) { return DirectorI18n.translate("gui.director.library."+key); }

    static int category(String path) {
        if (path.contains("glass")) return 1;
        if (path.contains("concrete") || path.contains("wool") || path.contains("terracotta")) return 2;
        if (path.contains("wood") || path.contains("planks") || path.contains("log") || path.contains("bamboo")) return 3;
        if (path.contains("stone") || path.contains("brick") || path.contains("deepslate")) return 4;
        if (path.contains("leaves") || path.contains("grass") || path.contains("flower") || path.contains("sapling")) return 5;
        return 6;
    }

    private void filter() {
        page = 0;
        filtered.clear();
        String q = query.get().strip().toLowerCase(Locale.ROOT);
        for (var row : rows) {
            int cat = category.get();
            if (cat==7 || cat==8) {
                if (library==null || !(cat==7 ? library.data().favorites() : library.data().recent()).contains(row.value.id())) continue;
            } else if (cat!=0 && row.category()!=cat) continue;
            if (q.startsWith("@") ? row.value.id().startsWith(q.substring(1)+":") : row.search.contains(q))
                filtered.add(row);
        }
        if (category.get()==8 && library!=null)
            filtered.sort(Comparator.comparingInt(row->library.data().recent().indexOf(row.value.id())));
    }

    private void open(List<State> selection,boolean fill) {
        thumbnails.clear();
        status = favorite = pendingDelete = null;
        name.set("");
        try {
            library = new BlockLibraryStore(net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir()
                    .resolve("director/block-library.json"));
        } catch (java.io.IOException | SecurityException error) { library=null; status="io"; }
        rows.clear();
        draft.clear();
        for (var state : selection) draft.put(state.id(),state);
        for (var block : Registries.BLOCK) {
            var state = block.getDefaultState();
            if (state.isAir()) continue;
            try {
                if (fill && !StructureBlocks.fillable(state)) continue;
                var id = Registries.BLOCK.getId(block);
                String name = block.getName().getString();
                StringBuilder search = new StringBuilder(name.toLowerCase(Locale.ROOT)).append(' ').append(id);
                state.streamTags().forEach(tag -> search.append(" #").append(tag.id()));
                rows.add(new Row(StructureBlocks.describe(state),name,search.toString(),category(id.getPath())));
            } catch (RuntimeException unsupported) {
                // Mod blocks may require a live world to determine hardness.
            }
        }
        rows.sort(Comparator.comparing(r -> r.value.id()));
        category.set(0);
        query.set("");
        filter();
    }

    private void tile(Row row,int texture) {
        String id = row.value.id();
        ImGui.pushID(id);
        boolean selected = draft.containsKey(id);
        float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY();
        if (ImGui.button("##tile",44,44)) {
            if (selected) { draft.remove(id); ratios.remove(id); }
            else if (draft.size()<64) draft.put(id,row.value);
            else status="full";
        }
        if (texture!=0) {
            var block = Registries.BLOCK.get(Identifier.of(id));
            thumbnails.draw(MinecraftClient.getInstance().getBlockRenderManager()
                    .getModel(block.getDefaultState()),texture,x,y);
        } else ImGui.getWindowDrawList().addText(x+4,y+12,0xffffffff,row.name.substring(0,Math.min(2,row.name.length())));
        if (selected) ImGui.getWindowDrawList().addRect(x+1,y+1,x+43,y+43,0xff55dd55,2,0,3);
        if (library!=null && library.data().favorites().contains(id))
            ImGui.getWindowDrawList().addCircleFilled(x+37,y+7,4,0xff39d9ff);
        if (ImGui.isItemClicked(1)) favorite=id;
        if (ImGui.isItemHovered()) {
            ImGui.beginTooltip();
            ImGui.textUnformatted(row.name);
            ImGui.textUnformatted(id);
            ImGui.textUnformatted(tr("favorite"));
            ImGui.endTooltip();
        }
        ImGui.popID();
    }

    public List<State> draw(List<State> selection,boolean fill) {
        return draw(selection,fill,null);
    }

    public List<State> draw(List<State> selection,boolean fill,List<Integer> weights) {
        confirmed=false;
        String popup = tr("title")+"###blockLibrary";
        if (ImGui.button(tr("choose")+" ("+selection.size()+")")) {
            open(selection,fill);
            ratios.clear();
            if (weights!=null) for (int i=0;i<selection.size();i++)
                ratios.put(selection.get(i).id(),new ImInt(weights.get(i)));
            ImGui.openPopup(popup);
        }
        if (!ImGui.beginPopupModal(popup,ImGuiWindowFlags.AlwaysAutoResize)) return selection;
        try {
            ImGui.textUnformatted(tr(fill ? "fill" : "brush"));
            if (ImGui.button(tr("sample"))) {
                try { sample(fill); } catch (RuntimeException unsupported) { status="unsupported"; }
            }
            ImGui.sameLine();
            ImGui.textUnformatted(tr("favorite"));
            ImGui.setNextItemWidth(275);
            if (ImGui.inputText(tr("search"),query)) filter();
            if (ImGui.isItemHovered()) ImGui.setTooltip("minecraft:stone   @minecraft   #minecraft:logs");
            ImGui.setNextItemWidth(200);
            if (ImGui.combo(tr("category"),category,tr("categories").split(","))) filter();
            var atlas = MinecraftClient.getInstance().getTextureManager().getTexture(ATLAS).getGlTexture();
            int texture = atlas instanceof GlTexture gl ? gl.getGlId() : 0;
            ImGui.beginChild("tiles",444,Math.clamp(ImGui.getIO().getDisplaySizeY()-390f,96f,254f),true);
            for (int i=page*PAGE;i<Math.min(filtered.size(),(page+1)*PAGE);i++) {
                if (i%8!=0) ImGui.sameLine();
                tile(filtered.get(i),texture);
            }
            if (filtered.isEmpty()) ImGui.textUnformatted(tr("empty"));
            ImGui.endChild();
            if (favorite!=null && library!=null) {
                try { library.favorite(favorite); if (category.get()==7) filter(); }
                catch (java.io.IOException | SecurityException error) { status="io"; }
                favorite=null;
            }
            if (ImGui.button("<") && page>0) page--;
            ImGui.sameLine();
            ImGui.textUnformatted((page+1)+" / "+Math.max(1,(filtered.size()+PAGE-1)/PAGE)+"   ("+filtered.size()+")");
            ImGui.sameLine();
            if (ImGui.button(">") && (page+1)*PAGE<filtered.size()) page++;
            ImGui.textUnformatted(tr("selected")+" "+draft.size()+" / 64");
            ImGui.beginChild("selected",444,82,true);
            String remove = null;
            for (var id : draft.keySet()) {
                ImGui.pushID(id);
                if (fill) {
                    var ratio = ratios.computeIfAbsent(id,k->new ImInt(1));
                    ImGui.setNextItemWidth(90);
                    if (ImGui.inputInt("##weight",ratio)) ratio.set(Math.clamp(ratio.get(),1,100));
                    if (ImGui.isItemHovered()) ImGui.setTooltip(tr("weight"));
                    ImGui.sameLine();
                }
                if (ImGui.selectable("×  "+id)) remove = id;
                if (ImGui.isItemHovered()) ImGui.setTooltip(id+" "+draft.get(id).properties());
                ImGui.popID();
            }
            if (remove!=null) { draft.remove(remove); ratios.remove(remove); }
            ImGui.endChild();
            try { groupControls(fill); }
            catch (java.io.IOException | SecurityException error) { status="io"; }
            if (status!=null) ImGui.textUnformatted(tr(status));
            if (ImGui.button(tr("clear"))) { draft.clear(); ratios.clear(); }
            ImGui.sameLine();
            if (ImGui.button(tr("cancel"))) ImGui.closeCurrentPopup();
            ImGui.sameLine();
            if (ImGui.button(tr("confirm"))) {
                ImGui.closeCurrentPopup();
                if (library!=null) {
                    try { library.remember(draft.keySet()); }
                    catch (java.io.IOException | SecurityException error) {
                        org.slf4j.LoggerFactory.getLogger(BlockPicker.class).warn("Could not save recent blocks",error);
                    }
                }
                confirmed=true;
                return List.copyOf(draft.values());
            }
            return selection;
        } finally { ImGui.endPopup(); }
    }
}
