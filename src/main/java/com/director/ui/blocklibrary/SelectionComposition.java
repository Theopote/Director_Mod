package com.director.ui.blocklibrary;

import com.director.core.voxel.VoxelStructure.State;
import com.director.ui.blocklibrary.BlockLibraryStore.Choice;
import java.util.*;

/** One entry per block ID, ranked independently of the selection set's iteration order. */
final class SelectionComposition {
    record Entry(Choice choice,int count,int variants) {}
    record Result(List<Entry> entries,int included,int omitted,int omittedTypes) {
        List<Choice> choices() { return entries.stream().map(Entry::choice).toList(); }
    }
    private static final class Type {
        private final Map<State,Integer> counts = new HashMap<>();
        private int total, peak;
        private State representative;
        void add(State state) {
            total++;
            int count = counts.merge(state,1,Integer::sum);
            if (count>peak || count==peak && state.properties().toString()
                    .compareTo(representative.properties().toString())<0) {
                representative=state;
                peak=count;
            }
        }
    }
    private final Map<String,Type> types = new HashMap<>();
    private int total;

    void add(State state) {
        types.computeIfAbsent(state.id(),ignored -> new Type()).add(state);
        total++;
    }

    private static int gcd(int a,int b) {
        while (b!=0) {
            int next = a%b;
            a=b;
            b=next;
        }
        return a;
    }

    Result finish() {
        var ranked = types.values().stream().sorted(Comparator.comparingInt((Type t)->t.total).reversed()
                .thenComparing(t->t.representative.id())).limit(64).toList();
        if (ranked.isEmpty()) return new Result(List.of(),0,0,0);
        int divisor=0, included=0;
        for (var type : ranked) {
            divisor=gcd(divisor,type.total);
            included+=type.total;
        }
        int largest = ranked.getFirst().total;
        var entries = new ArrayList<Entry>();
        for (var type : ranked) {
            int weight = largest/divisor<=100 ? type.total/divisor
                    : Math.max(1,(int)Math.round(100d*type.total/largest));
            entries.add(new Entry(new Choice(type.representative,weight),type.total,type.counts.size()));
        }
        return new Result(List.copyOf(entries),included,total-included,types.size()-entries.size());
    }
}
