package com.director.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Field;

/**
 * Resolves whether the player's Use key is physically held.
 * <p>
 * Minecraft {@link KeyBinding#isPressed()} can report false while a Screen is open or ImGui
 * has taken over input, even if the user still holds the bound mouse/keyboard key.
 * This helper reads the bound {@link InputUtil.Key} via reflection (Yarn field {@code boundKey})
 * and queries GLFW — preserving custom Use-key rebinds without hard-coding RMB only.
 */
final class UseKeyPhysicalState {
    private static final Field BOUND_KEY_FIELD = findBoundKeyField();

    private UseKeyPhysicalState() {}

    static boolean isUseKeyDown(MinecraftClient client) {
        if (client == null || client.options == null) {
            return false;
        }
        KeyBinding useKey = client.options.useKey;
        if (useKey == null) {
            return false;
        }

        InputUtil.Key bound = readBoundKey(useKey);
        if (bound != null && client.getWindow() != null) {
            long handle = client.getWindow().getHandle();
            InputUtil.Type type = bound.getCategory();
            int code = bound.getCode();
            if (type == InputUtil.Type.MOUSE) {
                return GLFW.glfwGetMouseButton(handle, code) == GLFW.GLFW_PRESS;
            }
            if (type == InputUtil.Type.KEYSYM) {
                return GLFW.glfwGetKey(handle, code) == GLFW.GLFW_PRESS;
            }
        }

        // Fallback when bound key cannot be resolved
        return useKey.isPressed();
    }

    private static InputUtil.Key readBoundKey(KeyBinding binding) {
        if (BOUND_KEY_FIELD == null) {
            return null;
        }
        try {
            Object value = BOUND_KEY_FIELD.get(binding);
            return value instanceof InputUtil.Key key ? key : null;
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    private static Field findBoundKeyField() {
        try {
            Field field = KeyBinding.class.getDeclaredField("boundKey");
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException e) {
            // Try common intermediary / alternate names if mappings differ
            for (Field field : KeyBinding.class.getDeclaredFields()) {
                if (InputUtil.Key.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    return field;
                }
            }
            return null;
        }
    }
}
