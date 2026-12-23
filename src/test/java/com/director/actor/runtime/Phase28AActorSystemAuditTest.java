package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorType;
import com.director.actor.prop.ActorPropTimelineSampler;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.core.DirectorServices;
import com.director.core.container.ContainerManager;
import com.director.export.video.ActorEffectExportDiagnostics;
import com.director.persistence.DirectorProjectArchive;
import com.director.persistence.ProjectWorldBinding;
import com.director.timeline.actor.ActorTrackOwnership;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.model.entity.EntityAnimationClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.TimelineSamplingContext;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.timeline.playback.entity.ActorRouteMotion;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import com.director.ui.actor.pose.ActorAnimationAssetEditing;
import com.director.ui.commands.impl.ProjectCommandsImpl;
import com.director.ui.timeline.commands.BaseTimelineCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.util.WorldIdentifier;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-A (AUDIT ONLY — ZERO PRODUCTION CODE CHANGES)
 * 演员系统全面架构与能力审计测试套件（覆盖 A-T01 ~ A-T20）。
 * 所有测试均严格标注实际验证等级（UNIT / INTEGRATION），不冒充 Minecraft 真机客户端渲染测试。
 *
 * <p><b>Phase 2.8-B evidence corrections (proxy ≠ full runtime acceptance):</b>
 * <ul>
 *   <li>A-T02: registry remove ≠ real preview entity destroy</li>
 *   <li>A-T07: track ownership judgment ≠ runtime resource release</li>
 *   <li>A-T08: model replace ≠ full old-runtime cleanup</li>
 *   <li>A-T09: independent sample caches ≠ same-UUID preview entity isolation</li>
 *   <li>A-T16: anonymous BaseTimelineCommand ≠ real actor UI edit entry points</li>
 *   <li>A-T18: archive entry check ≠ actor asset completeness; Format v2 boundary is not a permanent ban on future archive asset embedding</li>
 *   <li>A-T19: position sample parity ≠ final rendered frame parity</li>
 * </ul>
 * Full runtime coverage for those gaps is in {@code Phase28B*} tests where automatable.
 */
class Phase28AActorSystemAuditTest {

