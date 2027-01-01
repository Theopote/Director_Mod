package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance;
import com.director.actor.animation.pack.*;

record SoloTemplate(ActorPerformance.Recipe recipe,float speed) {
    SoloTemplate {
        if (!(speed>=.25f && speed<=4)) throw new IllegalArgumentException();
    }
    String encode() {
        if (recipe.customSteps()!=null) return new SequenceTemplate(recipe,speed).encode();
        if (recipe.clock()!=null) {
            var explicit=new ActorPerformance.Recipe(recipe.preset(),recipe.amplitude(),recipe.repeats(),
                    recipe.mirror(),recipe.seed(),recipe.fadeIn(),recipe.fadeOut(),recipe.sequence(),recipe.clock());
            return new SequenceTemplate(explicit,speed).encode();
        }
        return String.join("|","director:solo:1",recipe.preset().name(),""+speed,""+recipe.amplitude(),
                ""+recipe.repeats(),recipe.mirror()?"1":"0",""+recipe.seed(),""+recipe.fadeIn(),""+recipe.fadeOut());
    }
    static SoloTemplate decode(PerformanceTemplate t) {
        if (t.kind()!=PerformanceTemplate.Kind.SOLO) throw new IllegalArgumentException();
        if (t.linked()) t=GlobalAnimationPackStore.getInstance().resolveTemplate(t)
                .orElseThrow(()->new IllegalArgumentException("动作引用不可用"));
        if (t.code().startsWith(SequenceTemplate.PREFIX)) {
            var value=SequenceTemplate.decode(t.code());
            return new SoloTemplate(value.recipe(),value.speed());
        }
        var f=t.code().split("[|]",-1);
        return new SoloTemplate(new ActorPerformance.Recipe(ActorPerformance.valueOf(f[1]),Float.parseFloat(f[3]),
                Integer.parseInt(f[4]),f[5].equals("1"),Integer.parseInt(f[6]),Float.parseFloat(f[7]),
                Float.parseFloat(f[8])),Float.parseFloat(f[2]));
    }
}
