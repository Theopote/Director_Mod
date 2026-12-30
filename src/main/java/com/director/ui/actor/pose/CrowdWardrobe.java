package com.director.ui.actor.pose;

import com.director.actor.*;
import java.util.*;

/** A portable wardrobe stores choices, never actor UUIDs or local skin paths. */
record CrowdWardrobe(Cast cast,boolean skins,float heightSpread,Gear gear,int seed) {
    enum Cast {
        PLAYERS(ActorType.PLAYER), UNDEAD(ActorType.ZOMBIE,ActorType.SKELETON),
        MIXED(ActorType.PLAYER,ActorType.ZOMBIE,ActorType.SKELETON);
        final List<ActorType> types;
        Cast(ActorType... types) { this.types=List.of(types); }
    }
    enum Gear {
        NONE(), WORK("iron_pickaxe","iron_shovel","iron_axe","iron_hoe"),
        GUARD("iron_sword","wooden_sword","bow"), TORCH("torch");
        final List<String> items;
        Gear(String... items) { this.items=List.of(items); }
    }
    record Skin(String path,Actor.PlayerModel model) {}
    record Look(ActorType type,Skin skin,float scale,String prop) {}
    static final CrowdWardrobe DEFAULT=new CrowdWardrobe(Cast.PLAYERS,false,0,Gear.NONE,42);
    CrowdWardrobe {
        if (cast==null || gear==null || !(heightSpread>=0 && heightSpread<=.2f) || seed<0 || seed>9999)
            throw new IllegalArgumentException("外观模板参数无效");
    }
    static List<Skin> pool(ActorRegistry registry) {
        return registry.getAllActors().stream().filter(a->a.getType()==ActorType.PLAYER && a.getSkinFileName()!=null)
                .map(a->new Skin(a.getSkinFileName(),a.getPlayerModel())).distinct()
                .sorted(Comparator.comparing(Skin::path).thenComparing(Skin::model)).toList();
    }
    private static <T> List<T> distribute(List<T> source,int count,long seed) {
        var result=new ArrayList<T>();
        if (source.isEmpty()) return result;
        var rng=new Random(seed);
        var bag=new ArrayList<>(source);
        while (result.size()<count) {
            Collections.shuffle(bag,rng);
            result.addAll(bag);
        }
        return result;
    }
    List<Look> assign(int count,List<Skin> pool) {
        if (skins && cast!=Cast.UNDEAD && pool.isEmpty()) throw new IllegalArgumentException("请先为玩家演员导入皮肤");
        var types=distribute(cast.types,count,seed*1000003L);
        var faces=distribute(skins ? pool : List.<Skin>of(),count,seed*2000003L);
        var items=distribute(gear.items,count,seed*3000017L);
        var rng=new SplittableRandom(seed);
        var looks=new ArrayList<Look>();
        int face=0;
        for (int i=0;i<count;i++) {
            var type=types.get(i);
            var skin=type==ActorType.PLAYER && !faces.isEmpty() ? faces.get(face++) : null;
            looks.add(new Look(type,skin,1+(2*rng.nextFloat()-1)*heightSpread,items.isEmpty()?null:items.get(i)));
        }
        return List.copyOf(looks);
    }
    String encode() {
        return "director:wardrobe:1|"+cast+"|"+(skins?1:0)+"|"+heightSpread+"|"+gear+"|"+seed;
    }
    static CrowdWardrobe decode(String raw) {
        if (raw==null || raw.length()>128) throw new IllegalArgumentException();
        String[] f=raw.strip().split("[|]",-1);
        if (f.length!=6 || !f[0].equals("director:wardrobe:1") || !Set.of("0","1").contains(f[2]))
            throw new IllegalArgumentException();
        return new CrowdWardrobe(Cast.valueOf(f[1]),f[2].equals("1"),Float.parseFloat(f[3]),Gear.valueOf(f[4]),Integer.parseInt(f[5]));
    }
}
