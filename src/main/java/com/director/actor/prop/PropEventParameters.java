package com.director.actor.prop;

import com.director.actor.Actor;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.rig.skeleton.HumanoidRig;
import com.director.timeline.model.entity.EntityActionClip.ActionType;
import java.util.*;

/** Shared typed contract for authoring and dispatch; unknown JSON metadata is preserved. */
public final class PropEventParameters {
    private static final String DEFAULT_ATTACH_PROP_ID = "iron_pickaxe";
    private static final String DEFAULT_SWITCH_PROP_ID = "iron_sword";

    public static final Set<String> GRIP_KEYS = Set.of(
            "gripEnabled", "gripWeight",
            "rightGripX", "rightGripY", "rightGripZ",
            "leftGripX", "leftGripY", "leftGripZ",
            "elbowPoleX", "elbowPoleY", "elbowPoleZ");

    public static final Set<String> HOLD_VISUAL_KEYS = Set.of(
            "offsetX", "offsetY", "offsetZ",
            "rotationX", "rotationY", "rotationZ",
            "propScale", "itemPose");

    public static final Set<String> THROW_KEYS = Set.of(
            "targetX", "targetY", "targetZ", "arcHeight", "flightTime");

    public static final Set<String> KNOWN_KEYS = Set.of(
            "slot", "oldSlot", "newSlot", "propId", "newPropId",
            "offsetX", "offsetY", "offsetZ",
            "rotationX", "rotationY", "rotationZ",
            "propScale", "itemPose",
            "targetX", "targetY", "targetZ", "arcHeight", "flightTime",
            "gripEnabled", "gripWeight",
            "rightGripX", "rightGripY", "rightGripZ",
            "leftGripX", "leftGripY", "leftGripZ",
            "elbowPoleX", "elbowPoleY", "elbowPoleZ");

    private PropEventParameters() {}
    public static boolean supports(ActionType type) {
        return type == ActionType.ATTACH_PROP || type == ActionType.DETACH_PROP
                || type == ActionType.SWITCH_PROP || type == ActionType.THROW_PROP;
    }

    /**
     * Seed params for a newly authored timeline prop event so Apply/validate succeed
     * without requiring the author to fill every field first.
     */
    public static Map<String, Object> authoringDefaults(ActionType type) {
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        if (!supports(type)) return params;
        ActorPropSlot slot = ActorPropSlot.MAIN_HAND;
        switch (type) {
            case ATTACH_PROP -> {
                params.put("slot", slot.name());
                params.put("propId", DEFAULT_ATTACH_PROP_ID);
                PropHoldDefaults.applyForced(params, slot,
                        PropRegistry.getInstance().get(DEFAULT_ATTACH_PROP_ID).orElse(null));
            }
            case DETACH_PROP -> params.put("slot", slot.name());
            case SWITCH_PROP -> {
                params.put("newSlot", slot.name());
                params.put("newPropId", DEFAULT_SWITCH_PROP_ID);
                PropHoldDefaults.applyForced(params, slot,
                        PropRegistry.getInstance().get(DEFAULT_SWITCH_PROP_ID).orElse(null));
            }
            case THROW_PROP -> {
                params.put("slot", slot.name());
                params.put("targetX", 0f);
                params.put("targetY", 1f);
                params.put("targetZ", 3f);
                params.put("arcHeight", 1.5f);
                params.put("flightTime", 0.8f);
            }
            default -> { }
        }
        return params;
    }

