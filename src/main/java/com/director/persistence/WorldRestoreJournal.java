package com.director.persistence;

import com.director.core.container.BlockStore;
import com.director.core.container.visibility.ContainerVisibilityService;
import net.minecraft.block.BlockState;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtHelper;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtSizeTracker;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 真实世界持久化恢复日志（Phase 2.7.4.2-C.2）。
 *
 * <p>严格按 Minecraft 世界存档目录隔离（{@code <world>/director/world_restore_journal.dat}），
 * 绝不使用全局共享恢复文件，绝不修改 Director Archive Format v2 或 Timeline Schema v2。</p>
 *
 * <p>二进制封装格式（Format v1）：
 * {@code magic("DWJR") + int version(1) + int sha256Len(32) + byte[32] sha256 + int payloadLen + byte[payloadLen] compressedNbt}。
 * 写入采用临时文件原子替换（{@link AtomicFileWriter}），并在替换前保留上一份有效备份
 * {@code world_restore_journal.dat.prev}，确保写入失败绝不破坏唯一有效恢复记录。</p>
 */
public final class WorldRestoreJournal {

    private static final Logger LOGGER = LoggerFactory.getLogger(WorldRestoreJournal.class);

    public static final String JOURNAL_FILE_NAME = "world_restore_journal.dat";
    public static final String BACKUP_FILE_NAME = "world_restore_journal.dat.prev";
    public static final int FORMAT_VERSION = 1;
    private static final byte[] MAGIC = new byte[]{'D', 'W', 'J', 'R'};
    private static final long MAX_TRACKED_NBT_BYTES = 256L * 1024 * 1024; // 256 MiB
    private static final int MAX_ENVELOPE_BYTES = 128 * 1024 * 1024;      // 128 MiB

    private static final Map<Path, Object> WORLD_LOCKS = new ConcurrentHashMap<>();

    private WorldRestoreJournal() {}

    /** 持久化恢复记录生命周期状态。 */
    public enum JournalState {
        /** 工程文件尚未 COMMITTED 前预写入；若事务未提交可安全清理，绝不误恢复仍有效的工程 A。 */
        PREPARED,
        /** 工程文件已 COMMITTED，真实世界恢复责任已正式生效。 */
        COMMITTED_PENDING_RESTORE,
        /** 正在按分帧预算恢复中。 */
        DRAINING,
        /** 全部方块已写入服务端内存，等待区块持久化确认后再安全清理。 */
        AWAITING_CHUNK_PERSISTENCE,
        /** 恢复失败，保留完整恢复数据与诊断原因，等待用户安全重试。 */
        DEGRADED
    }

    /** 单方块恢复条目（支持生产真实 BlockState + 完整 BlockEntity NBT，以及无头测试态 stateId）。 */
    public record BlockEntry(
            long posLong,
            BlockState state,
            NbtCompound beNbt,
            String testStateId
    ) {
        public BlockPos pos() {
            return BlockPos.fromLong(posLong);
        }

        public BlockEntry deepCopy() {
            return new BlockEntry(posLong, state, beNbt == null ? null : beNbt.copy(), testStateId);
        }
    }

    /** 单容器恢复条目。 */
    public record ContainerEntry(
            UUID containerId,
            String containerName,
            String levelKey,
            List<BlockEntry> blocks
    ) {
        public RegistryKey<World> registryKey() {
            if (levelKey == null || levelKey.isBlank()) return null;
            Identifier id = Identifier.tryParse(levelKey);
            return id == null ? null : RegistryKey.of(RegistryKeys.WORLD, id);
        }
    }

