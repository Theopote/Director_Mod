package com.director.ui.dialogs;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 1.5 DIR-014-00: recovered-save dialog one-shot open and dismiss. */
class DialogManagerRecoveredSavePopupTest {

    @Test
    void showSetsOneShotOpenRequest() {
        DialogManager dialogs = new DialogManager();
        dialogs.showRecoveredSaveConfirm();
        assertTrue(dialogs.recoveredSaveOpenRequestedForTests());
        // Second show while already open still requests a single open pulse.
        dialogs.showRecoveredSaveConfirm();
        assertTrue(dialogs.recoveredSaveOpenRequestedForTests());
    }

    @Test
    void cancelClearsAwaitingDecisionAndInvokesCallback() {
        DialogManager dialogs = new DialogManager();
        AtomicBoolean cancelled = new AtomicBoolean();
        dialogs.setRecoveredSaveCancelCallback(() -> cancelled.set(true));
        dialogs.showRecoveredSaveConfirm();

        dialogs.cancelRecoveredSaveForTests();

        assertTrue(cancelled.get());
        assertFalse(dialogs.recoveredSaveOpenRequestedForTests());
        cancelled.set(false);
        dialogs.cancelRecoveredSaveForTests();
        assertFalse(cancelled.get());
    }

    @Test
    void titleBarOrEscDismissCancelsPendingDecision() {
        DialogManager dialogs = new DialogManager();
        AtomicInteger cancels = new AtomicInteger();
        dialogs.setRecoveredSaveCancelCallback(cancels::incrementAndGet);
        dialogs.showRecoveredSaveConfirm();

        dialogs.simulateRecoveredSavePopupDismissedForTests();

        assertEquals(1, cancels.get());
        assertFalse(dialogs.recoveredSaveOpenRequestedForTests());
        dialogs.simulateRecoveredSavePopupDismissedForTests();
        assertEquals(1, cancels.get());
    }

    @Test
    void confirmCallbackExceptionStillClearsJavaDialogState() {
        DialogManager dialogs = new DialogManager();
        dialogs.setRecoveredSaveConfirmCallback(() -> {
            throw new IllegalStateException("confirm boom");
        });
        dialogs.showRecoveredSaveConfirm();
        assertThrows(IllegalStateException.class, () -> {
            try {
                var method = DialogManager.class.getDeclaredMethod("onRecoveredSaveConfirm");
                method.setAccessible(true);
                method.invoke(dialogs);
            } catch (ReflectiveOperationException reflection) {
                Throwable cause = reflection.getCause();
                if (cause instanceof RuntimeException runtime) {
                    throw runtime;
                }
                throw new RuntimeException(reflection);
            }
        });
        assertFalse(dialogs.recoveredSaveOpenRequestedForTests());
        AtomicBoolean cancelled = new AtomicBoolean();
        dialogs.setRecoveredSaveCancelCallback(() -> cancelled.set(true));
        dialogs.cancelRecoveredSaveForTests();
        assertFalse(cancelled.get());
    }
}
