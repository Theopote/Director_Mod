package com.director.ui.commands.impl;

import com.director.ui.commands.HelpCommands;
import com.director.ui.dialogs.DialogManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.Desktop;
import java.net.URI;

public final class HelpCommandsImpl implements HelpCommands {

    private static final Logger LOGGER = LoggerFactory.getLogger(HelpCommandsImpl.class);

    private final DialogManager dialogManager;

    public HelpCommandsImpl(DialogManager dialogManager) {
        this.dialogManager = dialogManager;
    }

    @Override
    public void showShortcutHelp() {
        dialogManager.showShortcutsDialog();
    }

    @Override
    public void openUserManual() {
        LOGGER.info("[Help] Open user manual");
        try {
            Desktop.getDesktop().browse(new URI("https://github.com/Theopote/Director_Mod#readme"));
        } catch (Exception e) {
            LOGGER.error("[Help] 打开用户手册失败: {}", e.getMessage(), e);
            showLinkFailure("https://github.com/Theopote/Director_Mod#readme");
        }
    }

    @Override
    public void openVideoTutorial() {
        LOGGER.info("[Help] Open video tutorial");
        try {
            Desktop.getDesktop().browse(new URI("https://www.youtube.com/@theopote"));
        } catch (Exception e) {
            LOGGER.error("[Help] 打开视频教程失败: {}", e.getMessage(), e);
            showLinkFailure("https://www.youtube.com/@theopote");
        }
    }

    @Override
    public void reportBug() {
        try { Desktop.getDesktop().browse(new URI("https://github.com/Theopote/Director_Mod/issues")); }
        catch (Exception failure) { LOGGER.error("Could not open issue tracker", failure); showLinkFailure("https://github.com/Theopote/Director_Mod/issues"); }
    }

    private static void showLinkFailure(String url) {
        var client = net.minecraft.client.MinecraftClient.getInstance();
        if (client != null && client.player != null) client.player.sendMessage(
                net.minecraft.text.Text.translatable("gui.director.help.link_failed", url), false);
    }

    @Override
    public void showAboutDialog() {
        dialogManager.showAboutDialog();
    }

    @Override
    public void togglePerformanceDiagnostics() {
        dialogManager.togglePerformanceDiagnostics();
    }

    @Override
    public boolean isPerformanceDiagnosticsOpen() {
        return dialogManager.isPerformanceDiagnosticsOpen();
    }
}
