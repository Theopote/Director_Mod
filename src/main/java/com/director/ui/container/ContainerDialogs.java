package com.director.ui.container;

import com.director.core.container.commands.DeleteWorldBlocksCommand;
import imgui.type.ImBoolean;
import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.theme.Icons;
import imgui.ImGui;
import imgui.ImVec2;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiWindowFlags;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


/**
 * 管理容器面板内的所有弹窗。
 */
public class ContainerDialogs {

    private static final Logger LOGGER = LoggerFactory.getLogger(ContainerDialogs.class);

    private final ContainerPanelController controller;
    private final ContainerPanelState state;

    public ContainerDialogs(ContainerPanelController controller, ContainerPanelState state) {
        this.controller = controller;
        this.state = state;
    }

    private static String tr(String key) {
        return DirectorI18n.translate(key);
    }

    private static String tr(String key, Object... args) {
        return DirectorI18n.translate(key, args);
    }

    private DeleteWorldBlocksCommand erase;
    private String eraseError;
    private final ImBoolean acknowledged = new ImBoolean();
    private final ImBoolean largeConfirmed = new ImBoolean();
    private ContainerPanelController.SnowCleanupSummary snowCleanupSummary;

    private void renderCleanSnowDialog() {
        String title = tr("gui.director.container.clean_snow.action") + "###ConfirmCleanSnow";
        if (state.isCleanSnowRequested()) {
            state.setCleanSnowRequested(false);
            snowCleanupSummary = controller.auditSelectedContainersSnow();
            ImGui.openPopup(title);
        }
        ImVec2 center = ImGui.getMainViewport().getCenter();
        ImGui.setNextWindowPos(center.x, center.y, ImGuiCond.Appearing, 0.5f, 0.5f);
        if (!ImGui.beginPopupModal(title, ImGuiWindowFlags.AlwaysAutoResize)) return;
        try {
            if (snowCleanupSummary == null || snowCleanupSummary.cleanableCount() <= 0) {
                ImGui.textUnformatted(tr("gui.director.container.clean_snow.none"));
            } else {
                ImGui.textUnformatted(tr("gui.director.container.clean_snow.stats",
                        snowCleanupSummary.containerCount(),
                        snowCleanupSummary.cleanableCount(),
                        snowCleanupSummary.singleLayerCount(),
                        snowCleanupSummary.multiLayerCount()));
                ImGui.separator();
                ImGui.textWrapped(tr("gui.director.container.clean_snow.warning"));
            }
            ImGui.separator();
            if (ImGui.button(tr(DirectorLang.Common.CANCEL), com.director.ui.theme.UITheme.scaled(120f), 0)) {
                snowCleanupSummary = null;
                ImGui.closeCurrentPopup();
            }
            if (snowCleanupSummary != null && snowCleanupSummary.cleanableCount() > 0) {
                ImGui.sameLine();
                if (ImGui.button(tr("gui.director.container.clean_snow.confirm"), com.director.ui.theme.UITheme.scaled(180f), 0)) {
                    controller.cleanSelectedContainersSnow();
                    snowCleanupSummary = null;
                    ImGui.closeCurrentPopup();
                }
            }
        } finally {
            ImGui.endPopup();
        }
    }

