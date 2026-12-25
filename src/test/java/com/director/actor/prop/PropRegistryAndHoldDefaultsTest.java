package com.director.actor.prop;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;

import static org.junit.jupiter.api.Assertions.*;

/** Prop catalog resolution + default hold poses. */
class PropRegistryAndHoldDefaultsTest {

    @Test
    void builtinsIncludeIronPickaxeAndResolveByShortOrFullId() {
        var registry = PropRegistry.getInstance();
        assertTrue(registry.get("iron_pickaxe").isPresent());
        assertEquals(PropVisualType.ITEM, registry.get("iron_pickaxe").orElseThrow().getVisualType());
        assertEquals("minecraft:iron_pickaxe", registry.get("iron_pickaxe").orElseThrow().getBlockStateId());
        // Full id maps to the same builtin via path.
        assertEquals(registry.get("iron_pickaxe").orElseThrow().getId(),
                registry.get("minecraft:iron_pickaxe").orElseThrow().getId());
        assertTrue(registry.get("stone").isPresent());
        assertEquals(PropVisualType.BLOCK, registry.get("stone").orElseThrow().getVisualType());
    }

    @Test
    void suggestFindsPickaxeByQuery() {
        var hits = PropRegistry.getInstance().suggest("pickaxe", 20);
        assertFalse(hits.isEmpty());
        assertTrue(hits.stream().anyMatch(d -> d.getId().contains("pickaxe")
                || (d.getBlockStateId() != null && d.getBlockStateId().contains("pickaxe"))));
    }

    @Test
    void holdDefaultsDifferForToolVsBlockAndMirrorOffHand() {
        var pick = PropRegistry.getInstance().get("iron_pickaxe").orElseThrow();
        var stone = PropRegistry.getInstance().get("stone").orElseThrow();
        var main = PropHoldDefaults.forHold(ActorPropSlot.MAIN_HAND, pick);
        var off = PropHoldDefaults.forHold(ActorPropSlot.OFF_HAND, pick);
        assertEquals("HAND", main.itemPose());
        assertEquals(main.itemPose(), off.itemPose());
        assertEquals(-main.rotationZ(), off.rotationZ(), 1e-4f,
                "Off-hand melee tool should mirror Z rotation relative to main hand");
        var blockHand = PropHoldDefaults.forHold(ActorPropSlot.MAIN_HAND, stone);
        assertEquals("FIXED", blockHand.itemPose());
        assertTrue(blockHand.propScale() < 1f);
        assertTrue(PropHoldDefaults.looksLikeHandheldTool("minecraft:iron_pickaxe"));
        assertFalse(PropHoldDefaults.looksLikeHandheldTool("minecraft:stone"));
    }

