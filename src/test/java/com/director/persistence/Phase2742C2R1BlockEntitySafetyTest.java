package com.director.persistence;

import com.director.core.DirectorServices;
import com.director.core.container.BlockStore;
import com.director.core.container.Container;
import com.director.core.container.ContainerState;
import com.director.core.container.ContainerType;
import com.director.core.container.visibility.ContainerVisibilityService;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtString;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.2-C.2-R1 恢复冲突保护（同方块不同 NBT）与方块实体权威捕获安全测试。
 * 覆盖：C2R1-T10 ~ C2R1-T17。
 * 验证层级：MOCK_WORLD（真实 ServerWorld 箱子真机验证标注为 MANUAL_REQUIRED）。
 */
class Phase2742C2R1BlockEntitySafetyTest {

    private static final RegistryKey<World> OVERWORLD_KEY =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "overworld"));
    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-c2r1-be00-0000-000000000001", "minecraft:overworld", "WorldR1BE", "sess-r1-be1");
    private static final String AIR = ContainerVisibilityService.WorldBlockAccess.AIR_STATE_ID;

    @TempDir
    Path tempDir;

    private AuthoritativeNbtMockWorld world;
    private ContainerVisibilityService visibility;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectWorldHandoffCoordinator.resetForTests();
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        world = new AuthoritativeNbtMockWorld(OVERWORLD_KEY);
        visibility = new ContainerVisibilityService(null);
        visibility.setWorldBlockAccessForTesting(world);
        visibility.setServerExecutorForTesting(Runnable::run);
        DirectorServices.bindVisibilityService(visibility);
    }

    @AfterEach
    void tearDown() {
        ProjectWorldHandoffCoordinator.resetForTests();
        DirectorServices.bindVisibilityService(null);
        ProjectWorldBinding.overrideForTesting(null);
    }

    static final class AuthoritativeNbtMockWorld implements ContainerVisibilityService.WorldBlockAccess {
        private final Set<RegistryKey<World>> worlds = new HashSet<>();
        private final Map<RegistryKey<World>, Map<BlockPos, String>> states = new ConcurrentHashMap<>();
        private final Map<RegistryKey<World>, Map<BlockPos, NbtCompound>> beNbts = new ConcurrentHashMap<>();
        private final Set<BlockPos> dirtyMarked = ConcurrentHashMap.newKeySet();
        private volatile boolean failAuthoritativeCapture = false;
        private int blockWrites = 0;
        private int nbtWrites = 0;

        @SafeVarargs
        AuthoritativeNbtMockWorld(RegistryKey<World>... keys) {
            for (RegistryKey<World> k : keys) {
                worlds.add(k);
                states.put(k, new ConcurrentHashMap<>());
                beNbts.put(k, new ConcurrentHashMap<>());
            }
        }

        void setBlock(BlockPos pos, String state, NbtCompound beNbt) {
            states.get(OVERWORLD_KEY).put(pos.toImmutable(), state);
            if (beNbt != null) beNbts.get(OVERWORLD_KEY).put(pos.toImmutable(), beNbt.copy());
            else beNbts.get(OVERWORLD_KEY).remove(pos.toImmutable());
        }

        void resetCounters() { blockWrites = 0; nbtWrites = 0; dirtyMarked.clear(); }

        @Override public boolean hasWorld(RegistryKey<World> levelKey) { return worlds.contains(levelKey); }
        @Override public boolean isChunkLoaded(RegistryKey<World> levelKey, int cx, int cz) { return true; }
        @Override public String getBlockStateId(RegistryKey<World> levelKey, BlockPos pos) {
            return states.get(levelKey).getOrDefault(pos.toImmutable(), AIR);
        }
        @Override public boolean setBlockStateId(RegistryKey<World> levelKey, BlockPos pos, String stateId, String ownerTag) {
            states.get(levelKey).put(pos.toImmutable(), stateId);
            if (AIR.equals(stateId)) beNbts.get(levelKey).remove(pos.toImmutable());
            dirtyMarked.add(pos.toImmutable());
            blockWrites++;
            return true;
        }
        @Override public boolean hasBlockEntity(RegistryKey<World> levelKey, BlockPos pos) {
            String st = getBlockStateId(levelKey, pos);
            return st.contains("chest") || st.contains("sign") || st.contains("barrel") || st.contains("shulker");
        }
        @Override public NbtCompound getBlockEntityNbt(RegistryKey<World> levelKey, BlockPos pos) {
            NbtCompound n = beNbts.get(levelKey).get(pos.toImmutable());
            return n == null ? null : n.copy();
        }
        @Override public NbtCompound captureAuthoritativeBlockEntityNbt(RegistryKey<World> levelKey, BlockPos pos) {
            if (failAuthoritativeCapture) return null;
            return getBlockEntityNbt(levelKey, pos);
        }
        @Override public boolean setBlockEntityNbt(RegistryKey<World> levelKey, BlockPos pos, NbtCompound nbt, String ownerTag) {
            beNbts.get(levelKey).put(pos.toImmutable(), nbt.copy());
            dirtyMarked.add(pos.toImmutable());
            nbtWrites++;
            return true;
        }
    }

    private static NbtCompound chestWithItem(String itemId, int count) {
        NbtCompound nbt = new NbtCompound();
        NbtList items = new NbtList();
        NbtCompound item = new NbtCompound();
        item.putByte("Slot", (byte) 0);
        item.putString("id", itemId);
        item.putInt("count", count);
        items.add(item);
        nbt.put("Items", items);
        return nbt;
    }

    private static NbtCompound signWithText(String line1) {
        NbtCompound nbt = new NbtCompound();
        NbtCompound front = new NbtCompound();
        NbtList msgs = new NbtList();
        msgs.add(NbtString.of("\"" + line1 + "\""));
        front.put("messages", msgs);
        nbt.put("front_text", front);
        return nbt;
    }

    private void runSingleBlockJournalRestore(Path dir, BlockPos pos, String expectedState, NbtCompound expectedBe) throws Exception {
        var ce = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), "RestoreBE", "minecraft:overworld",
                List.of(new WorldRestoreJournal.BlockEntry(pos.asLong(), null, expectedBe, expectedState)));
        var rec = new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, UUID.randomUUID().toString(), 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                0, 1, 0, null, List.of(ce));
        WorldRestoreJournal.save(dir, rec);

        ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A);
        for (int i = 0; i < 5 && ProjectWorldHandoffCoordinator.currentState() != ProjectWorldHandoffCoordinator.State.ACTIVE; i++) {
            visibility.tick();
        }
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
    }

    // ==================== C2R1-T10: 不同 BlockState 的用户修改保护 [MOCK_WORLD] ====================

    @Test
    void c2r1T10_differentBlockStateUserEditIsPreservedAndRecordedInConflictSummary() throws Exception {
        BlockPos pos = new BlockPos(1, 64, 1);
        world.setBlock(pos, "minecraft:diamond_block", null);

        runSingleBlockJournalRestore(tempDir.resolve("t10").resolve("director"), pos, "minecraft:stone", null);

        assertEquals("minecraft:diamond_block", world.getBlockStateId(OVERWORLD_KEY, pos));
        assertNotNull(ProjectWorldHandoffCoordinator.lastConflictSummary(),
                "Conflict skip must be surfaced in conflict summary, never silently hidden");
    }

    // ==================== C2R1-T11: 相同 BlockState 不同箱子库存的保护 [MOCK_WORLD] ====================

    @Test
    void c2r1T11_sameChestBlockWithDifferentUserInventoryIsPreservedNotOverwritten() throws Exception {
        BlockPos pos = new BlockPos(2, 64, 2);
        NbtCompound userInventoryB = chestWithItem("minecraft:netherite_ingot", 12);
        NbtCompound oldInventoryA = chestWithItem("minecraft:cobblestone", 64);
        world.setBlock(pos, "minecraft:chest", userInventoryB);
        world.resetCounters();

        runSingleBlockJournalRestore(tempDir.resolve("t11").resolve("director"), pos, "minecraft:chest", oldInventoryA);

        assertEquals("minecraft:netherite_ingot",
                world.getBlockEntityNbt(OVERWORLD_KEY, pos).getList("Items").orElseThrow()
                        .getCompound(0).orElseThrow().getString("id", ""),
                "User's newer chest inventory B must NOT be overwritten by old restore inventory A");
        assertEquals(0, world.nbtWrites);
        assertNotNull(ProjectWorldHandoffCoordinator.lastConflictSummary());
    }

    // ==================== C2R1-T12: 相同告示牌不同文字的保护 [MOCK_WORLD] ====================

    @Test
    void c2r1T12_sameSignBlockWithDifferentUserTextIsPreservedNotOverwritten() throws Exception {
        BlockPos pos = new BlockPos(3, 64, 3);
        NbtCompound userSignB = signWithText("User Updated Sign B");
        NbtCompound oldSignA = signWithText("Old Sign A");
        world.setBlock(pos, "minecraft:oak_sign", userSignB);
        world.resetCounters();

        runSingleBlockJournalRestore(tempDir.resolve("t12").resolve("director"), pos, "minecraft:oak_sign", oldSignA);

        assertEquals(userSignB, world.getBlockEntityNbt(OVERWORLD_KEY, pos));
        assertEquals(0, world.nbtWrites);
        assertNotNull(ProjectWorldHandoffCoordinator.lastConflictSummary());
    }

    // ==================== C2R1-T13: 完全相同 NBT 的幂等恢复 [MOCK_WORLD] ====================

    @Test
    void c2r1T13_identicalBlockStateAndNbtSkipsCleanlyWithZeroConflictAndZeroWrites() throws Exception {
        BlockPos pos = new BlockPos(4, 64, 4);
        NbtCompound chestNbt = chestWithItem("minecraft:emerald", 10);
        world.setBlock(pos, "minecraft:chest", chestNbt);
        world.resetCounters();

        runSingleBlockJournalRestore(tempDir.resolve("t13").resolve("director"), pos, "minecraft:chest", chestNbt);

        assertEquals(0, world.blockWrites);
        assertEquals(0, world.nbtWrites);
        assertNull(ProjectWorldHandoffCoordinator.lastConflictSummary(), "Identical state+NBT is idempotent, not a conflict");
    }

    // ==================== C2R1-T14: 历史非空但不完整 NBT（缺少 Items）触发服务端权威重捕 [MOCK_WORLD] ====================

    @Test
    void c2r1T14_legacyNonEmptyIncompleteClientChestNbtTriggersAuthoritativeServerCaptureBeforeHide() {
        BlockPos pos = new BlockPos(5, 64, 5);
        NbtCompound realServerItems = chestWithItem("minecraft:diamond", 64);
        world.setBlock(pos, "minecraft:chest", realServerItems);

        // Simulate legacy container with NON-EMPTY client NBT lacking "Items"
        NbtCompound incompleteLegacyNbt = new NbtCompound();
        incompleteLegacyNbt.putString("CustomName", "\"Old Client Tag\"");
        incompleteLegacyNbt.putString(ContainerVisibilityService.WorldBlockAccess.TEST_STATE_NBT_KEY, "minecraft:chest");

        Container c = new Container(UUID.randomUUID(), "LegacyChest", ContainerType.GENERAL);
        c.setLevelKey(OVERWORLD_KEY);
        c.addBlocks(List.of(pos));
        c.getBlockStore().add(pos, new BlockStore.Entry(null, incompleteLegacyNbt));

        visibility.hideContainer(c);
        for (int i = 0; i < 5 && !AIR.equals(world.getBlockStateId(OVERWORLD_KEY, pos)); i++) visibility.tick();
        assertEquals(AIR, world.getBlockStateId(OVERWORLD_KEY, pos));

        // Now restore via handoff -> MUST restore the 64 diamonds captured authoritatively from server!
        c.setState(ContainerState.HIDDEN, false);
        var descriptors = ContainerVisibilityService.captureRestoreDescriptors(List.of(c), true);
        long handoffId = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 1L, "t14");
        ProjectWorldHandoffCoordinator.markFileTransactionCommitted(handoffId, 2L);
        visibility.submitHandoffRestoreBatch(handoffId, WORLD_A.sessionToken(), descriptors, true);
        for (int i = 0; i < 5 && ProjectWorldHandoffCoordinator.currentState() != ProjectWorldHandoffCoordinator.State.ACTIVE; i++) {
            visibility.tick();
        }

        NbtCompound restored = world.getBlockEntityNbt(OVERWORLD_KEY, pos);
        assertNotNull(restored);
        assertEquals("minecraft:diamond", restored.getList("Items").orElseThrow().getCompound(0).orElseThrow().getString("id", ""));
        assertEquals(64, restored.getList("Items").orElseThrow().getCompound(0).orElseThrow().getInt("count", 0));
    }

    // ==================== C2R1-T15: 创建容器后修改箱子库存，隐藏前捕获最新权威库存 [MOCK_WORLD] ====================

    @Test
    void c2r1T15_chestInventoryModifiedAfterContainerCreationIsCapturedAuthoritativelyBeforeHide() {
        BlockPos pos = new BlockPos(6, 64, 6);
        world.setBlock(pos, "minecraft:chest", chestWithItem("minecraft:apple", 5));

        // Client created container with state only (beNbt == null, matching C.2-F fix in BlockStore.putCaptured!)
        NbtCompound stateOnly = new NbtCompound();
        stateOnly.putString(ContainerVisibilityService.WorldBlockAccess.TEST_STATE_NBT_KEY, "minecraft:chest");
        Container c = new Container(UUID.randomUUID(), "UpdatedChest", ContainerType.GENERAL);
        c.setLevelKey(OVERWORLD_KEY);
        c.addBlocks(List.of(pos));
        c.getBlockStore().add(pos, new BlockStore.Entry(null, stateOnly));

        // User modifies real chest inventory BEFORE hiding!
        world.setBlock(pos, "minecraft:chest", chestWithItem("minecraft:golden_carrot", 32));

        visibility.hideContainer(c);
        for (int i = 0; i < 5 && !AIR.equals(world.getBlockStateId(OVERWORLD_KEY, pos)); i++) visibility.tick();
        assertEquals(AIR, world.getBlockStateId(OVERWORLD_KEY, pos));

        visibility.showContainer(c);
        for (int i = 0; i < 5 && !"minecraft:chest".equals(world.getBlockStateId(OVERWORLD_KEY, pos)); i++) visibility.tick();

        NbtCompound restored = world.getBlockEntityNbt(OVERWORLD_KEY, pos);
        assertEquals("minecraft:golden_carrot", restored.getList("Items").orElseThrow().getCompound(0).orElseThrow().getString("id", ""));
        assertEquals(32, restored.getList("Items").orElseThrow().getCompound(0).orElseThrow().getInt("count", 0));
    }

    // ==================== C2R1-T16: 权威 NBT 捕获失败时绝不删除真实方块 [MOCK_WORLD] ====================

    @Test
    void c2r1T16_authoritativeNbtCaptureFailureRefusesToDeleteRealChestBlock() {
        BlockPos pos = new BlockPos(7, 64, 7);
        NbtCompound preciousItems = chestWithItem("minecraft:nether_star", 3);
        world.setBlock(pos, "minecraft:chest", preciousItems);
        world.failAuthoritativeCapture = true;

        NbtCompound stateOnly = new NbtCompound();
        stateOnly.putString(ContainerVisibilityService.WorldBlockAccess.TEST_STATE_NBT_KEY, "minecraft:chest");
        Container c = new Container(UUID.randomUUID(), "ProtectedChest", ContainerType.GENERAL);
        c.setLevelKey(OVERWORLD_KEY);
        c.addBlocks(List.of(pos));
        c.getBlockStore().add(pos, new BlockStore.Entry(null, stateOnly));

        visibility.hideContainer(c);
        for (int i = 0; i < 5; i++) visibility.tick();

        assertEquals("minecraft:chest", world.getBlockStateId(OVERWORLD_KEY, pos),
                "When authoritative NBT capture fails, real chest MUST NOT be deleted to AIR");
        assertEquals(preciousItems, world.getBlockEntityNbt(OVERWORLD_KEY, pos));
    }

    // ==================== C2R1-T17: 方块实体恢复后标记 dirty 与区块持久化链路 [MOCK_WORLD] ====================

    @Test
    void c2r1T17_blockEntityRestoreMarksDirtyAndPersistsThroughJournalLifecycle() throws Exception {
        BlockPos pos = new BlockPos(8, 64, 8);
        NbtCompound chestNbt = chestWithItem("minecraft:beacon", 1);
        world.setBlock(pos, AIR, null);
        world.resetCounters();

        runSingleBlockJournalRestore(tempDir.resolve("t17").resolve("director"), pos, "minecraft:chest", chestNbt);

        assertTrue(world.dirtyMarked.contains(pos), "Restored BlockEntity position must be marked dirty for chunk persistence");
        assertEquals(chestNbt, world.getBlockEntityNbt(OVERWORLD_KEY, pos));
    }
}
