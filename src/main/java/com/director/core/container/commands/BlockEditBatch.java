package com.director.core.container.commands;

import java.util.*;
import java.util.function.BiConsumer;

/** Preflight every cell before touching the first batch. Roll back in reverse order. */
final class BlockEditBatch {
    private BlockEditBatch() {}
    static <P,S> void apply(Map<P,S> before, Map<P,S> after, BiConsumer<P,S> check, BiConsumer<P,S> write) {
        if (!before.keySet().equals(after.keySet())) throw new IllegalArgumentException();
        before.forEach(check);
        var positions = List.copyOf(before.keySet());
        int attempted = 0;
        try {
            for (int first=0; first<positions.size(); first+=256) {
                int end = Math.min(first+256, positions.size());
                for (int i=first; i<end; i++) {
                    P pos = positions.get(i);
                    check.accept(pos, before.get(pos));
                    attempted++;
                    write.accept(pos,after.get(pos));
                }
            }
        } catch (RuntimeException failure) {
            for (int i=attempted-1; i>=0; i--) {
                P pos = positions.get(i);
                try { write.accept(pos,before.get(pos)); }
                catch (RuntimeException rollback) { failure.addSuppressed(rollback); }
            }
            throw failure;
        }
    }
}
