package com.director.actor.animation.pack;

import java.util.*;
import com.director.actor.animation.pack.GlobalAnimationPackStore.DependencyStatus;

/** One global-library snapshot. The inspected manifest replaces its installed version for this walk. */
public final class PackDependencies {
    public record Finding(DependencyStatus status,String path,String minimum,String installed) {}
    public record Report(List<Finding> findings,int omitted,boolean warning) {}
    private record Visit(AnimationPackManifest pack,Iterator<String> next) {
        Visit(AnimationPackManifest pack) { this(pack,pack.terms().dependencies().iterator()); }
    }

    private final Map<String,AnimationPackManifest> active=new LinkedHashMap<>();
    private final Map<String,List<String>> reverse=new HashMap<>();
    private final Map<String,DependencyStatus> states;
    private final Map<AnimationPackManifest,Report> cache=new IdentityHashMap<>();

    PackDependencies(List<GlobalAnimationPackStore.Slot> slots,Map<String,DependencyStatus> states) {
        this.states=states;
        for (var slot:slots) if (slot.active() && slot.warnings().isEmpty())
            active.putIfAbsent(slot.manifest().packId(),slot.manifest());
        for (var pack:active.values()) for (String id:pack.terms().dependencies())
            reverse.computeIfAbsent(id,k->new ArrayList<>()).add(pack.packId());
    }

    List<String> dependents(String id) {
        var seen=new LinkedHashSet<String>();
        var queue=new ArrayDeque<String>();
        seen.add(id);
        queue.add(id);
        while (!queue.isEmpty()) {
            for (String parent:reverse.getOrDefault(queue.remove(),List.of()))
                if (seen.add(parent)) queue.add(parent);
        }
        seen.remove(id);
        return List.copyOf(seen);
    }

    Report inspect(AnimationPackManifest root) {
        var cached=cache.get(root);
        if (cached!=null) return cached;
        var stack=new ArrayDeque<Visit>();
        var path=new LinkedHashSet<String>();
        var done=new HashSet<String>();
        var direct=new ArrayList<Finding>();
        var indirect=new ArrayList<Finding>();
        int omitted=0;
        boolean warning=false;
        stack.push(new Visit(root));
        path.add(root.packId());
        while (!stack.isEmpty()) {
            var visit=stack.peek();
            if (!visit.next.hasNext()) {
                String id=stack.pop().pack.packId();
                path.remove(id);
                done.add(id);
                continue;
            }
            String id=visit.next.next();
            var target=active.get(id);
            String minimum=visit.pack.terms().minimumVersions().get(id);
            var status=states.getOrDefault(id,DependencyStatus.MISSING);
            if (path.contains(id)) status=DependencyStatus.CYCLE;
            else if (target!=null && minimum!=null) {
                if (!AnimationPackManifest.numericVersion(target.version())) status=DependencyStatus.UNKNOWN_VERSION;
                else if (GlobalAnimationPackStore.newer(minimum,target.version())) status=DependencyStatus.OUTDATED;
            }
            boolean problem=status!=DependencyStatus.ACTIVE;
            warning|=problem;
            if (stack.size()==1 || problem) {
                boolean first=stack.size()==1;
                if (!first && indirect.size()>=64) omitted++;
                else {
                    String chain=first?id:path.size()>12?root.packId()+" → … → "+visit.pack.packId()+" → "+id
                            :String.join(" → ",path)+" → "+id;
                    (first?direct:indirect).add(new Finding(status,chain,minimum,
                            target==null || status==DependencyStatus.CYCLE?null:target.version()));
                }
            }
            if (target!=null && !done.contains(id) && path.add(id)) stack.push(new Visit(target));
        }
        direct.addAll(indirect);
        var report=new Report(List.copyOf(direct),omitted,warning);
        if (cache.size()>states.size()+32) cache.clear();
        cache.put(root,report);
        return report;
    }
}
