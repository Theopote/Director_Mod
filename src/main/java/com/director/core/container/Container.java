package com.director.core.container;

import com.director.core.DirectorServices;
import net.minecraft.registry.RegistryKey;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * 容器数据模型
 * 代表一个可被时间线操控的方块集合
 * 
 * @author Director Team
 * @version 4.0
 */
public class Container {

    private static final Logger LOGGER = LoggerFactory.getLogger(Container.class);
    
    // ========== 基础属性 ==========
    private UUID id;
    private String name;
    private ContainerType type;
    
    // ========== 层级结构 ==========
    private Container parent;
    private final List<Container> children = new ArrayList<>();
    
    // ========== 方块数据 ==========
    private final Set<BlockPos> blocks = java.util.concurrent.ConcurrentHashMap.newKeySet();
    // Runtime position version, independent of names, colors and millisecond timestamps.
    private volatile long geometryRevision;
    private long sectionKeyGeometry = Long.MIN_VALUE;
    private long[] sectionKeys = new long[0];
    private BlockPos center;  // 中心点（用于变换）；几何变化后为空，读取时再算
    /** 登记到某个管理器后，方块变化才写入该管理器的归属索引。 */
    private ContainerManager registeredManager;
    private final BlockStore blockStore = new BlockStore();  // 方块快照存储（v5.0）
    private BoundingBox cachedBounds = null;  // 缓存的边界框（v5.0）
    private Integer cachedTotalBlockCount = null;
    
    // ========== 世界归属（v5.2 新增） ==========
    private net.minecraft.registry.RegistryKey<net.minecraft.world.World> levelKey;
    
    // ========== 容器状态（v5.0） ==========
    private ContainerState state = ContainerState.VISIBLE;  // 默认可见（v5.2修改：从HIDDEN改为VISIBLE）
    private boolean intakeEnabled = false;  // 实时接收开关
    
    // ========== 动画属性 ==========
    private float opacity = 1.0f;
    private boolean locked = false;
    private ContainerAnimationPreset defaultAnimationPreset = ContainerAnimationPreset.defaultPreset();
    
    // ========== 颜色标记 ==========
    private int color = 0xFFFFFFFF;
    
    // ========== 元数据 ==========
    private final Map<String, Object> metadata = new HashMap<>();
    private long createdTime;
    private long modifiedTime;
    /** 每次 markModified 加一。同一毫秒内的改名也能让自动保存重新编码这一份容器。 */
    private long editGeneration;
    
    public Container(String name) {
        this(UUID.randomUUID(), name, ContainerType.GENERAL);
    }
    
    public Container(String name, ContainerType type) {
        this(UUID.randomUUID(), name, type);
    }
    
    public Container(UUID id, String name, ContainerType type) {
        this.id = id;
        this.name = name;
        this.type = type;
        this.createdTime = System.currentTimeMillis();
        this.modifiedTime = this.createdTime;
    }
    
    public boolean isGroup() {
        return type == ContainerType.GROUP;
    }
    
    // ========== 层级管理 ==========
    
    public void addChild(Container child) {
        addChildAt(child, children.size());
    }

    void addChildAt(Container child, int index) {
        if (child == null) {
            throw new IllegalArgumentException("Cannot add a null child");
        }
        if (child == this) {
            throw new IllegalArgumentException("Cannot add container to itself");
        }
        if (isDescendantOf(child)) {
            throw new IllegalArgumentException("Cannot add an ancestor below its descendant");
        }
        if (child.parent == this && children.contains(child)) {
            // 已存在于当前容器中，仅调整顺序
            children.remove(child);
        } else {
            child.removeFromParent();
            child.parent = this;
        }

        int insertIndex = Math.max(0, Math.min(index, children.size()));
        children.add(insertIndex, child);
        markModified();
    }
    
    public void removeChild(Container child) {
        if (children.remove(child)) {
            child.parent = null;
            markModified();
        }
    }
    
    public void removeFromParent() {
        if (parent != null) {
            parent.removeChild(this);
        }
    }
    
