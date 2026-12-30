package com.director.core.voxel;

import java.io.IOException;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class VoxelPresetLibraryTest {
    @TempDir Path dir;
    private final VoxelEffects effects = VoxelPreset.VORTEX.apply(new VoxelEffects(
            VoxelEffects.OFF,VoxelEffects.OFF,-42,VoxelEffects.Morph.ARC,1.75f));

    @Test void roundTripRenameBackupAndDelete() throws IOException {
        var path = dir.resolve("director/presets.json");
        var first = new VoxelPresetLibrary(path);
        var item = first.save("  片头  ",effects);
        assertEquals("片头",item.name());
        var second = new VoxelPresetLibrary(path);
        var loaded = second.entries().getFirst();
        assertEquals(item,loaded);
        var renamed = second.rename(loaded,"Title");
        assertEquals(effects,renamed.effects());
        assertEquals(item,new VoxelPresetLibrary(path.resolveSibling("presets.json.bak")).entries().getFirst());
        assertThrows(IllegalArgumentException.class,() -> second.delete(loaded));
        assertThrows(IOException.class,() -> first.delete(item));
        assertEquals(item,first.entries().getFirst());
        assertEquals(renamed,new VoxelPresetLibrary(path).entries().getFirst());
        second.delete(renamed);
        assertTrue(new VoxelPresetLibrary(path).entries().isEmpty());
    }

    @Test void fractionalTimingsAndDistancesSurviveReload() throws IOException {
        var path = dir.resolve("presets.json");
        var library = new VoxelPresetLibrary(path);
        for (var preset : VoxelPreset.values()) library.save(preset.name(),preset.apply(effects));
        library.save("fractional",new VoxelEffects(
                new VoxelEffects.Phase(VoxelEffects.Kind.WAVE,.01f,4.37f,true),
                VoxelEffects.OFF,7,VoxelEffects.Morph.MOVE,1.13f));
        assertEquals(library.entries(),new VoxelPresetLibrary(path).entries());
    }

    @Test void invalidNamesAndCollisionsCannotReplaceExistingValues() throws IOException {
        var library = new VoxelPresetLibrary(dir.resolve("library.json"));
        var item = library.save("Title",effects);
        for (var name : new String[]{"  ","TITLE"," title ","a##b","x".repeat(49)})
            assertThrows(IllegalArgumentException.class,() -> library.save(name,VoxelEffects.NONE));
        var other = library.save("Other",VoxelEffects.NONE);
        assertThrows(IllegalArgumentException.class,() -> library.rename(other,"Title"));
        assertEquals(item,library.entries().getFirst());
    }

    @Test void unreadableOrDamagedDataIsNotReplaced() throws IOException {
        var path = dir.resolve("library.json");
        var library = new VoxelPresetLibrary(path);
        library.save("title",effects);
        var valid = Files.readString(path);
        for (var bad : new String[]{"", "{", "null", "{}",valid.replace("SWIRL","UNKNOWN"),
                valid.replace("1.75","-1.75"),valid.replace("version","unsupported")}) {
            Files.writeString(path,bad);
            assertThrows(IOException.class,() -> new VoxelPresetLibrary(path));
            assertThrows(IOException.class,() -> library.save("new",effects));
            assertEquals(bad,Files.readString(path));
            assertEquals(1,library.entries().size());
        }
    }

    @Test void missingTimingUsesModeDefaultsWithoutRewritingOrAcceptingDamage() throws IOException {
        var path = dir.resolve("paints.json");
        var library = new VoxelPresetLibrary(path);
        var once = new VoxelPaint(VoxelPaint.Mode.SCAN,VoxelGraphic.Material.RED,2,0);
        var loop = new VoxelPaint(VoxelPaint.Mode.SWEEP,VoxelGraphic.Material.WHITE,1,0);
        var value = new VoxelEffects(VoxelEffects.OFF,VoxelEffects.OFF,1,VoxelEffects.Morph.OFF,1,
                once,java.util.Map.of(VoxelLayers.Slot.FRONT,loop));
        library.save("paint",value);
        var json = com.google.gson.JsonParser.parseString(Files.readString(path)).getAsJsonObject();
        var settings = json.getAsJsonArray("entries").get(0).getAsJsonObject().getAsJsonObject("effects");
        var paint = settings.getAsJsonObject("paint");
        paint.remove("timing");
        settings.getAsJsonObject("layerPaints").getAsJsonObject("FRONT").remove("timing");
        Files.writeString(path,json.toString());
        assertEquals(value,new VoxelPresetLibrary(path).entries().getFirst().effects());
        assertEquals(json.toString(),Files.readString(path));
        paint.add("timing",com.google.gson.JsonNull.INSTANCE);
        Files.writeString(path,json.toString());
        assertThrows(IOException.class,()->new VoxelPresetLibrary(path));
    }
}
