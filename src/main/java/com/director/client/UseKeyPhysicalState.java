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
        if (GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_FOCUSED) == GLFW.GLFW_FALSE) {
            InputUtil.Key boundUnfocused = readBoundKey(useKey);
            return Sample.unknown(tokenOf(boundUnfocused, "unfocused"));
        }

        InputUtil.Key bound = readBoundKey(useKey);
        String token = tokenOf(bound, "unknown");
        if (bound == null || bound == InputUtil.UNKNOWN_KEY) {
            return Sample.unknown(token);
        }

        InputUtil.Type type = bound.getCategory();
        int code = bound.getCode();
        if (!canPoll(type, code)) {
            return Sample.unknown(token);
        }

        int glfwState;
        if (type == InputUtil.Type.MOUSE) {
            glfwState = mousePoll.poll(handle, code);
        } else if (type == InputUtil.Type.KEYSYM) {
            glfwState = keyPoll.poll(handle, code);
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
        // SCANCODE and others: not polled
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
     * Test / shared seam: focus + legality checked before {@code poll} is invoked.
     * Returns UNKNOWN without calling {@code poll} when focus/type/code are invalid.
     */
    static PressState sampleValidated(
            boolean windowFocused,
            InputUtil.Type type,
            int code,
            GlfwPoll poll) {
        if (!windowFocused) {
            return PressState.UNKNOWN;
        }
        if (!canPoll(type, code)) {
            return PressState.UNKNOWN;
        }
        return interpretGlfw(poll.poll(1L, code));
    }

    /** GLFW keysym whitelist (not every index in 0..KEY_LAST is valid). */
    static boolean isValidKeysym(int code) {
        if (code == GLFW.GLFW_KEY_UNKNOWN) {
            return false;
        }
        if (code >= GLFW.GLFW_KEY_SPACE && code <= GLFW.GLFW_KEY_WORLD_2) {
            return true;
        }
        if (code >= GLFW.GLFW_KEY_ESCAPE && code <= GLFW.GLFW_KEY_END) {
            return true;
        }
        if (code >= GLFW.GLFW_KEY_CAPS_LOCK && code <= GLFW.GLFW_KEY_PAUSE) {
            return true;
        }
        if (code >= GLFW.GLFW_KEY_F1 && code <= GLFW.GLFW_KEY_F25) {
            return true;
        }
        if (code >= GLFW.GLFW_KEY_KP_0 && code <= GLFW.GLFW_KEY_KP_EQUAL) {
            return true;
        }
        return code >= GLFW.GLFW_KEY_LEFT_SHIFT && code <= GLFW.GLFW_KEY_MENU;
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
