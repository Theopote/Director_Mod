package com.director.ui.actor.path;

import com.director.ui.feedback.InlineNotice;
import com.director.ui.theme.UITheme;
import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.theme.Icons;
import imgui.ImGui;
import imgui.ImVec2;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiInputTextFlags;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImString;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;

/**
 * 演员路径库面板：列出、重命名、锁定、可见性、删除已保存路径。
 */
public final class ActorPathLibraryPanel {

    private static final Logger LOGGER = LoggerFactory.getLogger(ActorPathLibraryPanel.class);
    private static final int NAME_BUFFER = 128;
    private static final String DELETE_POPUP_ID = "ConfirmActorPathDelete##ActorPathLibrary";

    private static float controlButtonSize() {
        return UITheme.Spacing.BUTTON_HEIGHT;
    }

    private final ImString renameBuffer = new ImString("", NAME_BUFFER);
    private UUID renamingPathId = null;
    private UUID selectedPathId = null;
    private UUID pendingDeletePathId = null;
    private boolean deleteConfirmPopupOpen = false;
    private String lastError = "";
    private com.director.timeline.model.TimelineModel viewModel;
    private com.director.actor.path.ActorPathLibrary viewLibrary;

    private static ActorPathLibraryPanel selectionOwner;

    public static UUID selectedPathFor(com.director.timeline.model.TimelineModel model) {
        return selectionOwner != null && selectionOwner.viewModel == model
                && selectionOwner.viewLibrary == ActorPathLibraryManager.getInstance()
                ? selectionOwner.selectedPathId : null;
    }

    /** 当路径工具退出某条库路径的编辑态（保存完成 / 新建路径 / Esc）时同步取消面板选中高亮。 */
    static void clearSelectedPathIfMatches(UUID pathId) {
        if (selectionOwner != null && pathId != null && pathId.equals(selectionOwner.selectedPathId)) {
            selectionOwner.selectedPathId = null;
        }
    }

    /** 切换或新建工程时彻底清理路径库面板的选中、重命名与删除弹窗状态。 */
    public static void clearSelectionState() {
        if (selectionOwner != null) {
            selectionOwner.selectedPathId = null;
            selectionOwner.renamingPathId = null;
            selectionOwner.pendingDeletePathId = null;
            selectionOwner.deleteConfirmPopupOpen = false;
            selectionOwner.lastError = "";
        }
    }

