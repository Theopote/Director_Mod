package com.director.ui.actor.pose;

import com.director.actor.animation.pack.PerformanceTemplate;
import com.director.timeline.model.entity.EntityAnimationClip.Formation;

/** Existing actors are chosen locally. Never serialize project coordinates or identity. */
record CrowdCastTemplate(ActorCrowd.Settings settings,Focus focus,float strength,Formation layout) {
    enum Focus { NONE,CAMERA,ACTOR }

    String encode() {
        var s=settings;
        String base=String.join("|","director:cast:1",s.scene().name(),""+s.seed(),""+s.delay(),
                ""+s.variation(),""+s.speed(),""+s.repeats(),s.mix()?"1":"0",focus.name(),""+strength);
        if (layout==null) return base;
        var f=layout;
        return String.join("|",base,f.shape(),""+f.spacing(),""+f.clearance(),""+f.seed(),
                ""+f.yaw(),f.faceCenter()?"1":"0",""+f.entrance(),""+f.exit(),""+f.stagger(),f.avoidance()?"1":"0");
    }

    static CrowdCastTemplate decode(String code) {
        var t=new PerformanceTemplate("Cast",code);
        if (t.kind()!=PerformanceTemplate.Kind.CAST) throw new IllegalArgumentException("请选择群演编排模板");
        var f=code.split("[|]",-1);
        var s=new ActorCrowd.Settings(ActorCrowd.Scene.valueOf(f[1]),Integer.parseInt(f[2]),
                Float.parseFloat(f[3]),Float.parseFloat(f[4]),Float.parseFloat(f[5]),Integer.parseInt(f[6]),f[7].equals("1"));
        var layout=f.length==10?null:new Formation(f[10],Float.parseFloat(f[11]),Float.parseFloat(f[12]),
                Integer.parseInt(f[13]),0,0,0,Float.parseFloat(f[14]),f[15].equals("1"),
                Float.parseFloat(f[16]),Float.parseFloat(f[17]),Float.parseFloat(f[18]),f[19].equals("1"));
        return new CrowdCastTemplate(s,Focus.valueOf(f[8]),Float.parseFloat(f[9]),layout);
    }
}
