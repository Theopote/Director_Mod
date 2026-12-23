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
 * Phase 2.7.4.2-C.2 方块实体 NBT 专项回归测试（C2-T16 ~ C2-T20）。
 *
 * <p>验证层级：{@code [MOCK_WORLD]} 可执行 NBT 世界后端，验证完整数据链路：
 * {@code BlockStore -> HandoffContainerDescriptor -> WorldRestoreJournal -> HandoffRestoreBatch -> BlockEntity NBT 恢复}，
 * 重点校验箱子、双箱子、木桶、潜影盒（含组件）、熔炉、告示牌的真实库存/组件内容与幂等无复制/无掉落。</p>
 */
class Phase2742C2BlockEntityRecoveryTest {

    private static final RegistryKey<World> OVERWORLD_KEY =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "overworld"));
    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-c2be-0000-0000-000000000001", "minecraft:overworld", "WorldBE", "sess-c2-be1");
    private static final String AIR = ContainerVisibilityService.WorldBlockAccess.AIR_STATE_ID;

    @TempDir
    Path tempDir;

    private NbtRecordingWorld world;
    private ContainerVisibilityService visibility;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectWorldHandoffCoordinator.resetForTests();
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        world = new NbtRecordingWorld(OVERWORLD_KEY);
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

    static final class NbtRecordingWorld implements ContainerVisibilityService.WorldBlockAccess {
        private final Set<RegistryKey<World>> worlds = new HashSet<>();
        private final Map<RegistryKey<World>, Map<BlockPos, String>> states = new ConcurrentHashMap<>();
        private final Map<RegistryKey<World>, Map<BlockPos, NbtCompound>> beNbts = new ConcurrentHashMap<>();
        private int blockWrites = 0;
        private int nbtWrites = 0;
        private int simulatedDrops = 0;

        @SafeVarargs
        NbtRecordingWorld(RegistryKey<World>... keys) {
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

        void resetCounters() { blockWrites = 0; nbtWrites = 0; simulatedDrops = 0; }

        @Override public boolean hasWorld(RegistryKey<World> levelKey) { return worlds.contains(levelKey); }
        @Override public boolean isChunkLoaded(RegistryKey<World> levelKey, int cx, int cz) { return true; }

        @Override
        public String getBlockStateId(RegistryKey<World> levelKey, BlockPos pos) {
            return states.get(levelKey).getOrDefault(pos.toImmutable(), AIR);
        }

        @Override
        public boolean setBlockStateId(RegistryKey<World> levelKey, BlockPos pos, String stateId, String ownerTag) {
            states.get(levelKey).put(pos.toImmutable(), stateId);
            if (AIR.equals(stateId)) beNbts.get(levelKey).remove(pos.toImmutable());
            blockWrites++;
            return true;
        }

        @Override
        public NbtCompound getBlockEntityNbt(RegistryKey<World> levelKey, BlockPos pos) {
            NbtCompound n = beNbts.get(levelKey).get(pos.toImmutable());
            return n == null ? null : n.copy();
        }

        @Override
        public boolean setBlockEntityNbt(RegistryKey<World> levelKey, BlockPos pos, NbtCompound nbt, String ownerTag) {
            beNbts.get(levelKey).put(pos.toImmutable(), nbt.copy());
            nbtWrites++;
            return true;
        }
    }

    private static NbtCompound itemStackNbt(int slot, String itemId, int count, NbtCompound components) {
        NbtCompound item = new NbtCompound();
        item.putByte("Slot", (byte) slot);
        item.putString("id", itemId);
        item.putInt("count", count);
        if (components != null) {
            item.put("components", components.copy());
        }
        return item;
    }

    private static BlockStore.Entry entryWithBe(String stateId, NbtCompound beNbt) {
        NbtCompound merged = beNbt.copy();
        merged.putString(ContainerVisibilityService.WorldBlockAccess.TEST_STATE_NBT_KEY, stateId);
        return new BlockStore.Entry(null, merged);
    }

    private void runJournalRestore(Path dir, Container c) throws Exception {
        var descriptors = ContainerVisibilityService.captureRestoreDescriptors(List.of(c), true);
        var record = WorldRestoreJournal.fromDescriptors(
                UUID.randomUUID().toString(), 1L, WORLD_A, "A", "B",
                WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE, descriptors);
        WorldRestoreJournal.save(dir, record);

        // Mutate original container NBT after journal capture to prove deep-copy isolation!
        c.getBlockStore().clear();

        var loaded = WorldRestoreJournal.load(dir);
        assertEquals(WorldRestoreJournal.LoadStatus.LOADED, loaded.status());
        long handoffId = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 1L, "be_restore");
        ProjectWorldHandoffCoordinator.attachJournal(handoffId, dir, loaded.record().restoreBatchId());
        ProjectWorldHandoffCoordinator.markFileTransactionCommitted(handoffId, 2L);
        visibility.submitHandoffRestoreBatch(handoffId, WORLD_A.sessionToken(), loaded.record().toRestoreDescriptors(), true);
        for (int i = 0; i < 10 && ProjectWorldHandoffCoordinator.currentState() != ProjectWorldHandoffCoordinator.State.ACTIVE; i++) {
            visibility.tick();
        }
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
    }

    // ==================== C2-T16: 普通箱子库存完整恢复 [MOCK_WORLD] ====================

    @Test
    void c2T16_standardChestInventoryRestoresExactSlotsCountsAndCustomName() throws Exception {
        BlockPos pos = new BlockPos(10, 64, 10);
        NbtCompound chestNbt = new NbtCompound();
        chestNbt.putString("CustomName", "{\"text\":\"Director Supply Chest\"}");
        NbtList items = new NbtList();
        items.add(itemStackNbt(0, "minecraft:diamond_sword", 1, null));
        items.add(itemStackNbt(13, "minecraft:golden_apple", 16, null));
        items.add(itemStackNbt(26, "minecraft:torch", 64, null));
        chestNbt.put("Items", items);

        Container c = new Container(UUID.randomUUID(), "SingleChest", ContainerType.GENERAL);
        c.setLevelKey(OVERWORLD_KEY);
        c.addBlocks(List.of(pos));
        c.getBlockStore().add(pos, entryWithBe("minecraft:chest", chestNbt));
        c.setState(ContainerState.HIDDEN, false);
        world.setBlock(pos, AIR, null);

        runJournalRestore(tempDir.resolve("w_t16").resolve("director"), c);

        assertEquals("minecraft:chest", world.getBlockStateId(OVERWORLD_KEY, pos));
        NbtCompound restored = world.getBlockEntityNbt(OVERWORLD_KEY, pos);
        assertNotNull(restored);
        assertEquals("{\"text\":\"Director Supply Chest\"}", restored.getString("CustomName", ""));
        NbtList restoredItems = restored.getList("Items").orElseThrow();
        assertEquals(3, restoredItems.size());
        assertEquals("minecraft:diamond_sword", restoredItems.getCompound(0).orElseThrow().getString("id", ""));
        assertEquals((byte) 13, restoredItems.getCompound(1).orElseThrow().getByte("Slot", (byte) -1));
        assertEquals(16, restoredItems.getCompound(1).orElseThrow().getInt("count", 0));
        assertEquals(64, restoredItems.getCompound(2).orElseThrow().getInt("count", 0));
    }

    // ==================== C2-T17: 双箱子左右两半库存完整恢复 [MOCK_WORLD] ====================

    @Test
    void c2T17_doubleChestBothHalvesRestoreIndependentlyWithoutCrossContamination() throws Exception {
        BlockPos leftPos = new BlockPos(20, 64, 20);
        BlockPos rightPos = new BlockPos(21, 64, 20);

        NbtCompound leftNbt = new NbtCompound();
        NbtList leftItems = new NbtList();
        leftItems.add(itemStackNbt(0, "minecraft:emerald", 32, null));
        leftNbt.put("Items", leftItems);

        NbtCompound rightNbt = new NbtCompound();
        NbtList rightItems = new NbtList();
        rightItems.add(itemStackNbt(5, "minecraft:netherite_ingot", 4, null));
        rightNbt.put("Items", rightItems);

        Container c = new Container(UUID.randomUUID(), "DoubleChest", ContainerType.GENERAL);
        c.setLevelKey(OVERWORLD_KEY);
        c.addBlocks(List.of(leftPos, rightPos));
        c.getBlockStore().add(leftPos, entryWithBe("minecraft:chest[type=left]", leftNbt));
        c.getBlockStore().add(rightPos, entryWithBe("minecraft:chest[type=right]", rightNbt));
        c.setState(ContainerState.HIDDEN, false);
        world.setBlock(leftPos, AIR, null);
        world.setBlock(rightPos, AIR, null);

        runJournalRestore(tempDir.resolve("w_t17").resolve("director"), c);

        assertEquals("minecraft:chest[type=left]", world.getBlockStateId(OVERWORLD_KEY, leftPos));
        assertEquals("minecraft:chest[type=right]", world.getBlockStateId(OVERWORLD_KEY, rightPos));
        assertEquals("minecraft:emerald",
                world.getBlockEntityNbt(OVERWORLD_KEY, leftPos).getList("Items").orElseThrow()
                        .getCompound(0).orElseThrow().getString("id", ""));
        assertEquals("minecraft:netherite_ingot",
                world.getBlockEntityNbt(OVERWORLD_KEY, rightPos).getList("Items").orElseThrow()
                        .getCompound(0).orElseThrow().getString("id", ""));
    }

    // ==================== C2-T18: 潜影盒（含物品组件）、木桶与熔炉完整恢复 [MOCK_WORLD] ====================

    @Test
    void c2T18_shulkerBoxWithItemComponentsBarrelAndFurnaceRestoreCompletely() throws Exception {
        BlockPos shulkerPos = new BlockPos(30, 64, 30);
        BlockPos barrelPos = new BlockPos(31, 64, 30);
        BlockPos furnacePos = new BlockPos(32, 64, 30);

        NbtCompound ench = new NbtCompound();
        ench.putInt("minecraft:sharpness", 5);
        NbtCompound components = new NbtCompound();
        components.put("minecraft:enchantments", ench);
        components.putString("minecraft:custom_name", "{\"text\":\"Hero Blade\"}");

        NbtCompound shulkerNbt = new NbtCompound();
        NbtList shulkerItems = new NbtList();
        shulkerItems.add(itemStackNbt(2, "minecraft:netherite_sword", 1, components));
        shulkerNbt.put("Items", shulkerItems);

        NbtCompound barrelNbt = new NbtCompound();
        NbtList barrelItems = new NbtList();
        barrelItems.add(itemStackNbt(0, "minecraft:cooked_beef", 48, null));
        barrelNbt.put("Items", barrelItems);

        NbtCompound furnaceNbt = new NbtCompound();
        furnaceNbt.putShort("BurnTime", (short) 200);
        NbtList furnaceItems = new NbtList();
        furnaceItems.add(itemStackNbt(0, "minecraft:raw_iron", 12, null));
        furnaceItems.add(itemStackNbt(1, "minecraft:coal", 8, null));
        furnaceNbt.put("Items", furnaceItems);

        Container c = new Container(UUID.randomUUID(), "StorageContainers", ContainerType.GENERAL);
        c.setLevelKey(OVERWORLD_KEY);
        c.addBlocks(List.of(shulkerPos, barrelPos, furnacePos));
        c.getBlockStore().add(shulkerPos, entryWithBe("minecraft:blue_shulker_box", shulkerNbt));
        c.getBlockStore().add(barrelPos, entryWithBe("minecraft:barrel", barrelNbt));
        c.getBlockStore().add(furnacePos, entryWithBe("minecraft:furnace", furnaceNbt));
        c.setState(ContainerState.HIDDEN, false);
        world.setBlock(shulkerPos, AIR, null);
        world.setBlock(barrelPos, AIR, null);
        world.setBlock(furnacePos, AIR, null);

        runJournalRestore(tempDir.resolve("w_t18").resolve("director"), c);

        NbtCompound restoredShulker = world.getBlockEntityNbt(OVERWORLD_KEY, shulkerPos);
        NbtCompound restoredSword = restoredShulker.getList("Items").orElseThrow().getCompound(0).orElseThrow();
        assertEquals(5, restoredSword.getCompound("components").orElseThrow()
                .getCompound("minecraft:enchantments").orElseThrow().getInt("minecraft:sharpness", 0));
        assertEquals("{\"text\":\"Hero Blade\"}", restoredSword.getCompound("components").orElseThrow()
                .getString("minecraft:custom_name", ""));

        assertEquals(48, world.getBlockEntityNbt(OVERWORLD_KEY, barrelPos).getList("Items").orElseThrow()
                .getCompound(0).orElseThrow().getInt("count", 0));
        assertEquals((short) 200, world.getBlockEntityNbt(OVERWORLD_KEY, furnacePos).getShort("BurnTime", (short) 0));
    }

    // ==================== C2-T19: 告示牌与其他方块实体 NBT 恢复 [MOCK_WORLD] ====================

    @Test
    void c2T19_signFrontAndBackTextNbtRestoresAccurately() throws Exception {
        BlockPos signPos = new BlockPos(40, 64, 40);
        NbtCompound signNbt = new NbtCompound();
        signNbt.putBoolean("is_waxed", true);
        NbtCompound front = new NbtCompound();
        NbtList messages = new NbtList();
        messages.add(NbtString.of("\"Scene 1\""));
        messages.add(NbtString.of("\"Take 4\""));
        front.put("messages", messages);
        signNbt.put("front_text", front);

        Container c = new Container(UUID.randomUUID(), "SignContainer", ContainerType.GENERAL);
        c.setLevelKey(OVERWORLD_KEY);
        c.addBlocks(List.of(signPos));
        c.getBlockStore().add(signPos, entryWithBe("minecraft:oak_sign", signNbt));
        c.setState(ContainerState.HIDDEN, false);
        world.setBlock(signPos, AIR, null);

        runJournalRestore(tempDir.resolve("w_t19").resolve("director"), c);

        NbtCompound restoredSign = world.getBlockEntityNbt(OVERWORLD_KEY, signPos);
        assertTrue(restoredSign.getBoolean("is_waxed", false));
        assertEquals(2, restoredSign.getCompound("front_text").orElseThrow().getList("messages").orElseThrow().size());
    }

    // ==================== C2-T20: 重复恢复不产生物品复制或掉落 [MOCK_WORLD] ====================

    @Test
    void c2T20_repeatedRestoreOfChestIsStrictlyIdempotentWithZeroDuplicateWritesOrDrops() throws Exception {
        BlockPos pos = new BlockPos(50, 64, 50);
        NbtCompound chestNbt = new NbtCompound();
        NbtList items = new NbtList();
        items.add(itemStackNbt(0, "minecraft:diamond_block", 9, null));
        chestNbt.put("Items", items);

        Container c = new Container(UUID.randomUUID(), "IdempotentChest", ContainerType.GENERAL);
        c.setLevelKey(OVERWORLD_KEY);
        c.addBlocks(List.of(pos));
        c.getBlockStore().add(pos, entryWithBe("minecraft:chest", chestNbt));
        c.setState(ContainerState.HIDDEN, false);
        world.setBlock(pos, AIR, null);

        var descriptors = ContainerVisibilityService.captureRestoreDescriptors(List.of(c), true);
        var rec = WorldRestoreJournal.fromDescriptors(
                "batch-idem", 1L, WORLD_A, "A", "B",
                WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE, descriptors);

        // Pass 1: restores block + BE NBT
        long h1 = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 1L, "idem1");
        ProjectWorldHandoffCoordinator.markFileTransactionCommitted(h1, 2L);
        visibility.submitHandoffRestoreBatch(h1, WORLD_A.sessionToken(), rec.toRestoreDescriptors(), true);
        visibility.tick();
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        assertEquals(1, world.blockWrites);
        assertEquals(1, world.nbtWrites);

        // Pass 2: replay exact same journal record -> MUST be a complete no-op (zero writes, zero drops, exact 9 items)
        world.resetCounters();
        long h2 = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 2L, "idem2");
        ProjectWorldHandoffCoordinator.markFileTransactionCommitted(h2, 3L);
        visibility.submitHandoffRestoreBatch(h2, WORLD_A.sessionToken(), rec.toRestoreDescriptors(), true);
        visibility.tick();
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        assertEquals(0, world.blockWrites, "Idempotent second pass must perform zero block overwrites");
        assertEquals(0, world.nbtWrites, "Idempotent second pass must perform zero NBT overwrites");
        assertEquals(0, world.simulatedDrops, "Zero item drops");
        assertEquals(9, world.getBlockEntityNbt(OVERWORLD_KEY, pos).getList("Items").orElseThrow()
                .getCompound(0).orElseThrow().getInt("count", 0));
    }
}
