package com.director.client;

import com.director.mixin.accessor.KeyBindingAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Resolves the physical state of the player's Use key via GLFW and {@link KeyBindingAccessor}.
 * <p>
 * SCANCODE bindings are not polled (no global scancode tracker) — documented limitation;
 * C-key and other KeyBinding.wasPressed() editor entries remain available.
 */
final class UseKeyPhysicalState {
    private static final Logger LOGGER = LoggerFactory.getLogger(UseKeyPhysicalState.class);
    private static volatile long lastAccessorFailLogMs;

    enum PressState {
        DOWN,
        UP,
        UNKNOWN
    }

    private UseKeyPhysicalState() {}

    static PressState sample(MinecraftClient client) {
        if (client == null || client.options == null) {
            return PressState.UNKNOWN;
        }
        KeyBinding useKey = client.options.useKey;
        if (useKey == null || useKey.isUnbound()) {
            return resolve(true, true, null, 0, null);
        }
        if (client.getWindow() == null) {
            return PressState.UNKNOWN;
        }
        long handle = client.getWindow().getHandle();
        if (handle == 0L) {
            return PressState.UNKNOWN;
        }
        boolean focused = GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_FOCUSED) != GLFW.GLFW_FALSE;

        InputUtil.Key bound = readBoundKey(useKey);
        if (bound == null || bound == InputUtil.UNKNOWN_KEY) {
            return resolve(focused, true, null, 0, null);
        }

        InputUtil.Type type = bound.getCategory();
        int code = bound.getCode();
        Integer glfwState = null;
        if (type == InputUtil.Type.MOUSE) {
            glfwState = GLFW.glfwGetMouseButton(handle, code);
        } else if (type == InputUtil.Type.KEYSYM) {
            glfwState = GLFW.glfwGetKey(handle, code);
        }
        return resolve(focused, false, type, code, glfwState);
    }

    /**
     * Shared production state conversion used by {@link #sample} and unit tests.
     */
    static PressState resolve(
            boolean windowFocused,
            boolean unbound,
            InputUtil.Type type,
            int code,
            Integer glfwState) {
        if (unbound || !windowFocused) {
            return PressState.UNKNOWN;
        }
        if (type == null) {
            return PressState.UNKNOWN;
        }
        if (type == InputUtil.Type.SCANCODE) {
            // No reliable poll without a global scancode map — keep UNKNOWN.
            return PressState.UNKNOWN;
        }
        if (type == InputUtil.Type.MOUSE) {
            if (code < 0 || code > GLFW.GLFW_MOUSE_BUTTON_LAST) {
                return PressState.UNKNOWN;
            }
        } else if (type == InputUtil.Type.KEYSYM) {
            if (code < 0 || code > GLFW.GLFW_KEY_LAST) {
                return PressState.UNKNOWN;
            }
        } else {
            return PressState.UNKNOWN;
        }
        if (glfwState == null) {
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

    /** Alias for {@link #resolve} used by older call sites (same production logic). */
    static PressState fromPolled(boolean windowFocused, boolean unbound, InputUtil.Type type, Integer glfwState) {
        int code = type == InputUtil.Type.MOUSE ? GLFW.GLFW_MOUSE_BUTTON_RIGHT : GLFW.GLFW_KEY_R;
        return resolve(windowFocused, unbound, type, code, glfwState);
    }

    static String bindingToken(MinecraftClient client) {
        if (client == null || client.options == null || client.options.useKey == null) {
            return "";
        }
        KeyBinding useKey = client.options.useKey;
        if (useKey.isUnbound()) {
            return "unbound";
        }
        InputUtil.Key bound = readBoundKey(useKey);
        if (bound == null || bound == InputUtil.UNKNOWN_KEY) {
            return "unknown";
        }
        return bound.getCategory().name() + ":" + bound.getCode();
    }

    private static InputUtil.Key readBoundKey(KeyBinding useKey) {
        try {
            return ((KeyBindingAccessor) (Object) useKey).director$getBoundKey();
        } catch (Throwable t) {
            long now = System.currentTimeMillis();
            if (now - lastAccessorFailLogMs > 10_000L) {
                lastAccessorFailLogMs = now;
                LOGGER.warn("[Director] KeyBindingAccessor failed; Use-key physical state unknown", t);
            }
            return null;
        }
    }
}
