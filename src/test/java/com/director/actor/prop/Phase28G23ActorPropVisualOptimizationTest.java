package com.director.actor.prop;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.runtime.ActorCacheDependencies;
import com.director.actor.runtime.ActorPerformanceMetrics;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import com.director.ui.actor.edit.ActorClipPropertyEditSession;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.item.ItemDisplayContext;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-G.2.3 — Actor Prop Visual Synchronization &amp; DisplayEntity Lifecycle Test Suite.
 *
 * <p>Verifies pure-Java dirty checking, scratch-object isolation, visual resource identity &amp;
 * {@code unavailable} recovery, lifecycle transitions (T01–T20), G.2.2 follow-up checks, and
 * S/M/L/XL visual sync benchmarks. Real Minecraft ClientWorld / DisplayEntity / Accessor /
 * Sodium+Iris+BSL rendering remains {@code MANUAL_REQUIRED}.</p>
 */
class Phase28G23ActorPropVisualOptimizationTest {

    /** Deterministic pure-Java recording backend (never claims real Minecraft rendering). */
    private static final class RecordingBackend implements ActorPropPreviewVisual.VisualBackend<Object, RecordingEntity> {
        int createCalls;
        int setPosCalls;
        int setTransformCalls;
        int setContextCalls;
        int discardCalls;
        int liveEntities;
        final Set<String> validAssets = new HashSet<>(List.of("minecraft:stone", "minecraft:dirt", "minecraft:iron_pickaxe", "minecraft:oak_planks"));
        RecordingEntity lastCreated;

        @Override
        public RecordingEntity create(Object world, PropDescriptor descriptor) {
            createCalls++;
            if (descriptor == null || descriptor.getVisualType() == PropVisualType.CUSTOM) return null;
            String asset = descriptor.getBlockStateId();
            if (asset == null || !validAssets.contains(asset)) return null;
            RecordingEntity e = new RecordingEntity(world, descriptor.getVisualType(), asset);
            liveEntities++;
            lastCreated = e;
            return e;
        }

        @Override
        public boolean isRemoved(RecordingEntity entity) {
            return entity.removed;
        }

        @Override
        public boolean isItemDisplay(RecordingEntity entity) {
            return entity.type == PropVisualType.ITEM;
        }

        @Override
        public void setItemDisplayContext(RecordingEntity entity, ItemDisplayContext context) {
            setContextCalls++;
            entity.context = context;
        }

        @Override
        public void setPosition(RecordingEntity entity, float x, float y, float z) {
            setPosCalls++;
            entity.pos.set(x, y, z);
        }

        @Override
        public void setTransformation(RecordingEntity entity, Matrix4f localAffine) {
            setTransformCalls++;
            entity.local.set(localAffine);
        }

        @Override
        public void discard(RecordingEntity entity) {
            discardCalls++;
            if (!entity.removed) {
                entity.removed = true;
                liveEntities--;
            }
        }
    }

    private static final class RecordingEntity {
        final Object world;
        final PropVisualType type;
        final String assetId;
        boolean removed;
        ItemDisplayContext context = ItemDisplayContext.FIXED;
        final Vector3f pos = new Vector3f();
        final Matrix4f local = new Matrix4f();

        RecordingEntity(Object world, PropVisualType type, String assetId) {
            this.world = world;
            this.type = type;
            this.assetId = assetId;
        }
    }

    private RecordingBackend backend;
    private ActorPropPreviewVisual visual;
    private final Object worldA = new Object();
    private final Object worldB = new Object();

    @BeforeEach
    void setUp() {
        backend = new RecordingBackend();
        visual = new ActorPropPreviewVisual(backend);
        ActorPerformanceMetrics.get().reset();
        ActorPerformanceMetrics.get().setEnabled(true);
    }

    @AfterEach
    void tearDown() {
        ActorPerformanceMetrics.get().setEnabled(false);
        ActorPerformanceMetrics.get().reset();
        TimelineCommandBridge.bind(null);
        // Restore default stone descriptor in case T08/T09 modified it
        PropRegistry.getInstance().register(new PropDescriptor("stone", "Stone", PropVisualType.BLOCK, "minecraft:stone"));
    }

    private static PropDescriptor blockProp(String id, String asset) {
        return new PropDescriptor(id, id, PropVisualType.BLOCK, asset);
    }