    public boolean hasChildren() {
        return !children.isEmpty();
    }
    
    public int getDepth() {
        int depth = 0;
        Container p = parent;
        while (p != null) {
            depth++;
            p = p.parent;
        }
        return depth;
    }
    
    public boolean isDescendantOf(Container other) {
        Container p = parent;
        while (p != null) {
            if (p == other) return true;
            p = p.parent;
        }
        return false;
    }
    
    public void addBlocks(Collection<BlockPos> positions) {
        if (isGroup()) {
            LOGGER.warn("[Container] 组 {} 不支持存储方块，忽略 addBlocks", name);
            return;
        }
        if (locked) {
            LOGGER.warn("[Container] 容器 {} 已锁定，禁止 addBlocks 操作", name);
            return;
        }
        boolean changed = false;
        java.util.ArrayList<BlockPos> added = null;
        for (BlockPos pos : positions) {
            if (pos == null) continue;
            pos = pos.toImmutable();
            if (!blocks.add(pos)) continue;
            changed = true;
            if (added == null) added = new java.util.ArrayList<>();
            added.add(pos);
        }
        if (changed) {
            geometryRevision++;
            cachedBounds = null;
            center = null;
            if (added != null) notifyBlocksAdded(added);
            markModified();
        }
    }
    
    public void removeBlock(BlockPos pos) {
        if (isGroup()) {
            return;
        }
        if (locked) {
            LOGGER.warn("[Container] 容器 {} 已锁定，禁止 removeBlock 操作", name);
            return;
        }
        if (pos != null && blocks.remove(pos)) {
            geometryRevision++;
            cachedBounds = null;
            blockStore.remove(pos);
            center = null;
            if (pos != null && registeredManager != null) {
                registeredManager.ownership().unindexPosition(this, pos);
            }
            markModified();
        }
    }
    
    /**
     * Clear geometry and snapshots. For hidden containers, DIR-048-06 requires a durable
     * restore handoff before discarding the only base snapshot.
     *
     * @return false when a hidden restore snapshot could not be prepared (data retained)
     */
    public boolean clearBlocks() {
        if (isGroup()) {
            return true;
        }
        if (locked) {
            LOGGER.warn("[Container] 容器 {} 已锁定，禁止 clearBlocks 操作", name);
            return false;
        }
        if (isHidden() && !blocks.isEmpty()) {
            var visibilityService = DirectorServices.get().visibilityOrNull();
            if (visibilityService == null) {
                LOGGER.warn("[Container] 清空隐藏容器 {} 失败：可见性服务不可用，保留原始快照", name);
                return false;
            }
            try {
                // Handoff responsibility to the runtime snapshot before discarding blockStore.
                if (!visibilityService.ensureReleaseSnapshot(this)) {
                    LOGGER.warn("[Container] 清空隐藏容器 {} 失败：无法移交恢复快照，保留原始数据", name);
                    return false;
                }
                visibilityService.restoreContainerBlocks(this, new java.util.ArrayList<>(blocks));
            } catch (Exception e) {
                LOGGER.warn("[Container] 清空隐藏容器 {} 前释放方块失败，保留原始快照: {}",
                        name, e.getMessage());
                return false;
            }
        }
        if (!blocks.isEmpty() && registeredManager != null) {
            registeredManager.ownership().unindexAll(this);
        }
        boolean hadBlocks = !blocks.isEmpty();
        blocks.clear();
        blockStore.clear();
        if (hadBlocks) geometryRevision++;
        cachedBounds = null;
        center = null;
        markModified();
        return true;
    }

    /**
     * 清理克隆体中的方块归属数据，不触发世界恢复。
     * <p>用于复制/粘贴容器时保留结构和属性，但避免多个容器持有同一批 Minecraft 方块坐标。
     */
    public void clearBlockReferencesForClone() {
        if (!blocks.isEmpty() && registeredManager != null) {
            registeredManager.ownership().unindexAll(this);
        }
        boolean hadBlocks = !blocks.isEmpty();
        blocks.clear();
        blockStore.clear();
        if (hadBlocks) geometryRevision++;
        cachedBounds = null;
        center = null;
        for (Container child : getChildrenInternal()) {
            child.clearBlockReferencesForClone();
        }
        markModified();
    }
    
