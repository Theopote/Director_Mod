package com.director.ui.container;

import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ContainerStructureClipboardTest {
    @Test void onlyGroupsCanBeCopiedAndTheirChildrenNeverClaimOriginalBlocks() {
        var manager = new ContainerManager();
        var history = new TimelineCommandHistory();
        var service = new ContainerCommandService(manager, history);
        try {
            var group = new Container("A", ContainerType.GROUP);
            var child = new Container("B");
            child.addBlocks(List.of(BlockPos.ORIGIN));
            group.addChild(child);
            manager.addContainer(group);
            service.copyContainerToClipboard(child.getId());
            assertTrue(service.isClipboardEmpty());
            service.copyContainerToClipboard(group.getId());
            service.pasteClipboard(null, -1);
            var copy = manager.getSelectedContainer();
            assertNotNull(copy);
            assertNotEquals(group.getId(), copy.getId());
            assertEquals(0, copy.getTotalBlockCount());
            assertEquals("B", copy.getChildren().getFirst().getName());
            assertNotEquals(child.getId(), copy.getChildren().getFirst().getId());
            assertTrue(child.containsBlock(BlockPos.ORIGIN));
            assertTrue(history.undo());
            assertTrue(manager.isRegistered(child));
        } finally {
            ContainerCommandBridge.bindHistory(null);
        }
    }
}
