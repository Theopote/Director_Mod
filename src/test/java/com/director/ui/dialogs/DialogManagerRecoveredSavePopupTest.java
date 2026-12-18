package com.director.ui.dialogs;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 1.4.1 DIR-013-08: recovered-save dialog cancel clears pending decision. */
class DialogManagerRecoveredSavePopupTest {

    @Test
    void cancelClearsAwaitingDecisionAndInvokesCallback() {
        DialogManager dialogs = new DialogManager();
        AtomicBoolean cancelled = new AtomicBoolean();
        dialogs.setRecoveredSaveCancelCallback(() -> cancelled.set(true));
        dialogs.showRecoveredSaveConfirm();

        dialogs.cancelRecoveredSaveForTests();

        assertTrue(cancelled.get());
        // Second cancel is idempotent and must not re-fire.
        cancelled.set(false);
        dialogs.cancelRecoveredSaveForTests();
        assertFalse(cancelled.get());
    }

    @Test
    void confirmCallbackExceptionStillClosesDialog() {
        DialogManager dialogs = new DialogManager();
        dialogs.setRecoveredSaveConfirmCallback(() -> {
            throw new IllegalStateException("confirm boom");
        });
        dialogs.showRecoveredSaveConfirm();
        assertThrows(IllegalStateException.class, () -> {
            // Mirror button path: confirm then ensure close happened via second cancel no-op.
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
        // Dialog closed in finally — cancel should be idempotent.
        AtomicBoolean cancelled = new AtomicBoolean();
        dialogs.setRecoveredSaveCancelCallback(() -> cancelled.set(true));
        dialogs.cancelRecoveredSaveForTests();
        assertFalse(cancelled.get());
    }
}
