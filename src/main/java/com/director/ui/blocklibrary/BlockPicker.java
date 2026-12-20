package com.director.ui.blocklibrary;

import com.director.core.voxel.StructureBlocks;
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
    private static final int COLS = 8;
    private static final int PAGE = 40;
    private static final Identifier ATLAS = Identifier.ofVanilla("textures/atlas/blocks.png");

    private record Row(State value, String name, String search, int category) {}

    private final ImString query = new ImString(192);
    private final ImInt category = new ImInt();
    private final List<Row> rows = new ArrayList<>(), filtered = new ArrayList<>();
    private final Map<String, String> displayNames = new HashMap<>();
    private final Map<String, State> draft = new LinkedHashMap<>();
    private int page;
    private String editing;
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
        if (draft.size() >= 64 && !draft.containsKey(value.id())) { status = "full"; return; }
        draft.put(value.id(), value);
        displayNames.putIfAbsent(value.id(), state.getBlock().getName().getString());
        status = "sampled";
    }

    private void groupControls(boolean fill, float panelWidth) throws java.io.IOException {
        if (library == null) return;
        float spacing = UITheme.Spacing.SMALL;
        float btnH = UITheme.Spacing.BUTTON_HEIGHT;

        // 已存组合行（左标签 + 右侧对齐铺满）
        String groupsLabel = tr("groups");
        float labelW = Math.max(UITheme.scaled(68f), ImGui.calcTextSize(groupsLabel).x + UITheme.scaled(8f));
        ImGui.alignTextToFramePadding();
        ImGui.textUnformatted(groupsLabel);
        ImGui.sameLine(0f, spacing);
        float comboW = Math.max(UITheme.scaled(100f), panelWidth - labelW - spacing);
        ImGui.setNextItemWidth(comboW);
        String currentName = name.get();
        if (ImGui.beginCombo("##savedGroups", currentName)) {
            try {
                for (var group : library.data().groups().entrySet()) {
                    boolean isCurrent = group.getKey().equals(currentName);
                    if (!ImGui.selectable(group.getKey(), isCurrent)) continue;
                    var choices = group.getValue();
                    boolean ok = choices.stream().allMatch(c -> rows.stream().anyMatch(r -> r.value.id().equals(c.block().id())));
                    if (ok && fill) {
                        try { ok = choices.stream().allMatch(c -> StructureBlocks.fillable(StructureBlocks.resolve(c.block()))); }
                        catch (RuntimeException invalid) { ok = false; }
                    }
                    if (!ok) { status = "unsupported"; continue; }
                    draft.clear();
                    ratios.clear();
                    for (var c : choices) {
                        draft.put(c.block().id(), c.block());
                        ratios.put(c.block().id(), new ImInt(c.weight()));
                    }
                    name.set(group.getKey());
                    status = null;
                }
            } finally {
                ImGui.endCombo();
            }
        }

        // 组合名称输入 + 另存组合 + 删除组合（精确对齐 panelWidth）
        String saveLabel = tr("save");
        String deleteLabel = tr("delete");
        float padX2 = ImGui.getStyle().getFramePaddingX() * 2f + UITheme.scaled(10f);
        float saveW = ImGui.calcTextSize(saveLabel).x + padX2;
        float deleteW = ImGui.calcTextSize(deleteLabel).x + padX2;
        float inputW = Math.max(UITheme.scaled(100f), panelWidth - saveW - deleteW - spacing * 2f);

        ImGui.setNextItemWidth(inputW);
        ImGui.inputTextWithHint("##paletteName", tr("name"), name);
        if (ImGui.isItemHovered()) ImGui.setTooltip(tr("name"));
        String key = name.get().strip();

        ImGui.sameLine(0f, spacing);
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
                library.save(key, draft.values().stream().map(s -> new BlockLibraryStore.Choice(s, weight(s.id()))).toList());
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
        filtered.clear();
        String q = query.get().strip().toLowerCase(Locale.ROOT);
        for (var row : rows) {
            int cat = category.get();
            if (cat == 7 || cat == 8) {
                if (library == null || !(cat == 7 ? library.data().favorites() : library.data().recent()).contains(row.value.id())) continue;
            } else if (cat != 0 && row.category() != cat) continue;
            if (q.startsWith("@") ? row.value.id().startsWith(q.substring(1) + ":") : row.search.contains(q))
                filtered.add(row);
        }
        if (category.get() == 8 && library != null)
            filtered.sort(Comparator.comparingInt(row -> library.data().recent().indexOf(row.value.id())));
    }

    private void open(List<State> selection, boolean fill) {
        thumbnails.clear();
        status = favorite = pendingDelete = null;
        name.set("");
        try {
            library = new BlockLibraryStore(net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir()
                    .resolve("director/block-library.json"));
        } catch (java.io.IOException | SecurityException error) { library = null; status = "io"; }
        rows.clear();
        displayNames.clear();
        draft.clear();
        for (var state : selection) draft.put(state.id(), state);
        for (var block : Registries.BLOCK) {
            var state = block.getDefaultState();
            if (state.isAir()) continue;
            try {
                if (fill && !StructureBlocks.fillable(state)) continue;
                var id = Registries.BLOCK.getId(block);
                String blockName = block.getName().getString();
                displayNames.put(id.toString(), blockName);
                StringBuilder search = new StringBuilder(blockName.toLowerCase(Locale.ROOT)).append(' ').append(id);
                state.streamTags().forEach(tag -> search.append(" #").append(tag.id()));
                rows.add(new Row(StructureBlocks.describe(state), blockName, search.toString(), category(id.getPath())));
            } catch (RuntimeException unsupported) {
                // Mod blocks may require a live world to determine hardness.
            }
        }
        rows.sort(Comparator.comparing(r -> r.value.id()));
        category.set(0);
        query.set("");
        filter();
    }

    private void tile(Row row, int texture, float tileSize) {
        String id = row.value.id();
        ImGui.pushID(id);
        try {
            boolean selected = draft.containsKey(id);
            float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY();
            if (ImGui.button("##tile", tileSize, tileSize)) {
                if (selected) { draft.remove(id); ratios.remove(id); }
                else if (draft.size() < 64) draft.put(id, row.value);
                else status = "full";
            }
            var drawList = ImGui.getWindowDrawList();
            if (texture != 0) {
                var block = Registries.BLOCK.get(Identifier.of(id));
                thumbnails.draw(MinecraftClient.getInstance().getBlockRenderManager()
                        .getModel(block.getDefaultState()), texture, x, y, tileSize);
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
            case "saved", "sampled", "deleted" -> InlineNotice.Level.INFO;
            case "io" -> InlineNotice.Level.ERROR;
            default -> InlineNotice.Level.WARNING;
        };
    }

    public List<State> draw(List<State> selection, boolean fill) {
        return draw(selection, fill, null);
    }

    public List<State> draw(List<State> selection, boolean fill, List<Integer> weights) {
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
        if (!ImGui.beginPopupModal(popup, ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoSavedSettings)) return selection;
        try {
            if (exporting) {
                ImGui.closeCurrentPopup();
                return selection;
            }

            float tileSize = UITheme.scaled(44f);
            float itemGap = ImGui.getStyle().getItemSpacingX();
            float winPadX = ImGui.getStyle().getWindowPaddingX();
            float scrollbarW = ImGui.getStyle().getScrollbarSize();
            // 8 列方块格 + 内边距 + 滚动条槽宽，消除右侧多余黑边
            float panelWidth = COLS * tileSize + (COLS - 1) * itemGap + winPadX * 2f + scrollbarW;
            float spacing = UITheme.Spacing.SMALL;
            float btnH = UITheme.Spacing.BUTTON_HEIGHT;

            ImGui.textDisabled(tr(fill ? "fill" : "brush"));

            // 顶部工具行：取样镜头中心 + 右键收藏说明（垂直对齐）
            if (ImGui.button(Icons.EYEDROPPER + " " + tr("sample"), 0f, btnH)) {
                try { sample(fill); } catch (RuntimeException unsupported) { status = "unsupported"; }
            }
            ImGui.sameLine(0f, spacing);
            ImGui.alignTextToFramePadding();
            ImGui.textDisabled(tr("favorite"));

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
                if (ImGui.isItemHovered()) ImGui.setTooltip("清空搜索");
            }

            // 分类选择行（左标签 + 右侧对齐 panelWidth）
            String catLabel = tr("category");
            float catLabelW = Math.max(UITheme.scaled(68f), ImGui.calcTextSize(catLabel).x + UITheme.scaled(8f));
            ImGui.alignTextToFramePadding();
            ImGui.textUnformatted(catLabel);
            ImGui.sameLine(0f, spacing);
            ImGui.setNextItemWidth(Math.max(UITheme.scaled(100f), panelWidth - catLabelW - spacing));
            if (ImGui.combo("##blockCategory", category, categoryLabels())) filter();

            // 8 列方块缩略图网格
            var atlas = MinecraftClient.getInstance().getTextureManager().getTexture(ATLAS).getGlTexture();
            int texture = atlas instanceof GlTexture gl ? gl.getGlId() : 0;
            int totalPages = Math.max(1, (filtered.size() + PAGE - 1) / PAGE);
            page = Math.clamp(page, 0, totalPages - 1);
            float gridHeight = Math.clamp(
                    ImGui.getIO().getDisplaySizeY() - UITheme.scaled(400f),
                    UITheme.scaled(110f),
                    tileSize * 5f + itemGap * 4f + ImGui.getStyle().getWindowPaddingY() * 2f
            );
            if (ImGui.beginChild("tiles", panelWidth, gridHeight, true)) {
                try {
                    for (int i = page * PAGE; i < Math.min(filtered.size(), (page + 1) * PAGE); i++) {
                        if (i % COLS != 0) ImGui.sameLine();
                        tile(filtered.get(i), texture, tileSize);
                    }
                    if (filtered.isEmpty()) ImGui.textDisabled(tr("empty"));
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
                if (ImGui.button("<##prevPage", pageBtnW, btnH) && page > 0) page--;
            } finally {
                ImGui.endDisabled();
            }
            ImGui.sameLine(0f, spacing);
            ImGui.alignTextToFramePadding();
            ImGui.textUnformatted((page + 1) + " / " + totalPages + "   (" + filtered.size() + ")");
            ImGui.sameLine(0f, spacing);
            ImGui.beginDisabled(page + 1 >= totalPages);
            try {
                if (ImGui.button(">##nextPage", pageBtnW, btnH) && page + 1 < totalPages) page++;
            } finally {
                ImGui.endDisabled();
            }

            // 已选方块列表（空态引导 + 中文名 + ID）
            ImGui.textUnformatted(tr("selected") + " " + draft.size() + " / 64");
            if (ImGui.beginChild("selected", panelWidth, UITheme.scaled(92f), true)) {
                try {
                    if (draft.isEmpty()) {
                        ImGui.textDisabled("尚未选择方块，点击上方方块格即可加入列表");
                    } else {
                        String remove = null;
                        for (var id : draft.keySet()) {
                            ImGui.pushID(id);
                            try {
                                if (fill) {
                                    var ratio = ratios.computeIfAbsent(id, k -> new ImInt(1));
                                    ImGui.setNextItemWidth(UITheme.scaled(88f));
                                    if (ImGui.inputInt("##weight", ratio)) ratio.set(Math.clamp(ratio.get(), 1, 100));
                                    if (ImGui.isItemHovered()) ImGui.setTooltip(tr("weight"));
                                    ImGui.sameLine(0f, spacing);
                                }
                                if (!draft.get(id).properties().isEmpty()) {
                                    stateEditor(id,fill);
                                    ImGui.sameLine(0f,spacing);
                                }
                                String blockName = displayNames.getOrDefault(id, id);
                                String rowLabel = blockName.equals(id)
                                        ? "×  " + id
                                        : "×  " + blockName + "  (" + id + ")";
                                if (ImGui.selectable(rowLabel)) remove = id;
                                if (ImGui.isItemHovered()) {
                                    ImGui.beginTooltip();
                                    ImGui.textUnformatted(blockName);
                                    ImGui.textDisabled(id + " " + draft.get(id).properties());
                                    ImGui.endTooltip();
                                }
                            } finally {
                                ImGui.popID();
                            }
                        }
                        if (remove != null) { draft.remove(remove); ratios.remove(remove); }
                    }
                } finally {
                    ImGui.endChild();
                }
            } else {
                ImGui.endChild();
            }

            // 已存组合控制区
            try { groupControls(fill, panelWidth); }
            catch (java.io.IOException | SecurityException error) { status = "io"; }

            if (status != null) {
                ImGui.spacing();
                InlineNotice.draw(statusLevel(status), tr(status));
            }

            // 底部 3 列等宽操作栏（主按钮「确认」高亮）
            ImGui.spacing();
            float footerBtnW = (panelWidth - spacing * 2f) / 3f;
            ImGui.beginDisabled(draft.isEmpty());
            try {
                if (ImGui.button(Icons.DELETE + " " + tr("clear") + "##clearBlocks", footerBtnW, btnH)) {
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
                confirmedClick = ImGui.button(Icons.CHECK + " " + tr("confirm") + "##confirmBlocks", footerBtnW, btnH);
            } finally {
                ImGui.popStyleColor(3);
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
