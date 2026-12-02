package com.director.ui.container;

import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import imgui.ImGui;
import imgui.ImVec2;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImInt;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ContainerTreeRendererLayoutTest {
    @Test
    void nestedRowsRestoreIndentForFollowingRows() {
        ImGui.createContext();
        try {
            ImGui.getIO().setIniFilename(null);
            ImGui.getIO().setDisplaySize(800, 600);
            ImGui.getIO().setDeltaTime(1.0f / 60.0f);
            ImGui.getIO().setMousePos(-100, -100);
            ImGui.getIO().getFonts().getTexDataAsRGBA32(new ImInt(), new ImInt());

            ContainerPanelState state = new ContainerPanelState();
            ContainerPanelController controller = new ContainerPanelController(
                    new ContainerManager(), new TimelineCommandHistory(), state);
            InlineRenamer renamer = new InlineRenamer(controller, state);
            Map<UUID, Float> rowPositions = new HashMap<>();
            ContainerTreeInteractionHandler interaction =
                    new ContainerTreeInteractionHandler(controller, state, renamer) {
                        @Override
                        void registerNodeRow(Container container, ImVec2 min, ImVec2 max) {
                            super.registerNodeRow(container, min, max);
                            rowPositions.put(container.getId(), min.x);
                        }
                    };
            ContainerTreeRenderer renderer = new ContainerTreeRenderer(controller, state, interaction, renamer);

            Container group = new Container("group", ContainerType.GROUP);
            Container subgroup = new Container("subgroup", ContainerType.GROUP);
            Container child = new Container("child");
            Container grandchild = new Container("grandchild");
            Container first = new Container("first");
            Container last = new Container("last");
            group.addChild(child);
            group.addChild(subgroup);
            subgroup.addChild(grandchild);
            group.addChild(new Container("another child"));
            List<Container> roots = List.of(first, group, last);

            ImGui.newFrame();
            try {
                ImGui.setNextWindowPos(0, 0);
                ImGui.setNextWindowSize(600, 500);
                ImGui.begin("tree layout test", ImGuiWindowFlags.NoSavedSettings);
                try {
                    float startX = ImGui.getCursorPosX();
                    float startScreenX = ImGui.getCursorScreenPosX();
                    interaction.beginFrame(Set.of());
                    renderer.renderTree(roots, "", Set.of());
                    assertEquals(startX, ImGui.getCursorPosX(), 0.01f);
                    float rootX = rowPositions.get(first.getId());
                    assertEquals(startScreenX, rootX, 0.01f);
                    assertEquals(rootX, rowPositions.get(group.getId()), 0.01f);
                    assertEquals(rootX, rowPositions.get(last.getId()), 0.01f);
                    assertEquals(rootX + 12.0f, rowPositions.get(child.getId()), 0.01f);
                    assertEquals(rootX + 24.0f, rowPositions.get(grandchild.getId()), 0.01f);
                } finally {
                    ImGui.end();
                }
            } finally {
                ImGui.endFrame();
            }
        } finally {
            ImGui.destroyContext();
        }
    }
}
