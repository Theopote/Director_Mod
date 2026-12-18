package com.director.ui.actor.model;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.util.WorldIdentifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.5.1 DIR-020-R01: rejected import must not leave disk side effects. */
class BbModelImportCommandRejectCleanupTest {

    private static final String TINY_PNG_B64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==";

    @TempDir
    Path tempDir;

    private TimelineCommandHistory history;
    private TimelineModel model;

    @BeforeEach
    void setUp() {
        WorldIdentifier.overrideWorldSavePathForTesting(tempDir);
        history = new TimelineCommandHistory();
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        history.setModel(model);
        TimelineCommandBridge.bind(history);
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
    }

    @Test
    void rejectedImportWhileExportBlockedRollsBackTextures() throws Exception {
        Path file = tempDir.resolve("model.bbmodel");
        Files.writeString(file, """
                {
                  "meta": { "format_version": "4.5", "model_format": "free" },
                  "resolution": { "width": 16, "height": 16 },
                  "elements": [
                    {
                      "uuid": "e1",
                      "name": "box",
                      "from": [0, 0, 0],
                      "to": [8, 8, 8],
                      "origin": [0, 0, 0],
                      "faces": { "north": { "uv": [0, 0, 8, 8], "texture": 0 } }
                    }
                  ],
                  "outliner": [
                    { "name": "root", "uuid": "b0", "origin": [0, 0, 0], "children": ["e1"] }
                  ],
                  "textures": [
                    {
                      "id": "0",
                      "name": "0",
                      "source": "data:image/png;base64,%s"
                    }
                  ]
                }
                """.formatted(TINY_PNG_B64));

        Path textureDir = tempDir.resolve("director").resolve("custom_model_textures").resolve("reject_model");
        Path textureFile = textureDir.resolve("0.png");
        assertFalse(Files.exists(textureFile));

        // Unbind history so Bridge throws before apply — still must clean importer writes.
        TimelineCommandBridge.bind(null);
        assertThrows(IllegalStateException.class, () ->
                BbModelAssetEditing.importFile(model, file, "rig_reject", "reject_model", null));

        // Re-bind and force REJECTED via export block is harder in unit tests; simulate unbound
        // history path which fails before command — catch must rollback.
        // Importer writes then Bridge throws → catch rollback.
        assertFalse(Files.exists(textureFile), "failed import must roll back extracted texture");
        if (Files.isDirectory(textureDir)) {
            try (var stream = Files.list(textureDir)) {
                assertTrue(stream.findAny().isEmpty(), "texture dir must be empty after rollback");
            }
        }
    }

    @Test
    void explicitRejectedResultRollsBackAfterImporterWrite() throws Exception {
        // Cover the APPLIED check path: bind a history that rejects every command.
        TimelineCommandBridge.bind(new TimelineCommandHistory() {
            @Override
            public TimelineCommand.Result executeCommand(TimelineCommand command) {
                return TimelineCommand.Result.REJECTED;
            }
        });

        Path file = tempDir.resolve("model2.bbmodel");
        Files.writeString(file, """
                {
                  "meta": { "format_version": "4.5", "model_format": "free" },
                  "resolution": { "width": 16, "height": 16 },
                  "elements": [
                    {
                      "uuid": "e1",
                      "name": "box",
                      "from": [0, 0, 0],
                      "to": [8, 8, 8],
                      "origin": [0, 0, 0]
                    }
                  ],
                  "outliner": [
                    { "name": "root", "uuid": "b0", "origin": [0, 0, 0], "children": ["e1"] }
                  ],
                  "textures": [
                    {
                      "id": "tex",
                      "source": "data:image/png;base64,%s"
                    }
                  ]
                }
                """.formatted(TINY_PNG_B64));

        Path textureFile = tempDir.resolve("director").resolve("custom_model_textures")
                .resolve("reject_model_b").resolve("tex.png");

        assertThrows(IllegalStateException.class, () ->
                BbModelAssetEditing.importFile(model, file, "rig_reject_b", "reject_model_b", null));
        assertFalse(Files.exists(textureFile), "REJECTED command must roll back importer textures");
    }
}