    /** 完整世界恢复日志记录。 */
    public record JournalRecord(
            int formatVersion,
            String restoreBatchId,
            long handoffId,
            String worldIdentity,
            String dimensionKey,
            String sourceProjectIdentity,
            String targetProjectIdentity,
            long createdAtEpochMs,
            JournalState state,
            int completedBlocks,
            int totalBlocks,
            int retryCount,
            String failureReason,
            List<ContainerEntry> containers
    ) {
        public JournalRecord withState(JournalState nextState, int nextCompleted, int nextRetryCount, String nextFailureReason) {
            return new JournalRecord(
                    formatVersion, restoreBatchId, handoffId, worldIdentity, dimensionKey,
                    sourceProjectIdentity, targetProjectIdentity, createdAtEpochMs,
                    nextState, nextCompleted, totalBlocks, nextRetryCount, nextFailureReason, containers);
        }

        /** 转换为 ContainerVisibilityService 可直接执行的不可变恢复描述符。 */
        public List<ContainerVisibilityService.HandoffContainerDescriptor> toRestoreDescriptors() {
            List<ContainerVisibilityService.HandoffContainerDescriptor> list = new ArrayList<>(containers.size());
            for (ContainerEntry ce : containers) {
                BlockStore store = new BlockStore();
                List<BlockPos> positions = new ArrayList<>(ce.blocks().size());
                for (BlockEntry be : ce.blocks()) {
                    BlockPos pos = be.pos().toImmutable();
                    positions.add(pos);
                    NbtCompound nbtCopy = be.beNbt() == null ? null : be.beNbt().copy();
                    if (be.state() == null && be.testStateId() != null) {
                        if (nbtCopy == null) nbtCopy = new NbtCompound();
                        nbtCopy.putString(ContainerVisibilityService.WorldBlockAccess.TEST_STATE_NBT_KEY, be.testStateId());
                    }
                    store.add(pos, new BlockStore.Entry(be.state(), nbtCopy));
                }
                list.add(new ContainerVisibilityService.HandoffContainerDescriptor(
                        ce.containerId(), ce.containerName(), ce.registryKey(), true, store, List.copyOf(positions)));
            }
            return List.copyOf(list);
        }
    }

    public enum LoadStatus {
        NONE,
        LOADED,
        CORRUPTED
    }

    public record LoadOutcome(LoadStatus status, JournalRecord record, String errorMessage) {
        public static LoadOutcome none() { return new LoadOutcome(LoadStatus.NONE, null, null); }
        public static LoadOutcome loaded(JournalRecord rec) { return new LoadOutcome(LoadStatus.LOADED, rec, null); }
        public static LoadOutcome corrupted(String error) { return new LoadOutcome(LoadStatus.CORRUPTED, null, error); }
    }

    /** 写盘故障注入钩子（仅供 C.2 测试验证临时文件失败保留旧有效记录）。 */
    public interface WriteHook {
        WriteHook NOOP = target -> {};
        void beforeWrite(Path journalFile) throws IOException;
    }

    private static volatile WriteHook testWriteHook = WriteHook.NOOP;

    public static void setWriteHookForTesting(WriteHook hook) {
        testWriteHook = hook != null ? hook : WriteHook.NOOP;
    }

    public static Path journalFileFor(Path worldDirectorDir) {
        if (worldDirectorDir == null) return null;
        return worldDirectorDir.toAbsolutePath().normalize().resolve(JOURNAL_FILE_NAME);
    }

    public static Path backupFileFor(Path worldDirectorDir) {
        if (worldDirectorDir == null) return null;
        return worldDirectorDir.toAbsolutePath().normalize().resolve(BACKUP_FILE_NAME);
    }

    private static Object worldLock(Path worldDirectorDir) {
        return WORLD_LOCKS.computeIfAbsent(worldDirectorDir.toAbsolutePath().normalize(), k -> new Object());
    }

    /** 从捕获的不可变恢复描述符构造持久化记录（全部 NBT 深拷贝）。 */
    public static JournalRecord fromDescriptors(
            String restoreBatchId,
            long handoffId,
            ProjectWorldBinding.Binding binding,
            String sourceProjectIdentity,
            String targetProjectIdentity,
            JournalState initialState,
            List<ContainerVisibilityService.HandoffContainerDescriptor> descriptors) {
        List<ContainerEntry> entries = new ArrayList<>();
        int totalBlocks = 0;
        if (descriptors != null) {
            for (ContainerVisibilityService.HandoffContainerDescriptor desc : descriptors) {
                if (desc == null || desc.containerId() == null) continue;
                BlockStore store = desc.persistentBlockStoreCopy();
                if (store == null || store.isEmpty()) continue;
                List<BlockEntry> blocks = new ArrayList<>(store.size());
                for (BlockPos pos : store.positions()) {
                    if (pos == null) continue;
                    BlockStore.Entry e = store.get(pos);
                    if (e == null) continue;
                    String testStateId = null;
                    if (e.state == null && e.beNbt != null
                            && e.beNbt.contains(ContainerVisibilityService.WorldBlockAccess.TEST_STATE_NBT_KEY)) {
                        testStateId = e.beNbt.getString(ContainerVisibilityService.WorldBlockAccess.TEST_STATE_NBT_KEY).orElse(null);
                    }
                    if (e.state == null && testStateId == null) continue;
                    blocks.add(new BlockEntry(pos.asLong(), e.state, e.beNbt == null ? null : e.beNbt.copy(), testStateId));
                }
                if (!blocks.isEmpty()) {
                    totalBlocks += blocks.size();
                    String lvl = desc.levelKey() != null ? desc.levelKey().getValue().toString() : "";
                    entries.add(new ContainerEntry(desc.containerId(), desc.containerName(), lvl, List.copyOf(blocks)));
                }
            }
        }
        return new JournalRecord(
                FORMAT_VERSION,
                restoreBatchId != null ? restoreBatchId : UUID.randomUUID().toString(),
                handoffId,
                binding != null ? binding.worldIdentity() : null,
                binding != null ? binding.dimensionKey() : null,
                sourceProjectIdentity != null ? sourceProjectIdentity : "",
                targetProjectIdentity != null ? targetProjectIdentity : "",
                System.currentTimeMillis(),
                initialState != null ? initialState : JournalState.PREPARED,
                0,
                totalBlocks,
                0,
                null,
                List.copyOf(entries));
    }

