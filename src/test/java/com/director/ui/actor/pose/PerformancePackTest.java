package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance;
import com.director.actor.animation.asset.*;
import com.director.actor.animation.pack.*;
import com.director.actor.rig.skeleton.HumanoidRig;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.director.actor.animation.pack.AnimationPackIO.ConflictPolicy.RENAME;
import static org.junit.jupiter.api.Assertions.*;

class PerformancePackTest {
    @TempDir Path root;
    private final ActorDuet.Recipe duet=new ActorDuet.Recipe(ActorDuet.Scene.HELLO,1.25f,.25f,true,false);
    private final CrowdWardrobe wardrobe=new CrowdWardrobe(CrowdWardrobe.Cast.MIXED,true,.12f,CrowdWardrobe.Gear.GUARD,45);
    private final CrowdScene.Template scene=new CrowdScene.Template(
            new CrowdScene(CrowdScene.Theme.FESTIVITY,CrowdScene.Focus.CENTER,48,1.1f,.5f,2),
            new CrowdStage.Layout(CrowdStage.Shape.RING,8,2,3,7,30),wardrobe);
    private final List<PerformanceTemplate> templates=List.of(new PerformanceTemplate("问候",duet.encode()),
            new PerformanceTemplate("外观",wardrobe.encode()),new PerformanceTemplate("庆典",scene.encode()));

    private AnimationPackManifest write(Path file,String version,List<AnimationAsset> assets,
                                        List<PerformanceTemplate> presets) throws Exception {
        return AnimationPackIO.exportPack(file,"test:show","Show","Creator",version,"","",List.of(),assets,presets);
    }

    @Test void mixedPackRetainsAllFourTypesAndLegacyFormat() throws Exception {
        var file=root.resolve("show.dirpack");
        var asset=ActorPerformance.GREETING.bake("local:hello","Hello",HumanoidRig.DEFINITION,1,2);
        assertEquals(1,write(file,"1",List.of(asset),List.of()).schemaVersion());
        assertTrue(AnimationPackIO.inspectPack(file).manifest().templates().isEmpty());
        var exported=write(file,"2",List.of(asset),templates);
        assertEquals(2,exported.schemaVersion());
        var project=new AnimationAssetLibrary();
        var report=AnimationPackIO.importPack(file,project,RENAME);
        assertEquals(exported,report.manifest());
        assertEquals(asset.recipe(),project.find(asset.id()).orElseThrow().recipe());
        var items=report.manifest().templates();
        assertEquals(duet,ActorDuet.Recipe.decode(items.get(0).code()));
        assertEquals(wardrobe,CrowdWardrobe.decode(items.get(1).code()));
        assertEquals(scene,CrowdScene.Template.decode(items.get(2).code()));
    }

    @Test void pureTemplatesCanBeInstalledUpgradedAndRestoredWithoutDummyMotions() throws Exception {
        var store=GlobalAnimationPackStore.forDirectory(root.resolve("packs"));
        var file=root.resolve("templates.dirpack");
        var library=new AnimationAssetLibrary();
        write(file,"1",List.of(),templates);
        store.installPack(file,library,RENAME);
        var before=store.active("test:show");
        assertEquals(templates,before.manifest().templates());
        var v2=write(file,"2",List.of(),List.of(templates.getLast()));
        store.install(file,v2,before,library,RENAME);
        assertEquals(v2,store.active("test:show").manifest());
        store.setActive(store.active("test:show"),false);
        store.setActive(store.slots().stream().filter(s->s.manifest().version().equals("1")).findFirst().orElseThrow(),true);
        assertEquals(templates,store.active("test:show").manifest().templates());
        assertEquals(0,library.size());
    }

    @Test void invalidPresetsAreRejectedBeforeWriting() throws Exception {
        var file=root.resolve("bad.dirpack");
        assertThrows(IllegalArgumentException.class,()->write(file,"1",List.of(),List.of(templates.getFirst(),templates.getFirst())));
        assertFalse(Files.exists(file));
        for (String value:List.of(duet.encode().replace("1.25","NaN"),scene.encode().replace("RING","OTHER"),
                wardrobe.encode().replace("GUARD","unknown"),"director:duet:2|HELLO|1|0|A|1"))
            assertThrows(IllegalArgumentException.class,()->new PerformanceTemplate("invalid",value));
    }

    @Test void allPerformancesRoundTripWithTheirBakedUpperBodyKeys() throws Exception {
        var file=root.resolve("library.dirpack");
        var assets=java.util.Arrays.stream(ActorPerformance.values())
                .map(p->p.bake("local:"+p.name().toLowerCase(java.util.Locale.ROOT),p.name(),HumanoidRig.DEFINITION,1,2))
                .toList();
        write(file,"1",assets,templates);
        var project=new AnimationAssetLibrary();
        AnimationPackIO.importPack(file,project,RENAME);
        for (var asset:assets) {
            var imported=project.find(asset.id()).orElseThrow();
            assertEquals(asset.recipe(),imported.recipe());
            assertEquals(asset.duration(),imported.duration(),.0001f);
            assertTrue(imported.findBoneTrack(HumanoidRig.LEFT_LEG).isEmpty());
            assertTrue(imported.findBoneTrack(HumanoidRig.RIGHT_LEG).isEmpty());
            for (String bone:List.of(HumanoidRig.HEAD,HumanoidRig.BODY,HumanoidRig.LEFT_ARM,HumanoidRig.RIGHT_ARM)) {
                float time=asset.duration()*.37f;
                assertEquals(asset.sampleScaled(time,1,AnimationLoopMode.ONCE).localTransform(bone).rotation(),
                        imported.sampleScaled(time,1,AnimationLoopMode.ONCE).localTransform(bone).rotation(),asset.name());
            }
        }
    }
}
