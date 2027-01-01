package com.director.actor.animation.pack;

import com.director.actor.animation.ActorPerformance;
import com.director.actor.animation.SequenceMotion;
import com.director.actor.animation.asset.AnimationAsset;
import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** A portable reference only. Resolution always uses the installed pack, never a project ID lookup. */
public record MotionLink(String packId,String assetId,String fingerprint) {
    public static final String PREFIX="director:solo:link:1|";
    private static final Gson JSON=new Gson();

    public MotionLink {
        for (String id:List.of(packId,assetId))
            if (id.isBlank() || !id.equals(id.strip()) || id.length()>256 || id.chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("Invalid linked ID");
        if (packId.contains(">=") || !fingerprint.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Invalid motion reference");
    }

    public String encode() { return PREFIX+JSON.toJson(this); }

    public static MotionLink decode(String code) {
        if (!code.startsWith(PREFIX) || code.length()>4096) throw new IllegalArgumentException("Invalid motion link");
        try {
            var link=JSON.fromJson(code.substring(PREFIX.length()),MotionLink.class);
            if (!link.encode().equals(code)) throw new IllegalArgumentException();
            return link;
        } catch (RuntimeException e) { throw new IllegalArgumentException("Invalid motion link",e); }
    }

    static Bound bind(String packId,AnimationAsset asset) {
        var motion=SequenceMotion.capture(asset);
        var step=new ActorPerformance.Step(motion);
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,List.of(step));
        String code=new SequenceTemplate(recipe,1).encode();
        try {
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8));
            return new Bound(new MotionLink(packId,asset.id(),HexFormat.of().formatHex(digest)),code,motion);
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    record Bound(MotionLink link,String code,SequenceMotion motion) {}
}
