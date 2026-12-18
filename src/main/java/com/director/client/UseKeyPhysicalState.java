package com.director.client;

import com.director.mixin.accessor.KeyBindingAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

/**
 * Resolves the physical state of the player's Use key via GLFW and the real bound key
 * from {@link KeyBindingAccessor} (no reflection / field-type guessing).
 */
final class UseKeyPhysicalState {

    enum PressState {
        /** Bound key is physically down. */
        DOWN,
        /** Bound key is physically up (reliable). */
        UP,
        /** Cannot reliably know (unbound, scancode-only, no focus, bad window). */
        UNKNOWN
    }

    private UseKeyPhysicalState() {}

    static PressState sample(MinecraftClient client) {
        if (client == null || client.options == null) {
            return PressState.UNKNOWN;
        }
        KeyBinding useKey = client.options.useKey;
        if (useKey == null || useKey.isUnbound()) {
            return PressState.UNKNOWN;
        }
        if (client.getWindow() == null) {
            return PressState.UNKNOWN;
        }
        long handle = client.getWindow().getHandle();
        if (handle == 0L) {
            return PressState.UNKNOWN;
        }
        // Unfocused window: GLFW may report release while the user still holds the key.
        if (GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_FOCUSED) == GLFW.GLFW_FALSE) {
            return PressState.UNKNOWN;
        }

        InputUtil.Key bound;
        try {
            bound = ((KeyBindingAccessor) (Object) useKey).director$getBoundKey();
        } catch (Throwable t) {
            return PressState.UNKNOWN;
        }
        if (bound == null || bound == InputUtil.UNKNOWN_KEY) {
            return PressState.UNKNOWN;
        }

        InputUtil.Type type = bound.getCategory();
        int code = bound.getCode();
        if (type == InputUtil.Type.MOUSE) {
            int state = GLFW.glfwGetMouseButton(handle, code);
            if (state == GLFW.GLFW_PRESS) {
                return PressState.DOWN;
            }
            if (state == GLFW.GLFW_RELEASE) {
                return PressState.UP;
            }
            return PressState.UNKNOWN;
        }
        if (type == InputUtil.Type.KEYSYM) {
            int state = GLFW.glfwGetKey(handle, code);
            if (state == GLFW.GLFW_PRESS) {
                return PressState.DOWN;
            }
            if (state == GLFW.GLFW_RELEASE) {
                return PressState.UP;
            }
            return PressState.UNKNOWN;
        }
        // SCANCODE (and any other type): no reliable poll without a global scancode tracker.
        return PressState.UNKNOWN;
    }

    /** Package-visible pure helper for tests — maps GLFW-style results without a live client. */
    static PressState fromPolled(boolean windowFocused, boolean unbound, InputUtil.Type type, Integer glfwState) {
        if (unbound || !windowFocused || glfwState == null) {
            return PressState.UNKNOWN;
        }
        if (type != InputUtil.Type.MOUSE && type != InputUtil.Type.KEYSYM) {
            return PressState.UNKNOWN;
        }
        if (glfwState == GLFW.GLFW_PRESS) {
            return PressState.DOWN;
        }
        if (glfwState == GLFW.GLFW_RELEASE) {
            return PressState.UP;
        }
        return PressState.UNKNOWN;
    }
}
