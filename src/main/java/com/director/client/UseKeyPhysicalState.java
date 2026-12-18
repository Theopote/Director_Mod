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
 * Validation (focus, type, code) happens <b>before</b> any GLFW poll.
 * Production {@link #sample} and test seams share {@link #pollBinding} so poll order cannot diverge.
 * SCANCODE bindings remain UNKNOWN (documented limitation); C-key entry stays available.
 */
final class UseKeyPhysicalState {
    private static final Logger LOGGER = LoggerFactory.getLogger(UseKeyPhysicalState.class);
    private static volatile long lastAccessorFailLogMs;

    enum PressState {
        DOWN,
        UP,
        UNKNOWN
    }

    /** One-shot sample: physical state + binding token (avoids double Accessor reads). */
    record Sample(PressState state, String bindingToken) {
        static Sample unknown(String token) {
            return new Sample(PressState.UNKNOWN, token == null ? "" : token);
        }
    }

    @FunctionalInterface
    interface GlfwPoll {
        /** @return GLFW_PRESS / GLFW_RELEASE / other */
        int poll(long windowHandle, int code);
    }

    private UseKeyPhysicalState() {}

    static Sample sample(MinecraftClient client) {
        return sample(client, UseKeyPhysicalState::pollMouse, UseKeyPhysicalState::pollKey);
    }

    /**
     * Production entry with injectable pollers — tests verify illegal codes never invoke poll.
     */
    static Sample sample(MinecraftClient client, GlfwPoll mousePoll, GlfwPoll keyPoll) {
        if (client == null || client.options == null) {
            return Sample.unknown("");
        }
        KeyBinding useKey = client.options.useKey;
        if (useKey == null) {
            return Sample.unknown("");
        }
        if (useKey.isUnbound()) {
            return Sample.unknown("unbound");
        }
        if (client.getWindow() == null) {
            return Sample.unknown("");
        }
        long handle = client.getWindow().getHandle();
        if (handle == 0L) {
            return Sample.unknown("");
        }
        boolean focused = GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_FOCUSED) != GLFW.GLFW_FALSE;
        InputUtil.Key bound = readBoundKey(useKey);
        String token = focused
                ? tokenOf(bound, "unknown")
                : tokenOf(bound, "unfocused");
        if (!focused) {
            return Sample.unknown(token);
        }
        if (bound == null || bound == InputUtil.UNKNOWN_KEY) {
            return Sample.unknown(token);
        }
        return pollBinding(true, handle, bound.getCategory(), bound.getCode(), token, mousePoll, keyPoll);
    }

    /**
     * Shared validate-then-poll entry used by production {@link #sample} and unit tests.
     * Returns UNKNOWN without calling pollers when focus/type/code are invalid.
     */
    static Sample pollBinding(
            boolean windowFocused,
            long windowHandle,
            InputUtil.Type type,
            int code,
            String bindingToken,
            GlfwPoll mousePoll,
            GlfwPoll keyPoll) {
        String token = bindingToken == null ? "" : bindingToken;
        if (!windowFocused || windowHandle == 0L) {
            return Sample.unknown(token);
        }
        if (!canPoll(type, code)) {
            return Sample.unknown(token);
        }
        int glfwState;
        if (type == InputUtil.Type.MOUSE) {
            glfwState = mousePoll.poll(windowHandle, code);
        } else if (type == InputUtil.Type.KEYSYM) {
            glfwState = keyPoll.poll(windowHandle, code);
        } else {
            return Sample.unknown(token);
        }
        return new Sample(interpretGlfw(glfwState), token);
    }

    /**
     * Whether this binding may be polled via GLFW. Must be checked <b>before</b> polling.
     */
    static boolean canPoll(InputUtil.Type type, int code) {
        if (type == InputUtil.Type.MOUSE) {
            return code >= 0 && code <= GLFW.GLFW_MOUSE_BUTTON_LAST;
        }
        if (type == InputUtil.Type.KEYSYM) {
            return isValidKeysym(code);
        }
        return false;
    }

    static PressState interpretGlfw(int glfwState) {
        if (glfwState == GLFW.GLFW_PRESS) {
            return PressState.DOWN;
        }
        if (glfwState == GLFW.GLFW_RELEASE) {
            return PressState.UP;
        }
        return PressState.UNKNOWN;
    }

    /**
     * Pure conversion used by tests when a poll result is already known.
     * Does not call GLFW — illegal type/code still yields UNKNOWN without needing a poll.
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
        if (!canPoll(type, code)) {
            return PressState.UNKNOWN;
        }
        if (glfwState == null) {
            return PressState.UNKNOWN;
        }
        return interpretGlfw(glfwState);
    }

    /**
     * GLFW keysym whitelist using documented discrete ranges (not every index in a span is valid).
     * Rejects gaps such as 64, 94, 100, 150 inside SPACE..WORLD_2.
     */
    static boolean isValidKeysym(int code) {
        if (code == GLFW.GLFW_KEY_SPACE
                || code == GLFW.GLFW_KEY_APOSTROPHE) {
            return true;
        }
        if (code >= GLFW.GLFW_KEY_COMMA && code <= GLFW.GLFW_KEY_SLASH) {
            return true; // 44-47
        }
        if (code >= GLFW.GLFW_KEY_0 && code <= GLFW.GLFW_KEY_9) {
            return true; // 48-57
        }
        if (code == GLFW.GLFW_KEY_SEMICOLON || code == GLFW.GLFW_KEY_EQUAL) {
            return true;
        }
        if (code >= GLFW.GLFW_KEY_A && code <= GLFW.GLFW_KEY_Z) {
            return true; // 65-90
        }
        if (code >= GLFW.GLFW_KEY_LEFT_BRACKET && code <= GLFW.GLFW_KEY_RIGHT_BRACKET) {
            return true; // 91-93
        }
        if (code == GLFW.GLFW_KEY_GRAVE_ACCENT
                || code == GLFW.GLFW_KEY_WORLD_1
                || code == GLFW.GLFW_KEY_WORLD_2) {
            return true;
        }
        if (code >= GLFW.GLFW_KEY_ESCAPE && code <= GLFW.GLFW_KEY_END) {
            return true; // 256-269
        }
        if (code >= GLFW.GLFW_KEY_CAPS_LOCK && code <= GLFW.GLFW_KEY_PAUSE) {
            return true; // 280-284
        }
        if (code >= GLFW.GLFW_KEY_F1 && code <= GLFW.GLFW_KEY_F25) {
            return true; // 290-314
        }
        if (code >= GLFW.GLFW_KEY_KP_0 && code <= GLFW.GLFW_KEY_KP_EQUAL) {
            return true; // 320-336
        }
        return code >= GLFW.GLFW_KEY_LEFT_SHIFT && code <= GLFW.GLFW_KEY_MENU; // 340-348
    }

    private static int pollMouse(long handle, int code) {
        return GLFW.glfwGetMouseButton(handle, code);
    }

    private static int pollKey(long handle, int code) {
        return GLFW.glfwGetKey(handle, code);
    }

    private static String tokenOf(InputUtil.Key bound, String fallback) {
        if (bound == null || bound == InputUtil.UNKNOWN_KEY) {
            return fallback;
        }
        return bound.getCategory().name() + ":" + bound.getCode();
    }

    private static InputUtil.Key readBoundKey(KeyBinding useKey) {
        try {
            return ((KeyBindingAccessor) (Object) useKey).director$getBoundKey();
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            long now = System.currentTimeMillis();
            if (now - lastAccessorFailLogMs > 10_000L) {
                lastAccessorFailLogMs = now;
                LOGGER.warn("[Director] KeyBindingAccessor failed; Use-key physical state unknown", t);
            }
            return null;
        }
    }
}
