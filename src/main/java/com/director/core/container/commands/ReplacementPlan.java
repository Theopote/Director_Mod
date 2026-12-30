package com.director.core.container.commands;

import java.util.*;

/** Choose a stable subset, then distribute weighted targets by rounded cumulative quotas. */
final class ReplacementPlan {
    record Result<P,S>(Map<P,S> changes,int sampled,int same) {}

    static <P extends Comparable<? super P>,S> Result<P,S> build(Map<P,S> eligible,Map<P,S> mapped,
            List<S> targets,List<Integer> weights,int percent,int seed) {
        return build(eligible,mapped,targets,weights,percent,seed,null);
    }

    static <P extends Comparable<? super P>,S> Result<P,S> build(Map<P,S> eligible,Map<P,S> mapped,
            List<S> targets,List<Integer> weights,int percent,int seed,java.util.function.ToDoubleFunction<P> order) {
        if (percent<1 || percent>100 || targets.isEmpty() || targets.size()>64
                || mapped!=null && !mapped.keySet().equals(eligible.keySet())
                || weights!=null && (weights.size()!=targets.size() || weights.stream().anyMatch(w->w<1 || w>100)))
            throw new IllegalArgumentException();
        var positions = new ArrayList<>(eligible.keySet());
        Collections.sort(positions);
        Collections.shuffle(positions,new Random(seed));
        int n = (int)Math.round(positions.size()*percent/100d);
        if (mapped==null && order!=null && targets.size()>1) {
            // Stable sort retains seeded order within a layer that straddles a quota.
            var sample=positions.subList(0,n);
            var scores=new HashMap<P,Double>();
            for (P pos:sample) scores.put(pos,order.applyAsDouble(pos));
            sample.sort(Comparator.comparingDouble(scores::get));
        }
        var result = new LinkedHashMap<P,S>();
        int total = weights==null ? targets.size() : weights.stream().mapToInt(Integer::intValue).sum();
        int index = 0, sum = weights==null ? 1 : weights.getFirst();
        for (int i=0;i<n;i++) {
            P pos = positions.get(i);
            if (mapped==null) {
                while (i>=Math.round(n*(double)sum/total)) {
                    index++;
                    sum+=weights==null ? 1 : weights.get(index);
                }
            }
            S next = mapped==null ? targets.get(index) : mapped.get(pos);
            if (!eligible.get(pos).equals(next)) result.put(pos,next);
        }
        return new Result<>(Collections.unmodifiableMap(result),n,n-result.size());
    }
}