    @Test
    void semanticCategoriesAndHoldPresetsCalibrateBackHeadJuggleAndReverseGrip() {
        var sword = new PropDescriptor("iron_sword", "Iron Sword", PropVisualType.ITEM, "minecraft:iron_sword");
        var shield = new PropDescriptor("shield", "Shield", PropVisualType.ITEM, "minecraft:shield");
        var snowball = new PropDescriptor("snowball", "Snowball", PropVisualType.ITEM, "minecraft:snowball");
        var helmet = new PropDescriptor("iron_helmet", "Iron Helmet", PropVisualType.ITEM, "minecraft:iron_helmet");

        var backSword = PropHoldDefaults.forHold(ActorPropSlot.BACK, sword);
        assertEquals("FIXED", backSword.itemPose());
        assertEquals(45f, backSword.rotationZ(), 1e-4f);
        assertTrue(backSword.offsetZ() < 0f, "Back weapon should sit behind torso");

        var backShield = PropHoldDefaults.forHold(ActorPropSlot.BACK, shield);
        assertEquals(0f, backShield.rotationZ(), 1e-4f);
        assertTrue(backShield.offsetZ() < 0f);

        var palmBall = PropHoldDefaults.forHold(ActorPropSlot.MAIN_HAND, snowball);
        assertEquals("FIXED", palmBall.itemPose());
        assertTrue(palmBall.propScale() < 1f);

        var headHelmet = PropHoldDefaults.forHold(ActorPropSlot.HEAD, helmet);
        assertEquals("HEAD", headHelmet.itemPose());

        var params = new LinkedHashMap<String, Object>();
        params.put("slot", "MAIN_HAND");
        params.put("propId", "iron_sword");
        PropHoldDefaults.applyForced(params, ActorPropSlot.MAIN_HAND, sword);
        assertTrue(PropHoldDefaults.matchesPose(params, PropHoldDefaults.forHold(ActorPropSlot.MAIN_HAND, sword)));
        params.put("offsetX", 0.5f);
        assertFalse(PropHoldDefaults.matchesPose(params, PropHoldDefaults.forHold(ActorPropSlot.MAIN_HAND, sword)));

        for (var preset : PropHoldDefaults.HoldPreset.values()) {
            var p = new LinkedHashMap<String, Object>();
            p.put("slot", "MAIN_HAND");
            p.put("propId", "iron_sword");
            PropHoldDefaults.applyPose(p, PropHoldDefaults.poseForPreset(preset, ActorPropSlot.MAIN_HAND, sword));
            assertDoesNotThrow(() -> PropEventParameters.validate(
                    com.director.timeline.model.entity.EntityActionClip.ActionType.ATTACH_PROP, p), preset.name());
        }

        // Switching MAIN_HAND <-> OFF_HAND mirrors even custom-tweaked offsets/rotations.
        var custom = new LinkedHashMap<String, Object>();
        custom.put("slot", "MAIN_HAND");
        custom.put("propId", "iron_sword");
        custom.put("offsetX", 0.08f);
        custom.put("offsetY", 0.03f);
        custom.put("rotationX", -15f);
        custom.put("rotationY", 12f);
        custom.put("rotationZ", -80f);
        custom.put("propScale", 1.1f);
        custom.put("itemPose", "HAND");
        PropHoldDefaults.adaptForSlotChange(custom, ActorPropSlot.MAIN_HAND, ActorPropSlot.OFF_HAND, sword);
        assertEquals(-0.08f, ((Number) custom.get("offsetX")).floatValue(), 1e-4f);
        assertEquals(0.03f, ((Number) custom.get("offsetY")).floatValue(), 1e-4f);
        assertEquals(-12f, ((Number) custom.get("rotationY")).floatValue(), 1e-4f);
        assertEquals(80f, ((Number) custom.get("rotationZ")).floatValue(), 1e-4f);

        // Switching across body regions (OFF_HAND -> BACK) recalibrates to back pose.
        PropHoldDefaults.adaptForSlotChange(custom, ActorPropSlot.OFF_HAND, ActorPropSlot.BACK, sword);
        assertEquals(45f, ((Number) custom.get("rotationZ")).floatValue(), 1e-4f);
        assertEquals(180f, ((Number) custom.get("rotationY")).floatValue(), 1e-4f);
        assertEquals("FIXED", custom.get("itemPose"));
    }

    @Test
    void applyMissingDoesNotOverwriteAuthoredOffsets() {
        var params = new LinkedHashMap<String, Object>();
        params.put("slot", "MAIN_HAND");
        params.put("propId", "iron_pickaxe");
        params.put("offsetX", 1.5f);
        var pick = PropRegistry.getInstance().get("iron_pickaxe").orElseThrow();
        PropHoldDefaults.applyMissing(params, ActorPropSlot.MAIN_HAND, pick);
        assertEquals(1.5f, ((Number) params.get("offsetX")).floatValue(), 1e-4f);
        assertTrue(params.containsKey("itemPose"));
        assertEquals("HAND", params.get("itemPose"));
    }