    /** 原子写入恢复记录（含 SHA-256 校验与前一份有效记录备份保护）。 */
    public static void save(Path worldDirectorDir, JournalRecord record) throws IOException {
        Objects.requireNonNull(worldDirectorDir, "worldDirectorDir");
        Objects.requireNonNull(record, "record");
        Path dir = worldDirectorDir.toAbsolutePath().normalize();
        Path file = journalFileFor(dir);
        Path backup = backupFileFor(dir);

        synchronized (worldLock(dir)) {
            Files.createDirectories(dir);
            byte[] encoded = encodeEnvelope(record);
            testWriteHook.beforeWrite(file);
            if (Files.isRegularFile(file)) {
                byte[] existing = Files.readAllBytes(file);
                // R1-F: 仅在当前主文件完整有效时才更新 .prev 备份，绝不用损坏的主文件覆盖唯一有效备份！
                boolean existingValid = false;
                try {
                    decodeEnvelope(existing);
                    existingValid = true;
                } catch (Exception ignored) {
                }
                if (existingValid) {
                    AtomicFileWriter.write(backup, tmp -> Files.write(tmp, existing));
                }
            }
            AtomicFileWriter.write(file, tmp -> Files.write(tmp, encoded));
        }
    }

    /** 校验并读取指定世界的恢复记录（不修改文件；损坏时明确返回 CORRUPTED）。 */
    public static LoadOutcome load(Path worldDirectorDir) {
        if (worldDirectorDir == null) return LoadOutcome.none();
        Path dir = worldDirectorDir.toAbsolutePath().normalize();
        Path file = journalFileFor(dir);
        synchronized (worldLock(dir)) {
            if (!Files.exists(file)) {
                return LoadOutcome.none();
            }
            try {
                if (!Files.isRegularFile(file)) {
                    return LoadOutcome.corrupted("恢复记录路径不是常规文件: " + file);
                }
                long size = Files.size(file);
                if (size <= 0 || size > MAX_ENVELOPE_BYTES) {
                    return LoadOutcome.corrupted("恢复记录大小非法（" + size + " 字节）");
                }
                byte[] raw = Files.readAllBytes(file);
                JournalRecord record = decodeEnvelope(raw);
                return LoadOutcome.loaded(record);
            } catch (Exception e) {
                LOGGER.error("[WorldRestoreJournal] 读取或校验恢复记录失败 {}: {}", file, e.getMessage());
                return LoadOutcome.corrupted("恢复记录已损坏或写入不完整：" + e.getMessage());
            }
        }
    }

    /**
     * 安全删除恢复记录（仅在区块持久化确认或未提交 PREPARED 清理时调用）。
     * 若传入 {@code expectedBatchId} 非空，则仅在当前磁盘记录 batchId 匹配时删除，防止误删新批次记录。
     */
    public static boolean deleteIfMatches(Path worldDirectorDir, String expectedBatchId) {
        if (worldDirectorDir == null) return false;
        Path dir = worldDirectorDir.toAbsolutePath().normalize();
        Path file = journalFileFor(dir);
        Path backup = backupFileFor(dir);
        synchronized (worldLock(dir)) {
            if (!Files.exists(file)) {
                deleteQuietly(backup);
                return true;
            }
            if (expectedBatchId != null && !expectedBatchId.isBlank()) {
                LoadOutcome existing = load(dir);
                if (existing.status() == LoadStatus.LOADED
                        && !expectedBatchId.equals(existing.record().restoreBatchId())) {
                    LOGGER.warn("[WorldRestoreJournal] 跳过删除：磁盘恢复记录 batchId={} 与目标 {} 不匹配",
                            existing.record().restoreBatchId(), expectedBatchId);
                    return false;
                }
                if (existing.status() == LoadStatus.CORRUPTED) {
                    LOGGER.warn("[WorldRestoreJournal] 拒绝自动删除已损坏恢复记录: {}", file);
                    return false;
                }
            }
            boolean deleted = deleteQuietly(file);
            deleteQuietly(backup);
            return deleted;
        }
    }

