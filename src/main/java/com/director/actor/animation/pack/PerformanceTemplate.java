package com.director.actor.animation.pack;

import java.util.Set;

/** Portable panel settings only. No resource paths, project IDs or executable commands. */
public record PerformanceTemplate(String name,String code) {
    public enum Kind { DUET, CROWD, WARDROBE }

    public PerformanceTemplate {
        if (name==null || name.isBlank() || name.length()>128 || name.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid template name");
        name=name.strip();
        if (code==null || code.length()>384) throw invalid();
        String[] f=code.split("[|]",-1);
        switch (f[0]) {
            case "director:duet:1" -> {
                if (f.length!=6 || code.length()>160) throw invalid();
                one(f[1],"HELLO","TALK","GOODBYE");
                number(f[2],.25f,4); number(f[3],0,2);
                one(f[4],"A","B"); one(f[5],"0","1");
            }
            case "director:wardrobe:1" -> wardrobe(code);
            case "director:crowd:1" -> {
                if (f.length!=19) throw invalid();
                one(f[1],"MARKET","FESTIVITY","AUDIENCE","WORK");
                one(f[2],"NONE","CENTER","CAMERA");
                integer(f[3],0,9999); number(f[4],.25f,4); number(f[5],0,5); integer(f[6],1,8);
                one(f[7],"GRID","RING","SCATTER");
                integer(f[8],2,64); number(f[9],1,6); number(f[10],1,16);
                integer(f[11],0,9999); number(f[12],1,600);
                wardrobe(code.split("[|]",14)[13]);
            }
            default -> throw invalid();
        }
    }
    public Kind kind() {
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