    @Test
    void authoringDefaultsValidateForAllPropEventTypes() {
        for (var type : new com.director.timeline.model.entity.EntityActionClip.ActionType[] {
                com.director.timeline.model.entity.EntityActionClip.ActionType.ATTACH_PROP,
                com.director.timeline.model.entity.EntityActionClip.ActionType.DETACH_PROP,
                com.director.timeline.model.entity.EntityActionClip.ActionType.SWITCH_PROP,
                com.director.timeline.model.entity.EntityActionClip.ActionType.THROW_PROP
        }) {
            var params = PropEventParameters.authoringDefaults(type);
            assertDoesNotThrow(() -> PropEventParameters.validate(type, params), type.name());
        }
        var attach = PropEventParameters.authoringDefaults(
                com.director.timeline.model.entity.EntityActionClip.ActionType.ATTACH_PROP);
        assertEquals("iron_pickaxe", attach.get("propId"));
        assertEquals("MAIN_HAND", attach.get("slot"));
        assertEquals("HAND", attach.get("itemPose"));
    }

    @Test
    void samplerDefaultsToolItemPoseWithoutInventingOffsets() {
        var track = new com.director.timeline.model.entity.ActorTrack();
        var spawn = new com.director.timeline.model.entity.EntitySpawnClip("S", 0, 10);
        track.addClip(spawn);
        var attach = new com.director.timeline.model.entity.EntityActionClip("A", 1, 1.1f);
        attach.setActionType(com.director.timeline.model.entity.EntityActionClip.ActionType.ATTACH_PROP);
        attach.setParams(java.util.Map.of("slot", "MAIN_HAND", "propId", "iron_pickaxe"));
        track.addClip(attach);
        var held = ActorPropTimelineSampler.heldAt(track, 2f);
        assertTrue(held.containsKey(ActorPropSlot.MAIN_HAND));
        var att = held.get(ActorPropSlot.MAIN_HAND);
        assertEquals("iron_pickaxe", att.propId());
        assertEquals("HAND", att.itemPose());
        assertEquals(0f, att.x(), 1e-4f);
        assertEquals(0f, att.y(), 1e-4f);
        assertEquals(0f, att.z(), 1e-4f);
    }

    @Test
    void sanitizeForTypeSwitchStripsStaleKeysAndMigratesCompatibleFields() {
        var initial = new java.util.LinkedHashMap<String, Object>();
        initial.put("slot", "BOTH_HANDS");
        initial.put("propId", "iron_sword");
        initial.put("gripEnabled", true);
        initial.put("gripWeight", 0.8f);
        initial.put("customTag", "keep-me");

        // ATTACH_PROP -> SWITCH_PROP: migrates slot/propId to newSlot/newPropId, keeps grip on BOTH_HANDS & customTag.
        var switched = PropEventParameters.sanitizeForTypeSwitch(
                com.director.timeline.model.entity.EntityActionClip.ActionType.SWITCH_PROP, initial);
        assertFalse(switched.containsKey("slot"));
        assertFalse(switched.containsKey("propId"));
        assertEquals("BOTH_HANDS", switched.get("newSlot"));
        assertEquals("iron_sword", switched.get("newPropId"));
        assertEquals(true, switched.get("gripEnabled"));
        assertEquals("keep-me", switched.get("customTag"));
        assertDoesNotThrow(() -> PropEventParameters.validate(
                com.director.timeline.model.entity.EntityActionClip.ActionType.SWITCH_PROP, switched));

        // SWITCH_PROP -> THROW_PROP: strips newSlot/newPropId/hold visual/grip keys, populates throw defaults, keeps customTag.
        var thrown = PropEventParameters.sanitizeForTypeSwitch(
                com.director.timeline.model.entity.EntityActionClip.ActionType.THROW_PROP, switched);
        assertEquals("BOTH_HANDS", thrown.get("slot"));
        assertFalse(thrown.containsKey("newSlot"));
        assertFalse(thrown.containsKey("newPropId"));
        assertFalse(thrown.containsKey("gripEnabled"));
        assertFalse(thrown.containsKey("gripWeight"));
        assertFalse(thrown.containsKey("propScale"));
        assertTrue(thrown.containsKey("flightTime"));
        assertEquals("keep-me", thrown.get("customTag"));
        assertDoesNotThrow(() -> PropEventParameters.validate(
                com.director.timeline.model.entity.EntityActionClip.ActionType.THROW_PROP, thrown));
    }
}
