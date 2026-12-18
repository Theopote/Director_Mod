package com.director.client;

import net.minecraft.client.util.InputUtil;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import java.util.concurrent.atomic.AtomicInteger;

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
    void canPollRejectsGapsInKeysymRange() {
        assertTrue(UseKeyPhysicalState.canPoll(InputUtil.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_RIGHT));
        assertTrue(UseKeyPhysicalState.canPoll(InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_R));
        assertFalse(UseKeyPhysicalState.canPoll(InputUtil.Type.KEYSYM, 1)); // gap: not a real key
        assertFalse(UseKeyPhysicalState.canPoll(InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN));
        assertFalse(UseKeyPhysicalState.canPoll(InputUtil.Type.SCANCODE, 30));
        assertFalse(UseKeyPhysicalState.canPoll(InputUtil.Type.MOUSE, -1));
        assertFalse(UseKeyPhysicalState.canPoll(InputUtil.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_LAST + 1));
    }

    @Test
    void unfocusedDoesNotInvokePoll() {
        AtomicInteger polls = new AtomicInteger();
        assertEquals(
                UseKeyPhysicalState.PressState.UNKNOWN,
                UseKeyPhysicalState.sampleValidated(
                        false,
                        InputUtil.Type.MOUSE,
                        GLFW.GLFW_MOUSE_BUTTON_RIGHT,
                        (h, c) -> {
                            polls.incrementAndGet();
                            return GLFW.GLFW_PRESS;
                        }));
        assertEquals(0, polls.get());
    }

    @Test
    void illegalKeysymDoesNotInvokePoll() {
        AtomicInteger polls = new AtomicInteger();
        assertEquals(
                UseKeyPhysicalState.PressState.UNKNOWN,
                UseKeyPhysicalState.sampleValidated(
                        true,
                        InputUtil.Type.KEYSYM,
                        1,
                        (h, c) -> {
                            polls.incrementAndGet();
                            return GLFW.GLFW_PRESS;
                        }));
        assertEquals(0, polls.get());
    }

    @Test
    void scancodeDoesNotInvokePoll() {
        AtomicInteger polls = new AtomicInteger();
        assertEquals(
                UseKeyPhysicalState.PressState.UNKNOWN,
                UseKeyPhysicalState.sampleValidated(
                        true,
                        InputUtil.Type.SCANCODE,
                        30,
                        (h, c) -> {
                            polls.incrementAndGet();
                            return GLFW.GLFW_PRESS;
                        }));
        assertEquals(0, polls.get());
    }

    @Test
    void validBindingInvokesPollOnce() {
        AtomicInteger polls = new AtomicInteger();
        assertEquals(
                UseKeyPhysicalState.PressState.DOWN,
                UseKeyPhysicalState.sampleValidated(
                        true,
                        InputUtil.Type.MOUSE,
                        GLFW.GLFW_MOUSE_BUTTON_RIGHT,
                        (h, c) -> {
                            polls.incrementAndGet();
                            assertEquals(GLFW.GLFW_MOUSE_BUTTON_RIGHT, c);
                            return GLFW.GLFW_PRESS;
                        }));
        assertEquals(1, polls.get());
    }
}