    private static final ProjectWorldBinding.Binding WORLD_AUDIT = ProjectWorldBinding.Binding.reliable(
            "world-uuid:28a00000-0000-0000-0000-000000000001", "minecraft:overworld", "AuditWorld", "sess-28a-1");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectCommandsImpl.clearActiveProjectArchive();
        ProjectWorldBinding.overrideForTesting(WORLD_AUDIT);
    }

    @AfterEach
    void tearDown() {
        ProjectCommandsImpl.clearActiveProjectArchive();
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
    }

    private TimelineTrack createActorTrackWithSpawn(Actor actor, float start, float end, Vector3f pos) {
        TimelineTrack track = new TimelineTrack(actor.getName(), TrackType.ACTOR);
        ActorTrack actorTrack = new ActorTrack(actor.getName());
        actorTrack.setActorRef(new ActorRef(actor.getActorId()));
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", start, end);
        spawn.setPosition(pos.x, pos.y, pos.z);
        actorTrack.addClip(spawn);
        track.setActorTrackPayload(actorTrack);
        return track;
    }

    // ==================== A-T01 & A-T02 [UNIT]: Actor 身份隔离、创建与删除 ====================

    @Test
    void aT01_aT02_actorIdentityIsolationAndRegistryLifecycle() {
        ActorRegistry registry = new ActorRegistry();
        Actor hero = registry.createActor("Hero", ActorType.PLAYER);

        assertEquals(hero, registry.getActor(hero.getActorId()).orElse(null));
        assertEquals(ActorType.PLAYER, hero.getType());

        // ActorRef decouples ActorTrack from Minecraft Entity IDs
        ActorTrack track = new ActorTrack("HeroTrack");
        track.setActorRef(new ActorRef(hero.getActorId()));
        assertEquals(hero.getActorId(), track.getActorRef().getActorId());
        assertTrue(registry.isValid(track.getActorRef()));

        // Removal cleanly drops actor from registry
        assertTrue(registry.removeActor(hero.getActorId()));
        assertTrue(registry.getActor(hero.getActorId()).isEmpty());
        assertFalse(registry.isValid(track.getActorRef()));
    }

    // ==================== A-T03, A-T04, A-T05 [UNIT]: 采样确定性、连续播放、直接/反向跳转与循环 ====================

    @Test
    void aT03_aT04_aT05_samplingDeterminismForwardReverseSeekAndLoop() {
        Actor actor = new Actor("Runner", ActorType.PLAYER);
        TimelineTrack track = createActorTrackWithSpawn(actor, 0f, 10f, new Vector3f(0f, 64f, 0f));
        ActorTrack actorTrack = track.getActorTrackPayload();

        ActorRouteClip route = new ActorRouteClip("WalkRoute", 0f, 10f);
        route.setWaypoints(List.of(new Vector3f(0f, 64f, 0f), new Vector3f(10f, 64f, 0f)));
        route.setLoopMode(ActorRouteClip.LoopMode.ONCE);
        actorTrack.addClip(route);

        EntityClipSampler sampler = new EntityClipSampler(actorTrack);

        // A-T03: Repeated sampling at identical timestamp yields identical position & active state
        EntitySample s1 = sampler.sampleSnapshot(5.0f);
        EntitySample s2 = sampler.sampleSnapshot(5.0f);
        assertTrue(s1.active && s2.active);
        assertEquals(s1.position.x, s2.position.x, 1e-5f);
        assertEquals(s1.position.y, s2.position.y, 1e-5f);
        assertEquals(s1.position.z, s2.position.z, 1e-5f);

        // A-T04: Continuous playback to t=5.0 matches direct seek snapshot at t=5.0
        EntitySample played = null;
        for (int i = 1; i <= 50; i++) {
            float prev = (i - 1) * 0.1f;
            float curr = i * 0.1f;
            played = sampler.samplePlayback(curr, List.of(new ActorEventSources.PlaybackWindow(prev, curr, false)));
        }
        assertNotNull(played);
        assertEquals(s1.position.x, played.position.x, 1e-4f);
        assertEquals(s1.position.z, played.position.z, 1e-4f);

        // A-T05: Reverse seek back to t=2.0 & loop wrap to t=0.5 are deterministic
        EntitySample rev = sampler.sampleSnapshot(2.0f);
        EntitySample revAgain = sampler.sampleSnapshot(2.0f);
        assertEquals(rev.position.x, revAgain.position.x, 1e-5f);
        assertTrue(rev.position.x < s1.position.x);

        EntitySample loopWrap = sampler.samplePlayback(0.5f, List.of(
                new ActorEventSources.PlaybackWindow(9.8f, 10.0f, false),
                new ActorEventSources.PlaybackWindow(0.0f, 0.5f, true)));
        EntitySample direct05 = sampler.sampleSnapshot(0.5f);
        assertEquals(direct05.position.x, loopWrap.position.x, 1e-4f);
    }

    // ==================== A-T06, A-T07, A-T08, A-T09 [UNIT]: 缓存失效、静音所有权、跨工程隔离 ====================

    @Test
    void aT06_aT07_aT08_aT09_cacheInvalidationMuteOwnershipAndSameUuidCrossProjectIsolation() {
        UUID sharedActorId = UUID.randomUUID();

        // Project A & Project B share the exact same actor UUID but have different positions!
        ActorTrack trackA = new ActorTrack("ProjA");
        trackA.setActorRef(new ActorRef(sharedActorId));
        EntitySpawnClip spawnA = new EntitySpawnClip("SpawnA", 0f, 10f);
        spawnA.setPosition(10f, 64f, 0f);
        trackA.addClip(spawnA);

        ActorTrack trackB = new ActorTrack("ProjB");
        trackB.setActorRef(new ActorRef(sharedActorId));
        EntitySpawnClip spawnB = new EntitySpawnClip("SpawnB", 0f, 10f);
        spawnB.setPosition(99f, 70f, 5f);
        trackB.addClip(spawnB);

        // A-T06: Pause + edit invalidates ActorTrackSampleCache via track.samplingRevision()
        ActorTrackSampleCache cacheA = new ActorTrackSampleCache(trackA, new EntityClipSampler(trackA));
        EntitySample beforeEdit = cacheA.sampleClips(3.0f, 0L, false, List.of());
        assertEquals(10f, beforeEdit.position.x, 1e-4f);

        spawnA.setPosition(42f, 64f, 0f);
        EntitySample afterEdit = cacheA.sampleClips(3.0f, 0L, false, List.of());
        assertEquals(42f, afterEdit.position.x, 1e-4f,
                "[A-T06] Editing spawn clip while paused must invalidate ActorTrackSampleCache");

        // A-T09: Same UUID in Project B uses independent ActorTrackSampleCache -> no cross-project bleed
        ActorTrackSampleCache cacheB = new ActorTrackSampleCache(trackB, new EntityClipSampler(trackB));
        EntitySample sampleB = cacheB.sampleClips(3.0f, 0L, false, List.of());
        assertEquals(99f, sampleB.position.x, 1e-4f,
                "[A-T09] Same actor UUID across different projects must not collide in ActorTrackSampleCache");

        // A-T07: Track mute & ActorTrackOwnership resolution
        TimelineTrack t1 = new TimelineTrack("T1", TrackType.ACTOR);
        t1.setActorTrackPayload(trackA);
        TimelineTrack t2 = new TimelineTrack("T2", TrackType.ACTOR);
        t2.setActorTrackPayload(trackB);
        assertSame(t1, ActorTrackOwnership.resolveOwnerTrack(List.of(t1, t2), sharedActorId, 3.0f));
        t1.setMuted(true);
        assertSame(t2, ActorTrackOwnership.resolveOwnerTrack(List.of(t1, t2), sharedActorId, 3.0f),
                "[A-T07] Muting track 1 must hand actor ownership to unmuted track 2");

        // A-T08: Project switch via commitRestoredState replaces tracks & bumps projectRevision
        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        live.setSuppressPersistenceWrites(true);
        live.addTrack(t1);
        long revBefore = live.getProjectRevision();
        TimelineModel next = new TimelineModel(new TimelineViewportState(), false);
        next.setSuppressPersistenceWrites(true);
        next.addTrack(t2);
        live.commitRestoredState(next, live.getViewportState());
        assertTrue(live.getProjectRevision() > revBefore);
        assertEquals(1, live.getTrackCount());
        assertEquals("T2", live.getTracks().get(0).getName());
    }

    // ==================== A-T10, A-T11, A-T12 [UNIT]: 资产引用、骨架兼容与裁剪源时间 ====================

    @Test
    void aT10_aT11_aT12_assetReferencesRigCompatibilityAndSourceTimeTrim() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        Actor actor = new Actor("RigActor", ActorType.PLAYER);
        TimelineTrack track = createActorTrackWithSpawn(actor, 0f, 10f, new Vector3f(0f, 64f, 0f));

        String assetId = "project:audit_test_anim_" + UUID.randomUUID();
        EntityAnimationClip animClip = new EntityAnimationClip("Wave", 1f, 5f);
        animClip.setAnimationId(assetId);
        track.getActorTrackPayload().addClip(animClip);
        model.addTrack(track);

        // A-T10: Reference count accurately detects active reference
        assertEquals(1, ActorAnimationAssetEditing.referenceCount(model, assetId),
                "[A-T10] Animation asset reference count must detect clip usage");

        // A-T11: Rig compatibility check for humanoid types
        assertTrue(ActorRigCompatibility.canChangeType(model, actor.getActorId(), ActorType.ZOMBIE));

        // A-T12: Left-trim preserves sourceOffset & sourceLength; sourceTime maps accurately
        animClip.trimTimeRange(2.5f, 5.0f);
        assertEquals(1.5f, animClip.getSourceOffset(), 1e-4f);
        assertEquals(4.0f, animClip.getSourceLength(), 1e-4f);
        assertEquals(2.0f, animClip.sourceTime(3.0f), 1e-4f,
                "[A-T12] sourceTime(3.0) with start=2.5 and sourceOffset=1.5 must equal 2.0");

        // Route motion sourceTime mapping on trimmed ONCE route
        ActorRouteClip route = new ActorRouteClip("TrimRoute", 0f, 10f);
        route.setWaypoints(List.of(new Vector3f(0f, 64f, 0f), new Vector3f(10f, 64f, 0f)));
        route.setLoopMode(ActorRouteClip.LoopMode.ONCE);
        route.trimTimeRange(2.0f, 8.0f);
        var m = ActorRouteMotion.once(route, route.sourceTime(5.0f));
        assertEquals(5.0f, route.sourceTime(5.0f), 1e-4f);
        assertEquals(5.0f, m.distance(), 1e-3f);
    }

    // ==================== A-T13 & A-T14 [UNIT]: 事件防重复消费与道具挂载/回退确定性 ====================

    @Test
    void aT13_aT14_eventConsumptionProtectionAndDeterministicPropReplay() {
        Actor actor = new Actor("PropHero", ActorType.PLAYER);
        TimelineTrack track = createActorTrackWithSpawn(actor, 0f, 10f, new Vector3f(0f, 64f, 0f));
        ActorTrack actorTrack = track.getActorTrackPayload();

        // A-T13: Action event triggered once across contiguous playback windows
        EntityActionClip soundAction = new EntityActionClip("Boom", 2.0f, 2.5f);
        soundAction.setActionType(EntityActionClip.ActionType.PLAY_SOUND);
        soundAction.setParam("sound", "minecraft:entity.experience_orb.pickup");
        actorTrack.addClip(soundAction);

        EntityClipSampler sampler = new EntityClipSampler(actorTrack);
        EntitySample w1 = sampler.samplePlayback(1.5f, List.of(new ActorEventSources.PlaybackWindow(1.0f, 1.5f, false)));
        EntitySample w2 = sampler.samplePlayback(2.2f, List.of(new ActorEventSources.PlaybackWindow(1.5f, 2.2f, false)));
        EntitySample w3 = sampler.samplePlayback(2.4f, List.of(new ActorEventSources.PlaybackWindow(2.2f, 2.4f, false)));
        assertTrue(w1.actionOccurrences.isEmpty());
        assertEquals(1, w2.actionOccurrences.size(), "[A-T13] Event must fire when playhead crosses t=2.0");
        assertTrue(w3.actionOccurrences.isEmpty(), "[A-T13] Event must not re-fire in subsequent contiguous window");

        // A-T14: Prop attach at t=1.0, detach at t=4.0; deterministic rewind
        EntityActionClip attach = new EntityActionClip("EquipSword", 1.0f, 1.2f);
        attach.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
        attach.setParam("propId", "stone");
        attach.setParam("slot", "MAIN_HAND");
        actorTrack.addClip(attach);

        EntityActionClip detach = new EntityActionClip("UnequipSword", 4.0f, 4.2f);
        detach.setActionType(EntityActionClip.ActionType.DETACH_PROP);
        detach.setParam("slot", "MAIN_HAND");
        actorTrack.addClip(detach);

        var beforeEquip = ActorPropTimelineSampler.sample(actorTrack, 0.5f, t -> Vec3d.ZERO);
        var whileEquipped = ActorPropTimelineSampler.sample(actorTrack, 2.5f, t -> Vec3d.ZERO);
        var afterDetach = ActorPropTimelineSampler.sample(actorTrack, 5.0f, t -> Vec3d.ZERO);
        var rewound = ActorPropTimelineSampler.sample(actorTrack, 2.5f, t -> Vec3d.ZERO);

        assertTrue(beforeEquip.held().isEmpty());
        assertEquals(1, whileEquipped.held().size(), "[A-T14] Prop must be held after ATTACH_PROP");
        assertTrue(afterDetach.held().isEmpty(), "[A-T14] Prop must be released after DETACH_PROP");
        assertEquals(1, rewound.held().size(), "[A-T14] Rewinding before DETACH_PROP must deterministically restore held prop");
    }

    // ==================== A-T15, A-T16, A-T17, A-T18 [INTEGRATION]: Undo/Redo、Dirty、DTO 往返与归档内容 ====================

    @Test
    void aT15_aT16_aT17_aT18_undoRedoDirtyPropagationDtoRoundTripAndArchiveContents() throws Exception {
        Path worldDir = tempDir.resolve("audit_28a_world");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);
        com.director.actor.path.ActorPathLibraryManager.reloadForCurrentWorld();
        com.director.actor.rig.skeleton.CustomRigPersistence.loadFromWorld(
                com.director.actor.rig.skeleton.CustomRigLibrary.getInstance());
        com.director.actor.animation.asset.AnimationAssetPersistence.loadFromWorld(
                com.director.actor.animation.asset.AnimationAssetLibrary.getEditorInstance());
        com.director.actor.model.CustomModelPersistence.loadFromWorld(
                com.director.actor.model.CustomModelLibrary.getInstance());

        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        Actor actor = new Actor("DirectorStar", ActorType.PLAYER);
        TimelineTrack track = createActorTrackWithSpawn(actor, 0f, 8f, new Vector3f(5f, 64f, -3f));
        live.addTrack(track);

        // A-T15 & A-T16: Real TimelineCommandHistory Undo/Redo mutating Actor name advances editRevision
        long revBeforeCmd = live.getEditRevision();
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.setModel(live);
        BaseTimelineCommand renameActorCmd = new BaseTimelineCommand(live, "RenameActor") {
            private final String before = actor.getName();
            @Override protected void doExecute() { actor.setName("LeadActor"); }
            @Override protected void doUndo() { actor.setName(before); }
            @Override public String getDescription() { return "RenameActor"; }
        };
        assertEquals(TimelineCommand.Result.APPLIED, history.executeCommand(renameActorCmd));
        assertEquals("LeadActor", actor.getName());
        assertTrue(live.getEditRevision() > revBeforeCmd,
                "[A-T16] Command-wrapped actor rename must advance TimelineModel.editRevision");

        long revBeforeUndo = live.getEditRevision();
        assertTrue(history.undo());
        assertEquals("DirectorStar", actor.getName(), "[A-T15] Undo must restore actor name");
        assertTrue(live.getEditRevision() > revBeforeUndo);
        assertTrue(history.redo());
        assertEquals("LeadActor", actor.getName(), "[A-T15] Redo must re-apply actor name");

        // A-T17: ActorTrack DTO round-trip preserves ActorRef & SpawnClip position
        TimelineModelPersistence.TimelineDTO dto = TimelineModelPersistence.toDTO(live, live.getViewportState());
        TimelineModel restored = TimelineModelPersistence.decodeToStagingStrict(dto);
        assertEquals(1, restored.getTrackCount());
        ActorTrack restoredActorTrack = restored.getTracks().get(0).getActorTrackPayload();
        assertNotNull(restoredActorTrack);
        assertEquals(actor.getActorId(), restoredActorTrack.getActorRef().getActorId());
        EntitySample restoredSample = new EntityClipSampler(restoredActorTrack).sampleSnapshot(2.0f);
        assertTrue(restoredSample.active);
        assertEquals(5f, restoredSample.position.x, 1e-4f);

        // A-T18: Inspect actual .director Format v2 ZIP entries (documents world-bound snapshot scope)
        Path archivePath = tempDir.resolve("ActorAudit.director");
        var res = DirectorProjectArchive.saveArchive(
                archivePath, live, live.getViewportState(), new ContainerManager(),
                WORLD_AUDIT, DirectorProjectArchive.ArchiveLimits.DEFAULT);
        assertTrue(res.success(), "Archive save must succeed: " + res.errorMessage());
        try (ZipFile zip = new ZipFile(archivePath.toFile())) {
            assertNotNull(zip.getEntry("manifest.json"));
            assertNotNull(zip.getEntry("timeline_model.json"));
            // Confirm audit fact A04-D1: actor_registry.json / animation_assets.json are NOT bundled in Format v2 ZIP
            assertNull(zip.getEntry("actor_registry.json"),
                    "[A-T18 AUDIT FACT] Archive Format v2 does not bundle actor_registry.json (stored per-world)");
            assertNull(zip.getEntry("animation_assets.json"),
                    "[A-T18 AUDIT FACT] Archive Format v2 does not bundle animation_assets.json (stored per-world)");
        }
    }

    // ==================== A-T19 [UNIT]: 预览与导出采样一致性及粒子导出显式阻断 ====================

    @Test
    void aT19_previewAndExportSamplingParityAndParticleExportFailFast() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        Actor actor = new Actor("ExportStar", ActorType.PLAYER);
        TimelineTrack track = createActorTrackWithSpawn(actor, 0f, 10f, new Vector3f(1f, 64f, 2f));
        ActorTrack actorTrack = track.getActorTrackPayload();

        ActorRouteClip route = new ActorRouteClip("Move", 0f, 10f);
        route.setWaypoints(List.of(new Vector3f(1f, 64f, 2f), new Vector3f(11f, 64f, 2f)));
        route.setLoopMode(ActorRouteClip.LoopMode.ONCE);
        actorTrack.addClip(route);
        model.addTrack(track);

        EntityClipSampler sampler = new EntityClipSampler(actorTrack);
        EntitySample previewSample;
        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.PREVIEW)) {
            previewSample = sampler.sampleSnapshot(4.0f);
        }
        EntitySample exportSample;
        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
            exportSample = sampler.sampleSnapshot(4.0f);
        }
        assertEquals(previewSample.position.x, exportSample.position.x, 1e-5f,
                "[A-T19] Preview and Export pure sampling at identical time must match");
        assertEquals(previewSample.active, exportSample.active);

        // Particle export limitation: explicitly fails fast rather than silently dropping particles
        EntityActionClip particleClip = new EntityActionClip("Spark", 3.0f, 3.5f);
        particleClip.setActionType(EntityActionClip.ActionType.SPAWN_PARTICLE);
        particleClip.setParam("particle", "minecraft:flame");
        actorTrack.addClip(particleClip);

        assertThrows(IllegalStateException.class,
                () -> ActorEffectExportDiagnostics.requireSupported(model, 0f, 10f),
                "[A-T19] Unmuted SPAWN_PARTICLE event must fail fast before offline export");
    }

    // ==================== A-T20 [UNIT MODEL-LAYER BENCHMARK]: 1 / 10 / 50 / 100 演员采样性能观察 ====================

    @Test
    void aT20_multiActorModelLayerSamplingBenchmark_1_10_50_100() {
        int[] counts = {1, 10, 50, 100};
        int frames = 60;
        for (int count : counts) {
            List<EntityClipSampler> samplers = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                Actor actor = new Actor("Bench_" + i, ActorType.PLAYER);
                TimelineTrack t = createActorTrackWithSpawn(actor, 0f, 20f, new Vector3f(i * 2f, 64f, 0f));
                ActorRouteClip route = new ActorRouteClip("R_" + i, 0f, 20f);
                route.setWaypoints(List.of(
                        new Vector3f(i * 2f, 64f, 0f),
                        new Vector3f(i * 2f, 64f, 20f),
                        new Vector3f(i * 2f + 5f, 64f, 30f)));
                route.setLoopMode(ActorRouteClip.LoopMode.ONCE);
                t.getActorTrackPayload().addClip(route);
                samplers.add(new EntityClipSampler(t.getActorTrackPayload()));
            }
            // Warmup
            for (EntityClipSampler s : samplers) {
                s.sampleSnapshot(1.0f);
            }
            long startNs = System.nanoTime();
            int activeTotal = 0;
            for (int f = 0; f < frames; f++) {
                float time = (f / 30.0f) * 5.0f;
                for (EntityClipSampler s : samplers) {
                    if (s.sampleSnapshot(time).active) {
                        activeTotal++;
                    }
                }
            }
            long elapsedNs = System.nanoTime() - startNs;
            double avgFrameMs = (elapsedNs / 1_000_000.0) / frames;
            assertEquals(count * frames, activeTotal);
            System.out.printf("[A-T20 MODEL-LAYER BENCHMARK] actors=%d frames=%d totalMs=%.3f avgFrameMs=%.4f%n",
                    count, frames, elapsedNs / 1_000_000.0, avgFrameMs);
        }
    }
}