    /**
     * Transitions an existing event's parameter map to {@code nextType}:
     * preserves custom unknown metadata and compatible values (e.g. migrating slot/propId
     * between ATTACH_PROP and SWITCH_PROP), strips stale keys exclusive to other event types,
     * and fills any missing required defaults.
     */
    public static Map<String, Object> sanitizeForTypeSwitch(ActionType nextType, Map<String, Object> existing) {
        LinkedHashMap<String, Object> result = existing == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(existing);
        if (!supports(nextType)) {
            return result;
        }
        // Migrate slot / propId between ATTACH_PROP and SWITCH_PROP before stripping stale keys.
        if (nextType == ActionType.SWITCH_PROP) {
            if (!result.containsKey("newSlot") && result.get("slot") instanceof String s) result.put("newSlot", s);
            if (!result.containsKey("newPropId") && result.get("propId") instanceof String p) result.put("newPropId", p);
            result.remove("slot");
            result.remove("propId");
            THROW_KEYS.forEach(result::remove);
        } else {
            if (!result.containsKey("slot") && result.get("newSlot") instanceof String s) result.put("slot", s);
            if (nextType == ActionType.ATTACH_PROP
                    && !result.containsKey("propId") && result.get("newPropId") instanceof String p) {
                result.put("propId", p);
            }
            result.remove("oldSlot");
            result.remove("newSlot");
            result.remove("newPropId");
            if (nextType != ActionType.ATTACH_PROP) {
                result.remove("propId");
                HOLD_VISUAL_KEYS.forEach(result::remove);
                GRIP_KEYS.forEach(result::remove);
            }
            if (nextType != ActionType.THROW_PROP) {
                THROW_KEYS.forEach(result::remove);
            }
        }
        for (var entry : authoringDefaults(nextType).entrySet()) {
            result.putIfAbsent(entry.getKey(), entry.getValue());
        }
        // Clear grip keys if the active slot is not BOTH_HANDS.
        String activeSlotKey = nextType == ActionType.SWITCH_PROP ? "newSlot" : "slot";
        if (!"BOTH_HANDS".equals(result.get(activeSlotKey))) {
            GRIP_KEYS.forEach(result::remove);
        }
        return result;
    }
    public static boolean supportsSlot(Actor actor, ActorPropSlot slot, ActionType type) {
        return actor != null && slot != null && com.director.actor.ActorBehaviorCapabilities.supportsLegacyPose(actor)
                && (type != ActionType.THROW_PROP || slot == ActorPropSlot.MAIN_HAND
                    || slot == ActorPropSlot.OFF_HAND || slot == ActorPropSlot.BOTH_HANDS);
    }
    public static void validate(ActionType type, Map<String,Object> params) {
        if (!supports(type)) throw new IllegalArgumentException("此事件尚未接入演员运行时");
        requireFiniteMetadata(params,0);
        ActorGripSettings.from(params);
        if (type == ActionType.SWITCH_PROP) {
            slot(params, "newSlot"); prop(params, "newPropId");
            if (params.containsKey("oldSlot")) slot(params, "oldSlot");
        } else {
            slot(params, "slot");
            if (type == ActionType.ATTACH_PROP) prop(params, "propId");
        }
        if (type == ActionType.ATTACH_PROP || type == ActionType.SWITCH_PROP)
            for (String key : List.of("offsetX","offsetY","offsetZ","rotationX","rotationY","rotationZ"))
                if (params.containsKey(key)) number(params,key);
        if (type == ActionType.ATTACH_PROP || type == ActionType.SWITCH_PROP) {
            if (params.containsKey("propScale")) {
                double scale=number(params,"propScale");
                if (scale < .01f || scale > 10) throw new IllegalArgumentException("道具尺寸倍率范围为 0.01–10");
            }
            if (params.containsKey("itemPose")
                    && !"FIXED".equals(params.get("itemPose"))
                    && !"HAND".equals(params.get("itemPose"))
                    && !"HEAD".equals(params.get("itemPose")))
                throw new IllegalArgumentException("请选择固定、握持或头戴物品朝向");
        }
        if (type == ActionType.THROW_PROP) {
            number(params,"targetX"); number(params,"targetY"); number(params,"targetZ");
            if (params.containsKey("arcHeight") && number(params,"arcHeight") < 0)
                throw new IllegalArgumentException("投掷弧高必须非负");
            if (params.containsKey("flightTime") && number(params,"flightTime") <= 0)
                throw new IllegalArgumentException("飞行时长必须大于零");
        }
    }
    public static void validateActor(Actor actor, ActionType type, Map<String,Object> params) {
        validate(type,params);
        if(ActorGripSettings.from(params).enabled()) {
            var rig=actor==null?null:ActorRigCompatibility.resolveRig(actor).orElse(null);
            String key=type==ActionType.SWITCH_PROP?"newSlot":"slot";
            if(slot(params,key)!=ActorPropSlot.BOTH_HANDS || rig==null
                    || rig.findBoneIndex(com.director.actor.rig.skeleton.ArticulatedPlayerRig.LEFT_FOREARM)<0
                    || rig.findBoneIndex(com.director.actor.rig.skeleton.ArticulatedPlayerRig.RIGHT_FOREARM)<0)
                throw new IllegalArgumentException("双手抓握需要双手槽位及带肘关节的骨架");
        }
        for (String key : type == ActionType.SWITCH_PROP ? List.of("newSlot","oldSlot") : List.of("slot"))
            if (params.containsKey(key) && !supportsSlot(actor,slot(params,key),type))
                throw new IllegalArgumentException("当前演员或事件不支持此道具槽位");
    }
    public static ActorPropSlot slot(Map<String,Object> params, String key) {
        if (!(params.get(key) instanceof String value)) throw new IllegalArgumentException("缺少有效道具槽位："+key);
        try { return ActorPropSlot.valueOf(value); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("无效道具槽位："+key); }
    }
    private static void prop(Map<String,Object> params, String key) {
        if (!(params.get(key) instanceof String value) || PropRegistry.getInstance().get(value).isEmpty())
            throw new IllegalArgumentException("道具不存在："+key);
    }
    public static double number(Map<String,Object> params, String key) {
        if (!(params.get(key) instanceof Number value) || !Double.isFinite(value.doubleValue())
                || !Float.isFinite(value.floatValue())) throw new IllegalArgumentException("参数必须为有限数值："+key);
        return value.doubleValue();
    }
    private static void requireFiniteMetadata(Object value,int depth) {
        if (depth > 64) throw new IllegalArgumentException("事件参数嵌套过深");
        if (value instanceof Double d && !Double.isFinite(d) || value instanceof Float f && !Float.isFinite(f))
            throw new IllegalArgumentException("事件参数包含非有限数值");
        if (value instanceof Map<?,?> map) for (var item : map.values()) requireFiniteMetadata(item,depth+1);
        if (value instanceof List<?> list) for (var item : list) requireFiniteMetadata(item,depth+1);
    }
    @SuppressWarnings("unchecked")
    public static Map<String,Object> copy(Map<String,Object> source, boolean immutable) {
        return (Map<String,Object>) copyValue(source,immutable,0);
    }
    private static Object copyValue(Object value, boolean immutable, int depth) {
        if (depth > 64) throw new IllegalArgumentException("事件参数嵌套过深");
        if (value == null || value instanceof String || value instanceof Boolean || value instanceof Byte
                || value instanceof Short || value instanceof Integer || value instanceof Long || value instanceof Float
                || value instanceof Double || value instanceof java.math.BigDecimal || value instanceof java.math.BigInteger) return value;
        if (value instanceof Map<?,?> map) {
            var result = new LinkedHashMap<String,Object>();
            for (var entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) throw new IllegalArgumentException("事件参数键必须为字符串");
                result.put(key,copyValue(entry.getValue(),immutable,depth+1));
            }
            return immutable ? Collections.unmodifiableMap(result) : result;
        }
        if (value instanceof List<?> list) {
            var result = new ArrayList<>(); for (var item : list) result.add(copyValue(item,immutable,depth+1));
            return immutable ? Collections.unmodifiableList(result) : result;
        }
        throw new IllegalArgumentException("事件参数只支持 JSON 值");
    }
}
