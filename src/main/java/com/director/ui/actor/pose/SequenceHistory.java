package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance.Step;
import java.util.ArrayDeque;
import java.util.List;

/** Local to one unsaved draft. A continuous slider drag produces a single edit. */
final class SequenceHistory {
    record State(List<Step> steps,int index) {
        State { steps=List.copyOf(steps); }
    }
    private final ArrayDeque<State> past=new ArrayDeque<>(),future=new ArrayDeque<>();
    private boolean dragging;

    void reset() { past.clear(); future.clear(); dragging=false; }
    boolean canUndo() { return !past.isEmpty(); }
    boolean canRedo() { return !future.isEmpty(); }

    void record(State before,List<Step> after,boolean sliding) {
        if (!before.steps.equals(after)) {
            if (!dragging) {
                if (past.size()==64) past.removeFirst();
                past.addLast(before);
            }
            future.clear();
            dragging=sliding;
        } else if (!sliding) dragging=false;
    }

    State restore(State current,boolean undo) {
        var source=undo?past:future;
        if (source.isEmpty()) return current;
        dragging=false;
        (undo?future:past).addLast(current);
        return source.removeLast();
    }
}
