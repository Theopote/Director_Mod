package com.director.ui.tools.impl;

import com.director.i18n.ToolI18n;
import com.director.ui.theme.Icons;
import com.director.ui.tools.EditorTool;
import com.director.ui.tools.SceneObjectPickController;
import com.director.ui.tools.ToolGroup;
import com.director.ui.tools.ToolLifecycle;
import com.director.ui.tools.ToolRegistry;
import net.minecraft.client.MinecraftClient;

/**
 * Universal world-space pointer tool for selecting Director scene objects
 * (lights, line-light anchors, actor paths, and actors) without selecting Minecraft terrain blocks.
 */
public final class SceneObjectSelectTool implements EditorTool, ToolLifecycle {

    public static final String ID = ToolRegistry.SCENE_SELECT_TOOL_ID;

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String getDisplayName() {
        return ToolI18n.name(ID);
    }

    @Override
    public String icon() {
        return Icons.CURSOR;
    }

    @Override
    public String getDescription() {
        return ToolI18n.description(ID);
    }

    @Override
    public ToolGroup getGroup() {
        return ToolGroup.WORLD;
    }

    @Override
    public boolean isEnabled() {
        MinecraftClient client = MinecraftClient.getInstance();
        return client != null && client.world != null;
    }

    @Override
    public boolean isActive() {
        return ID.equals(ToolRegistry.get().getActiveNonSelectionToolId());
    }

    @Override
    public void onActivate() {
        com.director.ui.actor.pose.ActorAnimationEditingLifecycle.cancelTransientWork();
        SceneObjectPickController.getInstance().resetInputState();
    }

    @Override
    public void onDeactivate() {
        SceneObjectPickController.getInstance().resetInputState();
    }
}
