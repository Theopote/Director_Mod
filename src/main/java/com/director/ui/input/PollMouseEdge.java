package com.director.ui.input;

/**
 * Shared edge-trigger helper for GLFW poll-based scene tools.
 * When the pointer is blocked by UI, sync {@code wasDown} to the current button
 * state without firing — otherwise a sticky capture frame permanently eats the press.
 */
public final class PollMouseEdge {
    private PollMouseEdge() {}

    public record Result(boolean pressed, boolean nextWasDown) {}

    public static Result evaluate(boolean down, boolean wasDown, boolean blockScene) {
        if (blockScene) {
            return new Result(false, down);
        }
        return new Result(down && !wasDown, down);
    }
}
