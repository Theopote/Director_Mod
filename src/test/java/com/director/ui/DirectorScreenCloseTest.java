package com.director.ui;

import com.director.ui.imgui.ImGuiStateChecker;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DirectorScreenCloseTest {
    @Test
    void removalDuringFrameDefersCleanupUntilRenderingFinishes() throws Exception {
        DirectorScreen screen = new DirectorScreen();
        Field frame = field("frameInProgress");
        frame.setBoolean(screen, true);

        screen.removed();

        assertTrue(field("deferredRemovalCleanup").getBoolean(screen));
        assertFalse(field("closeCleanupDone").getBoolean(screen));
    }

    @Test
    void closeDuringFrameDoesNotDependOnDiagnosticStack() throws Exception {
        DirectorScreen screen = new DirectorScreen();
        field("frameInProgress").setBoolean(screen, true);
        assertTrue(ImGuiStateChecker.getStackDepth() == 0);

        screen.close();

        assertTrue(field("deferredCloseRequested").getBoolean(screen));
        assertFalse(field("closeCleanupDone").getBoolean(screen));
    }

    private static Field field(String name) throws ReflectiveOperationException {
        Field field = DirectorScreen.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
