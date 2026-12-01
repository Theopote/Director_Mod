package com.director.core.selection.tools.magicwandtool;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MagicWandToolCancellationTest {
    @Test
    void recognizesWrappedCancellationExceptions() {
        assertTrue(MagicWandTool.isCancellation(new CancellationException()));
        assertTrue(MagicWandTool.isCancellation(
            new CompletionException(new IllegalStateException(new CancellationException()))));
        assertFalse(MagicWandTool.isCancellation(new CompletionException(new IllegalStateException())));
    }
}