    private static PropDescriptor itemProp(String id, String asset) {
        return new PropDescriptor(id, id, PropVisualType.ITEM, asset);
    }

    // ==================== T01: 1,000 Identical Syncs ====================

    @Test
    void t01_identicalVisualState1000SyncsSubmitsOnceAndNoops999() {
        PropDescriptor item = itemProp("iron_pickaxe", "minecraft:iron_pickaxe");
        Matrix4f socket = new Matrix4f().translate(1f, 2f, 3f).rotateY(0.5f);

        for (int i = 0; i < 1000; i++) {
            visual.syncInternal(worldA, item, socket, true, 1.0f, "HAND", ActorPropSlot.MAIN_HAND);
        }

        assertEquals(1, backend.createCalls);
        assertEquals(1, backend.setPosCalls);
        assertEquals(1, backend.setTransformCalls);
        assertEquals(1, backend.setContextCalls);
        var m = ActorPerformanceMetrics.get();
        assertEquals(1000, m.propVisualSyncAttemptCount.get());
        assertEquals(1, m.propVisualSyncCount.get());
        assertEquals(999, m.propVisualNoopCount.get());
        assertEquals(1, m.propVisualPositionUpdateCount.get());
        assertEquals(1, m.propVisualTransformUpdateCount.get());
        assertEquals(1, m.propVisualItemContextUpdateCount.get());
    }

    // ==================== T02–T06: Selective Channel Updates ====================