    private static boolean deleteQuietly(Path p) {
        try {
            return Files.deleteIfExists(p);
        } catch (IOException e) {
            LOGGER.warn("[WorldRestoreJournal] 删除恢复文件失败 {}: {}", p, e.getMessage());
            return false;
        }
    }

    // ==================== 编码与完整性校验 ====================

    public static byte[] encodeEnvelope(JournalRecord record) throws IOException {
        NbtCompound root = toNbt(record);
        ByteArrayOutputStream payloadOut = new ByteArrayOutputStream();
        NbtIo.writeCompressed(root, payloadOut);
        byte[] payload = payloadOut.toByteArray();
        byte[] sha256 = sha256(payload);

        ByteArrayOutputStream envOut = new ByteArrayOutputStream(MAGIC.length + 4 + 4 + sha256.length + 4 + payload.length);
        try (DataOutputStream dos = new DataOutputStream(envOut)) {
            dos.write(MAGIC);
            dos.writeInt(FORMAT_VERSION);
            dos.writeInt(sha256.length);
            dos.write(sha256);
            dos.writeInt(payload.length);
            dos.write(payload);
        }
        return envOut.toByteArray();
    }

    public static JournalRecord decodeEnvelope(byte[] raw) throws IOException {
        if (raw == null || raw.length < MAGIC.length + 12) {
            throw new IOException("文件头长度不足");
        }
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(raw))) {
            byte[] magic = new byte[MAGIC.length];
            dis.readFully(magic);
            if (!Arrays.equals(MAGIC, magic)) {
                throw new IOException("魔数不匹配，非有效的 Director 世界恢复记录");
            }
            int version = dis.readInt();
            if (version != FORMAT_VERSION) {
                throw new IOException("不支持的恢复记录格式版本: " + version);
            }
            int hashLen = dis.readInt();
            if (hashLen != 32) {
                throw new IOException("非法的 SHA-256 摘要长度: " + hashLen);
            }
            byte[] expectedSha = new byte[hashLen];
            dis.readFully(expectedSha);
            int payloadLen = dis.readInt();
            if (payloadLen <= 0 || payloadLen > MAX_ENVELOPE_BYTES || dis.available() != payloadLen) {
                throw new IOException("载荷长度与文件实际长度不一致（截断或尾部污染）");
            }
            byte[] payload = new byte[payloadLen];
            dis.readFully(payload);
            byte[] actualSha = sha256(payload);
            if (!Arrays.equals(expectedSha, actualSha)) {
                throw new IOException("SHA-256 完整性校验失败");
            }
            NbtCompound root = NbtIo.readCompressed(new ByteArrayInputStream(payload), NbtSizeTracker.of(MAX_TRACKED_NBT_BYTES));
            return fromNbt(root);
        }
    }

    private static NbtCompound toNbt(JournalRecord rec) {
        NbtCompound root = new NbtCompound();
        root.putInt("formatVersion", rec.formatVersion());
        root.putString("restoreBatchId", rec.restoreBatchId() != null ? rec.restoreBatchId() : "");
        root.putLong("handoffId", rec.handoffId());
        if (rec.worldIdentity() != null) root.putString("worldIdentity", rec.worldIdentity());
        if (rec.dimensionKey() != null) root.putString("dimensionKey", rec.dimensionKey());
        root.putString("sourceProjectIdentity", rec.sourceProjectIdentity() != null ? rec.sourceProjectIdentity() : "");
        root.putString("targetProjectIdentity", rec.targetProjectIdentity() != null ? rec.targetProjectIdentity() : "");
        root.putLong("createdAtEpochMs", rec.createdAtEpochMs());
        root.putString("state", rec.state().name());
        root.putInt("completedBlocks", rec.completedBlocks());
        root.putInt("totalBlocks", rec.totalBlocks());
        root.putInt("retryCount", rec.retryCount());
        if (rec.failureReason() != null) root.putString("failureReason", rec.failureReason());

        NbtList containerList = new NbtList();
        for (ContainerEntry ce : rec.containers()) {
            NbtCompound cTag = new NbtCompound();
            cTag.putString("containerId", ce.containerId().toString());
            cTag.putString("containerName", ce.containerName() != null ? ce.containerName() : "");
            cTag.putString("levelKey", ce.levelKey() != null ? ce.levelKey() : "");
            NbtList blockList = new NbtList();
            for (BlockEntry be : ce.blocks()) {
                NbtCompound bTag = new NbtCompound();
                bTag.putLong("pos", be.posLong());
                if (be.state() != null) {
                    bTag.put("state", NbtHelper.fromBlockState(be.state()));
                }
                if (be.testStateId() != null) {
                    bTag.putString("testStateId", be.testStateId());
                }
                if (be.beNbt() != null) {
                    bTag.put("be", be.beNbt().copy());
                }
                blockList.add(bTag);
            }
            cTag.put("blocks", blockList);
            containerList.add(cTag);
        }
        root.put("containers", containerList);
        return root;
    }

    private static JournalRecord fromNbt(NbtCompound root) throws IOException {
        if (root == null) throw new IOException("恢复记录 NBT 为空");
        int fmt = root.getInt("formatVersion", -1);
        if (fmt != FORMAT_VERSION) throw new IOException("恢复记录内部格式版本不匹配: " + fmt);
        String batchId = root.getString("restoreBatchId", "");
        if (batchId.isBlank()) throw new IOException("缺少 restoreBatchId");
        JournalState state;
        try {
            state = JournalState.valueOf(root.getString("state", ""));
        } catch (IllegalArgumentException e) {
            throw new IOException("未知的恢复记录状态: " + root.getString("state", ""));
        }

        List<ContainerEntry> containers = new ArrayList<>();
        NbtList cList = root.getList("containers").orElseGet(NbtList::new);
        for (int i = 0; i < cList.size(); i++) {
            NbtCompound cTag = cList.getCompound(i).orElse(null);
            if (cTag == null) continue;
            UUID cid;
            try {
                cid = UUID.fromString(cTag.getString("containerId", ""));
            } catch (IllegalArgumentException e) {
                throw new IOException("非法容器 UUID: " + cTag.getString("containerId", ""));
            }
            String cname = cTag.getString("containerName", "");
            String levelKey = cTag.getString("levelKey", "");
            List<BlockEntry> blocks = new ArrayList<>();
            NbtList bList = cTag.getList("blocks").orElseGet(NbtList::new);
            for (int j = 0; j < bList.size(); j++) {
                NbtCompound bTag = bList.getCompound(j).orElse(null);
                if (bTag == null) continue;
                long posLong = bTag.getLong("pos", 0L);
                BlockState bs = null;
                if (bTag.contains("state")) {
                    bs = NbtHelper.toBlockState(
                            Registries.BLOCK,
                            bTag.getCompound("state").orElseGet(NbtCompound::new));
                }
                String testStateId = bTag.contains("testStateId") ? bTag.getString("testStateId", null) : null;
                NbtCompound beNbt = bTag.contains("be") ? bTag.getCompound("be").orElseGet(NbtCompound::new).copy() : null;
                blocks.add(new BlockEntry(posLong, bs, beNbt, testStateId));
            }
            containers.add(new ContainerEntry(cid, cname, levelKey, List.copyOf(blocks)));
        }

        String worldId = root.contains("worldIdentity") ? root.getString("worldIdentity", null) : null;
        String dimKey = root.contains("dimensionKey") ? root.getString("dimensionKey", null) : null;
        String failureReason = root.contains("failureReason") ? root.getString("failureReason", null) : null;

        return new JournalRecord(
                fmt,
                batchId,
                root.getLong("handoffId", 0L),
                worldId,
                dimKey,
                root.getString("sourceProjectIdentity", ""),
                root.getString("targetProjectIdentity", ""),
                root.getLong("createdAtEpochMs", 0L),
                state,
                root.getInt("completedBlocks", 0),
                root.getInt("totalBlocks", 0),
                root.getInt("retryCount", 0),
                failureReason,
                List.copyOf(containers));
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 required", impossible);
        }
    }
}
