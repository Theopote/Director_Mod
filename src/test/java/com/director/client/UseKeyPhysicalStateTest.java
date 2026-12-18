package com.director.client;

import net.minecraft.client.util.InputUtil;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import static org.junit.jupiter.api.Assertions.*;

class UseKeyPhysicalStateTest {

    @Test
    void resolveMouseAndKeysym() {
        assertEquals(UseKeyPhysicalState.PressState.DOWN,
                UseKeyPhysicalState.resolve(true, false, InputUtil.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_RIGHT, GLFW.GLFW_PRESS));
        assertEquals(UseKeyPhysicalState.PressState.UP,
                UseKeyPhysicalState.resolve(true, false, InputUtil.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_RIGHT, GLFW.GLFW_RELEASE));
        assertEquals(UseKeyPhysicalState.PressState.DOWN,
                UseKeyPhysicalState.resolve(true, false, InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_R, GLFW.GLFW_PRESS));
    }

    @Test
    void unboundUnfocusedInvalidCodeScancodeAreUnknown() {
        assertEquals(UseKeyPhysicalState.PressState.UNKNOWN,
                UseKeyPhysicalState.resolve(true, true, InputUtil.Type.MOUSE, 1, GLFW.GLFW_PRESS));
        assertEquals(UseKeyPhysicalState.PressState.UNKNOWN,
                UseKeyPhysicalState.resolve(false, false, InputUtil.Type.MOUSE, 1, GLFW.GLFW_PRESS));
        assertEquals(UseKeyPhysicalState.PressState.UNKNOWN,
                UseKeyPhysicalState.resolve(true, false, InputUtil.Type.MOUSE, -1, GLFW.GLFW_PRESS));
        assertEquals(UseKeyPhysicalState.PressState.UNKNOWN,
                UseKeyPhysicalState.resolve(true, false, InputUtil.Type.SCANCODE, 30, GLFW.GLFW_PRESS));
        assertEquals(UseKeyPhysicalState.PressState.UNKNOWN,
                UseKeyPhysicalState.resolve(true, false, InputUtil.Type.KEYSYM, 1, null));
    }

    @Test
    void fromPolledDelegatesToResolve() {
        assertEquals(
                UseKeyPhysicalState.resolve(true, false, InputUtil.Type.MOUSE, 0, GLFW.GLFW_PRESS),
                UseKeyPhysicalState.fromPolled(true, false, InputUtil.Type.MOUSE, GLFW.GLFW_PRESS));
    }
}
