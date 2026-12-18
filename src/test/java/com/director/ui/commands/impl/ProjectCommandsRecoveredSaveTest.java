package com.director.ui.commands.impl;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.dialogs.DialogManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 1.4 DIR-012-00: recovered-save confirm must bind project identity. */
class ProjectCommandsRecoveredSaveTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void resetStatus() {
        com.director.persistence.PersistenceSaveStatus.resetForTests();
    }

    @Test
    void cancelConfirmKeepsProtectionAndDoesNotSave() throws Exception {
        Path file = tempDir.resolve("cancel/timeline_model.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"schemaVersion\":2,\"tracks\":[]}");
        String original = Files.readString(file);

        TimelineModel model = recoveredModel(file);
        ProjectCommandsImpl commands = new ProjectCommandsImpl(model, new DialogManager(), () -> {});
        commands.saveProject();
        assertNotNull(commands.pendingRecoveredSaveForTests());

        commands.cancelRecoveredSaveForTests();
        assertNull(commands.pendingRecoveredSaveForTests());
        assertTrue(model.isRecoveredPartialLoad());
        assertFalse(TimelineModelPersistence.saveToFile(model, model.getViewportState(), file));
        assertEquals(original, Files.readString(file));
    }

    @Test
    void confirmThenSuccessfulSaveLiftsProtection() throws Exception {
        Path file = tempDir.resolve("ok/timeline_model.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"schemaVersion\":2,\"tracks\":[]}");
        String original = Files.readString(file);

        TimelineModel model = recoveredModel(file);
        model.addTrack(new TimelineTrack("camera", TrackType.CAMERA));
        ProjectCommandsImpl commands = new ProjectCommandsImpl(model, new DialogManager(), () -> {});
        commands.saveProject();
        commands.confirmRecoveredSaveForTests();

        assertFalse(model.isRecoveredPartialLoad());
        assertNull(commands.pendingRecoveredSaveForTests());
        assertNotEquals(original, Files.readString(file));
    }

    @Test
    void staleConfirmAfterIdentityChangeDoesNotPerformSave() throws Exception {
        Path file = tempDir.resolve("stale/timeline_model.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"schemaVersion\":2,\"tracks\":[]}");
        String original = Files.readString(file);

        TimelineModel model = recoveredModel(file);
        ProjectCommandsImpl commands = new ProjectCommandsImpl(model, new DialogManager(), () -> {});
        commands.saveProject();
        assertNotNull(commands.pendingRecoveredSaveForTests());

        // Simulate project identity change while the dialog is still open.
        model.clearRecoveryContext();
        model.addTrack(new TimelineTrack("extra", TrackType.CAMERA));

        commands.confirmRecoveredSaveForTests();
        assertNull(commands.pendingRecoveredSaveForTests());
        assertFalse(model.isRecoveredOverwriteAuthorized());
        assertEquals(original, Files.readString(file));
    }

    @Test
    void staleConfirmDoesNotFallBackToOrdinarySave() throws Exception {
        Path file = tempDir.resolve("nofallback/timeline_model.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"schemaVersion\":2,\"tracks\":[]}");

        TimelineModel model = recoveredModel(file);
        ProjectCommandsImpl commands = new ProjectCommandsImpl(model, new DialogManager(), () -> {});
        commands.saveProject();

        model.clearRecoveryContext();
        long revisionBefore = model.getProjectRevision();
        commands.confirmRecoveredSaveForTests();

        assertEquals(revisionBefore, model.getProjectRevision());
        assertNull(commands.pendingRecoveredSaveForTests());
    }

    @Test
    void samePathReloadInvalidatesPreviousRecoveredConfirm() throws Exception {
        Path file = tempDir.resolve("reload/timeline_model.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"schemaVersion\":2,\"tracks\":[]}");
        String original = Files.readString(file);

        TimelineModel model = recoveredModel(file);
        ProjectCommandsImpl commands = new ProjectCommandsImpl(model, new DialogManager(), () -> {});
        commands.saveProject();
        var first = commands.pendingRecoveredSaveForTests();
        assertNotNull(first);
        long capturedRevision = first.projectRevision();

        // Same path after in-place restore: projectRevision advances (open/reload production path).
        TimelineModel staging = new TimelineModel(new TimelineViewportState(), false);
        staging.setSuppressPersistenceWrites(true);
        model.commitRestoredState(staging, model.getViewportState());
        model.markRecoveredPartialLoad(file);
        assertNotEquals(capturedRevision, model.getProjectRevision());

        commands.confirmRecoveredSaveForTests();
        assertNull(commands.pendingRecoveredSaveForTests());
        assertTrue(model.isRecoveredPartialLoad());
        assertEquals(original, Files.readString(file));
    }

    private static TimelineModel recoveredModel(Path file) {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(false);
        model.markRecoveredPartialLoad(file);
        assertTrue(model.isRecoveredPartialLoad());
        return model;
    }
}
