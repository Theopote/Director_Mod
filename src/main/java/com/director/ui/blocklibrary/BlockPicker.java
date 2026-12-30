package com.director.ui.blocklibrary;

import com.director.core.voxel.StructureBlocks;
import com.director.core.voxel.VoxelImage;
import com.director.core.voxel.VoxelStructure.State;
import com.director.export.video.VideoExportManager;
import com.director.i18n.DirectorI18n;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiCond;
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
    private static final int MAX_COLUMNS = 8;
    private boolean resetGridScroll;

    static int columns(float width, float tile, float gap) {
        return Math.clamp((int)((width+gap)/(tile+gap)),1,MAX_COLUMNS);
    }

    private static final int PAGE = 40;
    private static final Identifier ATLAS = Identifier.ofVanilla("textures/atlas/blocks.png");

    private record Row(State value, String name, String search, int category,int material,
                       net.minecraft.block.BlockState state) {}
    private final BlockFilterControls facets = new BlockFilterControls();
    private final Map<String,Integer> hues = new HashMap<>();

    private int hue(Row row) {
        return hues.computeIfAbsent(row.value.id(),id -> BlockFacets.color(id.substring(id.indexOf(':')+1),()->{
            try {
                var map = row.state.getMapColor(net.minecraft.world.EmptyBlockView.INSTANCE,
                        net.minecraft.util.math.BlockPos.ORIGIN);
                return map==net.minecraft.block.MapColor.CLEAR ? -1 : map.color & 0xffffff;
            } catch (RuntimeException unavailable) { return -1; }
        }));
    }

    private final ImString query = new ImString(192);
    private final ImInt category = new ImInt();
    private final List<Row> rows = new ArrayList<>(), filtered = new ArrayList<>();
    private final Map<String, String> displayNames = new HashMap<>();
    private final LinkedHashMap<String, State> draft = new LinkedHashMap<>();
    private int page;
    private String editing;
    private String replacing, dragging;
    private static final String DND = "DIRECTOR_PALETTE_ROW";

    private void replaceWith(State value) {
        if (!BlockOrder.replace(draft,ratios,replacing,value)) {
            status = "duplicateBlock";
            return;
        }
        replacing = null;
        status = null;
    }

    private State pending;

    private static <T extends Comparable<T>> String[] options(net.minecraft.state.property.Property<T> property) {
        return property.getValues().stream().map(property::name).toArray(String[]::new);
    }

    private void stateEditor(String id,boolean fill) {
        String title = tr("state")+"###state";
        if (ImGui.smallButton(tr("editState"))) {
            editing=id;
            pending=draft.get(id);
            ImGui.openPopup(title);
        }
        if (!id.equals(editing) || !ImGui.beginPopupModal(title,ImGuiWindowFlags.AlwaysAutoResize)) return;
        try {
            ImGui.textUnformatted(id);
            var state = StructureBlocks.resolveForSelection(pending);
            for (var property : state.getProperties()) {
                var values = options(property);
                String key = property.getName();
                var selected = new ImInt(Arrays.asList(values).indexOf(pending.properties().get(key)));
                if (ImGui.combo(key,selected,values)) {
                    var props = new TreeMap<>(pending.properties());
                    props.put(key,values[selected.get()]);
                    pending = new State(id,props);
                }
            }
            boolean supported = !fill || StructureBlocks.fillable(StructureBlocks.resolveForSelection(pending));
            if (!supported) ImGui.textWrapped(tr("unsupported"));
            if (ImGui.button(tr("cancel"))) ImGui.closeCurrentPopup();
            ImGui.sameLine();
            ImGui.beginDisabled(!supported);
            if (ImGui.button(tr("confirm"))) {
                draft.put(id,pending);
                ImGui.closeCurrentPopup();
            }
            ImGui.endDisabled();
        } catch (IllegalArgumentException invalid) {
            ImGui.textWrapped(tr("unsupported"));
            if (ImGui.button(tr("cancel"))) ImGui.closeCurrentPopup();
        } finally { ImGui.endPopup(); }
    }
    private final PalettePreview preview = new PalettePreview();
    private final BlockThumbnail thumbnails = new BlockThumbnail();
    private final Map<String, ImInt> ratios = new HashMap<>();
    private final ImString name = new ImString(200);
    private BlockLibraryStore library;
    private String status, favorite, pendingDelete;
    private String cachedCategoriesRaw;
    private String[] cachedCategories;
    private boolean confirmed;

    public boolean confirmed() { return confirmed; }

    public List<Integer> weights() {
        var result = draft.keySet().stream().map(this::weight).toList();
        return result.stream().allMatch(w -> w == 1) ? null : result;
    }

    private int weight(String id) {
        return Math.clamp(ratios.computeIfAbsent(id, key -> new ImInt(1)).get(), 1, 100);
    }

    private void sample(boolean fill) {
        status = "miss";
        var mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null) return;
        var camera = mc.gameRenderer.getCamera();
        var from = camera.getPos();
        var to = from.add(net.minecraft.util.math.Vec3d.fromPolar(camera.getPitch(), camera.getYaw()).multiply(128));
        var hit = mc.world.raycast(new net.minecraft.world.RaycastContext(from, to,
                net.minecraft.world.RaycastContext.ShapeType.OUTLINE,
                net.minecraft.world.RaycastContext.FluidHandling.NONE, mc.player));
        if (hit.getType() != net.minecraft.util.hit.HitResult.Type.BLOCK) return;
        var state = mc.world.getBlockState(hit.getBlockPos());
        if (fill && !StructureBlocks.fillable(state)) { status = "unsupported"; return; }
        var value = StructureBlocks.describe(state);
        if (replacing!=null) { replaceWith(value); return; }
        if (draft.size() >= 64 && !draft.containsKey(value.id())) { status = "full"; return; }
        draft.put(value.id(), value);
        displayNames.putIfAbsent(value.id(), state.getBlock().getName().getString());
        status = "sampled";
    }

    private boolean validChoice(State value,boolean fill) {
        try {
            var state=StructureBlocks.resolveForSelection(value);
            if (!state.isAir() && (!fill || StructureBlocks.fillable(state))) return true;
        } catch (RuntimeException unsupported) {
            // A saved state may be absent or require world access after a resource/mod change.
        }
        invalidBlock=value.id();
        status="invalidChoice";
        return false;
    }

    private boolean loadChoices(String label,List<BlockLibraryStore.Choice> choices,boolean fill) {
        // Validate the complete list before replacing any part of the current draft.
        for (var choice:choices) if (!validChoice(choice.block(),fill)) return false;
        replacing = null;
        draft.clear();
        ratios.clear();
        for (var choice : choices) {
            draft.put(choice.block().id(),choice.block());
            ratios.put(choice.block().id(),new ImInt(choice.weight()));
        }
        name.set(label);
        status = null;
        return true;
    }

    private List<BlockLibraryStore.Choice> choices() {
        return draft.values().stream().map(s -> new BlockLibraryStore.Choice(s,weight(s.id()))).toList();
    }

    private WorldPaletteScan scan;
    private boolean useExtracted;

    private void extractSelection(boolean fill,boolean weighted,float width) {
        useExtracted = false;
        var world = MinecraftClient.getInstance().world;
        var manager = com.director.core.DirectorServices.get().selection();
        var selected = manager==null ? null : manager.getSelectionSet();
        int size = selected==null ? 0 : selected.size();
        String title = tr("extract")+"###extractWorldPalette";
        ImGui.beginDisabled(world==null || size==0);
        try {
            if (ImGui.button(tr("extract")+" ("+size+")##extractSelection",width,UITheme.Spacing.BUTTON_HEIGHT)) {
                scan = new WorldPaletteScan(world,selected,fill);
                ImGui.openPopup(title);
            }
        } finally { ImGui.endDisabled(); }
        if (scan==null) return;
        ImGui.setNextWindowSizeConstraints(0,0,ImGui.getMainViewport().getWorkSizeX(),
                ImGui.getMainViewport().getWorkSizeY());
        if (!ImGui.beginPopupModal(title,ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoSavedSettings)) {
            scan=null;
            return;
        }
        try {
            if (!scan.advance(world,selected)) {
                status="selectionChanged";
                scan=null;
                ImGui.closeCurrentPopup();
                return;
            }
            ImGui.progressBar((float)scan.scanned/scan.total,width,0,scan.scanned+" / "+scan.total);
            var result=scan.result;
            if (result!=null) {
                ImGui.textUnformatted(tr("selectionIncluded")+" "+result.included()+" / "+scan.total);
                ImGui.textUnformatted(tr("selectionAir")+" "+scan.air+"   "+tr("selectionMissing")+" "+scan.unavailable
                        +"   "+tr("selectionUnsupported")+" "+scan.unsupported);
                if (result.omittedTypes()>0)
                    ImGui.textWrapped(tr("selectionLimit")+" "+result.omittedTypes()+" / "+result.omitted());
                if (result.entries().isEmpty()) ImGui.textWrapped(tr("selectionEmpty"));
                else {
                    ImGui.textWrapped(tr(weighted ? "selectionWeights" : "selectionOrder"));
                    if (result.entries().stream().anyMatch(e->e.variants()>1))
                        ImGui.textWrapped(tr("selectionVariants"));
                    if (ImGui.beginChild("##composition",width,UITheme.scaled(180f),true)) {
                        for (var entry : result.entries()) {
                            var state=entry.choice().block();
                            String label=displayNames.getOrDefault(state.id(),state.id());
                            ImGui.textUnformatted(String.format(Locale.ROOT,"%d  (%.1f%%)  %s%s",entry.count(),
                                    entry.count()*100d/result.included(),label,
                                    weighted ? "   × "+entry.choice().weight() : ""));
                            if (ImGui.isItemHovered()) ImGui.setTooltip(state.id()+" "+state.properties());
                        }
                    }
                    ImGui.endChild();
                    boolean direct = ImGui.button(tr("confirmSelection"));
                    ImGui.sameLine();
                    if (ImGui.button(tr("useSelection")) || direct) {
                        if (loadChoices("",result.choices(),fill)) {
                            status="selectionLoaded";
                            useExtracted=direct;
                        }
                        scan=null;
                        ImGui.closeCurrentPopup();
                        return;
                    }
                    ImGui.sameLine();
                }
            }
            if (ImGui.button(tr("cancel"))) {
                scan=null;
                ImGui.closeCurrentPopup();
            }
        } finally { ImGui.endPopup(); }
    }

    private void transfer(boolean save,boolean fill) {
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var filters = stack.mallocPointer(1);
            filters.put(stack.UTF8("*.json")).flip();
            String path = save
                    ? org.lwjgl.util.tinyfd.TinyFileDialogs.tinyfd_saveFileDialog(
                            tr("exportGroup"),"palette.json",filters,"Director palette JSON")
                    : org.lwjgl.util.tinyfd.TinyFileDialogs.tinyfd_openFileDialog(
                            tr("importGroup"),"",filters,"Director palette JSON",false);
            if (path==null || path.isBlank()) return;
            if (save) {
                if (!path.toLowerCase(Locale.ROOT).endsWith(".json")) path += ".json";
                String label = name.get().strip();
                new BlockPaletteFile(1,label.isEmpty() ? tr("untitledGroup") : label,choices())
                        .write(java.nio.file.Path.of(path));
                status = "exported";
            } else {
                var group = BlockPaletteFile.read(java.nio.file.Path.of(path));
                if (loadChoices(group.name(),group.choices(),fill)) {
                    if (library!=null && library.data().groups().containsKey(group.name())) name.set("");
                    status = "imported";
                }
            }
        } catch (java.nio.file.FileAlreadyExistsException conflict) {
            status = "fileExists";
        } catch (java.io.IOException | RuntimeException failure) {
            status = save ? "exportFailed" : "importFailed";
        }
    }

    private void transferControls(boolean fill,float width) {
        float gap = UITheme.Spacing.SMALL;
        float button = Math.max(1f,(width-gap)/2);
        if (ImGui.button(tr("importGroup"),button,UITheme.Spacing.BUTTON_HEIGHT)) transfer(false,fill);
        ImGui.sameLine(0f,gap);
        ImGui.beginDisabled(draft.isEmpty());
        try {
            if (ImGui.button(tr("exportGroup"),button,UITheme.Spacing.BUTTON_HEIGHT)) transfer(true,fill);
        } finally { ImGui.endDisabled(); }
    }

    private void groupControls(boolean fill, float panelWidth,boolean weighted,boolean gradient) throws java.io.IOException {
        if (library == null) return;
        float spacing = UITheme.Spacing.SMALL;
        float btnH = UITheme.Spacing.BUTTON_HEIGHT;

        // 已存组合行（左标签 + 右侧对齐铺满）
        String groupsLabel = tr("groups");
        float labelW = Math.max(UITheme.scaled(68f), ImGui.calcTextSize(groupsLabel).x + UITheme.scaled(8f));
        ImGui.alignTextToFramePadding();
        ImGui.textUnformatted(groupsLabel);
        ImGui.sameLine(0f, spacing);
        float copyW = ImGui.calcTextSize(tr("copyGroup")).x + 2*ImGui.getStyle().getFramePaddingX();
        boolean inlineCopy = panelWidth >= labelW + copyW + 2*spacing + UITheme.scaled(100f);
        float comboW = Math.max(UITheme.scaled(100f), panelWidth - labelW - spacing - (inlineCopy ? copyW+spacing : 0));
        ImGui.setNextItemWidth(comboW);
        String currentName = name.get();
        if (ImGui.beginCombo("##savedGroups", currentName)) {
            try {
                for (var group : library.data().groups().entrySet()) {
                    boolean isCurrent = group.getKey().equals(currentName);
                    boolean clicked = ImGui.selectable(group.getKey(), isCurrent);
                    if (ImGui.isItemHovered()) {
                        ImGui.beginTooltip();
                        try {
                            ImGui.textUnformatted(group.getKey()+" · "+group.getValue().size());
                            preview.draw(group.getValue(),weighted,gradient,Math.min(panelWidth,UITheme.scaled(300f)),thumbnails,0);
                        } finally { ImGui.endTooltip(); }
                    }
                    if (!clicked) continue;
                    loadChoices(group.getKey(),group.getValue(),fill);
                }
            } finally {
                ImGui.endCombo();
            }
        }

        if (inlineCopy) ImGui.sameLine(0f,spacing);
        ImGui.beginDisabled(!library.data().groups().containsKey(currentName));
        try {
            if (ImGui.button(tr("copyGroup"),copyW,btnH)) {
                try {
                    name.set(library.copy(currentName,tr("copySuffix")));
                    status = "copied";
                } catch (IllegalArgumentException invalid) { status = "invalid"; }
            }
            if (ImGui.isItemHovered()) ImGui.setTooltip(tr("copyHint"));
        } finally { ImGui.endDisabled(); }

        // 组合名称输入 + 另存组合 + 删除组合（精确对齐 panelWidth）
        String saveLabel = tr("save");
        String deleteLabel = tr("delete");
        float padX2 = ImGui.getStyle().getFramePaddingX() * 2f + UITheme.scaled(10f);
        float saveW = ImGui.calcTextSize(saveLabel).x + padX2;
        float deleteW = ImGui.calcTextSize(deleteLabel).x + padX2;
        float remaining = panelWidth - saveW - deleteW - spacing * 2f;
        boolean wrap = remaining < UITheme.scaled(100f);
        float inputW = wrap ? panelWidth : remaining;

        ImGui.setNextItemWidth(inputW);
        ImGui.inputTextWithHint("##paletteName", tr("name"), name);
        if (ImGui.isItemHovered()) ImGui.setTooltip(tr("name"));
        String key = name.get().strip();

        if (!wrap) ImGui.sameLine(0f, spacing);
        boolean canSave = !draft.isEmpty() && !key.isEmpty();
        boolean save;
        ImGui.beginDisabled(!canSave);
        try {
            save = ImGui.button(saveLabel + "##saveGroup", saveW, btnH);
        } finally {
            ImGui.endDisabled();
        }

        ImGui.sameLine(0f, spacing);
        boolean canDelete = !key.isEmpty() && library.data().groups().containsKey(key);
        ImGui.beginDisabled(!canDelete);
        try {
            if (ImGui.button(deleteLabel + "##deleteGroup", deleteW, btnH)) {
                pendingDelete = key;
                ImGui.openPopup("##removeGroup");
            }
        } finally {
            ImGui.endDisabled();
        }

        boolean remove = false;
        var center = ImGui.getMainViewport().getCenter();
        ImGui.setNextWindowPos(center.x, center.y, ImGuiCond.Appearing, 0.5f, 0.5f);
        if (ImGui.beginPopupModal("##removeGroup", ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoSavedSettings)) {
            try {
                ImGui.textUnformatted(tr("delete") + " " + pendingDelete + "?");
                ImGui.spacing();
                float modalBtnW = UITheme.scaled(96f);
                if (ImGui.button(tr("cancel") + "##cancelDelGroup", modalBtnW, btnH)) ImGui.closeCurrentPopup();
                ImGui.sameLine(0f, spacing);
                if (ImGui.button(tr("confirm") + "##confirmDelGroup", modalBtnW, btnH)) {
                    remove = true;
                    ImGui.closeCurrentPopup();
                }
            } finally {
                ImGui.endPopup();
            }
        }
        if (remove && pendingDelete != null) {
            library.delete(pendingDelete);
            pendingDelete = null;
            name.set("");
            status = "deleted";
        }
        if (save) {
            try {
                library.save(key,choices());
                status = "saved";
            } catch (IllegalArgumentException invalid) { status = "invalid"; }
        }
    }

    public static String tr(String key) { return DirectorI18n.translate("gui.director.library." + key); }

    private String[] categoryLabels() {
        String raw = tr("categories");
        if (cachedCategories == null || !raw.equals(cachedCategoriesRaw)) {
            cachedCategoriesRaw = raw;
            cachedCategories = raw.split(",");
        }
        return cachedCategories;
    }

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
        resetGridScroll = true;
        filtered.clear();
        String q = query.get().strip().toLowerCase(Locale.ROOT);
        var conditions = facets.snapshot(library);
        int cat = category.get();
        String prefix = q.startsWith("@") ? q.substring(1)+":" : null;
        for (var row : rows) {
            if (cat == 7 || cat == 8) {
                if (library == null || !(cat == 7 ? library.data().favorites() : library.data().recent()).contains(row.value.id())) continue;
            } else if (cat != 0 && row.category() != cat) continue;
            if (prefix!=null ? !row.value.id().startsWith(prefix) : !row.search.contains(q)) continue;
            if (conditions.matches(row.value.id(),row.material(),()->hue(row))) filtered.add(row);
        }
        if (category.get() == 8 && library != null)
            filtered.sort(Comparator.comparingInt(row -> library.data().recent().indexOf(row.value.id())));
    }

    private void imagePresets(float width) {
        ImGui.setNextItemWidth(width);
        if (!ImGui.beginCombo("##imagePreset", tr("preset"))) return;
        try {
            for (var preset : ImagePalette.Preset.values()) {
                if (!ImGui.selectable(tr("preset." + preset.key))) continue;
                var next = new LinkedHashMap<String,State>();
                for (var id : preset.ids()) {
                    for (var row : rows) {
                        if (id.equals(row.value.id())) {
                            next.put(id, row.value);
                            break;
                        }
                    }
                }
                if (next.size() != preset.ids().size()) {
                    status = "unsupported";
                    continue;
                }
                replacing = null;
                draft.clear();
                draft.putAll(next);
                ratios.clear();
                name.set("");
                status = null;
            }
        } finally {
            ImGui.endCombo();
        }
    }

    private long resourceRevision;
    private void open(List<State> selection, boolean fill) {
        scan = null;
        status = favorite = pendingDelete = null;
        name.set("");
        try {
            library = new BlockLibraryStore(net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir()
                    .resolve("director/block-library.json"));
        } catch (java.io.IOException | SecurityException error) { library = null; status = "io"; }
        replacing = dragging = null;
        draft.clear();
        for (var state : selection) draft.put(state.id(), state);
        category.set(0);
        query.set("");
        rebuildRows(fill,true);
    }

    private void rebuildRows(boolean fill,boolean opening) {
        resourceRevision=com.director.client.renderer.VoxelRenderer.resourceRevision();
        thumbnails.clear();
        preview.clear();
        rows.clear();
        hues.clear();
        var sources = new TreeSet<String>();
        displayNames.clear();
        for (var block : Registries.BLOCK) {
            var state = block.getDefaultState();
            if (state.isAir()) continue;
            try {
                if (fill && !StructureBlocks.fillable(state)) continue;
                var id = Registries.BLOCK.getId(block);
                String blockName = block.getName().getString();
                displayNames.put(id.toString(), blockName);
                StringBuilder search = new StringBuilder(blockName.toLowerCase(Locale.ROOT)).append(' ').append(id);
                int tagStart = search.length();
                state.streamTags().forEach(tag -> search.append(" #").append(tag.id()));
                String tags = search.substring(tagStart);
                rows.add(new Row(StructureBlocks.describe(state),blockName,search.toString(),category(id.getPath()),
                        BlockFacets.material(id.getPath(),tags),state));
                sources.add(id.getNamespace());
            } catch (RuntimeException unsupported) {
                // Mod blocks may require a live world to determine hardness.
            }
        }
        if (opening) facets.open(sources);
        rows.sort(Comparator.comparing(r -> r.value.id()));
        filter();
    }

    private void tile(Row row, int texture, float tileSize) {
        String id = row.value.id();
        ImGui.pushID(id);
        try {
            boolean selected = draft.containsKey(id);
            float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY();
            if (ImGui.button("##tile", tileSize, tileSize)) {
                if (replacing!=null) replaceWith(row.value);
                else if (selected) { draft.remove(id); ratios.remove(id); }
                else if (draft.size() < 64) draft.put(id, row.value);
                else status = "full";
            }
            if (!ImGui.isItemVisible()) return;
            selected = draft.containsKey(id);
            var drawList = ImGui.getWindowDrawList();
            if (texture != 0) {
                var state = row.state();
                if (selected && !row.value.equals(draft.get(id))) {
                    try { state = StructureBlocks.resolveForSelection(draft.get(id)); }
                    catch (IllegalArgumentException missing) { /* Keep the default thumbnail. */ }
                }
                thumbnails.draw(MinecraftClient.getInstance().getBlockRenderManager()
                        .getModel(state), texture, x, y, tileSize);
            } else {
                drawList.addText(x + UITheme.scaled(4f), y + UITheme.scaled(12f), 0xffffffff,
                        row.name.substring(0, Math.min(2, row.name.length())));
            }
            if (selected) {
                drawList.addRect(x + 1f, y + 1f, x + tileSize - 1f, y + tileSize - 1f,
                        0xff55dd55, UITheme.scaled(2f), 0, UITheme.scaled(2.5f));
            }
            if (library != null && library.data().favorites().contains(id)) {
                float dotR = UITheme.scaled(4f);
                float dotX = x + tileSize - UITheme.scaled(7f);
                float dotY = y + UITheme.scaled(7f);
                drawList.addCircleFilled(dotX, dotY, dotR, 0xff39d9ff);
                drawList.addCircle(dotX, dotY, dotR, 0xcc10141c, 0, UITheme.scaled(1.2f));
            }
            if (ImGui.isItemClicked(1)) favorite = id;
            if (ImGui.isItemHovered()) {
                ImGui.beginTooltip();
                ImGui.textUnformatted(row.name);
                ImGui.textDisabled(id);
                ImGui.textDisabled(tr("favorite"));
                ImGui.endTooltip();
            }
        } finally {
            ImGui.popID();
        }
    }

    private static InlineNotice.Level statusLevel(String statusKey) {
        return switch (statusKey) {
            case "selectionLoaded", "saved", "sampled", "deleted", "copied", "imported", "exported" -> InlineNotice.Level.INFO;
            case "io", "exportFailed", "importFailed" -> InlineNotice.Level.ERROR;
            default -> InlineNotice.Level.WARNING;
        };
    }

    public List<State> draw(List<State> selection, boolean fill) {
        return draw(selection, fill, null);
    }

    public List<State> draw(List<State> selection, boolean fill, List<Integer> weights) {
        return draw(selection, fill, weights, false, null);
    }

    public List<State> drawMapping(List<State> selection, List<Integer> weights) {
        return draw(selection, true, weights, false, "mapOrder");
    }

    public List<State> drawGradient(List<State> selection, List<Integer> weights) {
        return draw(selection, true, weights, false, "gradient");
    }

    public List<State> drawAnimation(List<State> selection, boolean sequence) {
        return draw(selection, true, null, false, sequence ? "animationSequence" : "animationTarget");
    }

    private List<VoxelImage.Swatch> imageColors = List.of();
    private String invalidBlock;
    public List<VoxelImage.Swatch> imageColors() { return imageColors; }

    public List<State> drawImagePalette(List<State> selection) {
        return draw(selection, true, null, true, null);
    }

    private List<State> draw(List<State> selection, boolean fill, List<Integer> weights, boolean image, String orderHint) {
        confirmed = false;
        boolean exporting = VideoExportManager.getInstance().isExporting();
        String popup = tr("title") + "###blockLibrary";
        ImGui.beginDisabled(exporting);
        try {
            if (ImGui.button(tr("choose") + " (" + selection.size() + ")")) {
                open(selection, fill);
                ratios.clear();
                if (weights != null) {
                    int count = Math.min(selection.size(), weights.size());
                    for (int i = 0; i < count; i++) {
                        ratios.put(selection.get(i).id(), new ImInt(weights.get(i)));
                    }
                }
                ImGui.openPopup(popup);
            }
        } finally {
            ImGui.endDisabled();
        }

        var center = ImGui.getMainViewport().getCenter();
        ImGui.setNextWindowPos(center.x, center.y, ImGuiCond.Appearing, 0.5f, 0.5f);
        var viewport = ImGui.getMainViewport();
        float maxW = Math.max(1f, viewport.getWorkSizeX() - UITheme.scaled(16f));
        float maxH = Math.max(1f, viewport.getWorkSizeY() - UITheme.scaled(16f));
        ImGui.setNextWindowSizeConstraints(0f,0f,maxW,maxH);
        if (!ImGui.beginPopupModal(popup, ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoSavedSettings)) return selection;
        try {
            if (exporting) {
                ImGui.closeCurrentPopup();
                return selection;
            }

            if (resourceRevision!=com.director.client.renderer.VoxelRenderer.resourceRevision())
                rebuildRows(fill,false);
            float tileSize = UITheme.scaled(44f);
            float itemGap = ImGui.getStyle().getItemSpacingX();
            float winPadX = ImGui.getStyle().getWindowPaddingX();
            float scrollbarW = ImGui.getStyle().getScrollbarSize();
            // Reserve both scrollbars so opening a long list cannot hide the last column.
            float preferred = MAX_COLUMNS * tileSize + (MAX_COLUMNS - 1) * itemGap + winPadX * 2f + scrollbarW;
            float panelWidth = Math.max(1f, Math.min(preferred,maxW - winPadX*2f - scrollbarW));
            float spacing = UITheme.Spacing.SMALL;
            float btnH = UITheme.Spacing.BUTTON_HEIGHT;

            ImGui.pushTextWrapPos(ImGui.getCursorPosX()+panelWidth);
            ImGui.textDisabled(tr(image ? "image" : orderHint!=null ? orderHint : fill ? "fill" : "brush"));
            ImGui.popTextWrapPos();

            // 顶部工具行：取样镜头中心 + 右键收藏说明（垂直对齐）
            if (ImGui.button(Icons.EYEDROPPER + " " + tr("sample"), 0f, btnH)) {
                try { sample(fill); } catch (RuntimeException unsupported) { status = "unsupported"; }
            }
            float free = panelWidth - ImGui.getItemRectSize().x - spacing;
            boolean inline = free >= (image ? UITheme.scaled(160f) : ImGui.calcTextSize(tr("favorite")).x);
            if (inline) ImGui.sameLine(0f, spacing);
            ImGui.alignTextToFramePadding();
            if (image) imagePresets(inline ? free : panelWidth);
            else ImGui.textDisabled(tr("favorite"));

            extractSelection(fill,fill && !image && orderHint==null,panelWidth);

            // 全宽搜索框（占位提示 + 一键清空按钮）
            boolean hasQuery = !query.get().isBlank();
            float clearBtnSize = ImGui.getFrameHeight();
            float searchW = hasQuery
                    ? Math.max(UITheme.scaled(120f), panelWidth - clearBtnSize - spacing)
                    : panelWidth;
            ImGui.setNextItemWidth(searchW);
            if (ImGui.inputTextWithHint("##blockSearch", tr("search"), query)) filter();
            if (ImGui.isItemHovered()) ImGui.setTooltip("minecraft:stone   @minecraft   #minecraft:logs");
            if (hasQuery) {
                ImGui.sameLine(0f, spacing);
                if (ImGui.button(Icons.DELETE + "##clearBlockSearch", clearBtnSize, clearBtnSize)) {
                    query.set("");
                    filter();
                }
                if (ImGui.isItemHovered()) ImGui.setTooltip(tr("clearSearch"));
            }

            // 分类选择行（左标签 + 右侧对齐 panelWidth）
            String catLabel = tr("category");
            float catLabelW = Math.max(UITheme.scaled(68f), ImGui.calcTextSize(catLabel).x + UITheme.scaled(8f));
            ImGui.alignTextToFramePadding();
            ImGui.textUnformatted(catLabel);
            ImGui.sameLine(0f, spacing);
            ImGui.setNextItemWidth(Math.max(UITheme.scaled(100f), panelWidth - catLabelW - spacing));
            if (ImGui.combo("##blockCategory", category, categoryLabels())) filter();

            if (facets.draw(library,draft.keySet(),panelWidth)) filter();

            // Keep page boundaries stable while the number of columns changes.
            var atlas = MinecraftClient.getInstance().getTextureManager().getTexture(ATLAS).getGlTexture();
            int texture = atlas instanceof GlTexture gl ? gl.getGlId() : 0;
            int totalPages = Math.max(1, (filtered.size() + PAGE - 1) / PAGE);
            page = Math.clamp(page, 0, totalPages - 1);
            float gridHeight = Math.clamp(
                    maxH - UITheme.scaled(500f),
                    UITheme.scaled(110f),
                    tileSize * 5f + ImGui.getStyle().getItemSpacingY() * 4f + ImGui.getStyle().getWindowPaddingY() * 2f
            );
            if (ImGui.beginChild("tiles", panelWidth, gridHeight, true)) {
                try {
                    if (resetGridScroll) {
                        ImGui.setScrollY(0f);
                        resetGridScroll = false;
                    }
                    int columns = columns(ImGui.getContentRegionAvailX(),tileSize,itemGap);
                    for (int i = page * PAGE; i < Math.min(filtered.size(), (page + 1) * PAGE); i++) {
                        if ((i - page * PAGE) % columns != 0) ImGui.sameLine();
                        tile(filtered.get(i), texture, tileSize);
                    }
                    if (filtered.isEmpty()) {
                        ImGui.textDisabled(tr("empty"));
                        if (ImGui.smallButton(tr("clearFacets")+"##emptyGrid")) {
                            category.set(0);
                            query.set("");
                            facets.reset();
                            filter();
                        }
                    }
                } finally {
                    ImGui.endChild();
                }
            } else {
                ImGui.endChild();
            }

            if (favorite != null && library != null) {
                try { library.favorite(favorite); if (category.get() == 7) filter(); }
                catch (java.io.IOException | SecurityException error) { status = "io"; }
                favorite = null;
            }

            // 分页栏（垂直对齐 + 首末页禁用）
            float pageBtnW = UITheme.scaled(32f);
            ImGui.beginDisabled(page <= 0);
            try {
                if (ImGui.button("<##prevPage", pageBtnW, btnH) && page > 0) { page--; resetGridScroll = true; }
            } finally {
                ImGui.endDisabled();
            }
            ImGui.sameLine(0f, spacing);
            ImGui.alignTextToFramePadding();
            ImGui.textUnformatted((page + 1) + " / " + totalPages + "   (" + filtered.size() + ")");
            ImGui.sameLine(0f, spacing);
            ImGui.beginDisabled(page + 1 >= totalPages);
            try {
                if (ImGui.button(">##nextPage", pageBtnW, btnH) && page + 1 < totalPages) { page++; resetGridScroll = true; }
            } finally {
                ImGui.endDisabled();
            }

            // 已选方块列表（空态引导 + 中文名 + ID）
            ImGui.textUnformatted(tr("selected") + " " + draft.size() + " / 64");
            if (draft.size()>1) {
                if (ImGui.getItemRectSize().x + spacing + ImGui.calcTextSize(tr("reverseOrder")).x
                        + 2*ImGui.getStyle().getFramePaddingX() <= panelWidth) ImGui.sameLine(0f,spacing);
                if (ImGui.smallButton(tr("reverseOrder"))) BlockOrder.reverse(draft);
            }
            if (replacing!=null) {
                if (ImGui.smallButton(tr("cancelReplace"))) { replacing=null; status=null; }
                else ImGui.textWrapped(tr("replaceHint")+" "+displayNames.getOrDefault(replacing,replacing));
            }
            if (ImGui.beginChild("selected", panelWidth, UITheme.scaled(112f), true)) {
                try {
                    if (draft.isEmpty()) {
                        ImGui.textWrapped(tr("emptySelection"));
                    } else {
                        String remove = null, moveFrom = null, moveTo = null;
                        for (var id : draft.keySet()) {
                            ImGui.pushID(id);
                            try {
                                float rowWidth = ImGui.getContentRegionAvailX();
                                boolean weighted = fill && !image && orderHint==null;
                                boolean editable = !draft.get(id).properties().isEmpty();
                                float weightW = UITheme.scaled(88f);
                                float editW = ImGui.calcTextSize(tr("editState")).x + ImGui.getStyle().getFramePaddingX()*2;
                                float controlsW = (weighted ? weightW+spacing : 0) + (editable ? editW+spacing : 0);
                                boolean inlineName = controlsW + UITheme.scaled(105f) <= rowWidth;
                                if (weighted) {
                                    var ratio = ratios.computeIfAbsent(id, k -> new ImInt(1));
                                    ImGui.setNextItemWidth(Math.min(weightW,rowWidth));
                                    if (ImGui.inputInt("##weight", ratio)) ratio.set(Math.clamp(ratio.get(), 1, 100));
                                    if (ImGui.isItemHovered()) ImGui.setTooltip(tr("weight"));
                                    if (inlineName || editable && controlsW<=rowWidth) ImGui.sameLine(0f, spacing);
                                }
                                if (editable) {
                                    stateEditor(id,fill);
                                    if (inlineName) ImGui.sameLine(0f,spacing);
                                }
                                String blockName = displayNames.getOrDefault(id, id);
                                if (ImGui.smallButton("×##remove")) remove = id;
                                ImGui.sameLine(0f,spacing);
                                if (ImGui.selectable(blockName+"###blockRow",id.equals(replacing))) {
                                    replacing = id.equals(replacing) ? null : id;
                                    status = null;
                                }
                                boolean hovered = ImGui.isItemHovered();
                                if (ImGui.beginDragDropSource()) {
                                    try {
                                        dragging = id;
                                        ImGui.setDragDropPayload(DND,id);
                                        ImGui.textUnformatted(blockName);
                                    } finally { ImGui.endDragDropSource(); }
                                }
                                if (ImGui.beginDragDropTarget()) {
                                    try {
                                        var payload = ImGui.acceptDragDropPayload(DND);
                                        if (payload!=null) {
                                            moveFrom = payload instanceof String text ? text : dragging;
                                            moveTo = id;
                                        }
                                    } finally { ImGui.endDragDropTarget(); }
                                }
                                if (ImGui.beginPopupContextItem("##blockOrder")) {
                                    try {
                                        if (ImGui.menuItem(tr("moveFirst"))) {
                                            moveFrom = id;
                                            moveTo = draft.firstEntry().getKey();
                                        }
                                        if (ImGui.menuItem(tr("moveLast"))) {
                                            moveFrom = id;
                                            moveTo = draft.lastEntry().getKey();
                                        }
                                    } finally { ImGui.endPopup(); }
                                } else if (hovered && !ImGui.isMouseDragging(0)) {
                                    ImGui.beginTooltip();
                                    ImGui.textUnformatted(blockName);
                                    ImGui.textDisabled(id + " " + draft.get(id).properties());
                                    ImGui.textUnformatted(tr("rowHint"));
                                    ImGui.endTooltip();
                                }
                            } finally {
                                ImGui.popID();
                            }
                        }
                        if (remove != null) {
                            draft.remove(remove);
                            ratios.remove(remove);
                            if (remove.equals(replacing)) { replacing = null; status = null; }
                        } else if (moveFrom!=null) BlockOrder.move(draft,moveFrom,moveTo);
                    }
                } finally {
                    ImGui.endChild();
                }
            } else {
                ImGui.endChild();
            }

            boolean weightedPreview = fill && !image && orderHint==null;
            boolean gradientPreview = "gradient".equals(orderHint);
            if (!draft.isEmpty()) preview.draw(choices(),weightedPreview,gradientPreview,panelWidth,thumbnails,texture);
            try { groupControls(fill,panelWidth,weightedPreview,gradientPreview); }
            catch (java.io.IOException | SecurityException error) { status = "io"; }

            transferControls(fill,panelWidth);
            if (status != null) {
                ImGui.spacing();
                InlineNotice.draw(statusLevel(status), tr(status) + (("noColor".equals(status) || "invalidChoice".equals(status)) ? " " + invalidBlock : ""));
            }

            // 底部 3 列等宽操作栏（主按钮「确认」高亮）
            ImGui.spacing();
            float footerBtnW = (panelWidth - spacing * 2f) / 3f;
            ImGui.beginDisabled(draft.isEmpty());
            try {
                if (ImGui.button(Icons.DELETE + " " + tr("clear") + "##clearBlocks", footerBtnW, btnH)) {
                    replacing = null;
                    draft.clear();
                    ratios.clear();
                }
            } finally {
                ImGui.endDisabled();
            }
            ImGui.sameLine(0f, spacing);
            if (ImGui.button(tr("cancel") + "##cancelBlocks", footerBtnW, btnH)) {
                ImGui.closeCurrentPopup();
            }
            ImGui.sameLine(0f, spacing);
            float[] accent = UITheme.toFloatArrayPublic(UITheme.Semantic.INFO);
            ImGui.pushStyleColor(ImGuiCol.Button, accent[0], accent[1], accent[2], 0.85f);
            ImGui.pushStyleColor(ImGuiCol.ButtonHovered, accent[0], accent[1], accent[2], 0.95f);
            ImGui.pushStyleColor(ImGuiCol.ButtonActive, accent[0], accent[1], accent[2], 1.0f);
            boolean confirmedClick;
            try {
                confirmedClick = ImGui.button(Icons.CHECK + " " + tr("confirm") + "##confirmBlocks", footerBtnW, btnH) || useExtracted;
            } finally {
                ImGui.popStyleColor(3);
            }
            if (confirmedClick) {
                for (var value:draft.values()) if (!validChoice(value,fill)) return selection;
            }
            if (confirmedClick && image) {
                var colors = new ArrayList<VoxelImage.Swatch>();
                for (var value : draft.values()) {
                    try {
                        colors.add(BlockTextureColor.sample(value));
                    } catch (RuntimeException unsupported) {
                        status = "noColor";
                        invalidBlock = value.id();
                        return selection;
                    }
                }
                imageColors = List.copyOf(colors);
            }
            if (confirmedClick) {
                ImGui.closeCurrentPopup();
                if (library != null) {
                    try { library.remember(draft.keySet()); }
                    catch (java.io.IOException | SecurityException error) {
                        org.slf4j.LoggerFactory.getLogger(BlockPicker.class).warn("Could not save recent blocks", error);
                    }
                }
                confirmed = true;
                return List.copyOf(draft.values());
            }
            return selection;
        } finally { ImGui.endPopup(); }
    }
}
