package com.director.actor.animation.pack;

import java.util.Set;

/** Portable panel settings only. No resource paths, project IDs or executable commands. */
public record PerformanceTemplate(String name,String code) {
    public enum Kind { DUET, CROWD, WARDROBE, CAST, SOLO, ENSEMBLE }

    public PerformanceTemplate {
        if (name==null || name.isBlank() || name.length()>128 || name.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid template name");
        name=name.strip();
        if (code!=null && code.startsWith(SequenceTemplate.PREFIX)) SequenceTemplate.decode(code);
        else if (code!=null && code.startsWith(EnsembleTemplate.PREFIX)) EnsembleTemplate.decode(code);
        else if (code!=null && code.startsWith(MotionLink.PREFIX)) MotionLink.decode(code);
        else validateLegacy(code);
    }

    // Sequence and ensemble JSON is canonical. Quoted text inside a string is escaped.
    public boolean linked() { return code.startsWith(MotionLink.PREFIX) || code.contains("\"sourceLink\":"); }

    public java.util.List<MotionLink> sources() {
        if (code.startsWith(MotionLink.PREFIX)) return java.util.List.of(MotionLink.decode(code));
        if (!linked()) return java.util.List.of();
        return StepLinks.targets(this).stream().map(StepLinks.Target::source)
                .filter(java.util.Objects::nonNull).distinct().toList();
    }

    public String preferenceKey() {
        return linked() || code.startsWith(SequenceTemplate.PREFIX) || code.startsWith(EnsembleTemplate.PREFIX)
                ? code.substring(0,code.indexOf('|')+1)+java.util.UUID.nameUUIDFromBytes(code.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                : code;
    }

    private static void validateLegacy(String code) {
        if (code==null || code.length()>384) throw invalid();
        String[] f=code.split("[|]",-1);
        switch (f[0]) {
            case "director:solo:1" -> {
                if (f.length!=9) throw invalid();
                com.director.actor.animation.ActorPerformance.valueOf(f[1]);
                number(f[2],.25f,4); number(f[3],.1f,1.5f); integer(f[4],1,8);
                one(f[5],"0","1"); integer(f[6],0,9999); number(f[7],0,2); number(f[8],0,2);
            }
            case "director:duet:1" -> {
                if (f.length!=6 || code.length()>160) throw invalid();
                one(f[1],"HELLO","TALK","GOODBYE");
                number(f[2],.25f,4); number(f[3],0,2);
                one(f[4],"A","B"); one(f[5],"0","1");
            }
            case "director:wardrobe:1" -> wardrobe(code);
            case "director:cast:1" -> {
                if (f.length!=10 && f.length!=20) throw invalid();
                one(f[1],"CHEER","AUDIENCE","PARTY");
                integer(f[2],0,9999); number(f[3],0,5); number(f[4],0,.5f);
                number(f[5],.25f,4); integer(f[6],1,8); one(f[7],"0","1");
                one(f[8],"NONE","CAMERA","ACTOR"); number(f[9],.05f,1);
                if (f.length==20) {
                    one(f[10],"GRID","RING","SCATTER");
                    number(f[11],1,6); number(f[12],1,16); integer(f[13],0,9999);
                    number(f[14],-180,180); one(f[15],"0","1");
                    transit(f,16);
                }
            }
            case "director:crowd:1","director:crowd:2" -> {
                boolean moving=f[0].endsWith(":2");
                if (f.length!=(moving?24:19)) throw invalid();
                if (moving) {
                    transit(f,19);
                    number(f[23],1,16);
                    if (Float.parseFloat(f[19])+Float.parseFloat(f[20])>=Float.parseFloat(f[12])) throw invalid();
                }
                one(f[1],"MARKET","FESTIVITY","AUDIENCE","WORK");
                one(f[2],"NONE","CENTER","CAMERA");
                integer(f[3],0,9999); number(f[4],.25f,4); number(f[5],0,5); integer(f[6],1,8);
                one(f[7],"GRID","RING","SCATTER");
                integer(f[8],2,64); number(f[9],1,6); number(f[10],1,16);
                integer(f[11],0,9999); number(f[12],1,600);
                wardrobe(String.join("|",java.util.Arrays.copyOfRange(f,13,19)));
            }
            default -> throw invalid();
        }
    }
    private static void transit(String[] f,int i) {
        number(f[i],0,30); number(f[i+1],0,30);
        number(f[i+2],0,.75f); one(f[i+3],"0","1");
    }
    public Kind kind() {
        if (code.startsWith(EnsembleTemplate.PREFIX)) return Kind.ENSEMBLE;
        if (code.startsWith("director:solo:")) return Kind.SOLO;
        if (code.startsWith("director:cast:")) return Kind.CAST;
        if (code.startsWith("director:duet:")) return Kind.DUET;
        return code.startsWith("director:crowd:") ? Kind.CROWD : Kind.WARDROBE;
    }
    private static void wardrobe(String code) {
        String[] f=code.split("[|]",-1);
        if (f.length!=6 || code.length()>128 || !"director:wardrobe:1".equals(f[0])) throw invalid();
        one(f[1],"PLAYERS","UNDEAD","MIXED"); one(f[2],"0","1");
        number(f[3],0,.2f); one(f[4],"NONE","WORK","GUARD","TORCH"); integer(f[5],0,9999);
    }
    private static void integer(String s,int min,int max) {
        int n=Integer.parseInt(s);
        if (n<min || n>max) throw invalid();
    }
    private static void number(String s,float min,float max) {
        float n=Float.parseFloat(s);
        if (!(n>=min && n<=max)) throw invalid();
    }
    private static void one(String value,String... allowed) {
        if (!Set.of(allowed).contains(value)) throw invalid();
    }
    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid or unsupported performance template");
    }
}
