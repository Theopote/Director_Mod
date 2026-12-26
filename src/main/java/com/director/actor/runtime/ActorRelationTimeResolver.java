package com.director.actor.runtime;

import com.director.actor.ActorBehaviorCapabilities;
import com.director.timeline.model.entity.ActorRelationClip;
import com.director.timeline.playback.entity.EntitySample;
import java.util.*;
import java.util.function.BiFunction;

/** Resolves relation placement against samples at one explicit time, never preview entities. */
public final class ActorRelationTimeResolver {
    private ActorRelationTimeResolver() {}
    @FunctionalInterface public interface PlacementConstraint {
        org.joml.Vector3f project(UUID actor,float time,EntitySample sample,org.joml.Vector3f requested);
    }
    public static void resolveInto(UUID actor, EntitySample sample, float time, BiFunction<UUID,Float,EntitySample> source) {
        resolveInto(actor,sample,time,source,(id,at,value,requested)->requested);
    }
    public static void resolveInto(UUID actor, EntitySample sample, float time, BiFunction<UUID,Float,EntitySample> source,PlacementConstraint constraint) {
        resolveInto(actor,sample,time,source,constraint,(id,message)->{});
    }
    public static void resolveInto(UUID actor,EntitySample sample,float time,BiFunction<UUID,Float,EntitySample> source,
            PlacementConstraint constraint,java.util.function.BiConsumer<UUID,String> diagnostic) {
        if (actor==null || sample==null || !Float.isFinite(time)) return;
        var perf = ActorPerformanceMetrics.get();
        long relT0 = (perf.isEnabled() && sample.relationEnabled && sample.relationTargetActorId != null)
                ? System.nanoTime() : 0L;
        try { resolve(actor,sample,time,source,constraint,diagnostic,new HashSet<>()); }
        catch (Cycle ignored) { diagnostic.accept(actor,"关系链存在循环或超过 128 层，已使用自身轨道位置"); }
        finally {
            if (relT0 != 0L) {
                perf.relationEvalCount.incrementAndGet();
                perf.relationEvalNanos.addAndGet(System.nanoTime() - relT0);
            }
        }
    }
    private static void resolve(UUID actor,EntitySample sample,float time,BiFunction<UUID,Float,EntitySample> source,PlacementConstraint constraint,java.util.function.BiConsumer<UUID,String> diagnostic,Set<UUID> visiting) {
        if (!visiting.add(actor) || visiting.size()>128) throw new Cycle();
        try {
            if (!sample.relationEnabled || sample.relationTargetActorId==null || sample.relationType==null) return;
            ActorRelationClip.RelationType type;
            try { type=ActorRelationClip.RelationType.valueOf(sample.relationType); }
            catch(IllegalArgumentException invalid) {
                diagnostic.accept(actor,"无法识别的关系类型，已使用自身轨道位置");
                return;
            }
            if (!ActorBehaviorCapabilities.supportsRelation(type)) {
                diagnostic.accept(actor,"关系类型尚未实现，已使用自身轨道位置");
                return;
            }
            String invalid = null;
            if (!Float.isFinite(sample.relationDistance) || sample.relationDistance < .1f)
                invalid = "distance=" + sample.relationDistance;
            else if (!Float.isFinite(sample.relationAngle)) invalid = "angle=" + sample.relationAngle;
            else if (!Float.isFinite(sample.relationHeightOffset)) invalid = "height=" + sample.relationHeightOffset;
            else if (!Float.isFinite(sample.relationAngularSpeed) || Math.abs(sample.relationAngularSpeed) > 3600f)
                invalid = "angularSpeed=" + sample.relationAngularSpeed;
            else if (!Float.isFinite(sample.relationLocalTime)) invalid = "localTime=" + sample.relationLocalTime;
            if (invalid != null) {
                String key = "gui.director.actor.diagnostics.relation_invalid_fallback";
                String translated = com.director.i18n.ActorPropertyAdapterI18n.tr(key, invalid);
                diagnostic.accept(actor, translated.contains(invalid) ? translated : translated + " (" + invalid + ")");
                return;
            }
            var target=source.apply(sample.relationTargetActorId,time);
            if (target==null || !target.active || target.visibility<=.01f || !target.position.isFinite() || !target.rotation.isFinite()) {
                diagnostic.accept(actor,"关系目标缺失、未激活或无法显示，已使用自身轨道位置"); return;
            }
            resolve(sample.relationTargetActorId,target,time,source,constraint,diagnostic,visiting);
            if (target.visibility<=.01f) { sample.visibility=0; sample.speed=0; return; }
            float yaw=worldLookYaw(target);
            double angle = switch (type) {
                case FACE_TO_FACE, PASS_OBJECT -> yaw;
                case MIRROR -> yaw + sample.relationAngle;
                case FOLLOW -> yaw + 180d;
                case RELATIVE_POSITION -> sample.relationAngle;
                case CIRCLE_AROUND -> sample.relationAngle
                        + (double) sample.relationAngularSpeed * sample.relationLocalTime;
            };
            if (!Double.isFinite(angle)) {
                diagnostic.accept(actor, "关系类型缺少位置解析实现：" + type);
                return;
            }
            double radians=Math.toRadians(angle % 360d);
            var position=new org.joml.Vector3f(target.position.x-(float)Math.sin(radians)*sample.relationDistance,
                    target.position.y+sample.relationHeightOffset,target.position.z+(float)Math.cos(radians)*sample.relationDistance);
            if (!position.isFinite()) {
                diagnostic.accept(actor, "关系计算位置超出有限坐标范围");
                return;
            }
            position=constraint.project(actor,time,sample,position);
            if (position==null || !position.isFinite()) { sample.visibility=0; sample.speed=0; return; }
            sample.position.set(position);
            sample.rootControl = EntitySample.RootControl.RELATION;
            // Relation owns root placement: inherit target speed for visual gait; for CIRCLE_AROUND
            // include orbital linear speed so actors walk naturally around a stationary target.
            float inheritedSpeed = Float.isFinite(target.speed) ? Math.max(0f, target.speed) : 0f;
            if (type == ActorRelationClip.RelationType.CIRCLE_AROUND) {
                float orbitalSpeed = Math.abs((float) Math.toRadians(sample.relationAngularSpeed)) * sample.relationDistance;
                sample.speed = (float) Math.hypot(inheritedSpeed, orbitalSpeed);
            } else {
                sample.speed = inheritedSpeed;
            }
            // Re-run automatic WALK/RUN inference using the relation-resolved speed
            // (EntityClipSampler ran earlier when the follower's own speed was still 0).
            com.director.timeline.playback.entity.EntityClipSampler.resolveAutoAction(sample);
            float facingOffset = Float.isFinite(sample.relationFacingOffset) ? sample.relationFacingOffset : 0f;
            float baseYaw = switch (type) {
                case FOLLOW -> yaw;
                case FACE_TO_FACE, PASS_OBJECT -> yaw + 180f;
                case MIRROR -> 2f * (float) (angle % 360d) + 180f - yaw;
                case RELATIVE_POSITION -> target.rotation.x;
                case CIRCLE_AROUND -> sample.relationMaintainLookAt
                        ? (float) (angle % 360d) + 180f
                        : (sample.relationAngularSpeed == 0 ? sample.rotation.x
                        : (float) (angle % 360d) + (sample.relationAngularSpeed < 0 ? -90f : 90f));
            };
            sample.rotation.x = ((baseYaw + facingOffset) % 360f + 360f) % 360f;
            if (sample.relationMaintainLookAt && type!=ActorRelationClip.RelationType.RELATIVE_POSITION) {
                sample.lookAtEnabled=true; sample.lookAtMode="WORLD_POINT";
                float eye = target.standingEyeHeight;
                float scaleY = target.scale.y;
                if (!Float.isFinite(eye) || eye <= 0f) eye = com.director.actor.ActorEyeHeight.standing(null);
                if (!Float.isFinite(scaleY) || scaleY <= 0f) scaleY = 1f;
                float partFactor = Float.isFinite(sample.relationLookAtHeightFactor)
                        ? Math.clamp(sample.relationLookAtHeightFactor, 0f, 1.5f) : 1.0f;
                sample.lookAtPoint.set(target.position.x, target.position.y + eye * scaleY * partFactor, target.position.z);
                sample.lookAtStrength=Math.max(.85f,sample.lookAtStrength);
            }
        } finally { visiting.remove(actor); }
    }
    private static boolean worldLook(EntitySample s) {
        return s.lookAtEnabled && (s.lookAtMode==null || "WORLD_POINT".equals(s.lookAtMode))
                && s.lookAtPoint.isFinite() && Float.isFinite(s.lookAtStrength)
                && s.lookAtPoint.distance(s.position)>=.01f;
    }
    public static float worldLookYaw(EntitySample s) {
        if (!worldLook(s)) return s.rotation.x;
        var d=new org.joml.Vector3f(s.lookAtPoint).sub(s.position);
        float target=(float)Math.toDegrees(Math.atan2(d.z,d.x))-90;
        float delta=net.minecraft.util.math.MathHelper.wrapDegrees(target-s.rotation.x);
        return s.rotation.x+delta*Math.clamp(s.lookAtStrength,0f,1f);
    }
    private static final class Cycle extends RuntimeException {}
}
