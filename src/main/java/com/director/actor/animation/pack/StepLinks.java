package com.director.actor.animation.pack;

import com.director.actor.animation.ActorPerformance.Recipe;
import com.director.actor.animation.ActorPerformance.Step;
import com.director.actor.animation.SequenceMotion;
import java.util.*;
import java.util.function.Function;

/** Addresses are zero-based role and step positions inside a publication draft. */
public final class StepLinks {
    private StepLinks() {}
    public record Target(int role,int step,String roleName,String name,MotionLink source) {}

    public static List<Target> targets(PerformanceTemplate template) {
        var result=new ArrayList<Target>();
        if (template.code().startsWith(SequenceTemplate.PREFIX))
            collect(result,0,"",SequenceTemplate.decode(template.code()).recipe());
        else if (template.code().startsWith(EnsembleTemplate.PREFIX)) {
            var roles=EnsembleTemplate.decode(template.code()).roles();
            for (int i=0;i<roles.size();i++) collect(result,i,roles.get(i).name(),roles.get(i).recipe());
        }
        return List.copyOf(result);
    }

    private static void collect(List<Target> result,int role,String name,Recipe recipe) {
        var steps=recipe.sequence();
        for (int i=0;i<steps.size();i++) {
            Step step=steps.get(i);
            if (step.waiting()) continue;
            var motion=step.embedded();
            result.add(new Target(role,i,name,motion==null?step.motion():motion.name(),
                    motion==null?null:motion.sourceLink()));
        }
    }

    static PerformanceTemplate replace(PerformanceTemplate template,int role,int index,MotionLink.Bound bound) {
        var motion=bound.motion();
        var stub=new SequenceMotion(motion.name(),motion.duration(),Map.of(),bound.link());
        if (template.code().startsWith(SequenceTemplate.PREFIX) && role==0) {
            var solo=SequenceTemplate.decode(template.code());
            return new PerformanceTemplate(template.name(),new SequenceTemplate(
                    replace(solo.recipe(),index,stub,false),solo.speed()).encode());
        }
        var ensemble=EnsembleTemplate.decode(template.code());
        var roles=new ArrayList<>(ensemble.roles());
        if (role<0 || role>=roles.size()) throw new IllegalArgumentException("Invalid role");
        var old=roles.get(role);
        roles.set(role,update(old,replace(old.recipe(),index,stub,old.link()!=null)));
        return new PerformanceTemplate(template.name(),new EnsembleTemplate(roles,ensemble.formation()).encode());
    }

    private static EnsembleTemplate.Role update(EnsembleTemplate.Role old,Recipe recipe) {
        return new EnsembleTemplate.Role(old.name(),recipe,old.speed(),old.delay(),old.gaze(),old.link());
    }

    private static Recipe replace(Recipe recipe,int index,SequenceMotion motion,boolean sync) {
        var steps=new ArrayList<>(recipe.sequence());
        if (index<0 || index>=steps.size() || steps.get(index).waiting())
            throw new IllegalArgumentException("请选择动作步骤");
        var previous=steps.get(index);
        var next=new Step("embedded",previous.speed(),previous.amplitude(),previous.hold(),previous.transition(),motion,null,previous.stepId());
        // Allocate only on an explicit bind. Resolving an installed template must be deterministic.
        if (previous.stepId()==null && motion.sourceLink()!=null) next=next.independentCopy();
        if (!sync && recipe.clock()!=null && next.duration()!=previous.duration())
            throw new IllegalArgumentException("独立分段变速序列需要相同时长的动作");
        steps.set(index,next);
        return new Recipe(recipe.preset(),recipe.amplitude(),recipe.repeats(),recipe.mirror(),recipe.seed(),
                recipe.fadeIn(),recipe.fadeOut(),steps,sync?null:recipe.clock());
    }

    static PerformanceTemplate resolve(PerformanceTemplate t,Function<MotionLink,SequenceMotion> lookup) {
        if (t.code().startsWith(SequenceTemplate.PREFIX)) {
            var solo=SequenceTemplate.decode(t.code());
            return new PerformanceTemplate(t.name(),new SequenceTemplate(resolve(solo.recipe(),lookup),solo.speed()).encode());
        }
        var group=EnsembleTemplate.decode(t.code());
        var roles=group.roles().stream().map(r->update(r,resolve(r.recipe(),lookup))).toList();
        return new PerformanceTemplate(t.name(),new EnsembleTemplate(roles,group.formation()).encode());
    }

    private static Recipe resolve(Recipe recipe,Function<MotionLink,SequenceMotion> lookup) {
        var steps=recipe.sequence();
        for (int i=0;i<steps.size();i++) {
            var stub=steps.get(i).embedded();
            if (stub==null || stub.sourceLink()==null) continue;
            var actual=lookup.apply(stub.sourceLink());
            if (actual.duration()!=stub.duration()) throw new IllegalArgumentException("Changed motion duration");
            recipe=replace(recipe,i,actual,false);
        }
        return recipe;
    }
}
