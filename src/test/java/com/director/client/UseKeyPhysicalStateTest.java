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
    void canPollRejectsGapsInsideSpaceToWorld2() {
        assertTrue(UseKeyPhysicalState.isValidKeysym(GLFW.GLFW_KEY_SPACE));
        assertTrue(UseKeyPhysicalState.isValidKeysym(GLFW.GLFW_KEY_A));
        assertTrue(UseKeyPhysicalState.isValidKeysym(GLFW.GLFW_KEY_WORLD_2));
        // Gaps previously accepted by SPACE..WORLD_2 continuous range
        assertFalse(UseKeyPhysicalState.isValidKeysym(64));
        assertFalse(UseKeyPhysicalState.isValidKeysym(94));
        assertFalse(UseKeyPhysicalState.isValidKeysym(100));
        assertFalse(UseKeyPhysicalState.isValidKeysym(150));
        assertFalse(UseKeyPhysicalState.canPoll(InputUtil.Type.KEYSYM, 64));
        assertFalse(UseKeyPhysicalState.canPoll(InputUtil.Type.KEYSYM, 94));
        assertFalse(UseKeyPhysicalState.canPoll(InputUtil.Type.KEYSYM, 100));
        assertFalse(UseKeyPhysicalState.canPoll(InputUtil.Type.KEYSYM, 150));
        assertFalse(UseKeyPhysicalState.canPoll(InputUtil.Type.SCANCODE, 30));
        assertFalse(UseKeyPhysicalState.canPoll(InputUtil.Type.MOUSE, -1));
    }

    @Test
    void unfocusedDoesNotInvokePollViaSharedPath() {
        AtomicInteger polls = new AtomicInteger();
        UseKeyPhysicalState.Sample sample = UseKeyPhysicalState.pollBinding(
                false,
                1L,
                InputUtil.Type.MOUSE,
                GLFW.GLFW_MOUSE_BUTTON_RIGHT,
                "mouse:1",
                (h, c) -> {
                    polls.incrementAndGet();
                    return GLFW.GLFW_PRESS;
                },
                (h, c) -> {
                    polls.incrementAndGet();
                    return GLFW.GLFW_PRESS;
                });
        assertEquals(UseKeyPhysicalState.PressState.UNKNOWN, sample.state());
        assertEquals(0, polls.get());
    }

    @Test
    void illegalKeysymDoesNotInvokePollViaSharedPath() {
        AtomicInteger polls = new AtomicInteger();
        for (int illegal : new int[] {64, 94, 100, 150}) {
            polls.set(0);
            UseKeyPhysicalState.Sample sample = UseKeyPhysicalState.pollBinding(
                    true,
                    1L,
                    InputUtil.Type.KEYSYM,
                    illegal,
                    "key:" + illegal,
                    (h, c) -> {
                        polls.incrementAndGet();
                        return GLFW.GLFW_PRESS;
                    },
                    (h, c) -> {
                        polls.incrementAndGet();
                        return GLFW.GLFW_PRESS;
                    });
            assertEquals(UseKeyPhysicalState.PressState.UNKNOWN, sample.state(), "code=" + illegal);
            assertEquals(0, polls.get(), "poll must not run for " + illegal);
        }
    }

    @Test
    void scancodeDoesNotInvokePollViaSharedPath() {
        AtomicInteger polls = new AtomicInteger();
        UseKeyPhysicalState.Sample sample = UseKeyPhysicalState.pollBinding(
                true,
                1L,
                InputUtil.Type.SCANCODE,
                30,
                "scancode:30",
                (h, c) -> {
                    polls.incrementAndGet();
                    return GLFW.GLFW_PRESS;
                },
                (h, c) -> {
                    polls.incrementAndGet();
                    return GLFW.GLFW_PRESS;
                });
        assertEquals(UseKeyPhysicalState.PressState.UNKNOWN, sample.state());
        assertEquals(0, polls.get());
    }

    @Test
    void validBindingInvokesCorrectPollerOnce() {
        AtomicInteger mousePolls = new AtomicInteger();
        AtomicInteger keyPolls = new AtomicInteger();
        UseKeyPhysicalState.Sample mouse = UseKeyPhysicalState.pollBinding(
                true,
                1L,
                InputUtil.Type.MOUSE,
                GLFW.GLFW_MOUSE_BUTTON_RIGHT,
                "mouse:1",
                (h, c) -> {
                    mousePolls.incrementAndGet();
                    assertEquals(GLFW.GLFW_MOUSE_BUTTON_RIGHT, c);
                    return GLFW.GLFW_PRESS;
                },
                (h, c) -> {
                    keyPolls.incrementAndGet();
                    return GLFW.GLFW_PRESS;
                });
        assertEquals(UseKeyPhysicalState.PressState.DOWN, mouse.state());
        assertEquals(1, mousePolls.get());
        assertEquals(0, keyPolls.get());

        UseKeyPhysicalState.Sample key = UseKeyPhysicalState.pollBinding(
                true,
                1L,
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_R,
                "key:82",
                (h, c) -> {
                    mousePolls.incrementAndGet();
                    return GLFW.GLFW_PRESS;
                },
                (h, c) -> {
                    keyPolls.incrementAndGet();
                    assertEquals(GLFW.GLFW_KEY_R, c);
                    return GLFW.GLFW_RELEASE;
                });
        assertEquals(UseKeyPhysicalState.PressState.UP, key.state());
        assertEquals(1, mousePolls.get());
        assertEquals(1, keyPolls.get());
    }
}
