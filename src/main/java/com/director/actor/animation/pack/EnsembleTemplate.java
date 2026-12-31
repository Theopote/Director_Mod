package com.director.actor.animation.pack;

import com.director.actor.animation.ActorPerformance;
import com.google.gson.Gson;
import java.util.List;

/** Roles refer to each other by position. Actor bindings never leave the project. */
public record EnsembleTemplate(List<Role> roles,Formation formation) {
    public EnsembleTemplate(List<Role> roles) { this(roles,null); }
    public enum Shape { LINE, COLUMN, RING }
    public record Formation(Shape shape,float spacing,float yaw,boolean faceCenter) {
        public Formation {
            if (shape==null || !(spacing>=1 && spacing<=12 && yaw>=-180 && yaw<=180))
                throw new IllegalArgumentException("Invalid ensemble formation");
        }
    }
    public static final String PREFIX="director:ensemble:1|";
    private static final Gson JSON=new Gson();

    public record Role(String name,ActorPerformance.Recipe recipe,float speed,float delay,int gaze) {
        public Role {
            if (name.isBlank() || name.length()>128 || name.chars().anyMatch(Character::isISOControl)
                    || !(speed>=.25f && speed<=4 && delay>=0 && delay<=60))
                throw new IllegalArgumentException("Invalid role");
            if (recipe.customSteps()!=null) new SequenceTemplate(recipe,speed);
        }
        public float end() { return delay+recipe.duration()/speed; }
    }

    public EnsembleTemplate {
        roles=List.copyOf(roles);
        if (roles.size()<2 || roles.size()>8) throw new IllegalArgumentException("Invalid cast size");
        for (int i=0;i<roles.size();i++) {
            int gaze=roles.get(i).gaze();
            if (gaze==i || gaze< -1 || gaze>=roles.size()) throw new IllegalArgumentException("Invalid gaze role");
        }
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
