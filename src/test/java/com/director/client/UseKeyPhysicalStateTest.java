package com.director.client;

import net.minecraft.client.util.InputUtil;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import static org.junit.jupiter.api.Assertions.*;

class UseKeyPhysicalStateTest {

    @Test
    void mouseDownAndUpAreReliable() {
        assertEquals(UseKeyPhysicalState.PressState.DOWN,
                UseKeyPhysicalState.fromPolled(true, false, InputUtil.Type.MOUSE, GLFW.GLFW_PRESS));
        assertEquals(UseKeyPhysicalState.PressState.UP,
                UseKeyPhysicalState.fromPolled(true, false, InputUtil.Type.MOUSE, GLFW.GLFW_RELEASE));
    }

    @Test
    void keysymDownAndUpAreReliable() {
        assertEquals(UseKeyPhysicalState.PressState.DOWN,
                UseKeyPhysicalState.fromPolled(true, false, InputUtil.Type.KEYSYM, GLFW.GLFW_PRESS));
        assertEquals(UseKeyPhysicalState.PressState.UP,
                UseKeyPhysicalState.fromPolled(true, false, InputUtil.Type.KEYSYM, GLFW.GLFW_RELEASE));
    }

    @Test
    void unboundOrUnfocusedIsUnknown() {
        assertEquals(UseKeyPhysicalState.PressState.UNKNOWN,
                UseKeyPhysicalState.fromPolled(true, true, InputUtil.Type.MOUSE, GLFW.GLFW_PRESS));
        assertEquals(UseKeyPhysicalState.PressState.UNKNOWN,
                UseKeyPhysicalState.fromPolled(false, false, InputUtil.Type.MOUSE, GLFW.GLFW_PRESS));
        assertEquals(UseKeyPhysicalState.PressState.UNKNOWN,
                UseKeyPhysicalState.fromPolled(true, false, InputUtil.Type.MOUSE, null));
    }

    @Test
    void scancodeTypeIsUnknownWithoutTracker() {
        assertEquals(UseKeyPhysicalState.PressState.UNKNOWN,
                UseKeyPhysicalState.fromPolled(true, false, InputUtil.Type.SCANCODE, GLFW.GLFW_PRESS));
    }

    @Test
    void unknownMustNotClearSuppressInTracker() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        edge.markScreenClosed();
        edge.noteHeldWhileBlocked(UseKeyPhysicalState.PressState.UNKNOWN);
        assertTrue(edge.isSuppressed());
    }
}
