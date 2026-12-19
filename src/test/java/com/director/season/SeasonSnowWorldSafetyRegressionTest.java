package com.director.season;

import com.director.core.container.Container;
import com.director.core.container.visibility.ContainerVisibilityService;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-040-01 / DIR-040-02 / DIR-040-05 regression suite asserting actual block-state
 * transitions across independent ClientWorld & ServerWorld targets without requiring
 * Fabric's runtime Minecraft registry bootstrap.
 */
class SeasonSnowWorldSafetyRegressionTest {

    private static final RegistryKey<World> TEST_OVERWORLD =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.ofVanilla("overworld"));

    enum SimBlock {
        AIR, STONE, OAK_PLANKS, SNOW_1, SNOW_2, SNOW_3, SNOW_4, SNOW_5, SNOW_6;

        boolean isSnow() {
            return name().startsWith("SNOW_");
        }
    }

    private static final class FakeWorld implements SeasonSnowManager.StateRestoreTarget<SimBlock> {
        final Map<BlockPos, SimBlock> blocks = new HashMap<>();
        final Map<BlockPos, SimBlock> baselineOverrides = new HashMap<>();
        int writes;

        void put(BlockPos pos, SimBlock state) {
            blocks.put(pos.toImmutable(), state);
        }

        void setNaturalBaseline(BlockPos pos, SimBlock baseline) {
            baselineOverrides.put(pos.toImmutable(), baseline);
        }

        @Override
        public boolean isChunkLoaded(int chunkX, int chunkZ) {
            return true;
        }

        @Override
        public SimBlock getState(BlockPos pos) {
            return blocks.getOrDefault(pos, SimBlock.AIR);
        }

        @Override
        public boolean isSnow(SimBlock state) {
            return state != null && state.isSnow();
        }

        @Override
        public SimBlock resolveRestoreState(SnowRestorePlan.Entry entry) {
            return baselineOverrides.getOrDefault(entry.pos(), SimBlock.AIR);
        }

        @Override
        public void setState(BlockPos pos, SimBlock state) {
            blocks.put(pos.toImmutable(), state);
            writes++;
        }
    }

    @BeforeAll
    static void services() {
        com.director.core.DirectorServices.initialize();
    }

    @AfterEach
    void cleanup() {
        SeasonBackend.clearOverride();
        SeasonComposition.setDiagnosticsEnabled(false);
        SeasonComposition.clearTraces();
        SeasonSnowManager.get().clearInFlightServerPlansForTest();
        SeasonSnowManager.get().shutdown();
        WaterFreezeManager.get().clearAll();
        SeasonWorldEffects.clear();
        SeasonPerfStats.get().reset();
    }

    @Test
    void clientRestoreDoesNotConsumeEntriesNeededByServerRestore() {
        SeasonSnowManager snow = SeasonSnowManager.get();
        BlockPos p1 = new BlockPos(10, 70, 10);
        BlockPos p2 = new BlockPos(11, 70, 10);

        FakeWorld clientWorld = new FakeWorld();
        FakeWorld serverWorld = new FakeWorld();
        clientWorld.put(p1, SimBlock.SNOW_3);
        clientWorld.put(p2, SimBlock.SNOW_5);
        serverWorld.put(p1, SimBlock.SNOW_3);
        serverWorld.put(p2, SimBlock.SNOW_5);

        snow.putTrackedSnowForTest(p1, null, 3, false);
        snow.putTrackedSnowForTest(p2, null, 5, false);
        snow.markSeasonPlacedForTest(p1);
        snow.markSeasonPlacedForTest(p2);

        SnowRestorePlan plan = snow.buildRestorePlan(TEST_OVERWORLD, false);
        assertEquals(2, plan.size(), "plan must contain all LEGACY-placed and tracked positions");
        assertThrows(UnsupportedOperationException.class, () -> plan.entries().clear(),
                "restore plan entries map must be immutable");

        // 1. Client restores both positions — must NOT mutate plan
        int clientRestored = snow.executeRestorePlanGeneric(clientWorld, plan, false, false);
        plan.markClientCompleted(clientRestored);
        assertEquals(2, clientRestored);
        assertTrue(plan.isClientCompleted());
        assertFalse(plan.isServerCompleted());
        assertEquals(SimBlock.AIR, clientWorld.getState(p1));
        assertEquals(SimBlock.AIR, clientWorld.getState(p2));

        // Server STILL holds snow until server restore task runs
        assertEquals(SimBlock.SNOW_3, serverWorld.getState(p1));
        assertEquals(SimBlock.SNOW_5, serverWorld.getState(p2));

        // In-flight plan keeps provenance active for container visibility until server finishes
        snow.registerInFlightServerPlanForTest(plan);
        snow.restoreAll(null); // idempotent second close call must NOT drop in-flight server plan
        assertTrue(snow.hasInFlightServerRestore(p1));
        assertTrue(snow.shouldRejectSnowRestore(p1));
        assertTrue(snow.mayClearSeasonLeftoverSnow(p1));

        // 2. Server executes the EXACT SAME plan — restores BOTH p1 and p2
        int serverRestored = snow.completeServerRestorePlanGenericForTest(serverWorld, plan);
        assertEquals(2, serverRestored, "server must restore every position client restored");
        assertTrue(plan.isServerCompleted());
        assertEquals(SimBlock.AIR, serverWorld.getState(p1));
        assertEquals(SimBlock.AIR, serverWorld.getState(p2));
        assertFalse(snow.hasInFlightServerRestore(p1));
    }

    @Test
    void asyncServerRestoreNeverOverwritesUserBlockEdits() {
        SeasonSnowManager snow = SeasonSnowManager.get();
        BlockPos editedPos = new BlockPos(20, 70, 20);
        BlockPos snowPos = new BlockPos(21, 70, 20);

        snow.putTrackedSnowForTest(editedPos, null, 2, false);
        snow.putTrackedSnowForTest(snowPos, null, 2, false);
        snow.markSeasonPlacedForTest(editedPos);
        snow.markSeasonPlacedForTest(snowPos);

        SnowRestorePlan plan = snow.buildRestorePlan(TEST_OVERWORLD, false);

        FakeWorld serverWorld = new FakeWorld();
        // User replaced editedPos with STONE before async server restore ran
        serverWorld.put(editedPos, SimBlock.STONE);
        serverWorld.put(snowPos, SimBlock.SNOW_2);

        int cleared = snow.completeServerRestorePlanGenericForTest(serverWorld, plan);
        assertEquals(1, cleared);
        assertEquals(SimBlock.STONE, serverWorld.getState(editedPos),
                "user edit must never be overwritten by async season restore");
        assertEquals(SimBlock.AIR, serverWorld.getState(snowPos));
    }

    @Test
    void naturalAndUserSnowBaselinesArePreservedNotWipedToAir() {
        SeasonSnowManager snow = SeasonSnowManager.get();
        BlockPos naturalPos = new BlockPos(30, 70, 30);
        BlockPos untouchedNaturalPos = new BlockPos(31, 70, 30);

        snow.putTrackedSnowForTest(naturalPos, null, 6, false);
        snow.markSeasonPlacedForTest(naturalPos);

        SnowRestorePlan plan = snow.buildRestorePlan(TEST_OVERWORLD, false);
        assertTrue(plan.contains(naturalPos));
        assertFalse(plan.contains(untouchedNaturalPos));

        FakeWorld serverWorld = new FakeWorld();
        serverWorld.setNaturalBaseline(naturalPos, SimBlock.SNOW_2);
        serverWorld.put(naturalPos, SimBlock.SNOW_6);
        serverWorld.put(untouchedNaturalPos, SimBlock.SNOW_2);

        int restored = snow.completeServerRestorePlanGenericForTest(serverWorld, plan);
        assertEquals(1, restored);
        assertEquals(SimBlock.SNOW_2, serverWorld.getState(naturalPos),
                "natural snow baseline must be restored to original 2 layers, never air");
        assertEquals(SimBlock.SNOW_2, serverWorld.getState(untouchedNaturalPos),
                "untouched natural snow must remain intact");
    }

    @Test
    void sessionTouchedAloneNeverEntersRestorePlan() {
        SeasonSnowManager snow = SeasonSnowManager.get();
        BlockPos touchedOnly = new BlockPos(40, 70, 40);
        snow.putTrackedSnowForTest(touchedOnly, null, 2, false);
        // Untrack without ever marking LEGACY sessionSeasonPlaced
        snow.dropActiveOwnershipKeepSessionTouchForTest(touchedOnly);
        assertTrue(snow.wasTouchedThisSession(touchedOnly));
        assertFalse(snow.ownsPosition(touchedOnly));
        assertFalse(snow.seasonPlacedWorldSnow(touchedOnly));

        SnowRestorePlan plan = snow.buildRestorePlan(TEST_OVERWORLD, false);
        assertFalse(plan.contains(touchedOnly),
                "sessionTouched alone must never authorize deleting world snow");
    }

    @Test
    void closeAndImmediateReopenProtectsNewSessionFromStaleServerRestore() {
        SeasonSnowManager snow = SeasonSnowManager.get();
        BlockPos pos = new BlockPos(50, 70, 50);

        // Session 1 places snow and closes
        snow.putTrackedSnowForTest(pos, null, 4, false);
        snow.markSeasonPlacedForTest(pos);
        SnowRestorePlan oldPlan = snow.buildRestorePlan(TEST_OVERWORLD, false);
        snow.restoreAll(null); // ends session 1

        // Session 2 immediately opens and places snow at the same position
        snow.putTrackedSnowForTest(pos, null, 4, false);
        snow.markSeasonPlacedForTest(pos);

        FakeWorld serverWorld = new FakeWorld();
        serverWorld.put(pos, SimBlock.SNOW_4);

        int cleared = snow.completeServerRestorePlanGenericForTest(serverWorld, oldPlan);
        assertEquals(0, cleared, "stale plan from session 1 must not clobber session 2 snow");
        assertEquals(SimBlock.SNOW_4, serverWorld.getState(pos));
    }

    @Test
    void snowProvenanceDistinguishesNewTemporaryHistoricalAndNaturalSnow() {
        SeasonSnowManager snow = SeasonSnowManager.get();
        BlockPos newTempPos = new BlockPos(70, 71, 70);
        BlockPos historicalPos = new BlockPos(71, 71, 70);
        BlockPos naturalBaselinePos = new BlockPos(72, 71, 70);

        snow.putTrackedSnowForTest(newTempPos, null, 2, false);
        snow.markSeasonPlacedForTest(newTempPos);

        // Category A: current session temporary snow
        assertEquals(SeasonComposition.SnowCategory.NEW_SESSION_TEMPORARY,
                SeasonComposition.classifySnowProvenance(newTempPos, true, false));
        // Category B: untouched snow in snapshot (historical candidate — never silently deleted)
        assertEquals(SeasonComposition.SnowCategory.HISTORICAL_POLLUTION_CANDIDATE,
                SeasonComposition.classifySnowProvenance(historicalPos, true, false));
        // Category C: natural/user snow baseline — always preserved
        assertEquals(SeasonComposition.SnowCategory.NATURAL_OR_USER_SNOW,
                SeasonComposition.classifySnowProvenance(naturalBaselinePos, true, true));
        // Non-snow
        assertEquals(SeasonComposition.SnowCategory.NON_SNOW,
                SeasonComposition.classifySnowProvenance(newTempPos, false, false));
    }

    @Test
    void closeDuringPlaybackCancelsPendingContainerVisibilityTargets() {
        ContainerVisibilityService service = new ContainerVisibilityService(null);
        Container c1 = new Container("building-a");
        Container c2 = new Container("building-b");
        service.showContainerBlocksForTimeline(c1, Set.of(new BlockPos(1, 64, 1)));
        service.showContainerBlocksForTimeline(c2, Set.of(new BlockPos(2, 64, 2)));
        assertEquals(2, service.diagnostics().submitted());

        service.cancelTimelineWorkOnClose();
        assertEquals(0, service.diagnostics().submitted());
        assertEquals(0, service.diagnostics().working());
    }

    @Test
    void blockWriteTracingIsOffByDefaultAndBoundedWhenEnabled() {
        assertFalse(SeasonComposition.diagnosticsEnabled());
        BlockPos pos = new BlockPos(80, 70, 80);
        SeasonComposition.traceWrite("test", SeasonComposition.Side.SERVER, pos,
                null, null, null, UUID.randomUUID(), 1L);
        assertTrue(SeasonComposition.recentTraces().isEmpty());

        SeasonComposition.setDiagnosticsEnabled(true);
        SeasonComposition.setDiagnosticsBudget(3);
        UUID cid = UUID.randomUUID();
        for (int i = 0; i < 10; i++) {
            SeasonComposition.traceWrite("container-show", SeasonComposition.Side.SERVER, pos,
                    null, null, null, cid, 42L);
        }
        List<SeasonComposition.BlockWriteTrace> traces = SeasonComposition.recentTraces();
        assertEquals(3, traces.size(), "trace output must respect configured budget");
        assertEquals(pos, traces.getFirst().pos());
        assertEquals(SeasonComposition.Side.SERVER, traces.getFirst().side());
        assertEquals(cid, traces.getFirst().containerId());
        assertEquals(42L, traces.getFirst().sessionId());
    }

    @Test
    void virtualBackendWritesZeroWorldSnowAndTracksIncrementalDirtyChunks() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        SeasonSnowManager snow = SeasonSnowManager.get();
        BlockPos p1 = new BlockPos(4, 70, 4);
        BlockPos p2 = new BlockPos(36, 70, 4); // different chunk

        snow.putTrackedSnowForTest(p1, null, 3, false);
        snow.putTrackedSnowForTest(p2, null, 5, false);

        assertFalse(snow.seasonPlacedWorldSnow(p1));
        assertFalse(snow.seasonPlacedWorldSnow(p2));
        assertEquals(2, snow.virtualSnowCells().size());
        assertEquals(2, snow.virtualSnowByChunk().size());

        Set<Long> dirty = snow.drainDirtyVirtualChunks();
        assertEquals(2, dirty.size());
        assertTrue(snow.drainDirtyVirtualChunks().isEmpty());

        // Restore plan in VIRTUAL mode must be empty (zero world snow writes to undo)
        SnowRestorePlan plan = snow.buildRestorePlan(TEST_OVERWORLD, true);
        assertTrue(plan.isEmpty(), "VIRTUAL backend must not schedule real-world snow clears");

        // Closing Director releases all virtual snow data
        snow.shutdown();
        assertTrue(snow.virtualSnowCells().isEmpty());
        assertTrue(snow.virtualSnowByChunk().isEmpty());
    }
}
