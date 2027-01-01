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

    private AnimationPackManifest dependencyPack(Path dir,String id,String version,String lines) throws Exception {
        return AnimationPackIO.exportPack(dir.resolve(id+".dirpack"),id,id,"Alex",version,"","",List.of(),
                List.of(),templates,null,AnimationPackManifest.Terms.parse("",lines));
    }

    @Test void followsSharedDependenciesAndRechecksAfterDisable() throws Exception {
        var dir=Files.createDirectory(root.resolve("deps"));
        dependencyPack(dir,"base","1.2","");
        dependencyPack(dir,"left","1","base >= 1.2.0");
        dependencyPack(dir,"right","1","base >= 1.10");
        var top=dependencyPack(dir,"top","1","left\nright");
        var store=GlobalAnimationPackStore.forDirectory(dir);
        store.syncInto(new AnimationAssetLibrary());
        var report=store.dependencies(top);
        assertTrue(report.warning());
        assertEquals(3,report.findings().size());
        var issue=report.findings().getLast();
        assertEquals("top → right → base",issue.path());
        assertEquals(GlobalAnimationPackStore.DependencyStatus.OUTDATED,issue.status());
        assertEquals("1.2",issue.installed());
        assertEquals("1.10",issue.minimum());
        assertEquals(List.of("left","right","top"),store.affectedByDisabling("base"));
        store.setActive(store.active("base"),false);
        assertEquals(GlobalAnimationPackStore.DependencyStatus.DISABLED,store.dependencies(top).findings().getLast().status());
        store.setActive(store.active("right"),false);
        assertEquals(List.of("left","top"),store.affectedByDisabling("base"));
    }

    @Test void cyclesAndPreviewReplacementUseCandidateDependencies() throws Exception {
        var dir=Files.createDirectory(root.resolve("cycles"));
        var a=dependencyPack(dir,"a","1","b");
        dependencyPack(dir,"b","1","a");
        dependencyPack(dir,"legacy","beta","");
        var store=GlobalAnimationPackStore.forDirectory(dir);
        store.syncInto(new AnimationAssetLibrary());
        var cycle=store.dependencies(a).findings().getLast();
        assertEquals(GlobalAnimationPackStore.DependencyStatus.CYCLE,cycle.status());
        assertEquals("a → b → a",cycle.path());
        assertEquals(List.of("b"),store.affectedByDisabling("a"));
        var next=dependencyPack(root,"a","2","legacy >= 1");
        assertEquals(GlobalAnimationPackStore.DependencyStatus.UNKNOWN_VERSION,
                store.dependencies(next).findings().getFirst().status());
        var nested=dependencyPack(root,"preview","1","a");
        assertTrue(store.hasUnavailableDependencies(nested));
        var noCycle=dependencyPack(root,"a","3","legacy");
        assertFalse(store.hasUnavailableDependencies(noCycle));
        assertTrue(store.hasUnavailableDependencies(a));
    }

    @Test void linkedMotionUsesOnlyTheDeclaredPackAndDetectsChangedSources() throws Exception {
        var dir=Files.createDirectory(root.resolve("store"));
        var base=dir.resolve("base.dirpack");
        var motion=new AnimationAsset("shared:wave","Wave",HumanoidRig.DEFINITION,1,AnimationLoopMode.ONCE);
        motion.getOrCreateBoneTrack("head").rotation().put(0,new org.joml.Quaternionf().rotateX(.4f),InterpolationMode.LINEAR);
        write(base,"1",List.of(motion),List.of());
        var store=GlobalAnimationPackStore.forDirectory(dir);
        var project=new AnimationAssetLibrary();
        project.register(new AnimationAsset(motion.id(),"Shadow",HumanoidRig.DEFINITION,2,AnimationLoopMode.ONCE));
        store.syncInto(project);
        var link=store.link("Wave","test:show",motion.id());
        var file=root.resolve("show.dirpack");
        var published=AnimationPackIO.exportPack(file,"test:linked","Linked","A","1","","",List.of(),
                List.of(),List.of(link));
        assertEquals(3,published.schemaVersion());
        assertEquals(List.of("test:show"),published.terms().dependencies());
        var inspected=AnimationPackIO.inspectPack(file);
        assertTrue(inspected.assets().isEmpty());
        assertFalse(link.code().contains("channels"));
        assertEquals(published,inspected.manifest());
        var draft=root.resolve("show.dirdraft");
        PublicationDraft.from(inspected).save(draft);
        var restored=PublicationDraft.read(draft).templates().getFirst();
        var snapshot=store.resolveTemplate(restored).orElseThrow();
        assertEquals(1f,SoloTemplate.decode(snapshot).recipe().duration());
        assertEquals("Shadow",project.find(motion.id()).orElseThrow().name());
        assertThrows(IllegalArgumentException.class,()->store.link("Wrong","other",motion.id()));
        store.setActive(store.active("test:show"),false);
        assertTrue(store.resolveTemplate(restored).isEmpty());
        assertEquals(1f,SoloTemplate.decode(snapshot).recipe().duration());
        store.setActive(store.slots().getFirst(),true);
        assertEquals(snapshot,store.resolveTemplate(restored).orElseThrow());
        motion.setDuration(2);
        write(store.active("test:show").file(),"2",List.of(motion),List.of());
        store.invalidateCache();
        store.syncInto(project);
        assertTrue(store.resolveTemplate(restored).isEmpty());
        assertTrue(store.hasUnavailableDependencies(published));
        var rebound=store.link(restored.name(),"test:show",motion.id());
        assertNotEquals(restored,rebound);
        assertEquals(2f,SoloTemplate.decode(store.resolveTemplate(rebound).orElseThrow()).recipe().duration());
        assertThrows(IllegalArgumentException.class,()->AnimationPackIO.exportPack(root.resolve("self.dirpack"),
                "test:show","Self","A","1","","",List.of(),List.of(),List.of(link)));
    }

    @Test void stepLinksRoundTripAcrossPacksAndRetimingPreservesChoreography() throws Exception {
        var dir=Files.createDirectory(root.resolve("sources"));
        for (int i=1;i<=2;i++) {
            var asset=new AnimationAsset("same:id","A"+i,HumanoidRig.DEFINITION,i,AnimationLoopMode.ONCE);
            asset.getOrCreateBoneTrack("head").rotation().put(0,new org.joml.Quaternionf().rotateX(.3f*i),InterpolationMode.LINEAR);
            AnimationPackIO.exportPack(dir.resolve(i+".dirpack"),"pack"+i,"Source","A","1","","",List.of(),List.of(asset));
        }
        var store=GlobalAnimationPackStore.forDirectory(dir);
        store.syncInto(new AnimationAssetLibrary());
        var wait=ActorPerformance.Step.pause(.5f,.2f);
        var walk=ActorPerformance.Step.move(new ActorPerformance.Destination(true,2,0,0,true),1,.2f);
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,.8f,2,true,1,.1f,.2f,List.of(
                new ActorPerformance.Step("wave",2,.5f,.75f,.35f),wait,walk,new ActorPerformance.Step("nod")));
        var solo=new PerformanceTemplate("Solo",new SequenceTemplate(recipe,1.25f).encode());
        var first=store.linkStep(solo,0,0,"pack1","same:id");
        var both=store.linkStep(first,0,3,"pack2","same:id");
        assertThrows(IllegalArgumentException.class,()->store.linkStep(both,0,1,"pack1","same:id"));
        assertThrows(IllegalArgumentException.class,()->store.linkStep(both,0,2,"pack1","same:id"));
        var actual=SequenceTemplate.decode(store.resolveTemplate(both).orElseThrow().code());
        assertEquals(1.25f,actual.speed());
        assertEquals(2,actual.recipe().repeats());
        var steps=actual.recipe().sequence();
        assertNotNull(steps.getFirst().stepId());
        assertNotEquals(steps.getFirst().stepId(),steps.getLast().stepId());
        var rebound=store.linkStep(both,0,0,"pack2","same:id");
        var resolved=SequenceTemplate.decode(store.resolveTemplate(rebound).orElseThrow().code());
        assertEquals(steps.getFirst().stepId(),resolved.recipe().sequence().getFirst().stepId());
        assertEquals("A1",steps.getFirst().embedded().name());
        assertEquals("A2",steps.getLast().embedded().name());
        assertEquals(.5f,steps.getFirst().amplitude());
        assertEquals(2f,steps.getFirst().speed());
        assertEquals(.75f,steps.getFirst().hold());
        assertEquals(.35f,steps.getFirst().transition());
        assertEquals(wait,steps.get(1));
        assertEquals(walk,steps.get(2));
        assertNotNull(actual.recipe().bake("test:bake","Baked",HumanoidRig.DEFINITION));
        var leader=new EnsembleTemplate.Role("Lead",recipe,1,0,1);
        var follower=new EnsembleTemplate.Role("Reply",recipe,1,0,0,new EnsembleTemplate.Link(0,0,1,0,0,.2f));
        var group=new PerformanceTemplate("Group",new EnsembleTemplate(List.of(leader,follower)).encode());
        var a=store.linkStep(group,0,0,"pack1","same:id");
        var b=store.linkStep(a,1,3,"pack2","same:id");
        var file=root.resolve("linked.dirpack");
        var published=AnimationPackIO.exportPack(file,"show","Show","A","1","","",List.of(),List.of(),List.of(both,b));
        assertEquals(List.of("pack1","pack2"),published.terms().dependencies());
        assertEquals(published,AnimationPackIO.inspectPack(file).manifest());
        var catalog=new TemplateCatalog(k->k,store.slots(),List.of(published),List.of(),store);
        var rows=catalog.filter("",null,0,null,"show");
        assertEquals(2,rows.size());
        assertEquals(List.of(both,b),rows.stream().map(TemplateCatalog.Entry::publication).toList());
        for (var row:rows) {
            assertFalse(row.template().linked());
            assertTrue(row.publication().linked());
            assertEquals(row.template(),store.resolveTemplate(row.publication()).orElseThrow());
        }
        var draftFile=root.resolve("steps.dirdraft");
        PublicationDraft.from(AnimationPackIO.inspectPack(file)).save(draftFile);
        assertEquals(List.of(both,b),PublicationDraft.read(draftFile).templates());
        var original=EnsembleTemplate.decode(store.resolveTemplate(b).orElseThrow().code());
        assertEquals(.7f,original.roles().get(1).delay(),.0001f);
        store.setActive(store.active("pack1"),false);
        assertTrue(store.resolveTemplate(b).isEmpty());
        assertTrue(new TemplateCatalog(k->k,store.slots(),List.of(published),List.of(),store)
                .filter("",null,0,null,"show").isEmpty());
        var fixed=store.linkStep(b,0,0,"pack2","same:id");
        var result=EnsembleTemplate.decode(store.resolveTemplate(fixed).orElseThrow().code());
        assertEquals(1.2f,result.roles().get(1).delay(),.0001f);
        assertEquals(follower.link(),result.roles().get(1).link());
        assertEquals(0,result.roles().get(1).gaze());
        assertEquals(walk,result.roles().get(0).recipe().sequence().get(2));
        assertEquals("A2",result.roles().get(1).recipe().sequence().get(3).embedded().name());
    }

    @Test void versionedDependenciesRejectInvalidDeclarations() {
        var terms=AnimationPackManifest.Terms.parse("","base>=1.2\nprops");
        assertEquals("base >= 1.2\nprops",terms.lines());
        assertThrows(IllegalArgumentException.class,()->AnimationPackManifest.Terms.parse("","base >= beta"));
        assertThrows(IllegalArgumentException.class,()->AnimationPackManifest.Terms.parse("","base>=1\nbase>=2"));
        assertThrows(IllegalArgumentException.class,()->new AnimationPackManifest.Terms("",List.of(),java.util.Map.of("a","1")));
    }

    @Test void brokenPackWithMissingMotionCannotSatisfyDependency() throws Exception {
        var dir=Files.createDirectory(root.resolve("packs"));
        try (var zip=new java.util.zip.ZipOutputStream(Files.newOutputStream(dir.resolve("bad.dirpack")))) {
            zip.putNextEntry(new java.util.zip.ZipEntry("manifest.json"));
            zip.write("""
                    {"format":"director:animation_pack","schemaVersion":1,"packId":"broken",
                     "entries":[{"assetId":"a","file":"missing.json","rigId":"humanoid"}]}
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        var store=GlobalAnimationPackStore.forDirectory(dir);
        store.syncInto(new AnimationAssetLibrary());
        assertEquals(GlobalAnimationPackStore.DependencyStatus.INVALID,store.dependencyStatus("broken"));
    }

    @Test void dependencyStatusTracksInstallDisableAndRestore() throws Exception {
        var store=GlobalAnimationPackStore.forDirectory(root.resolve("store"));
        var library=new AnimationAssetLibrary();
        var file=root.resolve("base.dirpack");
        var base=write(file,"1",List.of(),templates);
        assertEquals(AnimationPackManifest.Terms.EMPTY,AnimationPackIO.inspectPack(file).manifest().terms());
        var declared=new AnimationPackManifest.Terms("Credit Alex",List.of(base.packId()));
        var pack=AnimationPackIO.exportPack(root.resolve("main.dirpack"),"test:main","Main","Alex","1","","",
                List.of(),List.of(),templates,null,declared);
        assertTrue(store.hasUnavailableDependencies(pack));
        assertEquals(GlobalAnimationPackStore.DependencyStatus.MISSING,store.dependencyStatus(base.packId()));
        store.install(file,base,null,library,RENAME);
        assertFalse(store.hasUnavailableDependencies(pack));
        store.setActive(store.active(base.packId()),false);
        assertEquals(GlobalAnimationPackStore.DependencyStatus.DISABLED,store.dependencyStatus(base.packId()));
        assertTrue(store.hasUnavailableDependencies(pack));
        store.setActive(store.slots().getFirst(),true);
        assertFalse(store.hasUnavailableDependencies(pack));
        assertThrows(IllegalArgumentException.class,()->AnimationPackIO.checkExport(base.packId(),"Base","Alex","1",
                "","",List.of(),List.of(),templates,null,declared));
        assertThrows(IllegalArgumentException.class,()->new AnimationPackManifest.Terms("界".repeat(1400),List.of()));
        assertThrows(IllegalArgumentException.class,()->new AnimationPackManifest.Terms("",List.of("a\nb")));
    }

    @Test void draftRestoresChoicesAndCanUpgradeWithoutTouchingOriginal() throws Exception {
        var dirpack=root.resolve("v1.dirpack");
        var png=root.resolve("cover.png");
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(16,9,2),"png",png.toFile());
        var a=ActorPerformance.GREETING.bake("test:greet","File greeting",HumanoidRig.DEFINITION,1,1);
        var b=ActorPerformance.GREETING.bake("test:other","Other",HumanoidRig.DEFINITION,1,1);
        var terms=AnimationPackManifest.Terms.parse("署名 Alex\n仅限演示","other:scene >= 1.2\nother:scene");
        var manifest=AnimationPackIO.exportPack(dirpack,"community:festival","彩排","Alex","1.2.9","Show","简介",
                List.of("stage show","庆典"),List.of(a,b),templates,PackCover.read(png),terms);
        var source=PublicationDraft.from(AnimationPackIO.inspectPack(dirpack));
        var draft=new PublicationDraft(source.packId(),"正式版",source.author(),source.category(),source.description(),
                source.tags(),PublicationDraft.increment(source.version()),source.cover(),source.motions(),templates,
                java.util.Set.of(b.id()),java.util.Set.of(templates.getFirst().name()),source.originalTags(),source.terms());
        var file=root.resolve("festival.dirdraft");
        draft.save(file);
        var restored=PublicationDraft.read(file);
        var panel=new PackPublishing();
        try {
            panel.restore(restored);
            assertEquals("1.2.10",PerformancePackPanel.version.get());
            assertEquals("community:festival",panel.packId("正式版"));
            assertEquals(manifest.tags(),panel.tags());
            assertArrayEquals(source.cover().bytes(),panel.cover().bytes());
            assertEquals(2,panel.snapshot(List.of(),false).motions().size());
            assertEquals(2,panel.snapshot(List.of(),false).excluded().size());
            assertEquals(List.of(restored.motions().getFirst()),panel.selectedMotions());
            assertEquals(templates.subList(1,3),PerformancePackPanel.selection());
            var override=ActorPerformance.GREETING.bake(a.id(),"Project",HumanoidRig.DEFINITION,1,2);
            panel.switchSource(override);
            assertSame(override,panel.selectedMotions().getFirst());
            panel.switchSource(override);
            assertEquals("File greeting",panel.selectedMotions().getFirst().name());
            panel.snapshot(panel.selectedMotions(),true).save(file);
            assertEquals(restored.unchecked(),PublicationDraft.read(file).unchecked());
            assertEquals(restored.excluded(),PublicationDraft.read(file).excluded());
            var store=GlobalAnimationPackStore.forDirectory(root.resolve("installed"));
            var library=new AnimationAssetLibrary();
            store.install(dirpack,manifest,null,library,RENAME);
            var next=root.resolve("v2.dirpack");
            var upgraded=AnimationPackIO.exportPack(next,panel.packId("正式版"),panel.title(""),panel.author(),
                    restored.version(),panel.category(),panel.description(),panel.tags(),panel.selectedMotions(),
                    PerformancePackPanel.selection(),panel.cover(),panel.terms());
            assertEquals(terms,upgraded.terms());
            assertEquals(List.of("other:scene"),upgraded.terms().dependencies());
            assertTrue(ActorAnimationAssetPanel.matchesPack(upgraded,"署名 other:scene"));
            store.install(next,upgraded,store.active(source.packId()),library,RENAME);
            assertEquals(upgraded,store.active(source.packId()).manifest());
            assertEquals(manifest,AnimationPackIO.inspectPack(dirpack).manifest());
            assertEquals(1,upgraded.entries().size());
            assertEquals(2,upgraded.templates().size());
        } finally { PerformancePackPanel.clear(); }
    }

    @Test void projectSwitchClearsLoadedCrowdScene() {
        CrowdStagePanel.load(scene);
        assertTrue(CrowdStagePanel.includesActions());
        CrowdStagePanel.resetProject();
        assertFalse(CrowdStagePanel.includesActions());
    }

    @Test void malformedDraftAndInvalidVersionsAreRejected() throws Exception {
        var file=root.resolve("broken.dirdraft");
        Files.writeString(file,"{}");
        assertThrows(java.io.IOException.class,()->PublicationDraft.read(file));
        assertNull(PublicationDraft.increment("release"));
        assertNull(PublicationDraft.increment("999999999"));
        assertEquals("2.0",PublicationDraft.increment("1.999999999"));
    }

    @Test void publishingRoundTripKeepsCoverAndChecksBeforeReplacement() throws Exception {
        var png=root.resolve("image.png");
        var image=new java.awt.image.BufferedImage(16,9,java.awt.image.BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0,0,0xff123456);
        javax.imageio.ImageIO.write(image,"png",png.toFile());
        var cover=PackCover.read(png);
        var output=root.resolve("published.dirpack");
        var tags=List.of("节日","Stage");
        var bytes=AnimationPackIO.checkExport("demo:stage","Stage","Alex","1.2","Show","介绍",tags,List.of(),templates,cover);
        assertTrue(bytes>cover.bytes().length);
        assertFalse(java.nio.file.Files.exists(output));
        var manifest=AnimationPackIO.exportPack(output,"demo:stage","Stage","Alex","1.2","Show","介绍",tags,List.of(),templates,cover);
        var inspected=AnimationPackIO.inspectPack(output);
        assertEquals(manifest,inspected.manifest());
        assertEquals(tags,manifest.tags());
        assertEquals("介绍",manifest.description());
        assertArrayEquals(java.nio.file.Files.readAllBytes(png),inspected.cover().bytes());
        assertEquals(0xff563412,inspected.cover().thumbnail().color(0,0));
        var store=GlobalAnimationPackStore.forDirectory(root.resolve("global"));
        store.install(output,manifest,null,new AnimationAssetLibrary(),RENAME);
        var slot=store.active("demo:stage");
        assertEquals(16,store.cover(slot).width());
        var motion=ActorPerformance.GREETING.bake("test:duplicate","Hello",HumanoidRig.DEFINITION,1,1);
        assertThrows(java.io.IOException.class,()->write(output,"1",List.of(motion,motion),List.of()));
        assertEquals(manifest,AnimationPackIO.inspectPack(output).manifest());
        Files.write(png,java.util.Arrays.copyOf(cover.bytes(),cover.bytes().length-12));
        assertThrows(java.io.IOException.class,()->PackCover.read(png));
        Files.write(png,new byte[2*1024*1024+1]);
        assertThrows(java.io.IOException.class,()->PackCover.read(png));
        java.nio.file.Files.writeString(png,"not png");
        assertThrows(java.io.IOException.class,()->PackCover.read(png));
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2049,1,2),"png",png.toFile());
        assertThrows(java.io.IOException.class,()->PackCover.read(png));
    }

    @Test void reviewReservesOriginalIdsAndBothPoliciesMatchThePreview() throws Exception {
        var file=root.resolve("preview.dirpack");
        var a=ActorPerformance.GREETING.bake("local:wave","Wave",HumanoidRig.DEFINITION,1,1);
        var b=ActorPerformance.GREETING.bake("local:wave_2","Second",HumanoidRig.DEFINITION,1,1);
        var manifest=write(file,"1",List.of(a,b),templates);
        assertTrue(ActorAnimationAssetPanel.matchesPack(manifest,"creator SECOND 问候"));
        assertFalse(ActorAnimationAssetPanel.matchesPack(manifest,"creator missing"));
        var inspected=AnimationPackIO.inspectPack(file);
        for (var policy:List.of(RENAME,AnimationPackIO.ConflictPolicy.SKIP)) {
            var project=new AnimationAssetLibrary();
            project.register(a);
            long before=project.revision();
            var plan=AnimationPackIO.plan(inspected,project,policy);
            assertEquals(before,project.revision());
            assertEquals(policy==RENAME?"local:wave_3":null,plan.getFirst().destination());
            assertEquals(b.id(),plan.getLast().destination());
            var report=AnimationPackIO.importPack(file,project,policy);
            assertEquals(plan.stream().filter(d->!d.skipped()).map(AnimationPackIO.Decision::destination).toList(),report.importedIds());
            assertSame(a,project.find(a.id()).orElseThrow());
        }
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

    @Test void customSequenceSurvivesLibraryAndPackAndCanBeRebaked() throws Exception {
        var draft=new java.util.ArrayList<>(List.of(
                new ActorPerformance.Step("wave",2,.5f,.75f,.35f),
                new ActorPerformance.Step("nod",.75f,1,0,.2f)));
        var recipe=new ActorPerformance.Recipe(ActorPerformance.WATCH,1,2,true,0,.2f,.3f,draft);
        draft.clear();
        assertEquals(2,recipe.sequence().size());
        var original=recipe.bake("project:custom","招呼",HumanoidRig.DEFINITION);
        assertEquals(2*(.2f+.6f+.75f+.35f+1.2f+.3f),recipe.duration(),.00001f);
        assertEquals(recipe.duration(),original.duration());
        for (float t:new float[]{.8f,1.15f,1.55f})
            assertEquals(.6f,original.sample(t).localTransform("left_arm").rotation().angle(),.001f);
        assertTrue(original.findBoneTrack("right_arm").isEmpty());
        var library=new AnimationAssetLibrary();
        assertTrue(library.addIfAbsent(original));
        var saved=root.resolve("actions.json");
        AnimationAssetPersistence.save(saved,library);
        var reopened=new AnimationAssetLibrary();
        AnimationAssetPersistence.load(saved,reopened);
        var asset=reopened.find(original.id()).orElseThrow();
        assertEquals(recipe,asset.recipe());
        var file=root.resolve("custom.dirpack");
        write(file,"1",List.of(asset),List.of());
        var imported=new AnimationAssetLibrary();
        AnimationPackIO.importPack(file,imported,RENAME);
        var copy=imported.find(original.id()).orElseThrow();
        assertEquals(recipe,copy.recipe());
        var rebuilt=copy.recipe().bake("project:rebuilt","招呼",HumanoidRig.DEFINITION);
        assertEquals(original.duration(),rebuilt.duration());
        for (String bone:List.of("left_arm","head","body"))
            for (float time=0;time<original.duration();time+=.1f)
                assertEquals(original.sample(time).localTransform(bone).rotation(),
                        rebuilt.sample(time).localTransform(bone).rotation());
    }

    @Test void rejectUnsupportedStepsAndUnboundedSequences() {
        for (String key:List.of("walk","graze","project:custom","missing"))
            assertThrows(IllegalArgumentException.class,()->new ActorPerformance.Step(key));
        assertThrows(IllegalArgumentException.class,()->new ActorPerformance.Step("nod",Float.NaN,1,0,.2f));
        assertThrows(IllegalArgumentException.class,()->new ActorPerformance.Step("nod",1,1,-1,.2f));
        for (int size:new int[]{0,ActorPerformance.MAX_STEPS+1})
            assertThrows(IllegalArgumentException.class,()->new ActorPerformance.Recipe(
                    ActorPerformance.GREETING,1,1,false,0,0,0,
                    java.util.Collections.nCopies(size,new ActorPerformance.Step("wave"))));
    }

    @Test void waitReturnsToRestAndMovesWithItsTiming() throws Exception {
        var wave=new ActorPerformance.Step("wave",1,1,.5f,.25f);
        var nod=new ActorPerformance.Step("nod");
        var wait=ActorPerformance.Step.pause(1,.4f);
        var list=new java.util.ArrayList<>(List.of(wait,wave,nod));
        SoloSequenceEditor.move(list,0,2);
        assertEquals(List.of(wave,nod,wait),list);
        SoloSequenceEditor.move(list,2,1);
        assertEquals(List.of(wave,wait,nod),list);
        SoloSequenceEditor.move(list,1,99);
        assertEquals(List.of(wave,wait,nod),list);
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,list);
        var asset=recipe.bake("project:wait","Wait",HumanoidRig.DEFINITION);
        assertEquals(1.2f+.5f+.25f+1+.4f+.9f,asset.duration(),.0001f);
        assertEquals(1.2f,asset.sample(1.6f).localTransform("right_arm").rotation().angle(),.001f);
        for (float t:new float[]{1.95f,2.45f,2.95f})
            assertEquals(0,asset.sample(t).localTransform("right_arm").rotation().angle(),.001f);
        var file=root.resolve("wait.dirpack");
        write(file,"1",List.of(asset),List.of());
        var imported=new AnimationAssetLibrary();
        AnimationPackIO.importPack(file,imported,RENAME);
        assertEquals(recipe,imported.find(asset.id()).orElseThrow().recipe());
        assertThrows(IllegalArgumentException.class,()->new ActorPerformance.Recipe(
                ActorPerformance.WATCH,1,1,false,0,0,0,List.of(wait)));
        assertThrows(IllegalArgumentException.class,()->ActorPerformance.Step.pause(0,.2f));
    }

    @Test void movingScenesAndCastSettingsRoundTripWithoutWorldIdentity() throws Exception {
        var travel=new CrowdScene.Travel(3,4,.25f,true,5);
        var moving=new CrowdScene.Template(new CrowdScene(CrowdScene.Theme.FESTIVITY,CrowdScene.Focus.CENTER,
                48,1.1f,.5f,2,travel),scene.layout(),wardrobe);
        var setup=new ActorCrowd.Settings(ActorCrowd.Scene.PARTY,43,1,.1f,1.25f,3,true);
        var layout=new com.director.timeline.model.entity.EntityAnimationClip.Formation("GRID",2,4,42,
                123456,72,-123456,32,true,2,3,.25f,true);
        var cast=new CrowdCastTemplate(setup,CrowdCastTemplate.Focus.ACTOR,.7f,layout);
        assertFalse(cast.encode().contains("123456"));
        var items=List.of(new PerformanceTemplate("Scene",moving.encode()),new PerformanceTemplate("Cast",cast.encode()));
        var file=root.resolve("cast.dirpack");
        write(file,"2",List.of(),items);
        var imported=AnimationPackIO.importPack(file,new AnimationAssetLibrary(),RENAME).manifest().templates();
        assertEquals(items,imported);
        assertEquals(moving,CrowdScene.Template.decode(imported.getFirst().code()));
        var decoded=CrowdCastTemplate.decode(imported.getLast().code());
        assertEquals(0,decoded.layout().x());
        assertEquals(0,decoded.layout().z());
        assertEquals(cast.encode(),decoded.encode());
        assertEquals(CrowdCastTemplate.Focus.ACTOR,decoded.focus());
        assertEquals(setup,decoded.settings());
        assertEquals(PerformanceTemplate.Kind.CAST,imported.getLast().kind());
        assertThrows(IllegalArgumentException.class,()->CrowdCastTemplate.decode(cast.encode()+"|0"));
        assertThrows(IllegalArgumentException.class,()->CrowdScene.Template.decode(moving.encode().replace("|0.25|","|NaN|")));
        assertThrows(IllegalArgumentException.class,()->new PerformanceTemplate("Bad",moving.encode()+"|unknown"));
    }

    @Test void starterPackOpensBothWorkflowsWithoutLocalAssets() throws Exception {
        var file=Path.of("docs/examples/director-crowd-starter.dirpack");
        var library=new AnimationAssetLibrary();
        var items=AnimationPackIO.importPack(file,library,RENAME).manifest().templates();
        assertEquals(4,items.size());
        assertEquals(0,library.size());
        for (var item:items) {
            if (item.kind()==PerformanceTemplate.Kind.CROWD) {
                var scene=CrowdScene.Template.decode(item.code());
                var looks=scene.wardrobe().assign(scene.layout().count(),List.of());
                assertEquals(looks.size(),scene.scene().schedule(looks.size(),0,scene.layout().duration(),
                        i->looks.get(i).prop()==null).size());
            } else assertEquals(item.code(),CrowdCastTemplate.decode(item.code()).encode());
        }
    }
}
