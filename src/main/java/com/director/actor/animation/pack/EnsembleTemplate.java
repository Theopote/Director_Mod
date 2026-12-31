package com.director.actor.animation.pack;

import com.director.actor.animation.ActorPerformance;
import com.google.gson.Gson;
import java.util.List;

/** Roles refer to each other by position. Actor bindings never leave the project. */
public record EnsembleTemplate(List<Role> roles,Formation formation) {
    public EnsembleTemplate(List<Role> roles) { this(roles,null); }
    public enum Shape { LINE, COLUMN, RING, CUSTOM }
    public record Offset(float x,float z,float yaw) {
        public Offset {
            if (!(Math.abs(x)<=128 && Math.abs(z)<=128 && Math.abs(yaw)<=180))
                throw new IllegalArgumentException("Invalid role offset");
        }
    }
    public record Formation(Shape shape,float spacing,float yaw,boolean faceCenter,List<Offset> offsets,Boolean terrain) {
        public Formation(Shape shape,float spacing,float yaw,boolean faceCenter) {
            this(shape,spacing,yaw,faceCenter,null,null);
        }
        public boolean grounded() { return Boolean.TRUE.equals(terrain); }
        public Formation {
            if (shape==Shape.CUSTOM) {
                offsets=List.copyOf(offsets);
                if (offsets.size()<2 || offsets.size()>8 || faceCenter)
                    throw new IllegalArgumentException("Invalid custom formation");
            } else if (offsets!=null) throw new IllegalArgumentException("Unexpected role offsets");
            if (Boolean.FALSE.equals(terrain)) terrain=null;
            if (shape==null || !(spacing>=1 && spacing<=12 && yaw>=-180 && yaw<=180))
                throw new IllegalArgumentException("Invalid ensemble formation");
        }
    }
    public static final String PREFIX="director:ensemble:1|";
    private static final Gson JSON=new Gson();

    public record Point(int cue,float progress,int response,float phase,float offset) {
        public Point {
            if (cue<0 || response<0 || !(progress>=0 && progress<=1 && phase>=0 && phase<=1 && Math.abs(offset)<=60))
                throw new IllegalArgumentException("Invalid ensemble cue");
        }
        public float trigger(Role source) {
            if (cue>=source.recipe.sequence().size()) throw new IllegalArgumentException("Missing ensemble cue");
            return source.recipe.cueTime(cue,progress);
        }
        public float local(Role target) {
            if (response>=target.recipe.sequence().size()) throw new IllegalArgumentException("Missing ensemble cue");
            return target.recipe.cueTime(response,phase);
        }
    }

    /** Only earlier roles may drive a response, so one forward pass resolves the whole cast. */
    public record Link(int leader,int cue,float progress,int response,float phase,float offset,Point second) {
        public Link(int leader,int cue,float progress,int response,float phase,float offset) {
            this(leader,cue,progress,response,phase,offset,null);
        }
        public Link {
            if (leader<0 || leader>=7) throw new IllegalArgumentException("Invalid ensemble leader");
            new Point(cue,progress,response,phase,offset);
        }
        public Point first() { return new Point(cue,progress,response,phase,offset); }
        public Link withPoints(Point a,Point b) {
            return new Link(leader,a.cue,a.progress,a.response,a.phase,a.offset,b);
        }
        public Role resolve(Role source,Role target) {
            var first=first();
            float trigger=first.trigger(source),local=first.local(target),speed=target.speed;
            if (second!=null) {
                float gap=second.trigger(source)-trigger;
                float interval=gap/source.speed+(second.offset-offset);
                float distance=second.local(target)-local;
                if (!(gap>0 && interval>0 && distance>0))
                    throw new IllegalArgumentException("Reversed ensemble cues");
                speed=distance/interval;
                if (!(speed>=.249999f && speed<=4.00001f))
                    throw new IllegalArgumentException("Invalid linked speed");
                speed=Math.clamp(speed,.25f,4f);
            }
            float delay=source.delay+trigger/source.speed+offset-local/speed;
            if (delay<0 && delay>-.00001f) delay=0;
            return new Role(target.name,target.recipe,speed,delay,target.gaze,this);
        }
    }

    public record Role(String name,ActorPerformance.Recipe recipe,float speed,float delay,int gaze,Link link) {
        public Role(String name,ActorPerformance.Recipe recipe,float speed,float delay,int gaze) {
            this(name,recipe,speed,delay,gaze,null);
        }
        public Role linked(Link value) { return new Role(name,recipe,speed,delay,gaze,value); }
        public Role {
            if (name.isBlank() || name.length()>128 || name.chars().anyMatch(Character::isISOControl)
                    || !(speed>=.25f && speed<=4 && delay>=0 && delay<=60))
                throw new IllegalArgumentException("Invalid role");
            if (recipe.customSteps()!=null) new SequenceTemplate(recipe,speed);
        }
        public float end() { return delay+recipe.duration()/speed; }
    }

    public EnsembleTemplate {
        roles=new java.util.ArrayList<>(roles);
        if (formation!=null && formation.offsets()!=null && formation.offsets().size()!=roles.size())
            throw new IllegalArgumentException("Role count does not match formation");
        if (roles.size()<2 || roles.size()>8) throw new IllegalArgumentException("Invalid cast size");
        for (int i=0;i<roles.size();i++) {
            var role=roles.get(i);
            var link=role.link;
            if (link!=null) {
                if (link.leader>=i) throw new IllegalArgumentException("Invalid ensemble leader");
                roles.set(i,link.resolve(roles.get(link.leader),role));
            }
            int gaze=roles.get(i).gaze();
            if (gaze==i || gaze< -1 || gaze>=roles.size()) throw new IllegalArgumentException("Invalid gaze role");
        }
        roles=List.copyOf(roles);
    }

    public String encode() {
        String code=PREFIX+JSON.toJson(this);
        checkSize(code);
        return code;
    }
    private static void checkSize(String code) {
        if (code.length()>1048576 || code.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>1048576)
            throw new IllegalArgumentException("Ensemble too large");
    }
    public static EnsembleTemplate decode(String code) {
        checkSize(code);
        if (!code.startsWith(PREFIX)) throw new IllegalArgumentException("Invalid ensemble version");
        try {
            var value=JSON.fromJson(code.substring(PREFIX.length()),EnsembleTemplate.class);
            if (!value.encode().equals(code)) throw new IllegalArgumentException();
            return value;
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("Invalid ensemble",invalid);
        }
    }
}
