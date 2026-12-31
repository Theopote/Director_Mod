package com.director.actor.animation.pack;

import com.director.actor.animation.ActorPerformance;
import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;

/** Portable solo sequence. Local staging and world coordinates never enter the payload. */
public record SequenceTemplate(ActorPerformance.Recipe recipe,float speed) {
    public static final String PREFIX="director:solo:2|";
    private static final Gson JSON=new Gson();
    private static final int LIMIT=512*1024;

    public SequenceTemplate {
        if (recipe.customSteps()==null || !(speed>=.25f && speed<=4))
            throw new IllegalArgumentException("Invalid sequence");
        int keys=0;
        for (var step:recipe.sequence()) {
            if (step.destination()!=null && !step.destination().relative())
                throw new IllegalArgumentException("World destination");
            if (step.embedded()!=null)
                for (var channel:step.embedded().channels().values()) keys+=channel.size();
        }
        if (keys*recipe.repeats()>4096) throw new IllegalArgumentException("Too many embedded keys");
    }

    public String encode() {
        String code=PREFIX+JSON.toJson(this);
        checkSize(code);
        return code;
    }

    private static void checkSize(String code) {
        if (code.length()>LIMIT || code.getBytes(StandardCharsets.UTF_8).length>LIMIT)
            throw new IllegalArgumentException("Sequence too large");
    }

    public static SequenceTemplate decode(String code) {
        checkSize(code);
        if (!code.startsWith(PREFIX)) throw new IllegalArgumentException("Unknown sequence version");
        try {
            var value=JSON.fromJson(code.substring(PREFIX.length()),SequenceTemplate.class);
            // Reject ignored fields, missing parameters and implicit type conversions.
            if (!value.encode().equals(code)) throw new IllegalArgumentException();
            return value;
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("Invalid sequence template",invalid);
        }
    }
}
