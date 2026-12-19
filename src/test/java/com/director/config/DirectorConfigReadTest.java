package com.director.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class DirectorConfigReadTest {
    @Test void normalizesBeforePublishing(@TempDir Path dir) throws Exception {
        var file = Files.writeString(dir.resolve("director.json"), """
                {"ui":{"defaultFps":999,"autoSaveIntervalSeconds":-1},
                 "performance":{"maxSelectedBlocks":2147483647,"maxBlocksPerContainer":-2,
                   "timelineWorldPlacementsPerFrame":0,"timelineVisibilityServerTickMultiplierCatchUp":-1},
                 "debug":null,"compatibility":{"requiredMods":null}}
                """);
        var config = DirectorConfig.readConfig(file);
        assertEquals(60f, config.ui.defaultFps);
        assertEquals(1, config.ui.autoSaveIntervalSeconds);
        assertEquals(200000, config.performance.maxSelectedBlocks);
        assertEquals(200000, config.performance.maxBlocksPerContainer);
        assertEquals(1, config.performance.timelineWorldPlacementsPerFrame);
        assertEquals(1, config.performance.timelineVisibilityServerTickMultiplierCatchUp);
        assertNotNull(config.debug);
        assertEquals("VIRTUAL", config.debug.seasonBackend);
        assertNotNull(config.compatibility.requiredMods);
    }

    @Test void missingSeasonBackendDefaultsToVirtual(@TempDir Path dir) throws Exception {
        var file = Files.writeString(dir.resolve("director.json"), """
                {"configVersion":"1.0","debug":{"enableDebugMode":false}}
                """);
        var config = DirectorConfig.readConfig(file);
        assertEquals("VIRTUAL", config.debug.seasonBackend);
    }

    @Test void explicitLegacyDebugConfigIsPreserved(@TempDir Path dir) throws Exception {
        var file = Files.writeString(dir.resolve("director.json"), """
                {"configVersion":"1.0","debug":{"enableDebugMode":true,"seasonBackend":"legacy"}}
                """);
        var config = DirectorConfig.readConfig(file);
        assertEquals("LEGACY", config.debug.seasonBackend);
    }

    @Test void illegalSeasonBackendMigratesToVirtual(@TempDir Path dir) throws Exception {
        var file = Files.writeString(dir.resolve("director.json"), """
                {"configVersion":"1.0","debug":{"seasonBackend":"experimental"}}
                """);
        var config = DirectorConfig.readConfig(file);
        assertEquals("VIRTUAL", config.debug.seasonBackend);
    }

    @Test void virtualCasingNormalizedIdempotently(@TempDir Path dir) throws Exception {
        var file = Files.writeString(dir.resolve("director.json"), """
                {"configVersion":"1.0","debug":{"seasonBackend":"Virtual"}}
                """);
        var first = DirectorConfig.readConfig(file);
        assertEquals("VIRTUAL", first.debug.seasonBackend);
        Files.writeString(file, """
                {"configVersion":"1.0","debug":{"seasonBackend":"VIRTUAL"}}
                """);
        var second = DirectorConfig.readConfig(file);
        assertEquals("VIRTUAL", second.debug.seasonBackend);
    }
}
