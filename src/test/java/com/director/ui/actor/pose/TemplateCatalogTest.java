package com.director.ui.actor.pose;

import com.director.actor.animation.pack.*;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class TemplateCatalogTest {
    @TempDir Path root;

    private AnimationPackManifest pack(String id,String title,PerformanceTemplate item) {
        return new AnimationPackManifest(AnimationPackManifest.FORMAT_ID,2,id,title,"Nora","1.2",
                "Cast","",List.of("舞台"),List.of(),List.of(item));
    }

    private GlobalAnimationPackStore.Slot slot(AnimationPackManifest pack,boolean active,List<String> warnings) {
        return new GlobalAnimationPackStore.Slot(root.resolve("test.dirpack"),pack,active,1,
                java.nio.file.attribute.FileTime.fromMillis(0),warnings);
    }

    @Test void builtinsCoverEveryTypeAndPreviewsCanBeSampled() {
        var catalog=new TemplateCatalog(k->k,List.of(),List.of());
        var shelf=new ActorAssetShelf(root.resolve("prefs.json"));
        var rows=catalog.filter("",null,0,shelf);
        assertEquals(24,rows.size());
        for (var kind:PerformanceTemplate.Kind.values()) {
            var matches=catalog.filter("",kind,0,shelf);
            assertFalse(matches.isEmpty());
            for (var row:matches) {
                assertEquals(kind,row.template().kind());
                var demo=TemplateCatalog.preview(row.template());
                if (kind==PerformanceTemplate.Kind.WARDROBE) {
                    assertNull(demo);
                    continue;
                }
                var tile=new PerformanceCards.Tile();
                tile.demo=demo;
                assertNotNull(ActorMotionThumbnail.project(tile.sample(0,demo.cover())));
            }
        }
    }

    private List<EnsembleTemplate.Role> cast(String key) {
        return EnsembleTemplate.decode(new StoryLibrary(k->k).stories().stream()
                .filter(s->s.key().equals(key)).findFirst().orElseThrow().code()).roles();
    }

    private float at(EnsembleTemplate.Role role,int index,float progress) {
        return role.delay()+role.recipe().cueTime(index,progress)/role.speed();
    }

    @Test void responsesFollowTheirPartnersAfterSerialization() {
        var pair=cast("reunion");
        assertTrue(at(pair.get(1),0,0)>at(pair.getFirst(),1,0));
        var crew=cast("briefing");
        assertTrue(at(crew.get(1),1,0)>at(crew.getFirst(),1,1));
        assertTrue(at(crew.get(2),0,0)>at(crew.getFirst(),1,1));
        var team=cast("expedition");
        assertTrue(at(team.get(1),0,0)>at(team.getFirst(),2,0));
        assertTrue(at(team.get(2),0,0)>at(team.getFirst(),3,0));
        var stage=cast("curtain");
        float previous=at(stage.getFirst(),0,.5f);
        for (var audience:stage.subList(1,4)) {
            float reaction=at(audience,0,0);
            assertTrue(reaction>previous);
            previous=reaction;
        }
    }

    @Test void chainedCuesResolveInOrderAndRejectImpossibleTimings() {
        var pair=cast("reunion");
        var a=pair.getFirst();
        var b=pair.getLast();
        var fast=new EnsembleTemplate.Role(a.name(),a.recipe(),2,1,a.gaze());
        var c=b.linked(new EnsembleTemplate.Link(1,0,1,0,0,.3f));
        var template=new EnsembleTemplate(List.of(fast,b,c));
        var roles=EnsembleTemplate.decode(template.encode()).roles();
        assertEquals(at(fast,1,.2f),at(roles.get(1),0,0),.001f);
        assertEquals(at(roles.get(1),0,1)+.3f,at(roles.get(2),0,0),.001f);
        assertThrows(IllegalArgumentException.class,()->new EnsembleTemplate(List.of(a,c)));
        for (var link:List.of(new EnsembleTemplate.Link(0,99,1,0,0,0),
                new EnsembleTemplate.Link(0,0,0,0,0,-10),new EnsembleTemplate.Link(0,0,1,0,0,60)))
            assertThrows(IllegalArgumentException.class,()->new EnsembleTemplate(List.of(a,b.linked(link))));
    }

    @Test void markerDragKeepsLinksAndMovesDownstreamResponses() {
        var pair=cast("reunion");
        var b=pair.getLast();
        var c=b.linked(new EnsembleTemplate.Link(1,0,1,0,0,.3f));
        var original=new EnsembleTemplate(List.of(pair.getFirst(),b,c)).roles();
        var moved=EnsembleTiming.move(original,1,true,.254f);
        var edges=EnsembleTiming.edges(moved);
        assertEquals(2,edges.size());
        assertEquals(.25f,edges.getFirst().response()-edges.getFirst().trigger(),.001f);
        assertEquals(original.getLast().delay()+.25f,moved.getLast().delay(),.001f);
        assertEquals(.3f,edges.getLast().response()-edges.getLast().trigger(),.001f);
        var early=EnsembleTiming.edges(EnsembleTiming.move(original,1,true,-.18f));
        assertEquals(-.18f,early.getFirst().response()-early.getFirst().trigger(),.001f);
        var detached=EnsembleTiming.move(original,1,false,.25f);
        assertNull(detached.get(1).link());
        assertEquals(c.link(),detached.getLast().link());
        assertThrows(IllegalArgumentException.class,()->EnsembleTiming.move(original,0,false,60));
        assertThrows(IllegalArgumentException.class,()->EnsembleTiming.move(original,1,true,-60));
        assertEquals(0,original.getFirst().delay());
    }

    @Test void secondPointKeepsBothBeatsWhenLeaderChangesSpeed() {
        var pair=cast("challenge");
        var guard=pair.getFirst();
        for (float rate:new float[]{.5f,1.25f,2f}) {
            var leader=new EnsembleTemplate.Role(guard.name(),guard.recipe(),rate,0,guard.gaze());
            var scene=new EnsembleTemplate(List.of(leader,pair.getLast()));
            var roles=EnsembleTemplate.decode(scene.encode()).roles();
            var edges=EnsembleTiming.edges(roles);
            assertEquals(2,edges.size());
            assertEquals(rate,roles.getLast().speed(),.0001f);
            for (var edge:edges) assertEquals(edge.trigger(),edge.response(),.0001f);
            var moved=EnsembleTiming.move(roles,1,2,.05f);
            var changed=EnsembleTiming.edges(moved);
            assertEquals(edges.getFirst().response(),changed.getFirst().response(),.0001f);
            assertEquals(edges.getLast().response()+.05f,changed.getLast().response(),.0001f);
            assertTrue(moved.getLast().speed()<roles.getLast().speed());
        }
    }

    @Test void secondPointRejectsReversedMissingAndExcessiveRate() {
        var pair=cast("challenge");
        var b=pair.getLast();
        var link=b.link();
        for (var point:List.of(link.first(),new EnsembleTemplate.Point(3,.5f,0,0,0),
                new EnsembleTemplate.Point(99,0,2,0,0),new EnsembleTemplate.Point(3,.5f,2,0,-5),
                new EnsembleTemplate.Point(3,.5f,2,0,30))) {
            var invalid=b.linked(link.withPoints(link.first(),point));
            assertThrows(IllegalArgumentException.class,()->new EnsembleTemplate(List.of(pair.getFirst(),invalid)));
        }
        var single=b.linked(link.withPoints(link.first(),null));
        assertEquals(1,EnsembleTiming.edges(new EnsembleTemplate(List.of(pair.getFirst(),single)).roles()).size());
    }

    @Test void curtainKeepsAllThreeCuesAndBakesIntermediatePose() {
        var roles=cast("curtain");
        var fan=roles.get(1);
        assertEquals(1,fan.recipe().clock().size());
        var original=EnsembleTiming.edges(roles);
        var edited=EnsembleTiming.move(roles,1,3,.2f);
        var scene=new EnsembleTemplate(edited);
        assertEquals(scene,EnsembleTemplate.decode(scene.encode()));
        var edges=EnsembleTiming.edges(edited);
        for (int i=0;i<3;i++) {
            var e=edges.get(i);
            assertEquals(e.trigger()+e.offset(),e.response(),.0001f);
            assertEquals(original.get(i).response()+(i==2?.2f:0),e.response(),.0001f);
        }
        var rig=com.director.actor.rig.skeleton.HumanoidRig.DEFINITION;
        var recipe=edited.get(1).recipe();
        var raw=recipe.withClock(null).bake("test:base","base",rig);
        var baked=recipe.bake("test:warped","warped",rig);
        float at=recipe.clock().getFirst().at();
        assertEquals(recipe.duration(),baked.duration(),.0001f);
        for (var entry:baked.boneTracks().entrySet()) {
            var rotation=entry.getValue().rotation();
            var expected=raw.boneTracks().get(entry.getKey()).rotation().sample(at,new org.joml.Quaternionf());
            assertEquals(1,Math.abs(expected.dot(rotation.findAt(recipe.mapped(at)).orElseThrow().value())),.0001f);
        }
        var link=fan.link();
        var reduced=fan.linked(link.withPoints(link.first(),link.second()));
        assertNull(new EnsembleTemplate(List.of(roles.getFirst(),reduced)).roles().getLast().recipe().clock());
    }

    @Test void soloEditingPreservesClockUntilStepOrFadeChanges() {
        var loaded=cast("curtain").get(1).recipe();
        var draft=loaded.withClock(null);
        assertEquals(loaded,SoloSequenceEditor.restoreTiming(draft,loaded));
        var changed=new com.director.actor.animation.ActorPerformance.Recipe(draft.preset(),.8f,
                draft.repeats(),true,42,draft.fadeIn(),draft.fadeOut(),draft.customSteps());
        assertEquals(loaded.clock(),SoloSequenceEditor.restoreTiming(changed,loaded).clock());
        var shifted=new com.director.actor.animation.ActorPerformance.Recipe(draft.preset(),1,1,false,0,
                draft.fadeIn()+.1f,draft.fadeOut(),draft.customSteps());
        assertNull(SoloSequenceEditor.restoreTiming(shifted,loaded).clock());
        var reordered=new com.director.actor.animation.ActorPerformance.Recipe(draft.preset(),1,1,false,0,
                draft.fadeIn(),draft.fadeOut(),draft.customSteps().subList(1,3));
        assertNull(SoloSequenceEditor.restoreTiming(reordered,loaded).clock());
        assertEquals(loaded,SoloSequenceEditor.restoreTiming(draft,loaded));
    }

    @Test void soloExportKeepsTimingOnPresetWithoutExplicitSteps() {
        var original=cast("curtain").get(1).recipe();
        var preset=new com.director.actor.animation.ActorPerformance.Recipe(
                original.preset(),1,1,false,0,.1f,.1f).withClock(original.clock());
        var code=new SoloTemplate(preset,1.25f).encode();
        var decoded=SoloTemplate.decode(new PerformanceTemplate("Timed",code));
        assertEquals(preset.clock(),decoded.recipe().clock());
        assertEquals(preset.sequence(),decoded.recipe().sequence());
        assertEquals(preset.duration(),decoded.recipe().duration(),.001f);
        assertEquals(1.25f,decoded.speed());
    }

    @Test void featuredBreathsRemainEditableAndSubtle() {
        var breath=cast("curtain").getFirst().recipe().sequence().get(1);
        assertEquals("breathe",breath.motion());
        assertEquals(.25f,breath.amplitude(),.001f);
        assertEquals(1.35f,breath.duration(),.001f);
    }

    @Test void challengeAlignsSwingAndCounterWithReactionKeys() {
        var pair=cast("challenge");
        var guard=pair.getFirst();
        var rival=pair.getLast();
        assertEquals(at(guard,2,.25f),at(rival,1,4f/6),.001f);
        assertEquals(at(guard,3,.5f),at(rival,2,0),.001f);
        assertEquals(guard.end()-guard.recipe().fadeOut(),at(guard,3,1),.001f);
        assertThrows(IllegalArgumentException.class,()->guard.recipe().cueTime(0,Float.NaN));
    }

    @Test void featuredScenesFilterByCastAndThemeAndTravelAsStandalonePack() throws Exception {
        var catalog=new TemplateCatalog(k->k,List.of(),List.of());
        var shelf=new ActorAssetShelf(root.resolve("prefs.json"));
        var stories=catalog.filter("",null,0,shelf,null,null,1,0);
        assertEquals(10,stories.size());
        assertEquals(10,stories.stream().map(TemplateCatalog.Entry::key).distinct().count());
        for (var theme:StoryLibrary.Theme.values()) {
            var matches=catalog.filter("",null,0,shelf,null,null,theme.ordinal()+2,0);
            assertEquals(2,matches.size());
            assertEquals(1,matches.stream().filter(e->e.count()==1).count());
        }
        assertEquals(1,catalog.filter("clap",null,0,shelf,null,null,1,4).size());
        assertTrue(catalog.filter("clap",null,0,shelf,null,null,1,2).isEmpty());
        for (var item:stories) {
            var demo=TemplateCatalog.preview(item.template());
            assertEquals(item.duration(),demo.duration(),.001f);
            assertEquals(item.count(),demo.roles());
            assertFalse(item.summary().isBlank());
            for (var cue:demo.cues()) {
                var tile=new PerformanceCards.Tile();
                tile.demo=demo;
                assertNotNull(tile.sample(cue.role(),(cue.start()+cue.end())*.5f));
            }
        }
        var file=root.resolve("stories.dirpack");
        var entries=stories.stream().map(TemplateCatalog.Entry::template).toList();
        AnimationPackIO.exportPack(file,"demo:stories","Stories","Director","1.0.0","","",List.of(),List.of(),entries);
        var pack=AnimationPackIO.importPack(file,new com.director.actor.animation.asset.AnimationAssetLibrary(),
                AnimationPackIO.ConflictPolicy.RENAME);
        assertEquals(entries,pack.manifest().templates());
        var imported=new TemplateCatalog(k->k,List.of(),List.of(pack.manifest()));
        assertEquals(10,imported.filter("",null,0,shelf,"demo:stories",null,1,0).size());
    }

    @Test void searchCombinesMetadataTranslatedCategoriesAndActionNames() {
        var t=new PerformanceTemplate("迎宾",new ActorDuet.Recipe(ActorDuet.Scene.HELLO,1,.4f,false,true).encode());
        var pack=pack("demo:welcome","Festival",t);
        var shelf=new ActorAssetShelf(root.resolve("prefs.json"));
        var catalog=new TemplateCatalog(k->k.equals("template_duet")?"双人":k,List.of(
                slot(pack,true,List.of()),slot(pack("off","Hidden",t),false,List.of()),
                slot(pack("bad","Broken",t),true,List.of("invalid"))),List.of(pack));
        assertEquals(1,catalog.filter("  双人  NORA 迎宾   wave 舞台 festival ",null,0,shelf).size());
        assertEquals(1,catalog.filter("demo:welcome",PerformanceTemplate.Kind.DUET,0,shelf).size());
        assertTrue(catalog.filter("Nora",PerformanceTemplate.Kind.CROWD,0,shelf).isEmpty());
        assertEquals(1,catalog.filter("",null,0,shelf,"demo:welcome").size());
        assertTrue(catalog.filter("",null,0,shelf,"demo").isEmpty());
        assertTrue(catalog.filter("hidden",null,0,shelf).isEmpty());
        assertTrue(catalog.filter("broken",null,0,shelf).isEmpty());
    }

    @Test void favoritesAndRecentsPersistByRecipeAndIgnoreMissingSources() {
        var a=new PerformanceTemplate("A",new ActorDuet.Recipe(ActorDuet.Scene.TALK,2,.8f,true,true).encode());
        var b=new PerformanceTemplate("B",new ActorDuet.Recipe(ActorDuet.Scene.TALK,2,.7f,true,true).encode());
        var file=root.resolve("prefs.json");
        var shelf=new ActorAssetShelf(file);
        assertTrue(shelf.toggle(a.code()));
        assertTrue(shelf.used(a.code()));
        assertTrue(shelf.used(b.code()));
        var renamed=new PerformanceTemplate("C",a.code());
        var catalog=new TemplateCatalog(k->k,List.of(),List.of(pack("a","One",renamed),
                pack("b","Two",b),pack("alias","Third",a)));
        var reopened=new ActorAssetShelf(file);
        assertEquals(List.of(renamed),catalog.filter("",null,1,reopened).stream().map(TemplateCatalog.Entry::template).toList());
        assertEquals(List.of(b,renamed),catalog.filter("",null,2,reopened).stream().map(TemplateCatalog.Entry::template).toList());
        assertTrue(new TemplateCatalog(k->k,List.of(),List.of()).filter("",null,1,reopened).isEmpty());
        assertTrue(reopened.toggle(a.code()));
        assertTrue(catalog.filter("",null,1,reopened).isEmpty());
    }
}
