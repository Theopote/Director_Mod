package com.director.client;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ClientInputRecoveryTest {

    @Test
    void limitedRetryThenAbandon() {
        ClientInputRecovery recovery = new ClientInputRecovery();
        recovery.markFailed();
        AtomicInteger calls = new AtomicInteger();

        for (int i = 0; i < ClientInputRecovery.MAX_ATTEMPTS; i++) {
            assertFalse(recovery.tryRecover(false, false, () -> {
                calls.incrementAndGet();
                throw new IllegalStateException("fail");
            }, null));
        }
        assertEquals(ClientInputRecovery.MAX_ATTEMPTS, calls.get());
        assertFalse(recovery.isPending(), "abandoned clears pending rather than faking forever");
    }

    @Test
    void successClearsPending() {
        ClientInputRecovery recovery = new ClientInputRecovery();
        recovery.markFailed();
        assertTrue(recovery.tryRecover(false, false, () -> {}, null));
        assertFalse(recovery.isPending());
    }

    @Test
    void skipsWhenSessionActiveOrScreenOpen() {
        ClientInputRecovery recovery = new ClientInputRecovery();
        recovery.markFailed();
        AtomicInteger calls = new AtomicInteger();
        assertFalse(recovery.tryRecover(true, false, calls::incrementAndGet, null));
        assertFalse(recovery.tryRecover(false, true, calls::incrementAndGet, null));
        assertEquals(0, calls.get());
        assertTrue(recovery.isPending());
    }

    @Test
    void newSessionClearDropsStaleRecovery() {
        ClientInputRecovery recovery = new ClientInputRecovery();
        recovery.markFailed();
        recovery.clear();
        assertFalse(recovery.isPending());
        assertTrue(recovery.tryRecover(false, false, () -> {
            throw new AssertionError("should not run");
        }, null));
    }

    @Test
    void activeSessionIsNotPreemptedByStaleRecovery() {
        ClientInputRecovery recovery = new ClientInputRecovery();
        recovery.markFailed();
        assertFalse(recovery.tryRecover(true, false, () -> {
            throw new AssertionError("must not restore over active edit session");
        }, null));
        assertTrue(recovery.isPending());
    }
}