    public void render() {
        selectionOwner = this;
        var model = com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
        var library = ActorPathLibraryManager.getInstance();
        if (viewModel != model || viewLibrary != library) {
            viewModel = model; viewLibrary = library;
            renamingPathId = null; selectedPathId = null; pendingDeletePathId = null;
            deleteConfirmPopupOpen = false; lastError = "";
        }
        // 在独立“路径”标签页中直接展开，避免点进 Tab 后还要二次展开
        String readOnlyReason = editReason(null);
        if (!readOnlyReason.isEmpty()) {
            InlineNotice.draw(InlineNotice.Level.WARNING, readOnlyReason);
        }
        if (selectedPathId != null && library.get(selectedPathId) == null) selectedPathId = null;
        if (renamingPathId != null && (library.get(renamingPathId) == null || !editReason(library.get(renamingPathId)).isEmpty()))
            renamingPathId = null;

        ImGui.beginDisabled(!readOnlyReason.isEmpty());
        if (ImGui.smallButton(Icons.ADD + " " + ActorPropertyAdapterI18n.tr("gui.director.actor.path.new_path")
                + "##actorPathNew")) {
            startNewPathFromPanel();
        }
        ImGui.endDisabled();
        if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
            ImGui.setTooltip(readOnlyReason.isEmpty()
                    ? ActorPropertyAdapterI18n.tr("gui.director.actor.path.new_path_tip")
                    : readOnlyReason);
        }
        ImGui.sameLine();
        ImGui.beginDisabled(!readOnlyReason.isEmpty());
        if (ImGui.smallButton("导入 JSON##actorPathImport")) {
            importPathFromClipboard();
        }
        ImGui.endDisabled();
        if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
            ImGui.setTooltip(readOnlyReason.isEmpty() ? "从剪贴板导入路径 JSON 为新的路径库条目" : readOnlyReason);
        }
        if (selectedPathId != null) {
            ActorPathDefinition sel = library.get(selectedPathId);
            if (sel != null) {
                ImGui.sameLine();
                if (ImGui.smallButton("导出 JSON##actorPathExport")) {
                    exportPathToClipboard(sel);
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("将选中路径的 JSON 复制到剪贴板");
                }
                ImGui.sameLine();
                ImGui.beginDisabled(!readOnlyReason.isEmpty());
                if (ImGui.smallButton("复制路径##actorPathDup")) {
                    duplicatePath(sel);
                }
                ImGui.endDisabled();
                if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                    ImGui.setTooltip(readOnlyReason.isEmpty() ? "复制当前选中路径" : readOnlyReason);
                }
                ImGui.sameLine();
                ImGui.beginDisabled(!readOnlyReason.isEmpty() || sel.getWaypoints().size() < 2);
                if (ImGui.smallButton(ActorPropertyAdapterI18n.tr("gui.director.actor.path.project_ground")
                        + "##actorPathProject")) {
                    projectSelectedToGround(sel);
                }
                ImGui.endDisabled();
                if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                    ImGui.setTooltip(readOnlyReason.isEmpty()
                            ? ActorPropertyAdapterI18n.tr("gui.director.actor.path.project_ground_tip")
                            : readOnlyReason);
                }
            }
        }
        ImGui.sameLine();
        ImGui.textDisabled("(?)");
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.PathLibrary.HINT));
        }
        ImGui.separator();

        var paths = ActorPathLibraryManager.getAllPaths();
        if (paths.isEmpty()) {
            ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.PathLibrary.EMPTY));
        } else {
            for (ActorPathDefinition path : paths) {
                boolean selected = path.getId().equals(selectedPathId);
                ImGui.pushID(path.getId().toString());

                if (renamingPathId != null && renamingPathId.equals(path.getId())) {
                    renderRenameRow(path);
                } else {
                    renderPathRow(path, selected);
                }

                ImGui.popID();
            }
        }
        if (!lastError.isEmpty()) {
            InlineNotice.draw(InlineNotice.Level.ERROR, lastError);
        }

        renderDeleteConfirmPopup();
    }

    public UUID getSelectedPathId() {
        return selectedPathId;
    }

    private void renderPathRow(ActorPathDefinition path, boolean selected) {
        String label = ActorPropertyAdapterI18n.tr(
                DirectorLang.Properties.AdapterActor.PathLibrary.WAYPOINT_COUNT_FMT,
                path.getName(),
                path.getWaypoints().size()
        );
        if (path.isLocked()) {
            label = Icons.LOCK + " " + label;
        }

        float spacing = ImGui.getStyle().getItemSpacingX();
        float btnSize = controlButtonSize();
        float controlsWidth = btnSize * 5 + spacing * 4;
        float available = ImGui.getContentRegionAvailX();
        boolean wrapped = available < controlsWidth + UITheme.scaled(100f);
        float nameWidth = wrapped ? Math.max(1, available) : Math.max(1, available - controlsWidth - spacing);
        if (ImGui.selectable(label, selected, 0, nameWidth, 0)) {
            if (selected) {
                // 再次点击已选中的路径 -> 取消选中并回到空白草稿态，方便直接绘制新路径
                selectedPathId = null;
                lastError = "";
                var controller = ActorPathController.getInstance();
                if (controller.isActive() && path.getId().equals(controller.getEditingLibraryPathId())) {
                    controller.startNewPath();
                }
            } else {
                selectedPathId = path.getId();
                String reason = editReason(path);
                lastError = reason.isEmpty() ? openLibraryPath(path.getId()) : reason;
            }
        }
        if (ImGui.isItemHovered()) {
            String reason = editReason(path);
            int refs = viewModel != null ? com.director.actor.query.ActorPathReferences.referenceCount(viewModel, path.getId()) : 0;
            String refSuffix = refs > 0
                    ? "\n" + ActorPropertyAdapterI18n.tr("gui.director.actor.path.refs_fmt", refs)
                    : "";
            ImGui.setTooltip(label + refSuffix + (reason.isEmpty() ? "" : "\n" + reason));
        }
        if (!wrapped) ImGui.sameLine();
        boolean canFocus = path.getWaypoints() != null && !path.getWaypoints().isEmpty()
                && (viewModel == null || !viewModel.isPlaying());
        ImGui.beginDisabled(!canFocus);
        if (iconButton(Icons.TARGET, "##locate")) {
            focusPathInWorld(path);
        }
        disabledTooltip(ActorPropertyAdapterI18n.tr("gui.director.actor.path.locate_tip"),
                canFocus ? "" : ActorPropertyAdapterI18n.tr("gui.director.actor.path.pause"));
        ImGui.endDisabled();
        ImGui.sameLine();
        ImGui.beginDisabled(!editReason(null).isEmpty());
        if (iconButton(path.isLocked() ? Icons.LOCK : Icons.UNLOCK, "##lock")) {
            boolean becomingLocked = !path.isLocked();
            boolean changed = edit(model -> ActorPathEditing.setLocked(model, viewLibrary, path, becomingLocked, ActorPathController.librarySaver()));
            if (changed && becomingLocked && path.getId().equals(ActorPathController.getInstance().getEditingLibraryPathId())) {
                ActorPathController.getInstance().onPathRemovedFromLibrary(path.getId());
            }
        }
        disabledTooltip(ActorPropertyAdapterI18n.tr(
                path.isLocked()
                        ? DirectorLang.Properties.AdapterActor.PathLibrary.UNLOCK
                        : DirectorLang.Properties.AdapterActor.PathLibrary.LOCK
        ), editReason(null));

        ImGui.sameLine();
        if (iconButton(path.isVisible() ? Icons.VISIBLE : Icons.INVISIBLE, "##visible")) {
            edit(model -> ActorPathEditing.setVisible(model, viewLibrary, path, !path.isVisible(), ActorPathController.librarySaver()));
        }
        disabledTooltip(ActorPropertyAdapterI18n.tr(
                path.isVisible()
                        ? DirectorLang.Properties.AdapterActor.PathLibrary.HIDE
                        : DirectorLang.Properties.AdapterActor.PathLibrary.SHOW
        ), editReason(null));

        ImGui.endDisabled();
        if (!wrapped || available >= controlsWidth)
            ImGui.sameLine();
        String rowEditReason = editReason(path);
        String rowDeleteReason = deleteReason(path);
        ImGui.beginDisabled(!rowEditReason.isEmpty());
        if (iconButton(Icons.EDIT, "##rename")) {
            renamingPathId = path.getId();
            renameBuffer.set(path.getName());
        }
        disabledTooltip(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.PathLibrary.RENAME),
                rowEditReason);
        ImGui.endDisabled();
        ImGui.sameLine();
        ImGui.beginDisabled(!rowDeleteReason.isEmpty());
        if (iconButton(Icons.DELETE, "##delete")) openDeleteConfirmPopup(path.getId());
        disabledTooltip(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.PathLibrary.DELETE),
                rowDeleteReason);
        ImGui.endDisabled();
    }

    private String editReason(ActorPathDefinition path) {
        return ActorPathEditAvailability.editReason(viewModel, path);
    }

    private String deleteReason(ActorPathDefinition path) {
        return ActorPathEditAvailability.deleteReason(viewModel, path);
    }

    private void startNewPathFromPanel() {
        var client = net.minecraft.client.MinecraftClient.getInstance();
        if (client == null || client.world == null) {
            lastError = ActorPropertyAdapterI18n.tr("gui.director.actor.path.tool_inactive");
            return;
        }
        var tools = com.director.ui.tools.ToolRegistry.get();
        tools.initializeIfNeeded();
        var controller = ActorPathController.getInstance();
        if (!tools.activate(com.director.ui.tools.ToolRegistry.ACTOR_PATH_TOOL_ID) || !controller.isActive()) {
            lastError = ActorPropertyAdapterI18n.tr("gui.director.actor.path.tool_inactive");
            return;
        }
        controller.startNewPath();
        selectedPathId = null;
        lastError = "";
    }

    private void focusPathInWorld(ActorPathDefinition path) {
        if (path == null) return;
        var res = com.director.client.focus.WorldFocusService.getInstance().focusPath(viewModel, path);
        if (!res.isAccepted() && res.message() != null && !res.message().isBlank()) {
            lastError = res.message();
        } else {
            lastError = "";
        }
    }

    private String openLibraryPath(UUID pathId) {
        var client = net.minecraft.client.MinecraftClient.getInstance();
        if (client == null || client.world == null)
            return ActorPropertyAdapterI18n.tr("gui.director.actor.path.tool_inactive");
        var tools = com.director.ui.tools.ToolRegistry.get();
        tools.initializeIfNeeded();
        var controller = ActorPathController.getInstance();
        if (!tools.activate(com.director.ui.tools.ToolRegistry.ACTOR_PATH_TOOL_ID) || !controller.isActive())
            return ActorPropertyAdapterI18n.tr("gui.director.actor.path.tool_inactive");
        controller.loadPathForEditing(pathId);
        if (!pathId.equals(controller.getEditingLibraryPathId())) {
            String reason = controller.getLastError();
            return reason == null || reason.isEmpty()
                    ? ActorPropertyAdapterI18n.tr("gui.director.actor.path_movement.missing") : reason;
        }
        return "";
    }

    private void disabledTooltip(String action, String reason) {
        if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
            ImGui.setTooltip(reason == null || reason.isEmpty() ? action : reason);
        }
    }

    private boolean iconButton(String icon, String id) {
        float size = controlButtonSize();
        return ImGui.button(icon + id, size, size);
    }

    private void renderRenameRow(ActorPathDefinition path) {
        ImGui.setNextItemWidth(Math.max(1, ImGui.getContentRegionAvailX()));
        if (ImGui.inputText("##renameInput", renameBuffer, ImGuiInputTextFlags.EnterReturnsTrue)) {
            commitRename(path.getId());
        }
        if (ImGui.button(Icons.CHECK + "##ok")) {
            commitRename(path.getId());
        }
        ImGui.sameLine();
        if (ImGui.button(Icons.CLOSE + "##cancel")) {
            renamingPathId = null;
        }
    }

    private void openDeleteConfirmPopup(UUID pathId) {
        pendingDeletePathId = pathId;
        deleteConfirmPopupOpen = true;
    }

    private void renderDeleteConfirmPopup() {
        if (!deleteConfirmPopupOpen || pendingDeletePathId == null) {
            return;
        }

        if (!ImGui.isPopupOpen(DELETE_POPUP_ID)) {
            ImGui.openPopup(DELETE_POPUP_ID);
        }

        ImVec2 center = ImGui.getMainViewport().getCenter();
        ImGui.setNextWindowPos(center.x, center.y, ImGuiCond.Appearing, 0.5f, 0.5f);
        ImGui.setNextWindowSizeConstraints(UITheme.scaled(360f), 0f, UITheme.scaled(560f), Float.MAX_VALUE);
        if (ImGui.beginPopupModal(DELETE_POPUP_ID, ImGuiWindowFlags.AlwaysAutoResize)) {
            ActorPathDefinition path = ActorPathLibraryManager.getPath(pendingDeletePathId);
            String pathName = path != null ? path.getName() : pendingDeletePathId.toString();

            ImGui.text(Icons.WARNING + " "
                    + ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.PathLibrary.DELETE_CONFIRM));
            ImGui.text(ActorPropertyAdapterI18n.tr(
                    DirectorLang.Properties.AdapterActor.PathLibrary.DELETE_NAME_FMT, pathName));
            InlineNotice.draw(InlineNotice.Level.ERROR,
                    ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.PathLibrary.DELETE_WARNING));
            ImGui.separator();

            String reason = path == null ? "路径已删除" : deleteReason(path);
            if (!reason.isEmpty()) ImGui.textWrapped(reason);
            ImGui.beginDisabled(!reason.isEmpty());
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.DELETE), 100, 0)) {
                confirmDelete();
                ImGui.closeCurrentPopup();
            }
            ImGui.endDisabled();
            ImGui.sameLine();
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.CANCEL), 100, 0)) {
                cancelDelete();
                ImGui.closeCurrentPopup();
            }
            ImGui.endPopup();
        }
    }

    private void confirmDelete() {
        if (pendingDeletePathId == null) {
            return;
        }
        UUID pathId = pendingDeletePathId;
        if (edit(model -> ActorPathEditing.remove(model, viewLibrary, viewLibrary.get(pathId), ActorPathController.librarySaver()))) {
            if (pathId.equals(selectedPathId)) {
                selectedPathId = null;
            }
            if (pathId.equals(renamingPathId)) {
                renamingPathId = null;
            }
            ActorPathController.getInstance().onPathRemovedFromLibrary(pathId);
        }
        deleteConfirmPopupOpen = false;
        pendingDeletePathId = null;
    }

    private void cancelDelete() {
        deleteConfirmPopupOpen = false;
        pendingDeletePathId = null;
    }

    private void commitRename(UUID pathId) {
        String newName = renameBuffer.get().trim();
        if (newName.isEmpty()) {
            lastError = "路径名称不能为空";
            return;
        }
        if (!ActorPathLibraryManager.getInstance().isNameAvailable(newName, pathId)) {
            lastError = "路径名称已存在，请使用其他名称";
            LOGGER.warn("[ActorPathLibraryPanel] 路径名称已存在: {}", newName);
            return;
        }
        if (edit(model -> ActorPathEditing.rename(model, viewLibrary, viewLibrary.get(pathId), newName, ActorPathController.librarySaver()))) {
            renamingPathId = null;
        }
    }
    private void projectSelectedToGround(ActorPathDefinition source) {
        if (source == null || viewLibrary == null) return;
        var client = net.minecraft.client.MinecraftClient.getInstance();
        if (client == null || client.world == null) {
            lastError = ActorPropertyAdapterI18n.tr("gui.director.actor.path.tool_inactive");
            return;
        }
        String[] truncated = {""};
        if (edit(model -> {
            var result = ActorPathEditing.projectToGround(model, viewLibrary, source,
                    ActorPathController.requireClientTerrain(), ActorPathController.librarySaver());
            selectedPathId = result.path().getId();
            if (result.truncated()) {
                truncated[0] = ActorPropertyAdapterI18n.tr("gui.director.actor.path.ground_truncated")
                        + (result.warning().isEmpty() ? "" : " " + result.warning());
            }
        })) {
            lastError = truncated[0];
        }
    }

    private void duplicatePath(ActorPathDefinition source) {
        if (source == null || viewLibrary == null) return;
        String baseName = source.getName() + " Copy";
        String candidate = baseName;
        int suffix = 2;
        while (!viewLibrary.isNameAvailable(candidate, null)) {
            candidate = baseName + " " + suffix++;
        }
        String name = candidate;
        UUID[] createdId = {null};
        if (edit(model -> {
            var copy = ActorPathEditing.duplicate(model, viewLibrary, source, name, ActorPathController.librarySaver());
            selectedPathId = copy.getId();
            createdId[0] = copy.getId();
        })) {
            lastError = "";
            // 复制后自动加载并整体选中新副本，弹出整条路径平移 Gizmo 方便立即移开重叠路径
            if (createdId[0] != null) {
                String openErr = openLibraryPath(createdId[0]);
                if (openErr.isEmpty()) {
                    ActorPathController.getInstance().selectWholePath();
                }
            }
        }
    }

    private void exportPathToClipboard(ActorPathDefinition path) {
        if (path == null) return;
        var root = new com.google.gson.JsonObject();
        root.addProperty("name", path.getName());
        root.addProperty("interpolation", path.getInterpolationMode().name());
        if (path.isClosed()) {
            root.addProperty("closed", true);
        }
        var pts = new com.google.gson.JsonArray();
        for (var p : path.getWaypoints()) {
            var arr = new com.google.gson.JsonArray();
            arr.add(p.x); arr.add(p.y); arr.add(p.z);
            pts.add(arr);
        }
        root.add("waypoints", pts);
        ImGui.setClipboardText(new com.google.gson.Gson().toJson(root));
        lastError = "";
    }

    private void importPathFromClipboard() {
        if (viewLibrary == null) return;
        try {
            String raw = ImGui.getClipboardText();
            if (raw == null || raw.isBlank()) { lastError = "Clipboard is empty"; return; }
            var root = com.google.gson.JsonParser.parseString(raw).getAsJsonObject();
            String baseName = root.has("name") ? root.get("name").getAsString() : "Imported Path";
            String candidate = baseName;
            int suffix = 2;
            while (!viewLibrary.isNameAvailable(candidate, null)) {
                candidate = baseName + " " + suffix++;
            }
            var pts = new java.util.ArrayList<org.joml.Vector3f>();
            for (var el : root.getAsJsonArray("waypoints")) {
                var arr = el.getAsJsonArray();
                pts.add(new org.joml.Vector3f(arr.get(0).getAsFloat(), arr.get(1).getAsFloat(), arr.get(2).getAsFloat()));
            }
            if (pts.size() < 2) { lastError = "Imported path needs at least 2 waypoints"; return; }
            var mode = com.director.timeline.model.entity.ActorRouteClip.InterpolationMode.LINEAR;
            if (root.has("interpolation")) {
                try {
                    mode = com.director.timeline.model.entity.ActorRouteClip.InterpolationMode.valueOf(
                            root.get("interpolation").getAsString());
                } catch (IllegalArgumentException ignored) {}
            }
            var importMode = mode;
            boolean importClosed = root.has("closed") && root.get("closed").getAsBoolean();
            String importName = candidate;
            if (edit(model -> {
                var created = ActorPathEditing.saveNew(model, viewLibrary, importName, pts, importMode, importClosed,
                        ActorPathController.librarySaver());
                selectedPathId = created.getId();
            })) {
                lastError = "";
            }
        } catch (Exception ex) {
            lastError = "Invalid path JSON: " + ex.getMessage();
        }
    }

    private boolean edit(java.util.function.Consumer<com.director.timeline.model.TimelineModel> action) {
        try {
            if (viewModel == null || viewModel != com.director.core.DirectorServices.get().containerTimeline().getTimelineModel()
                    || viewLibrary != ActorPathLibraryManager.getInstance()) return false;
            action.accept(viewModel); lastError = ""; return true;
        } catch (IllegalArgumentException | IllegalStateException failure) {
            lastError = failure.getMessage(); LOGGER.warn("[ActorPathLibraryPanel] {}", lastError); return false;
        }
    }
}
