package com.director.ui.input;

import org.lwjgl.glfw.GLFW;

/**
 * Press/release ownership for Director scene mouse buttons.
 * <p>
 * One physical press has one owner until release. Crossing UI↔scene mid-drag does not
 * reassign ownership.
 */
public final class DirectorMouseRouting {
    public enum Owner {
        NONE,
        UI,
        SELECTION,
        POINT_LIGHT,
        NON_SELECTION_TOOL,
        GIZMO,
        EXPORT_BLOCK
    }

    private Owner left = Owner.NONE;
    private Owner right = Owner.NONE;
    private Owner middle = Owner.NONE;

    public Owner ownerOf(int button) {
        return switch (button) {
            case GLFW.GLFW_MOUSE_BUTTON_LEFT -> left;
            case GLFW.GLFW_MOUSE_BUTTON_RIGHT -> right;
            case GLFW.GLFW_MOUSE_BUTTON_MIDDLE -> middle;
            default -> Owner.NONE;
        };
    }

    public void begin(int button, Owner owner) {
        set(button, owner == null ? Owner.NONE : owner);
    }

    public Owner end(int button) {
        Owner previous = ownerOf(button);
        set(button, Owner.NONE);
        return previous;
    }

    public void clearAll() {
        left = Owner.NONE;
        right = Owner.NONE;
        middle = Owner.NONE;
    }

    /**
     * Resolve press owner for a scene click when Director is open.
     * Priority: export block → UI → gizmo (left) → point light → non-selection tool → selection.
     */
    public static Owner resolvePressOwner(
            boolean exporting,
            boolean overUi,
            boolean leftButton,
            boolean gizmoCapturingLeft,
            boolean pointLightActive,
            boolean nonSelectionToolActive) {
        if (exporting && !overUi) {
            return Owner.EXPORT_BLOCK;
        }
        if (overUi) {
            return Owner.UI;
        }
        if (leftButton && gizmoCapturingLeft) {
            return Owner.GIZMO;
        }
        if (pointLightActive) {
            return Owner.POINT_LIGHT;
        }
        if (nonSelectionToolActive) {
            return Owner.NON_SELECTION_TOOL;
        }
        return Owner.SELECTION;
    }

    private void set(int button, Owner owner) {
        switch (button) {
            case GLFW.GLFW_MOUSE_BUTTON_LEFT -> left = owner;
            case GLFW.GLFW_MOUSE_BUTTON_RIGHT -> right = owner;
            case GLFW.GLFW_MOUSE_BUTTON_MIDDLE -> middle = owner;
            default -> {
            }
        }
    }
}
