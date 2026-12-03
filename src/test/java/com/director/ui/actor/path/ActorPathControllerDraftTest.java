package com.director.ui.actor.path;

import com.director.timeline.model.entity.ActorRouteClip;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ActorPathControllerDraftTest {
    @Test void rejectsNonFiniteDraftBeforeItCanBeCached() {
        assertThrows(IllegalArgumentException.class, () -> ActorPathController.validateDraftPoints(
                List.of(new Vector3f(Float.NaN,0,0)), ActorRouteClip.InterpolationMode.CATMULL_ROM));
        assertDoesNotThrow(() -> ActorPathController.validateDraftPoints(
                List.of(new Vector3f(), new Vector3f(1,2,3)), ActorRouteClip.InterpolationMode.CATMULL_ROM));
    }

    private ActorPathController controller() throws Exception {
        var constructor = ActorPathController.class.getDeclaredConstructor(); constructor.setAccessible(true);
        return constructor.newInstance();
    }
    private void set(ActorPathController controller, String field, Object value) throws Exception {
        var member = ActorPathController.class.getDeclaredField(field); member.setAccessible(true); member.set(controller, value);
    }
    @SuppressWarnings("unchecked") private List<Vec3d> points(ActorPathController controller) throws Exception {
        var member = ActorPathController.class.getDeclaredField("pathPoints"); member.setAccessible(true);
        return (List<Vec3d>) member.get(controller);
    }
    @Test void sceneCurvePickFindsVisibleUnlockedPathWithoutLoadingItFirst() throws Exception {
        var c = controller(); var path = new com.director.actor.path.ActorPathDefinition("Pick test");
        path.setWaypoints(List.of(new Vector3f(-1,0,5),new Vector3f(1,0,5)));
        var library = com.director.actor.path.ActorPathLibraryManager.getInstance(); library.add(path);
        var method = ActorPathController.class.getDeclaredMethod("pickLibraryPath", Vec3d.class, Vec3d.class); method.setAccessible(true);
        try {
            assertEquals(path.getId(), method.invoke(c, Vec3d.ZERO, new Vec3d(0,0,1)));
            path.setVisible(false); assertNotEquals(path.getId(), method.invoke(c, Vec3d.ZERO, new Vec3d(0,0,1)));
            path.setVisible(true); path.setLocked(true); assertNotEquals(path.getId(), method.invoke(c, Vec3d.ZERO, new Vec3d(0,0,1)));
        } finally { library.remove(path.getId()); }
    }
    @Test void completingSinglePointDraftCancelsWithoutCreatingPath() throws Exception {
        var controller = controller(); points(controller).add(new Vec3d(1,2,3));
        set(controller, "drawing", true); set(controller, "selectedAnchorIndex", 0);
        controller.finalizePath(); assertFalse(controller.isDrawing());
        assertEquals(0, controller.getAnchorCount()); assertEquals(-1, controller.getSelectedAnchorIndex());
    }
    @Test void startingNewDraftClearsOldRouteBindingWithoutChangingRoute() throws Exception {
        var controller = controller(); var source = new ActorRouteClip("Old", 0, 3);
        source.setWaypoints(List.of(new Vector3f(), new Vector3f(4,0,0)));
        set(controller, "editingClip", source); set(controller, "editingLibraryPathId", UUID.randomUUID());
        points(controller).add(new Vec3d(9,9,9)); set(controller, "selectedAnchorIndex", 0);
        var method = ActorPathController.class.getDeclaredMethod("beginNewDraft"); method.setAccessible(true); method.invoke(controller);
        assertFalse(controller.isRouteEditing()); assertFalse(controller.isLibraryEditing());
        assertEquals(0, controller.getAnchorCount()); assertEquals(-1, controller.getSelectedAnchorIndex());
        assertEquals(new Vector3f(4,0,0), source.getWaypoints().getLast());
    }
    @Test void cancellationRestoresDraftAndReleaseCannotCommitCancelledGesture() throws Exception {
        var controller = controller(); var before = List.of(Vec3d.ZERO, new Vec3d(4,0,0));
        points(controller).addAll(List.of(Vec3d.ZERO, new Vec3d(10,0,0)));
        set(controller, "anchorDragActive", true); set(controller, "anchorDragDirty", true);
        set(controller, "dragBeforePoints", before); controller.cancelAnchorDrag();
        assertEquals(before, controller.getAnchorPositions()); controller.finishAnchorDrag();
        assertEquals(before, controller.getAnchorPositions());
    }
    @Test void deactivationDiscardsGestureAndClearsPersistentTargetReference() throws Exception {
        var controller = controller(); var source = new ActorRouteClip("Route", 0, 3);
        source.setWaypoints(List.of(new Vector3f(), new Vector3f(4,0,0)));
        set(controller, "active", true); set(controller, "editingClip", source);
        set(controller, "anchorDragActive", true); set(controller, "anchorDragDirty", true);
        set(controller, "dragBeforePoints", List.of(Vec3d.ZERO, new Vec3d(4,0,0)));
        points(controller).addAll(List.of(Vec3d.ZERO, new Vec3d(20,0,0))); controller.deactivate();
        assertFalse(controller.isActive()); assertFalse(controller.isRouteEditing()); assertEquals(0, controller.getAnchorCount());
        assertEquals(new Vector3f(4,0,0), source.getWaypoints().getLast()); controller.finishAnchorDrag();
        assertEquals(new Vector3f(4,0,0), source.getWaypoints().getLast());
    }

    private Object invoke(ActorPathController controller, String name) throws Exception {
        var method = ActorPathController.class.getDeclaredMethod(name);
        method.setAccessible(true); return method.invoke(controller);
    }

    @Test void draftsPersistAndRecoverSeparatelyAcrossWorldPaths(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var c = controller();
        try {
            for (String world : List.of("one", "two")) {
                var path = java.nio.file.Files.createDirectories(dir.resolve(world));
                com.director.util.WorldIdentifier.overrideWorldSavePathForTesting(path);
                points(c).clear(); invoke(c, "loadLocalDraft");
                points(c).add(new Vec3d(world.equals("one") ? 1 : 2, 0, 0));
                invoke(c, "saveLocalDraft");
                assertTrue(java.nio.file.Files.exists(path.resolve("director/actor-path-draft.json")));
            }
            com.director.util.WorldIdentifier.overrideWorldSavePathForTesting(dir.resolve("one"));
            points(c).clear(); assertEquals(true, invoke(c, "loadLocalDraft"));
            assertEquals(new Vec3d(1,0,0), points(c).getFirst());
        } finally { com.director.util.WorldIdentifier.overrideWorldSavePathForTesting(null); }
    }

    @Test void failedDiskWriteRecoversFromMemory(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var c = controller();
        try {
            com.director.util.WorldIdentifier.overrideWorldSavePathForTesting(dir);
            invoke(c, "loadLocalDraft");
            java.nio.file.Files.writeString(dir.resolve("director"), "blocks directory creation");
            points(c).add(new Vec3d(3,4,5)); invoke(c, "saveLocalDraft");
            points(c).clear(); assertEquals(true, invoke(c, "loadLocalDraft"));
            assertEquals(new Vec3d(3,4,5), points(c).getFirst());
        } finally { com.director.util.WorldIdentifier.overrideWorldSavePathForTesting(null); }
    }


    @Test void corruptMemoryFallsBackToDiskWithoutFailureNotice(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var c = controller();
        try {
            com.director.util.WorldIdentifier.overrideWorldSavePathForTesting(dir);
            invoke(c, "loadLocalDraft"); points(c).add(new Vec3d(1,2,3)); invoke(c, "saveLocalDraft");
            var field = ActorPathController.class.getDeclaredField("memoryDrafts"); field.setAccessible(true);
            @SuppressWarnings("unchecked") var drafts = (java.util.Map<java.nio.file.Path, Object>) field.get(c);
            var type = Class.forName(ActorPathController.class.getName() + "$StoredDraft");
            var ctor = type.getDeclaredConstructors()[0]; ctor.setAccessible(true);
            drafts.put(dir.resolve("director/actor-path-draft.json"), ctor.newInstance(
                    List.of(new Vector3f(Float.NaN,0,0)), ActorRouteClip.InterpolationMode.CATMULL_ROM));
            points(c).clear(); assertEquals(true, invoke(c, "loadLocalDraft"));
            assertEquals(new Vec3d(1,2,3), points(c).getFirst());
            var notified = ActorPathController.class.getDeclaredField("draftFailureNotified"); notified.setAccessible(true);
            assertFalse(notified.getBoolean(c));
            try (var files = java.nio.file.Files.list(dir.resolve("director"))) {
                assertEquals(1, files.count());
            }
        } finally { com.director.util.WorldIdentifier.overrideWorldSavePathForTesting(null); }
    }
}
