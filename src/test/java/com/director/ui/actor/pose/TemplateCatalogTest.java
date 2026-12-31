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
        assertEquals(14,rows.size());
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
