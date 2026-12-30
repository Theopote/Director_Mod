package com.director.actor.animation.pack;

import com.director.actor.animation.asset.*;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import java.nio.file.*;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.director.actor.animation.pack.AnimationPackIO.ConflictPolicy.RENAME;
import static org.junit.jupiter.api.Assertions.*;

class GlobalPackLifecycleTest {
    @TempDir Path root;

    @Test void directSaveCannotShadowAnotherGlobalMotion() throws Exception {
        var store=GlobalAnimationPackStore.forDirectory(root.resolve("packs"));
        var motion=new AnimationAsset("local:wave","Wave",ArticulatedPlayerRig.DEFINITION,2,AnimationLoopMode.ONCE);
        store.saveAssetAsGlobalPack("挥手","","","",List.of(),motion,null);
        assertThrows(IOException.class,()->store.saveAssetAsGlobalPack("其他","","","",List.of(),motion,null));
        assertEquals(1,store.slots().size());
    }

    private Path source(String id,String version,String motion) throws IOException {
        var path=Files.createTempDirectory(root,"src").resolve("test.dirpack");
        var asset=new AnimationAsset(motion,"Motion "+version,ArticulatedPlayerRig.DEFINITION,2,AnimationLoopMode.ONCE);
        AnimationPackIO.exportPack(path,id,"Test","A",version,"","",List.of(),List.of(asset));
        return path;
    }

    @Test void sameNameDifferentIdsAndRemovedPackDoNotOverwrite() throws Exception {
        var store=GlobalAnimationPackStore.forDirectory(root.resolve("packs"));
        var project=new AnimationAssetLibrary();
        store.installPack(source("a","1","a:one"),project,RENAME);
        store.installPack(source("b","1","b:one"),project,RENAME);
        assertNotEquals(store.active("a").file(),store.active("b").file());
        var a=store.active("a");
        store.setActive(a,false);
        assertNull(store.active("a"));
        assertTrue(project.contains("a:one"));
        var fresh=new AnimationAssetLibrary();
        assertEquals(1,store.syncInto(fresh));
        assertFalse(fresh.contains("a:one"));
        assertThrows(IOException.class,()->store.setActive(a,false));
        store.setActive(store.slots().stream().filter(p->!p.active()).findFirst().orElseThrow(),true);
        assertEquals(1,store.syncInto(fresh));
        assertTrue(fresh.contains("a:one"));
        assertEquals(2,store.getCachedPackCount());
    }

    @Test void upgradePreservesProjectAndRollbackVersion() throws Exception {
        var store=GlobalAnimationPackStore.forDirectory(root.resolve("packs"));
        var project=new AnimationAssetLibrary();
        var v1=source("a","1.2","a:motion");
        store.installPack(v1,project,RENAME);
        var prior=store.active("a");
        var original=project.find("a:motion").orElseThrow();
        original.setName("local");
        assertThrows(IOException.class,()->store.installPack(v1,project,RENAME));
        var v2=source("a","1.10","a:motion");
        var result=store.install(v2,AnimationPackIO.inspectPack(v2).manifest(),prior,project,RENAME);
        assertEquals(1,result.renamedIds().size());
        assertEquals("local",original.name());
        assertSame(original,project.find("a:motion").orElseThrow());
        assertEquals("1.10",store.active("a").manifest().version());
        var archived=store.slots().stream().filter(p->!p.active()).findFirst().orElseThrow();
        assertThrows(IOException.class,()->store.setActive(archived,true));
        assertThrows(IOException.class,()->store.install(v1,null,store.active("a"),project,RENAME));
        assertThrows(IOException.class,()->store.install(v2,null,prior,project,RENAME));
        store.setActive(store.active("a"),false);
        store.setActive(archived,true);
        assertEquals("1.2",store.active("a").manifest().version());
        assertEquals(2,project.size());
    }

    @Test void failedLibraryWriteRestoresPackage() throws Exception {
        var store=GlobalAnimationPackStore.forDirectory(root.resolve("packs"));
        store.installPack(source("a","1","a:motion"),null,RENAME);
        var broken=new AnimationAssetLibrary() {
            @Override public boolean addIfAbsent(AnimationAsset asset) {
                super.addIfAbsent(asset);
                throw new IllegalStateException("failed registration");
            }
        };
        var next=source("a","2","a:motion");
        assertThrows(IllegalStateException.class,()->store.install(next,null,store.active("a"),broken,RENAME));
        assertEquals(0,broken.size());
        var fresh=new AnimationAssetLibrary();
        assertEquals(1,store.syncInto(fresh));
        assertEquals("Motion 1",fresh.find("a:motion").orElseThrow().name());
    }

    @Test void externalChangesAndMotionConflictsAreRejected() throws Exception {
        var store=GlobalAnimationPackStore.forDirectory(root.resolve("packs"));
        store.installPack(source("a","1","a:motion"),null,RENAME);
        var slot=store.active("a");
        assertThrows(IOException.class,()->store.installPack(source("b","2","a:motion"),null,RENAME));
        Files.copy(source("b","2","b:motion"),slot.file(),StandardCopyOption.REPLACE_EXISTING);
        assertThrows(IOException.class,()->store.setActive(slot,false));
        assertNotNull(store.active("b"));
        assertFalse(GlobalAnimationPackStore.newer("1.0.0","1"));
        assertFalse(GlobalAnimationPackStore.newer("1-beta","1"));
        assertNotEquals(GlobalAnimationPackStore.packIdForName("问候"),GlobalAnimationPackStore.packIdForName("告别"));
    }
}