    public boolean containsBlock(BlockPos pos) {
        return pos != null && blocks.contains(pos);
    }
    
    public int getBlockCount() {
        return blocks.size();
    }
    
    /**
     * 获取包括所有子容器的总方块数
     */
    public int getTotalBlockCount() {
        if (cachedTotalBlockCount != null) {
            return cachedTotalBlockCount;
        }
        int count = blocks.size();
        for (Container child : children) {
            count += child.getTotalBlockCount();
        }
        cachedTotalBlockCount = count;
        return count;
    }
    
    /**
     * 计算容器的边界框（使用缓存优化）
     */
    public BoundingBox getBoundingBox() {
        if (cachedBounds != null) {
            return cachedBounds;
        }
        
        if (blocks.isEmpty()) {
            cachedBounds = new BoundingBox(BlockPos.ORIGIN, BlockPos.ORIGIN);
            return cachedBounds;
        }
        
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        
        for (BlockPos pos : blocks) {
            minX = Math.min(minX, pos.getX());
            minY = Math.min(minY, pos.getY());
            minZ = Math.min(minZ, pos.getZ());
            maxX = Math.max(maxX, pos.getX());
            maxY = Math.max(maxY, pos.getY());
            maxZ = Math.max(maxZ, pos.getZ());
        }
        
        cachedBounds = new BoundingBox(new BlockPos(minX, minY, minZ), new BlockPos(maxX, maxY, maxZ));
        return cachedBounds;
    }
    
    /**
     * 更新中心点
     */
    private void updateCenter() {
        if (blocks.isEmpty()) {
            center = null;
            return;
        }
        
        long sumX = 0, sumY = 0, sumZ = 0;
        for (BlockPos pos : blocks) {
            sumX += pos.getX();
            sumY += pos.getY();
            sumZ += pos.getZ();
        }
        
        int count = blocks.size();
        center = new BlockPos((int)(sumX / count), (int)(sumY / count), (int)(sumZ / count));
    }
    
    // ========== 元数据 ==========
    
    public void setMetadata(String key, Object value) {
        metadata.put(key, value);
        markModified();
    }
    
    public Object getMetadata(String key) {
        return metadata.get(key);
    }
    
    public Object getMetadata(String key, Object defaultValue) {
        return metadata.getOrDefault(key, defaultValue);
    }
    
    public boolean hasMetadata(String key) {
        return metadata.containsKey(key);
    }

    public Map<String, Object> getMetadataView() {
        return Collections.unmodifiableMap(metadata);
    }
    
    public void removeMetadata(String key) {
        metadata.remove(key);
        markModified();
    }
    
    // ========== 工具方法 ==========
    
    private void markModified() {
        this.modifiedTime = System.currentTimeMillis();
        this.editGeneration++;
        invalidateTotalBlockCountCache();
        try {
            com.director.core.container.persistence.ContainerPersistence.requestAutoSave();
        } catch (Exception e) {
            LOGGER.debug("[Container] auto-save skipped: {}", e.getMessage());
        }
    }

    private void invalidateTotalBlockCountCache() {
        Container current = this;
        while (current != null) {
            current.cachedTotalBlockCount = null;
            current = current.parent;
        }
    }
    
    public Container clone() {
        return copyTree(true);
    }

    /** Clipboard templates do not need a transient deep copy of every block entity. */
    public Container copyStructure() {
        return copyTree(false);
    }

