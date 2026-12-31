package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance;
import com.director.actor.animation.SequenceMotion;
import com.director.actor.animation.asset.InterpolationMode;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.pack.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PersonalTemplatesTest {
    @TempDir Path root;

    private static PerformanceTemplate sample(String name) {
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1.25f,3,true,76,.4f,.8f);
        return new PerformanceTemplate(name,new SoloTemplate(recipe,1.5f).encode());
    }

    @Test void copiesHaveIndependentNamesAndCategoriesAndSurviveReload() throws Exception {
        var file=root.resolve("personal.json");
        var store=new PersonalTemplates(file);
        var first=store.save(null,sample("问候"),"庆典");
        var copy=store.save(null,sample("问候副本"),"日常");
        assertNotEquals(first.id(),copy.id());
        var edit=store.save(first,sample("入场问候"),"开场");
        assertEquals(first.id(),edit.id());
        var again=new PersonalTemplates(file);
        assertFalse(again.unreadable());
        assertEquals(List.of(edit,copy),again.items());
        var catalog=new TemplateCatalog(k->k,List.of(),List.of(),again.items());
        var shelf=new ActorAssetShelf(root.resolve("shelf.json"));
        assertEquals(2,catalog.filter("问候",PerformanceTemplate.Kind.SOLO,3,shelf).size());
        assertEquals(1,catalog.filter("开场",null,3,shelf).size());
        assertEquals(edit,catalog.filter("",null,3,shelf,null,"开场").getFirst().personal());
        assertThrows(IllegalArgumentException.class,()->again.save(null,sample("入场问候"),"other"));
        assertThrows(IllegalArgumentException.class,()->again.save(null,sample("new"),"x".repeat(49)));
        again.delete(copy);
        assertEquals(List.of(edit),new PersonalTemplates(file).items());
        assertThrows(IOException.class,()->store.delete(edit));
        assertEquals(List.of(edit),store.items().stream().filter(i->i.id().equals(first.id())).toList());
        assertEquals(List.of(edit),new PersonalTemplates(file).items());
    }

    @Test void sequenceTravelsWithoutSourceLibraryOrWorldBindings() throws Exception {
        var key=new SequenceMotion.Key(0,0,0,0,1,InterpolationMode.LINEAR,null);
        var motion=new SequenceMotion("挥手|A",1,Map.of("right_arm",List.of(key)));
        var move=new ActorPerformance.Destination(true,2,0,-1,true,.4f,true);
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1.1f,2,true,42,.2f,.3f,List.of(
                ActorPerformance.Step.move(move,2,.15f),ActorPerformance.Step.pause(.5f,.2f),
                new ActorPerformance.Step(motion),ActorPerformance.GREETING.defaultSteps().getFirst()));
        var original=new SoloTemplate(recipe,1.25f);
        var template=new PerformanceTemplate("欢迎",original.encode());
        var path=root.resolve("local.json");
        new PersonalTemplates(path).save(null,template,"场景");
        var store=new PersonalTemplates(path);
        var shelf=new ActorAssetShelf(root.resolve("favorites.json"));
        var catalog=new TemplateCatalog(k->k,List.of(),List.of(),store.items());
        var row=catalog.filter("挥手",PerformanceTemplate.Kind.SOLO,3,shelf).getFirst();
        assertTrue(row.key().length()<80);
        assertTrue(shelf.toggle(row.key()));
        assertEquals(List.of(row),catalog.filter("欢迎",null,1,shelf));
        var file=root.resolve("scene.dirpack");
        AnimationPackIO.exportPack(file,"demo:scene","Scene","Creator","1.0.0","","",List.of(),List.of(),List.of(row.template()));
        var pack=AnimationPackIO.importPack(file,new AnimationAssetLibrary(),AnimationPackIO.ConflictPolicy.RENAME);
        var copy=pack.manifest().templates().getFirst();
        assertEquals(original,SoloTemplate.decode(copy));
        assertEquals(row.key(),copy.preferenceKey());
        String code=copy.code();
        assertThrows(IllegalArgumentException.class,()->new PerformanceTemplate("world",code.replace("relative\":true","relative\":false")));
        assertThrows(IllegalArgumentException.class,()->new PerformanceTemplate("extra",code.replaceFirst("[{]","{\"target\":1,")));
        assertThrows(IllegalArgumentException.class,()->new PerformanceTemplate("too big",SequenceTemplate.PREFIX+"x".repeat(524288)));
    }

    @Test void invalidFileRemainsUntouched() throws Exception {
        var file=root.resolve("personal.json");
        for (var malformed:List.of("broken","null","{\"version\":9,\"items\":[]}")) {
            Files.writeString(file,malformed);
            var store=new PersonalTemplates(file);
            assertTrue(store.unreadable());
            assertThrows(IOException.class,()->store.save(null,sample("A"),""));
            assertEquals(malformed,Files.readString(file));
        }
    }

    @Test void personalSoloExportsAsPortablePackWithoutLocalClassification() throws Exception {
        var store=new PersonalTemplates(root.resolve("local.json"));
        var local=store.save(null,sample("My greeting"),"private");
        var file=root.resolve("solo.dirpack");
        AnimationPackIO.exportPack(file,"demo:solo","Show","Creator","1.0.0","","",List.of(),List.of(),List.of(local.template()));
        store.delete(local);
        var result=AnimationPackIO.importPack(file,new AnimationAssetLibrary(),AnimationPackIO.ConflictPolicy.RENAME);
        var copy=result.manifest().templates().getFirst();
        assertEquals(local.template(),copy);
        var solo=SoloTemplate.decode(copy);
        assertEquals(1.5f,solo.speed());
        assertEquals(new ActorPerformance.Recipe(ActorPerformance.GREETING,1.25f,3,true,76,.4f,.8f),solo.recipe());
        assertEquals(copy.code(),solo.encode());
        assertTrue(store.items().isEmpty());
        for (var code:List.of(copy.code().replace("1.5","NaN"),copy.code().replace("GREETING","NO_SUCH_PRESET"),
                copy.code()+"|extra",copy.code().replace("|76|","|-1|")))
            assertThrows(IllegalArgumentException.class,()->new PerformanceTemplate("invalid",code));
    }

    @Test void explicitUpdateReplacesOnlyTheChosenRecipe() throws Exception {
        var file=root.resolve("personal.json");
        var store=new PersonalTemplates(file);
        var original=store.save(null,sample("A"),"dialogue");
        var copy=store.save(null,sample("B"),"dialogue");
        var updated=new PerformanceTemplate("A",original.template().code().replace("|1.5|","|2.0|"));
        var edited=store.save(original,updated,original.category());
        assertEquals(original.id(),edited.id());
        assertEquals(2f,SoloTemplate.decode(edited.template()).speed());
        assertThrows(IOException.class,()->store.delete(original));
        assertEquals(List.of(edited,copy),new PersonalTemplates(file).items());
    }
}
