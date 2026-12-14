package com.director.core.container;
import org.junit.jupiter.api.Test;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import static org.junit.jupiter.api.Assertions.*;
class OwnershipOverlapTest {
    @Test void reportsOnlyConflictingDimensionsWithoutDroppingOwners() {
        var index = new ContainerOwnershipIndex(null);
        var first = new Container("first");
        var second = new Container("second");
        var unbound = new Container("legacy");
        first.setLevelKey(RegistryKey.of(RegistryKeys.WORLD, Identifier.of("test", "first")));
        second.setLevelKey(RegistryKey.of(RegistryKeys.WORLD, Identifier.of("test", "second")));
        for (var owner : java.util.List.of(first, second, unbound)) owner.addBlocks(java.util.List.of(BlockPos.ORIGIN));
        index.bindAndIndex(first);
        index.bindAndIndex(second);
        assertEquals(0, index.countConflicts());
        index.bindAndIndex(unbound);
        assertEquals(1, index.countConflicts());
        index.unindexAndUnbind(unbound);
        assertEquals(0, index.countConflicts());
        second.setLevelKey(first.getLevelKey());
        assertEquals(1, index.countConflicts());
    }

    @Test void removingFirstOwnerKeepsOverlappingSurvivorIndexed() {
        var index=new ContainerOwnershipIndex(null);
        var a=new Container("source");var b=new Container("merged");var pos=BlockPos.ORIGIN;
        a.addBlocks(java.util.List.of(pos));b.addBlocks(java.util.List.of(pos));
        index.bindAndIndex(a);index.bindAndIndex(b);index.unindexAndUnbind(a);
        var accepted=new java.util.HashSet<>(java.util.Set.of(pos));
        index.removeOwned(accepted,null,null);assertTrue(accepted.isEmpty());
        accepted.add(pos);index.removeOwned(accepted,null,b.getId());assertTrue(accepted.contains(pos));
    }

    @Test void invalidPersistedEasingFallsBackWithoutRejectingContainer() throws Exception {
        var tag=new net.minecraft.nbt.NbtCompound();tag.putString("easing","misspelled_curve");
        var type=com.director.core.container.persistence.ContainerPersistence.class;
        var method=type.getDeclaredMethod("decodeAnimationPreset",net.minecraft.nbt.NbtCompound.class);
        method.setAccessible(true);
        var preset=(ContainerAnimationPreset)method.invoke(null,tag);
        assertEquals("LINEAR",preset.getEasing());
    }
}