    private void renderEraseDialog() {
        String title = tr("gui.director.container.erase.action") + "###EraseWorldBlocks";
        if (state.isEraseRequested()) {
            state.setEraseRequested(false);
            erase = null;
            eraseError = null;
            acknowledged.set(false);
            largeConfirmed.set(false);
            try { erase = controller.prepareErase(); }
            catch (RuntimeException error) {
                eraseError = DeleteWorldBlocksCommand.errorKey(error);
                LOGGER.warn("World deletion preflight rejected", error);
            }
            ImGui.openPopup(title);
        }
        ImVec2 center = ImGui.getMainViewport().getCenter();
        ImGui.setNextWindowPos(center.x, center.y, ImGuiCond.Appearing, .5f, .5f);
        if (!ImGui.beginPopupModal(title, ImGuiWindowFlags.AlwaysAutoResize)) return;
        try {
            if (erase == null) {
                ImGui.textUnformatted(tr(eraseError));
            } else {
                ImGui.textUnformatted(tr("gui.director.container.erase.scope", erase.name(), erase.dimension()));
                ImGui.textUnformatted(tr("gui.director.container.erase.stats", erase.containers(), erase.count(), erase.entities()));
                ImGui.separator();
                ImGui.textColored(1f, .4f, .3f, 1f, tr("gui.director.container.erase.warning"));
                ImGui.checkbox(tr("gui.director.container.erase.accept"), acknowledged);
                if (erase.count() >= 1024) ImGui.checkbox(tr("gui.director.container.erase.large"), largeConfirmed);
            }
            if (ImGui.button(tr(DirectorLang.Common.CANCEL), com.director.ui.theme.UITheme.scaled(140f), 0)) {
                erase = null;
                ImGui.closeCurrentPopup();
            }
            ImGui.setItemDefaultFocus();
            if (erase != null) {
                ImGui.sameLine();
                boolean enabled = acknowledged.get() && (erase.count() < 1024 || largeConfirmed.get());
                if (!enabled) ImGui.beginDisabled();
                ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, .75f, .12f, .1f, 1f);
                try {
                    if (ImGui.button(tr("gui.director.container.erase.confirm"), com.director.ui.theme.UITheme.scaled(190f), 0) && enabled) {
                        controller.erase(erase);
                        erase = null;
                        ImGui.closeCurrentPopup();
                    }
                } finally {
                    ImGui.popStyleColor();
                    if (!enabled) ImGui.endDisabled();
                }
            }
        } finally { ImGui.endPopup(); }
    }

    public void render() {
        renderEraseDialog();
        renderCleanSnowDialog();
        if (state.isPendingDeletionRequested() && !ImGui.isPopupOpen(tr(DirectorLang.ContainerPanel.ContextMenu.RELEASE_CONTAINER) + "###ConfirmDeletion")) {
            LOGGER.debug("[ContainerDialogs] pending deletion detected, opening ConfirmDeletion");
            ImGui.openPopup(tr(DirectorLang.ContainerPanel.ContextMenu.RELEASE_CONTAINER) + "###ConfirmDeletion");
        }
        renderDeletionConfirmDialog();
        renderClearAllConfirmDialog();
    }

    private void renderConfirmDialog(Runnable onConfirm) {
        ImVec2 center = ImGui.getMainViewport().getCenter();
        ImGui.setNextWindowPos(center.x, center.y, ImGuiCond.Appearing, 0.5f, 0.5f);
        if (ImGui.beginPopupModal("ConfirmClearAll", ImGuiWindowFlags.AlwaysAutoResize)) {
            ImGui.text(Icons.WARNING + " " + tr(DirectorLang.ContainerPanel.Dialog.CLEAR_ALL_CONFIRM));
            ImGui.separator();
            if (ImGui.button(tr(DirectorLang.Common.OK), com.director.ui.theme.UITheme.scaled(120f), 0)) {
                if (onConfirm != null) {
                    onConfirm.run();
                }
                ImGui.closeCurrentPopup();
            }
            ImGui.sameLine();
            if (ImGui.button(tr(DirectorLang.Common.CANCEL), com.director.ui.theme.UITheme.scaled(120f), 0)) {
                ImGui.closeCurrentPopup();
            }
            ImGui.endPopup();
        }
    }

    private void renderDeletionConfirmDialog() {
        ImVec2 center = ImGui.getMainViewport().getCenter();
        ImGui.setNextWindowPos(center.x, center.y, ImGuiCond.Appearing, 0.5f, 0.5f);
        if (ImGui.beginPopupModal(tr(DirectorLang.ContainerPanel.ContextMenu.RELEASE_CONTAINER) + "###ConfirmDeletion", ImGuiWindowFlags.AlwaysAutoResize)) {
            ImGui.text(Icons.WARNING + " " + tr(DirectorLang.ContainerPanel.Dialog.DELETE_CONFIRM));
            ImGui.separator();
            if (ImGui.button(tr(DirectorLang.ContainerPanel.Dialog.CONFIRM_DELETE), com.director.ui.theme.UITheme.scaled(120f), 0)) {
                LOGGER.info("[ContainerDialogs] delete confirmed");
                controller.deleteSelectedContainers();
                state.setPendingDeletionRequested(false);
                ImGui.closeCurrentPopup();
            }
            ImGui.sameLine();
            if (ImGui.button(tr(DirectorLang.Common.CANCEL), com.director.ui.theme.UITheme.scaled(120f), 0)) {
                LOGGER.info("[ContainerDialogs] delete cancelled");
                state.setPendingDeletionRequested(false);
                ImGui.closeCurrentPopup();
            }
            ImGui.endPopup();
        }
    }

    private void renderClearAllConfirmDialog() {
        renderConfirmDialog(
                controller::clearAllContainers
        );
    }
}