    @Test
    void t02_to_t06_selectivePositionRotationScaleContextAndHandUpdates() {
        PropDescriptor item = itemProp("iron_pickaxe", "minecraft:iron_pickaxe");
        Matrix4f socket = new Matrix4f().translate(1f, 2f, 3f);
        visual.syncInternal(worldA, item, socket, true, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        assertEquals(1, backend.setPosCalls);
        assertEquals(1, backend.setTransformCalls);
        assertEquals(1, backend.setContextCalls);

        // T02: Position-only change -> only setPosition increments!
        socket.setTranslation(4f, 5f, 6f);
        visual.syncInternal(worldA, item, socket, true, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        assertEquals(2, backend.setPosCalls);
        assertEquals(1, backend.setTransformCalls, "Pure translation must not rebuild local affine transform");
        assertEquals(1, backend.setContextCalls);

        // T03: Rotation-only change -> only setTransformation increments!
        socket.rotateY(0.75f);
        visual.syncInternal(worldA, item, socket, true, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        assertEquals(2, backend.setPosCalls, "Pure rotation must not call setPosition");
        assertEquals(2, backend.setTransformCalls);
        assertEquals(1, backend.setContextCalls);

        // T04: Scale-only change -> only setTransformation increments!
        visual.syncInternal(worldA, item, socket, true, 1.5f, "FIXED", ActorPropSlot.MAIN_HAND);
        assertEquals(2, backend.setPosCalls);
        assertEquals(3, backend.setTransformCalls);
        assertEquals(1, backend.setContextCalls);

        // T05: ItemDisplayContext-only change (FIXED -> HAND -> HEAD) -> only setItemDisplayContext increments!
        visual.syncInternal(worldA, item, socket, true, 1.5f, "HAND", ActorPropSlot.MAIN_HAND);
        assertEquals(2, backend.setPosCalls);
        assertEquals(3, backend.setTransformCalls);
        assertEquals(2, backend.setContextCalls);
        assertEquals(ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, backend.lastCreated.context);

        visual.syncInternal(worldA, item, socket, true, 1.5f, "HEAD", ActorPropSlot.MAIN_HAND);
        assertEquals(3, backend.setContextCalls);
        assertEquals(ItemDisplayContext.HEAD, backend.lastCreated.context);

        // T06: MAIN_HAND <-> OFF_HAND switch with HAND pose
        visual.syncInternal(worldA, item, socket, true, 1.5f, "HAND", ActorPropSlot.OFF_HAND);
        assertEquals(4, backend.setContextCalls);
        assertEquals(ItemDisplayContext.THIRD_PERSON_LEFT_HAND, backend.lastCreated.context);
        visual.syncInternal(worldA, item, socket, true, 1.5f, "HAND", ActorPropSlot.MAIN_HAND);
        assertEquals(5, backend.setContextCalls);
        assertEquals(ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, backend.lastCreated.context);
    }

    // ==================== T07–T11: Resource Identity, Unavailable Recovery, External Removal ====================

    @Test
    void t07_to_t11_resourceRebuildUnavailableRecoveryAndExternalRemoval() {
        Matrix4f socket = new Matrix4f().translate(0f, 1f, 0f);

        // T07: BLOCK -> ITEM switch rebuilds entity cleanly
        PropDescriptor blk = blockProp("g23_swap", "minecraft:stone");
        PropDescriptor itm = itemProp("g23_swap", "minecraft:iron_pickaxe");
        visual.syncInternal(worldA, blk, socket, true, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        assertEquals(1, backend.createCalls);
        assertEquals(PropVisualType.BLOCK, backend.lastCreated.type);

        visual.syncInternal(worldA, itm, socket, true, 1.0f, "HAND", ActorPropSlot.MAIN_HAND);
        assertEquals(2, backend.createCalls);
        assertEquals(1, backend.discardCalls);
        assertEquals(PropVisualType.ITEM, backend.lastCreated.type);
        assertEquals(1, ActorPerformanceMetrics.get().propVisualResourceRebuildCount.get());

        // T08: Same-ID descriptor replacement in PropRegistry triggers rebuild via ResourceIdentity
        PropRegistry.getInstance().register(new PropDescriptor("stone", "Stone Dirt", PropVisualType.BLOCK, "minecraft:dirt"));
        PropDescriptor updatedStone = PropRegistry.getInstance().get("stone").orElseThrow();
        visual.syncInternal(worldA, updatedStone, socket, true, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        assertEquals("minecraft:dirt", backend.lastCreated.assetId);

        // T10: Invalid resource fails once, marks unavailable, and does NOT repeatedly attempt create()
        ActorPropPreviewVisual badVis = new ActorPropPreviewVisual(backend);
        PropDescriptor bad = blockProp("g23_broken", "minecraft:nonexistent_block");
        int createsBefore = backend.createCalls;
        for (int i = 0; i < 10; i++) {
            badVis.syncInternal(worldA, bad, socket, true, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        }
        assertTrue(badVis.isUnavailable());
        assertEquals(createsBefore + 1, backend.createCalls, "Invalid resource must not retry create() every frame");

        // CUSTOM never substitutes a block or item
        ActorPropPreviewVisual customVis = new ActorPropPreviewVisual(backend);
        PropDescriptor custom = new PropDescriptor("g23_custom", "Custom", PropVisualType.CUSTOM, "minecraft:stone");
        customVis.syncInternal(worldA, custom, socket, true, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        assertTrue(customVis.isUnavailable());

        // T09: Repairing the invalid resource recovers automatically in the same world!
        PropDescriptor fixed = blockProp("g23_broken", "minecraft:stone");
        badVis.syncInternal(worldA, fixed, socket, true, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        assertFalse(badVis.isUnavailable(), "Repaired resource must clear unavailable and create entity");
        assertTrue(badVis.hasLiveEntity());

        // T11: External entity removal triggers full recreation + full sync
        RecordingEntity e = backend.lastCreated;
        e.removed = true;
        int posBefore = backend.setPosCalls;
        int xformBefore = backend.setTransformCalls;
        badVis.syncInternal(worldA, fixed, socket, true, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        assertTrue(badVis.hasLiveEntity());
        assertNotSame(e, backend.lastCreated);
        assertEquals(posBefore + 1, backend.setPosCalls);
        assertEquals(xformBefore + 1, backend.setTransformCalls);
    }

    // ==================== T12–T15: Visibility, Permanent Removal, World Switch, Dispose ====================

    @Test
    void t12_to_t15_visibilityToggleWorldSwitchAndDisposeLifecycle() {
        PropDescriptor prop = blockProp("stone", "minecraft:stone");
        Matrix4f socket = new Matrix4f().translate(2f, 3f, 4f);

        // T12: Repeated visibility toggle discards cleanly (zero leaked hidden entities) & no-ops while hidden
        visual.syncInternal(worldA, prop, socket, true, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        assertEquals(1, backend.liveEntities);
        visual.syncInternal(worldA, prop, socket, false, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        assertEquals(0, backend.liveEntities, "Hidden prop must discard DisplayEntity so no shadow/shader leak occurs");
        int discardsAfterHide = backend.discardCalls;
        for (int i = 0; i < 10; i++) {
            visual.syncInternal(worldA, prop, socket, false, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        }
        assertEquals(discardsAfterHide, backend.discardCalls, "Repeated hidden syncs must be no-ops");

        // Re-show recreates cleanly with full sync
        visual.syncInternal(worldA, prop, socket, true, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        assertEquals(1, backend.liveEntities);

        // T14: ClientWorld switch forces discard + recreate in new world
        RecordingEntity entityInA = backend.lastCreated;
        visual.syncInternal(worldB, prop, socket, true, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        assertTrue(entityInA.removed);
        assertSame(worldB, backend.lastCreated.world);
        assertEquals(1, backend.liveEntities);

        // T13 & T15: Permanent removal / project switch / Director close
        visual.dispose();
        assertEquals(0, backend.liveEntities);
        assertFalse(visual.hasLiveEntity());
    }

    // ==================== T16: Undo/Redo + In-Place RuntimeProp Reuse ====================

    @Test
    void t16_undoRedoAndInPlaceRuntimePropReusePreserveOwnershipAndDescriptorSync() {
        Actor actor = new Actor("G23Hero", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(actor);
        try {
            TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
            model.setDuration(60f);
            TimelineCommandHistory history = new TimelineCommandHistory();
            TimelineCommandBridge.bind(history);
            TimelineTrack tl = new TimelineTrack("ActorTL", TrackType.ACTOR);
            ActorTrack track = new ActorTrack("G23Hero");
            track.setActorRef(new ActorRef(actor.getActorId()));
            tl.setActorTrackPayload(track);
            model.addTrack(tl);
            track.addClip(new EntitySpawnClip("S", 0f, 10f));
            EntityActionClip clip = new EntityActionClip("Equip", 1f, 1.1f);
            clip.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
            clip.setParams(Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "stone", "propScale", 1.0f));
            track.addClip(clip);
            tl.addClip(new EntityTimelineClip(clip, ActorTrack.DEFAULT_CLIP_COLOR_ABGR));
            model.setCurrentTime(1.0f);

            ActorPropRuntime runtime = new ActorPropRuntime();
            var snap1 = ActorPropTimelineSampler.sampleTransforms(track, 2.0f, (at, sl, att) -> new Matrix4f().identity());
            runtime.sync(snap1);
            RuntimeProp initialProp = runtime.getProp(ActorPropSlot.MAIN_HAND);
            assertNotNull(initialProp);
            assertEquals(1.0f, initialProp.getVisualScale(), 1e-6f);

            // Edit scale via Undoable session -> updates visualScale cleanly AND transfers live visual without discard/recreate flicker!
            initialProp.adoptVisual(visual);
            visual.syncInternal(worldA, initialProp.getDescriptor(), new Matrix4f().translate(1f, 2f, 3f), true, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
            int createsBeforeEdit = backend.createCalls;
            int discardsBeforeEdit = backend.discardCalls;

            var session = new ActorClipPropertyEditSession(model, clip);
            ((EntityActionClip) session.draft()).setParam("propScale", 2.0f);
            assertTrue(session.commit());
            var snap2 = ActorPropTimelineSampler.sampleTransforms(track, 2.0f, (at, sl, att) -> new Matrix4f().identity());
            runtime.sync(snap2);
            RuntimeProp afterEdit = runtime.getProp(ActorPropSlot.MAIN_HAND);
            assertEquals(2.0f, afterEdit.getVisualScale(), 1e-6f);
            assertSame(visual, afterEdit.visual(), "Same visual resource edit must transfer live visual without flicker");
            assertEquals(createsBeforeEdit, backend.createCalls, "Parameter edit must not recreate DisplayEntity");
            assertEquals(discardsBeforeEdit, backend.discardCalls, "Parameter edit must not discard DisplayEntity");
            assertTrue(ActorPerformanceMetrics.get().displayEntityReusedCount.get() >= 1);
            runtime.sync(snap2);
            assertSame(afterEdit, runtime.getProp(ActorPropSlot.MAIN_HAND), "Unchanged sync must preserve RuntimeProp instance");

            // Undo restores scale=1.0f; Redo restores scale=2.0f
            history.undo();
            runtime.sync(ActorPropTimelineSampler.sampleTransforms(track, 2.0f, (at, sl, att) -> new Matrix4f().identity()));
            assertEquals(1.0f, runtime.getProp(ActorPropSlot.MAIN_HAND).getVisualScale(), 1e-6f);

            history.redo();
            runtime.sync(ActorPropTimelineSampler.sampleTransforms(track, 2.0f, (at, sl, att) -> new Matrix4f().identity()));
            assertEquals(2.0f, runtime.getProp(ActorPropSlot.MAIN_HAND).getVisualScale(), 1e-6f);

            // Same-ID PropRegistry replacement propagates immediately into RuntimeProp.descriptor
            PropRegistry.getInstance().register(new PropDescriptor("stone", "Stone Replaced", PropVisualType.ITEM, "minecraft:iron_pickaxe"));
            runtime.sync(ActorPropTimelineSampler.sampleTransforms(track, 2.0f, (at, sl, att) -> new Matrix4f().identity()));
            assertEquals(PropVisualType.ITEM, runtime.getProp(ActorPropSlot.MAIN_HAND).getDescriptor().getVisualType());
            assertEquals("minecraft:iron_pickaxe", runtime.getProp(ActorPropSlot.MAIN_HAND).getDescriptor().getBlockStateId());

            runtime.dispose();
        } finally {
            ActorRegistryManager.getInstance().removeActor(actor.getActorId());
        }
    }

    // ==================== T17–T20: Affine Precision, Tiny Motion, Preview/Export Isolation, Metrics ====================

    @Test
    void t17_to_t20_nonUniformAffineTinyMotionPreviewExportIsolationAndMetricsOffOverhead() {
        PropDescriptor blk = blockProp("stone", "minecraft:stone");

        // T17: Non-uniform scale + shear preserved & defensive copy immune to caller Matrix4f mutation
        Matrix4f affine = new Matrix4f(
                1.5f, 0.2f, 0.0f, 0.0f,
                0.3f, 0.7f, 0.1f, 0.0f,
                0.0f, 0.0f, 2.1f, 0.0f,
                5.0f, 6.0f, 7.0f, 1.0f);
        visual.syncInternal(worldA, blk, affine, true, 1.25f, "FIXED", ActorPropSlot.MAIN_HAND);
        Matrix4f expected = ActorPropPreviewVisual.modelTransform(PropVisualType.BLOCK, affine, 1.25f);
        expected.setTranslation(expected.getTranslation(new Vector3f()).sub(5f, 6f, 7f));
        assertEquals(expected, backend.lastCreated.local, "Non-uniform scale + shear must be preserved exactly");

        // Mutate caller's Matrix4f in-place -> visual's committed copy must NOT be affected!
        affine.m00(9.9f);
        visual.syncInternal(worldA, blk, affine, true, 1.25f, "FIXED", ActorPropSlot.MAIN_HAND);
        assertEquals(2, backend.setTransformCalls, "Mutating caller Matrix4f after sync must be detected via defensive copy");

        // T18: Continuous tiny motion (1e-5f per frame x 100 frames) -> zero epsilon drop, zero drift
        ActorPropPreviewVisual motionVis = new ActorPropPreviewVisual(backend);
        int posStart = backend.setPosCalls;
        for (int i = 0; i < 100; i++) {
            Matrix4f step = new Matrix4f().translate(i * 1e-5f, 0f, 0f);
            motionVis.syncInternal(worldA, blk, step, true, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        }
        assertEquals(posStart + 100, backend.setPosCalls, "Every 1e-5f motion step must submit without epsilon drop");
        assertEquals(99 * 1e-5f, backend.lastCreated.pos.x, 1e-8f);

        // T19: Preview & Export visual instances share zero mutable state
        RecordingBackend previewBackend = new RecordingBackend();
        RecordingBackend exportBackend = new RecordingBackend();
        ActorPropPreviewVisual previewVis = new ActorPropPreviewVisual(previewBackend);
        ActorPropPreviewVisual exportVis = new ActorPropPreviewVisual(exportBackend);
        previewVis.syncInternal(worldA, blk, new Matrix4f().translate(1f, 0f, 0f), true, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        exportVis.syncInternal(worldB, blk, new Matrix4f().translate(99f, 0f, 0f), true, 2.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        assertEquals(1f, previewBackend.lastCreated.pos.x, 1e-6f);
        assertEquals(99f, exportBackend.lastCreated.pos.x, 1e-6f);
        exportVis.dispose();
        assertTrue(previewVis.hasLiveEntity(), "Disposing export visual must never affect preview visual");

        // T20: Metrics disabled -> counters stay 0
        ActorPerformanceMetrics.get().setEnabled(false);
        ActorPerformanceMetrics.get().reset();
        previewVis.syncInternal(worldA, blk, new Matrix4f().translate(2f, 0f, 0f), true, 1.0f, "FIXED", ActorPropSlot.MAIN_HAND);
        assertEquals(0, ActorPerformanceMetrics.get().propVisualSyncAttemptCount.get());
        assertEquals(0, ActorPerformanceMetrics.get().propVisualSyncCount.get());
    }

    // ==================== Section 7: G.2.2 Follow-Up Checks ====================

    @Test
    void g22FollowUp_propNamespaceAliasIsolationAndSignatureBreakdown() {
        // Registering "othermod:stone" must NOT bump revisionOf("stone") or revisionOf("minecraft:stone")
        long stoneRevBefore = PropRegistry.getInstance().revisionOf("stone");
        long mcStoneRevBefore = PropRegistry.getInstance().revisionOf("minecraft:stone");
        PropRegistry.getInstance().register(new PropDescriptor("othermod:stone", "Other Stone", PropVisualType.BLOCK, "minecraft:stone"));
        assertEquals(stoneRevBefore, PropRegistry.getInstance().revisionOf("stone"),
                "Custom namespace 'othermod:stone' must not collide with vanilla 'stone'");
        assertEquals(mcStoneRevBefore, PropRegistry.getInstance().revisionOf("minecraft:stone"),
                "Custom namespace 'othermod:stone' must not collide with 'minecraft:stone'");

        // Measure dependency signature overhead separately from prop evaluation (warmed-up, 50 actors x 2 props)
        List<ActorTrack> tracks = new ArrayList<>(50);
        for (int i = 0; i < 50; i++) {
            ActorTrack t = new ActorTrack("L_" + i);
            t.addClip(new EntitySpawnClip("S", 0f, 600f));
            EntityActionClip c1 = new EntityActionClip("P1", 10f, 10.1f);
            c1.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
            c1.setParams(Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "stone"));
            EntityActionClip c2 = new EntityActionClip("P2", 100f, 100.1f);
            c2.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
            c2.setParams(Map.of("slot", ActorPropSlot.OFF_HAND.name(), "propId", "dirt"));
            t.addClip(c1);
            t.addClip(c2);
            tracks.add(t);
        }
        for (int w = 0; w < 5; w++) {
            for (ActorTrack t : tracks) {
                var deps = ActorCacheDependencies.of(t);
                ActorCacheDependencies.animationAssetSignature(deps);
                ActorCacheDependencies.pathSignature(deps);
                ActorCacheDependencies.propSignature(deps);
            }
        }
        long[] sigNanos = new long[30];
        long[] evalNanos = new long[30];
        for (int f = 0; f < 30; f++) {
            float time = 120f + f * 0.05f;
            long t0 = System.nanoTime();
            for (ActorTrack t : tracks) {
                var deps = ActorCacheDependencies.of(t);
                ActorCacheDependencies.animationAssetSignature(deps);
                ActorCacheDependencies.builtinAnimationSignature(deps);
                ActorCacheDependencies.pathSignature(deps);
                ActorCacheDependencies.propSignature(deps);
            }
            sigNanos[f] = System.nanoTime() - t0;

            long t1 = System.nanoTime();
            for (ActorTrack t : tracks) {
                ActorPropTimelineSampler.heldAt(t, time);
            }
            evalNanos[f] = System.nanoTime() - t1;
        }
        System.out.printf(Locale.ROOT,
                "G22-FOLLOWUP Tier L (50 actors) | depSig %s | propEval %s%n",
                formatStats(sigNanos), formatStats(evalNanos));
    }

    // ==================== Section 9: S / M / L / XL Visual Sync Benchmarks ====================

    @Test
    void section9_visualSyncBenchmarksAcrossSMLXL() {
        System.out.println("=== G.2.3 SECTION 9: S / M / L / XL PROP VISUAL SYNC BENCHMARK ===");
        PropDescriptor item = itemProp("iron_pickaxe", "minecraft:iron_pickaxe");
        int[][] tiers = {{5, 10}, {20, 40}, {50, 100}, {100, 200}};
        String[] names = {"S", "M", "L", "XL"};

        for (int ti = 0; ti < tiers.length; ti++) {
            int propCount = tiers[ti][1];
            RecordingBackend b = new RecordingBackend();
            ActorPropPreviewVisual[] visuals = new ActorPropPreviewVisual[propCount];
            Matrix4f[] sockets = new Matrix4f[propCount];
            for (int i = 0; i < propCount; i++) {
                visuals[i] = new ActorPropPreviewVisual(b);
                sockets[i] = new Matrix4f().translate(i, 1f, 0f);
                visuals[i].syncInternal(worldA, item, sockets[i], true, 1.0f, "HAND", ActorPropSlot.MAIN_HAND);
            }

            // 1. Static repeat sync (100 frames)
            ActorPerformanceMetrics.get().reset();
            long[] staticNanos = new long[100];
            for (int f = 0; f < 100; f++) {
                long t0 = System.nanoTime();
                for (int i = 0; i < propCount; i++) {
                    visuals[i].syncInternal(worldA, item, sockets[i], true, 1.0f, "HAND", ActorPropSlot.MAIN_HAND);
                }
                staticNanos[f] = System.nanoTime() - t0;
            }
            long staticSubmits = ActorPerformanceMetrics.get().propVisualSyncCount.get();
            long staticNoops = ActorPerformanceMetrics.get().propVisualNoopCount.get();
            assertEquals(0, staticSubmits, "Static unchanged props must produce 0 submissions");
            assertEquals((long) propCount * 100, staticNoops);

            // 2. Partial motion (20% of props moving, 80% static, 30 frames)
            ActorPerformanceMetrics.get().reset();
            int moving = Math.max(1, propCount / 5);
            long[] partialNanos = new long[30];
            for (int f = 0; f < 30; f++) {
                long t0 = System.nanoTime();
                for (int i = 0; i < propCount; i++) {
                    if (i < moving) sockets[i].setTranslation(i + (f + 1) * 0.05f, 1f, 0f);
                    visuals[i].syncInternal(worldA, item, sockets[i], true, 1.0f, "HAND", ActorPropSlot.MAIN_HAND);
                }
                partialNanos[f] = System.nanoTime() - t0;
            }
            long partialPos = ActorPerformanceMetrics.get().propVisualPositionUpdateCount.get();
            long partialXform = ActorPerformanceMetrics.get().propVisualTransformUpdateCount.get();
            long partialNoop = ActorPerformanceMetrics.get().propVisualNoopCount.get();
            assertEquals((long) moving * 30, partialPos);
            assertEquals(0, partialXform, "Pure translation partial motion must execute 0 AffineTransformation rebuilds");
            assertEquals((long) (propCount - moving) * 30, partialNoop);

            // 3. Full motion (all props translating + rotating, 30 frames)
            ActorPerformanceMetrics.get().reset();
            long[] fullNanos = new long[30];
            for (int f = 0; f < 30; f++) {
                long t0 = System.nanoTime();
                for (int i = 0; i < propCount; i++) {
                    sockets[i].identity().translate(i + (f + 1) * 0.05f, 1f, 0f).rotateY((f + 1) * 0.1f);
                    visuals[i].syncInternal(worldA, item, sockets[i], true, 1.0f, "HAND", ActorPropSlot.MAIN_HAND);
                }
                fullNanos[f] = System.nanoTime() - t0;
            }
            assertEquals((long) propCount * 30, ActorPerformanceMetrics.get().propVisualSyncCount.get());

            // Dispose cleanly -> zero live entities
            for (var v : visuals) v.dispose();
            assertEquals(0, b.liveEntities);

            System.out.printf(Locale.ROOT,
                    "G23-BENCH Tier %-2s (props=%3d) | static100f %s (submit=0 noop=%d) | partial20%% %s (pos=%d xform=0 noop=%d) | full30f %s%n",
                    names[ti], propCount,
                    formatStats(staticNanos), staticNoops,
                    formatStats(partialNanos), partialPos, partialNoop,
                    formatStats(fullNanos));
        }
    }

    private static String formatStats(long[] nanos) {
        long[] s = nanos.clone();
        Arrays.sort(s);
        long sum = 0;
        for (long v : s) sum += v;
        double avg = (sum / (double) s.length) / 1_000_000.0;
        double p50 = s[s.length / 2] / 1_000_000.0;
        double p95 = s[Math.min(s.length - 1, (int) Math.ceil(s.length * 0.95) - 1)] / 1_000_000.0;
        double max = s[s.length - 1] / 1_000_000.0;
        return String.format(Locale.ROOT, "avg=%.4fms p50=%.4fms p95=%.4fms max=%.4fms", avg, p50, p95, max);
    }
}