    private Container copyTree(boolean includeBlocks) {
        Container copy = new Container(UUID.randomUUID(), includeBlocks ? name + " (副本)" : name, type);
        if (includeBlocks) {
            copy.blocks.addAll(this.blocks);
            copy.geometryRevision = this.geometryRevision;
            copy.center = this.center;
        }
        copy.levelKey = this.levelKey;
        copy.state = this.state;
        copy.intakeEnabled = this.intakeEnabled;
        copy.defaultAnimationPreset = this.defaultAnimationPreset != null ? this.defaultAnimationPreset.copy() : null;
        copy.opacity = this.opacity;
        copy.locked = this.locked;
        copy.color = this.color;
        copy.metadata.putAll(this.metadata);
        if (!includeBlocks) {
            for (Container child : children) copy.addChild(child.copyStructure());
            return copy;
        }
        Map<BlockPos, BlockStore.Entry> snapshots = new HashMap<>();
        for (Map.Entry<BlockPos, BlockStore.Entry> entry : this.blockStore.raw().entrySet()) {
            BlockStore.Entry value = entry.getValue();
            if (entry.getKey() != null && value != null) {
                snapshots.put(entry.getKey(), value.copy());
            }
        }
        if (!snapshots.isEmpty()) {
            copy.blockStore.addAll(snapshots);
        }
        
        // 递归克隆子容器
        for (Container child : children) {
            copy.addChild(child.clone());
        }
        
        return copy;
    }
    
    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof Container other)) return false;
        return id.equals(other.id);
    }
    
    @Override
    public int hashCode() {
        return id.hashCode();
    }
    
    @Override
    public String toString() {
        return String.format("Container[%s, blocks=%d, children=%d]", 
            name, blocks.size(), children.size());
    }
    
    // ========== Getters & Setters ==========
    
    public UUID getId() { return id; }

    /**
     * 仅用于加载或恢复旧数据时修复重复 ID。
     * 正常业务代码不应调用，否则会破坏时间线绑定等外部引用。
     */
    public void replaceIdForRecovery(UUID newId) {
        if (newId != null && !newId.equals(this.id)) {
            this.id = newId;
        }
    }
    
    public String getName() { return name; }
    public void setName(String name) { 
        this.name = sanitizeName(name);
        markModified();
    }

    private String sanitizeName(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        int nullIndex = raw.indexOf('\0');
        String effective = (nullIndex >= 0) ? raw.substring(0, nullIndex) : raw;
        return effective.replaceAll("\\p{Cntrl}", "").trim();
    }
    
    public ContainerType getType() { return type; }
    public void setType(ContainerType type) {
        if (this.type != type) {
            boolean wasGroup = isGroup();
            this.type = type;
            if (isGroup()) {
                setIntakeEnabled(false);
            }
            if (registeredManager != null && wasGroup != isGroup()) {
                if (isGroup()) registeredManager.ownership().unindexAll(this);
                else registeredManager.ownership().reindex(this);
            }
            markModified();
        }
    }
    
    public Container getParent() { return parent; }
    
    public List<Container> getChildren() { return new ArrayList<>(children); }

    List<Container> getChildrenInternal() { return children; }

    public List<Container> getChildrenView() { return Collections.unmodifiableList(children); }

    public int indexOfChild(Container child) { return children.indexOf(child); }

    public int getChildCount() { return children.size(); }
    
    public Set<BlockPos> getBlocks() { return new HashSet<>(blocks); }

    public Set<BlockPos> getBlocksView() { return Collections.unmodifiableSet(blocks); }

    /** Changes only when this container's owned positions change; not a snapshot version. */
    public long getGeometryRevision() { return geometryRevision; }
    
    /**
     * Mean of owned block coordinates, truncated toward zero on each axis (not the bounding-box
     * midpoint). Computed lazily after geometry changes; an empty container returns null.
     */
    public BlockPos getCenter() {
        if (center == null && !blocks.isEmpty()) updateCenter();
        return center;
    }
    /** Supplies a cached center until the next geometry edit; this is not a persistent pivot. */
    public void setCenter(BlockPos center) { 
        this.center = center; 
        markModified();
    }

    public long getEditGeneration() { return editGeneration; }

    /**
     * 这个容器占用的区块键混合全局全量失效和各 section 的失效代数。
     * 几何不变时不重新扫描方块。
     */
    public long sectionFingerprint() {
        return com.director.core.container.visibility.ClientSectionInvalidation.getInstance()
                .fingerprint(currentSectionKeys());
    }

    private long[] currentSectionKeys() {
        if (sectionKeyGeometry == geometryRevision) return sectionKeys;
        java.util.HashSet<Long> unique = new java.util.HashSet<>();
        for (BlockPos pos : blocks) {
            if (pos != null) {
                unique.add(com.director.core.container.visibility.ClientSectionInvalidation.section(pos));
            }
        }
        long[] keys = new long[unique.size()];
        int index = 0;
        for (Long key : unique) keys[index++] = key;
        java.util.Arrays.sort(keys);
        sectionKeys = keys;
        sectionKeyGeometry = geometryRevision;
        return sectionKeys;
    }

    void bindRegisteredManager(ContainerManager manager) {
        this.registeredManager = manager;
    }

    void unbindRegisteredManager(ContainerManager manager) {
        if (this.registeredManager == manager) this.registeredManager = null;
    }

    boolean isBoundTo(ContainerManager manager) {
        return this.registeredManager == manager;
    }

    private void notifyBlocksAdded(Collection<BlockPos> added) {
        if (registeredManager != null) registeredManager.ownership().indexAdded(this, added);
    }
    
    public ContainerAnimationPreset getDefaultAnimationPreset() {
        return defaultAnimationPreset != null
                ? defaultAnimationPreset.copy()
                : ContainerAnimationPreset.defaultPreset();
    }

    public void setDefaultAnimationPreset(ContainerAnimationPreset preset) {
        this.defaultAnimationPreset = preset != null ? preset.copy() : ContainerAnimationPreset.defaultPreset();
        markModified();
    }
    
    public float getOpacity() { return opacity; }
    public void setOpacity(float opacity) {
        if (!Float.isFinite(opacity)) {
            throw new IllegalArgumentException("Opacity must be finite");
        }
        this.opacity = Math.max(0f, Math.min(1f, opacity));
        markModified();
    }
    
    public boolean isLocked() { return locked; }
    public void setLocked(boolean locked) {
        setLocked(locked, true);
    }

    public void setLocked(boolean locked, boolean cascade) {
        if (this.locked != locked) {
            this.locked = locked;
            markModified();
        }
        // 组的锁定状态应级联到子容器
        if (cascade && isGroup()) {
            for (Container child : getChildrenInternal()) {
                child.setLocked(locked);
            }
        }
    }
    
    public int getColor() { return color; }
    public void setColor(int color) { 
        this.color = color; 
        markModified();
    }
    
    public long getCreatedTime() { return createdTime; }
    public long getModifiedTime() { return modifiedTime; }

    /**
     * 仅用于持久化恢复，避免经过会刷新 modifiedTime 的业务 setter。
     */
    public void restoreTimestampsForRecovery(long createdTime, long modifiedTime) {
        if (createdTime >= 0L) {
            this.createdTime = createdTime;
        }
        if (modifiedTime >= 0L) {
            this.modifiedTime = modifiedTime;
        }
    }
    
    // ========== 世界归属（v5.2） ==========
    
    public RegistryKey<World> getLevelKey() {
        return levelKey;
    }
    
    public void setLevelKey(RegistryKey<World> levelKey) {
        boolean changed = !java.util.Objects.equals(this.levelKey, levelKey);
        this.levelKey = levelKey;
        if (changed && registeredManager != null) registeredManager.ownership().reindex(this);
        markModified();
    }
    
    // ========== 容器状态（v5.0） ==========
    
    public ContainerState getState() { return state; }

    public void setState(ContainerState state) {
        setState(state, true);
    }

    /**
     * @param syncVisibility {@code false} 时仅更新逻辑状态，不触发 {@link com.director.core.container.visibility.ContainerVisibilityService} 全量隐藏/显示（时间线接管方块时使用）
     */
    public void setState(ContainerState state, boolean syncVisibility) {
        boolean previouslyVisible = isEffectivelyVisible();
        if (this.state != state) {
            ContainerState oldState = this.state;
            this.state = state;
            markModified();
            
            LOGGER.debug("[Container] 容器 {} 状态变更: {} -> {}，方块数量: {}", 
                name, oldState.getDisplayName(), state.getDisplayName(), getBlockCount());
            if (syncVisibility && previouslyVisible != isEffectivelyVisible()) {
                refreshEffectiveVisibility(previouslyVisible);
            }
        }
    }
    
    /** The container's own visibility preference, independent of ancestor groups. */
    public boolean isLocallyVisible() { return state == ContainerState.VISIBLE; }

    /** Whether this container and every ancestor group allow it to be visible. */
    public boolean isEffectivelyVisible() {
        for (Container current = this; current != null; current = current.parent) {
            if (current.state != ContainerState.VISIBLE) return false;
        }
        return true;
    }

    public boolean isHidden() { return !isEffectivelyVisible(); }
    public boolean isStateVisible() { return isEffectivelyVisible(); }

    /** Reapplies inherited visibility after this container is reparented. */
    public void refreshEffectiveVisibility() {
        if (isGroup()) {
            for (Container child : getChildrenInternal()) child.refreshEffectiveVisibility();
            return;
        }
        syncVisibility(isEffectivelyVisible());
    }

    /** Applies visibility only to leaves whose effective state changed across a hierarchy update. */
    public void refreshEffectiveVisibility(boolean previouslyVisible) {
        boolean effectivelyVisible = isEffectivelyVisible();
        if (!isGroup()) {
            if (previouslyVisible != effectivelyVisible) syncVisibility(effectivelyVisible);
            return;
        }
        for (Container child : getChildrenInternal()) {
            child.refreshEffectiveVisibility(previouslyVisible && child.isLocallyVisible());
        }
    }

    private void syncVisibility(boolean effectivelyVisible) {
        try {
            if (!DirectorServices.isInitialized()) return;
            var visibilityService = DirectorServices.get().visibilityOrNull();
            if (visibilityService == null) {
                LOGGER.warn("[Container] ContainerVisibilityService未初始化，无法切换可见性");
                return;
            }
            if (effectivelyVisible) visibilityService.showContainer(this);
            else visibilityService.hideContainer(this);
        } catch (IllegalStateException e) {
            LOGGER.warn("[Container] 切换容器可见性跳过（服务未就绪）: {}", e.getMessage());
        } catch (Exception e) {
            LOGGER.error("[Container] 切换容器可见性失败: {}", e.getMessage(), e);
        }
    }
    
    public void toggleState() {
        setState(state.toggle());
    }
    
    public boolean isIntakeEnabled() { return intakeEnabled; }
    public void setIntakeEnabled(boolean enabled) {
        if (isGroup()) {
            enabled = false;
        }
        if (locked && enabled) {
            LOGGER.warn("[Container] 容器 {} 已锁定，禁止开启实时接收", name);
            return;
        }
        if (this.intakeEnabled != enabled) {
            this.intakeEnabled = enabled;
            markModified();
        }
    }
    
    public BlockStore getBlockStore() { return blockStore; }
    
    // ========== 内部类 ==========
    
    public static class BoundingBox {
        private final BlockPos min;
        private final BlockPos max;
        
        public BoundingBox(BlockPos min, BlockPos max) {
            this.min = min;
            this.max = max;
        }
        
        public BlockPos getMin() { return min; }
        public BlockPos getMax() { return max; }
        
        public int getWidth() { return max.getX() - min.getX() + 1; }
        public int getHeight() { return max.getY() - min.getY() + 1; }
        public int getDepth() { return max.getZ() - min.getZ() + 1; }
        
        public int getVolume() { return getWidth() * getHeight() * getDepth(); }
        
        public BlockPos getCenter() {
            return new BlockPos(
                (min.getX() + max.getX()) / 2,
                (min.getY() + max.getY()) / 2,
                (min.getZ() + max.getZ()) / 2
            );
        }
        
        public boolean contains(BlockPos pos) {
            return pos.getX() >= min.getX() && pos.getX() <= max.getX()
                && pos.getY() >= min.getY() && pos.getY() <= max.getY()
                && pos.getZ() >= min.getZ() && pos.getZ() <= max.getZ();
        }
    }
}

