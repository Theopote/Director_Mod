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
            if (category.get()!=0 && row.category()!=category.get()) continue;
            if (q.startsWith("@") ? row.value.id().startsWith(q.substring(1)+":") : row.search.contains(q))
                filtered.add(row);
        }
    }

    private void open(List<State> selection,boolean fill) {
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
            if (selected) draft.remove(id);
            else if (draft.size()<64) draft.put(id,row.value);
        }
        if (texture!=0) {
            var block = Registries.BLOCK.get(Identifier.of(id));
            var sprite = MinecraftClient.getInstance().getBlockRenderManager()
                    .getModel(block.getDefaultState()).particleSprite();
            ImGui.getWindowDrawList().addImage(texture,x+5,y+5,x+39,y+39,
                    sprite.getMinU(),sprite.getMinV(),sprite.getMaxU(),sprite.getMaxV());
        } else ImGui.getWindowDrawList().addText(x+4,y+12,0xffffffff,row.name.substring(0,Math.min(2,row.name.length())));
        if (selected) ImGui.getWindowDrawList().addRect(x+1,y+1,x+43,y+43,0xff55dd55,2,0,3);
        if (ImGui.isItemHovered()) {
            ImGui.beginTooltip();
            ImGui.textUnformatted(row.name);
            ImGui.textUnformatted(id);
            ImGui.endTooltip();
        }
        ImGui.popID();
    }

    public List<State> draw(List<State> selection,boolean fill) {
        String popup = tr("title")+"###blockLibrary";
        if (ImGui.button(tr("choose")+" ("+selection.size()+")")) {
            open(selection,fill);
            ImGui.openPopup(popup);
        }
        if (!ImGui.beginPopupModal(popup,ImGuiWindowFlags.AlwaysAutoResize)) return selection;
        try {
            ImGui.textUnformatted(tr(fill ? "fill" : "brush"));
            ImGui.setNextItemWidth(320);
            if (ImGui.inputText(tr("search"),query)) filter();
            if (ImGui.isItemHovered()) ImGui.setTooltip("minecraft:stone   @minecraft   #minecraft:logs");
            ImGui.setNextItemWidth(200);
            if (ImGui.combo(tr("category"),category,tr("categories").split(","))) filter();
            var atlas = MinecraftClient.getInstance().getTextureManager().getTexture(ATLAS).getGlTexture();
            int texture = atlas instanceof GlTexture gl ? gl.getGlId() : 0;
            ImGui.beginChild("tiles",444,254,true);
            for (int i=page*PAGE;i<Math.min(filtered.size(),(page+1)*PAGE);i++) {
                if (i%8!=0) ImGui.sameLine();
                tile(filtered.get(i),texture);
            }
            if (filtered.isEmpty()) ImGui.textUnformatted(tr("empty"));
            ImGui.endChild();
            if (ImGui.button("<") && page>0) page--;
            ImGui.sameLine();
            ImGui.textUnformatted((page+1)+" / "+Math.max(1,(filtered.size()+PAGE-1)/PAGE)+"   ("+filtered.size()+")");
            ImGui.sameLine();
            if (ImGui.button(">") && (page+1)*PAGE<filtered.size()) page++;
            ImGui.textUnformatted(tr("selected")+" "+draft.size()+" / 64");
            ImGui.beginChild("selected",444,82,true);
            String remove = null;
            for (var id : draft.keySet()) if (ImGui.selectable("×  "+id)) remove = id;
            if (remove!=null) draft.remove(remove);
            ImGui.endChild();
            if (ImGui.button(tr("clear"))) draft.clear();
            ImGui.sameLine();
            if (ImGui.button(tr("cancel"))) ImGui.closeCurrentPopup();
            ImGui.sameLine();
            if (ImGui.button(tr("confirm"))) {
                ImGui.closeCurrentPopup();
                return List.copyOf(draft.values());
            }
            return selection;
        } finally { ImGui.endPopup(); }
    }
}
