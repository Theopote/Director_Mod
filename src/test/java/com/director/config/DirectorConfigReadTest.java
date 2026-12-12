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
        assertNotNull(config.compatibility.requiredMods);
    }
}
